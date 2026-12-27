package app.mbrowser.engine.ocr

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Proxy
import java.io.File

/**
 * Coordinates multi-engine OCR (PaddleOCR ONNX, Tesseract 5, and Xiaomi-OCR-0 / Vision AI fallback)
 * with an in-memory LRU cache keyed by source cacheKey + requested engine/markdown mode.
 */
class OcrEngineManager(context: Context, val store: OcrModelStore) {
    constructor(context: Context) : this(context, OcrModelStore(context.applicationContext))
    val tesseract = TesseractOcrEngine(store)
    val paddle = PaddleOnnxOcrEngine(store)
    val xiaomi = XiaomiOcrEngine()

    private val recognitionMutex = Mutex()
    private val cache = object : LruCache<String, OcrResult>(32) {}
    private val translationDictionaries by lazy {
        context.applicationContext.assets.open("translation-ocr-dictionaries.json").bufferedReader().use {
            RustBridge.json.decodeFromString<Map<String, List<String>>>(it.readText())
        }
    }

    private val yamlDictCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun resolveTranslationDictionary(recognizerDir: File): List<String> {
        val packId = recognizerDir.parentFile?.name.orEmpty()
        val staticDict = translationDictionaries[packId]?.takeIf { it.isNotEmpty() }
        val cacheKey = recognizerDir.absolutePath
        val resolved = staticDict ?: yamlDictCache[cacheKey] ?: run {
            val yml = File(recognizerDir, "inference.yml")
            if (yml.isFile) {
                parseYamlCharacterDict(yml).also { if (it.isNotEmpty()) yamlDictCache[cacheKey] = it }
            } else {
                emptyList()
            }
        }
        return resolved
    }

    suspend fun recognizeTranslationPaddle(bitmap: Bitmap, detector: File, recognizer: File): Result<OcrResult> =
        recognitionMutex.withLock {
            val dictionary = resolveTranslationDictionary(recognizer)
            paddle.recognize(bitmap, File(detector, "inference.onnx"), File(recognizer, "inference.onnx"), dictionary)
        }

    suspend fun recognizeTranslationPaddleCrops(
        bitmap: Bitmap,
        boxes: List<NormalizedRect>,
        recognizer: File,
        detectorFallback: File? = null,
    ): Result<List<OcrLine>> = recognitionMutex.withLock {
        val dictionary = resolveTranslationDictionary(recognizer)
        check(dictionary.isNotEmpty()) {
            mlStr(
                R.string.ml_ocr_dict_missing,
                "OCR dictionary for %1\$s not found",
                recognizer.parentFile?.name ?: recognizer.name,
            )
        }
        paddle.recognizeCrops(
            bitmap = bitmap,
            boxes = boxes,
            recFile = File(recognizer, "inference.onnx"),
            dict = dictionary,
            detFallbackFile = detectorFallback?.let { File(it, "inference.onnx").takeIf(File::isFile) },
        )
    }

    internal fun parseYamlCharacterDict(file: File): List<String> {
        val chars = mutableListOf<String>()
        var inDict = false
        file.forEachLine(Charsets.UTF_8) { raw ->
            val trimmed = raw.trim()
            if (trimmed.startsWith("character_dict:")) {
                inDict = true
                return@forEachLine
            }
            if (inDict) {
                when {
                    raw.startsWith("  -") || trimmed.startsWith("- ") -> {
                        val entry = trimmed.removePrefix("-").trim()
                        val singleQuoted = entry.length >= 2 && entry.startsWith('\'') && entry.endsWith('\'')
                        val doubleQuoted = entry.length >= 2 && entry.startsWith('"') && entry.endsWith('"')
                        val unquoted = if (singleQuoted || doubleQuoted) {
                            entry.substring(1, entry.length - 1)
                        } else entry
                        chars += unquoted
                    }
                    trimmed.isNotEmpty() && !raw.startsWith(" ") -> inDict = false
                }
            }
        }
        return chars
    }

    fun clearCache() {
        cache.evictAll()
    }

    fun resolvedEngine(settings: OcrSettings): OcrEngineKind {
        val preferred = OcrEngineKind.fromWire(settings.preferredEngine)
        if (preferred != OcrEngineKind.AUTO) return preferred
        if (store.paddleStatus().ready) return OcrEngineKind.PADDLE_OCR
        if (store.isTesseractReady(settings.languages)) return OcrEngineKind.TESSERACT_5
        return OcrEngineKind.XIAOMI_OCR_0
    }

    fun availabilitySummary(settings: OcrSettings, hasVisionFallback: Boolean): String {
        val paddleReady = store.paddleStatus().ready
        val tessReady = store.isTesseractReady(settings.languages)
        val xiaomiReady = settings.xiaomiBaseUrl.isNotBlank() || (settings.allowVisionFallback && hasVisionFallback)
        return when {
            paddleReady -> mlStr(R.string.ml_ocr_paddle_offline, "PaddleOCR (offline)")
            tessReady -> "Tesseract 5 (${store.resolveTesseractLanguageSpec(settings.languages)})"
            xiaomiReady -> "Xiaomi-OCR-0 / Vision AI"
            else -> mlStr(R.string.ml_ocr_none_installed, "No models installed")
        }
    }

    suspend fun recognize(
        cacheKey: String,
        bitmap: Bitmap,
        settings: OcrSettings,
        forceEngine: OcrEngineKind? = null,
        markdownMode: Boolean = false,
        visionFallbackEndpoint: XiaomiOcrEngine.EndpointConfig? = null,
        proxyForUrl: (String) -> Proxy? = { Proxy.NO_PROXY },
        cacheResult: Boolean = true,
        incognito: Boolean = false,
        proxyCredentialsForUrl: (String) -> HttpProxyCredentials? = { null },
    ): Result<OcrResult> {
        val effectiveCache = cacheResult && !incognito
        val target = forceEngine ?: OcrEngineKind.fromWire(settings.preferredEngine)
        val fullKey = "$cacheKey|${target.wire}|$markdownMode|${settings.languages.joinToString(",")}"
        if (effectiveCache) cache.get(fullKey)?.let { cached -> return Result.success(cached) }

        return recognitionMutex.withLock {
            if (effectiveCache) cache.get(fullKey)?.let { cached -> return@withLock Result.success(cached) }
            val result = when {
                markdownMode || target == OcrEngineKind.XIAOMI_OCR_0 ->
                    runXiaomiOrFallback(
                        bitmap = bitmap,
                        settings = settings,
                        markdownMode = markdownMode,
                        visionFallbackEndpoint = visionFallbackEndpoint,
                        proxyForUrl = proxyForUrl,
                        proxyCredentialsForUrl = proxyCredentialsForUrl,
                    )
                target == OcrEngineKind.PADDLE_OCR ->
                    paddle.recognize(bitmap)
                target == OcrEngineKind.TESSERACT_5 ->
                    tesseract.recognize(bitmap, settings.languages)
                else -> recognizeAuto(bitmap, settings, visionFallbackEndpoint, proxyForUrl, proxyCredentialsForUrl)
            }
            if (effectiveCache) result.onSuccess { res -> cache.put(fullKey, res) }
            result
        }
    }

    private suspend fun recognizeAuto(
        bitmap: Bitmap,
        settings: OcrSettings,
        visionFallbackEndpoint: XiaomiOcrEngine.EndpointConfig?,
        proxyForUrl: (String) -> Proxy?,
        proxyCredentialsForUrl: (String) -> HttpProxyCredentials?,
    ): Result<OcrResult> {
        val canFallbackVision =
            settings.xiaomiBaseUrl.isNotBlank() || (settings.allowVisionFallback && visionFallbackEndpoint != null)
        return when {
            store.paddleStatus().ready -> {
                val primary = paddle.recognize(bitmap)
                when {
                    primary.isSuccess && !primary.getOrNull()?.fullText.isNullOrBlank() -> primary
                    store.isTesseractReady(settings.languages) -> tesseract.recognize(bitmap, settings.languages)
                    canFallbackVision -> runXiaomiOrFallback(
                        bitmap = bitmap,
                        settings = settings,
                        markdownMode = false,
                        visionFallbackEndpoint = visionFallbackEndpoint,
                        proxyForUrl = proxyForUrl,
                        proxyCredentialsForUrl = proxyCredentialsForUrl,
                    )
                    else -> primary
                }
            }
            store.isTesseractReady(settings.languages) ->
                tesseract.recognize(bitmap, settings.languages)
            canFallbackVision ->
                runXiaomiOrFallback(
                    bitmap = bitmap,
                    settings = settings,
                    markdownMode = false,
                    visionFallbackEndpoint = visionFallbackEndpoint,
                    proxyForUrl = proxyForUrl,
                    proxyCredentialsForUrl = proxyCredentialsForUrl,
                )
            else -> Result.failure(
                IllegalStateException(
                    mlStr(
                        R.string.ml_ocr_none_configured,
                        "No OCR engine configured. Download PaddleOCR / Tesseract 5 or specify a Xiaomi-OCR-0 server.",
                    ),
                ),
            )
        }
    }

    private suspend fun runXiaomiOrFallback(
        bitmap: Bitmap,
        settings: OcrSettings,
        markdownMode: Boolean,
        visionFallbackEndpoint: XiaomiOcrEngine.EndpointConfig?,
        proxyForUrl: (String) -> Proxy?,
        proxyCredentialsForUrl: (String) -> HttpProxyCredentials?,
    ): Result<OcrResult> {
        suspend fun recognizeEndpoint(endpoint: XiaomiOcrEngine.EndpointConfig): Result<OcrResult> {
            val route = proxyForUrl(endpoint.baseUrl)
                ?: return Result.failure(
                    java.io.IOException(mlStr(R.string.ml_ocr_kill_switch, "Kill Switch blocked network OCR")),
                )
            val useTabRoute = !endpoint.hasExplicitProxy && endpoint.proxy == Proxy.NO_PROXY && route != Proxy.NO_PROXY
            val config = if (useTabRoute) {
                endpoint.copy(proxy = route, proxyCredentials = proxyCredentialsForUrl(endpoint.baseUrl))
            } else {
                endpoint
            }
            return xiaomi.recognize(bitmap, config, markdownMode)
        }

        val dedicatedUrl = settings.xiaomiBaseUrl.trim()
        if (dedicatedUrl.isNotBlank()) {
            val dedicatedCfg = XiaomiOcrEngine.EndpointConfig(
                baseUrl = dedicatedUrl,
                modelName = settings.xiaomiModel.ifBlank { "xiaomi-ocr-0" },
                apiKey = settings.xiaomiApiKey,
            )
            val res = recognizeEndpoint(dedicatedCfg)
            if (res.isSuccess || !settings.allowVisionFallback || visionFallbackEndpoint == null) {
                return res
            }
        }
        if (settings.allowVisionFallback && visionFallbackEndpoint != null) {
            return recognizeEndpoint(visionFallbackEndpoint)
        }
        return Result.failure(
            IllegalStateException(
                mlStr(
                    R.string.ml_ocr_xiaomi_setup,
                    "Configure Xiaomi-OCR-0 server URL (vLLM/Ollama) or add a Vision AI model for fallback OCR.",
                ),
            ),
        )
    }
}
