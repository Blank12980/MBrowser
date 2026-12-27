package app.mbrowser.viewmodel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.translation.AtlasVlmEndpoint
import app.mbrowser.engine.translation.CachedImageText
import app.mbrowser.engine.translation.ComicDetection
import app.mbrowser.engine.translation.ImageTextRegion
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.asImageRegions
import app.mbrowser.engine.translation.attachComicLayout
import app.mbrowser.engine.translation.bitmapFingerprint
import app.mbrowser.engine.translation.comicRecognitionAreas
import app.mbrowser.engine.translation.detectComicRegions
import app.mbrowser.engine.translation.mlKitOcr
import app.mbrowser.engine.translation.mangaOcr
import app.mbrowser.engine.translation.paddleVlOcr
import app.mbrowser.engine.translation.recognizeImageRegions
import app.mbrowser.engine.translation.resolveEffectiveOcrForLanguage
import app.mbrowser.engine.translation.withSoundEffects
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

internal data class PageImageTranslation(
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val cachedCount: Int = 0,
    val requested: Boolean = false,
    val error: String? = null,
    val failedImageIds: List<String> = emptyList(),
)

/**
 * Shared image capture, bitmap downsampling, OCR recognition + caching,
 * DOM progress badge emission, and payload construction helper for translation coordinators.
 */
internal class WebImageCaptureHelper(
    private val state: UiStateHolder,
    private val proxyPort: ProxyResolutionPort,
    private val aiResolver: AiRuntimeResolverPort,
    private val privacy: PrivacyProxyCoordinator,
    private val geckoEngine: MBrowserGeckoEngine,
    private val ocrManager: OcrEngineManager,
    private val models: TranslationModelStore,
    private val pageTranslationCache: PageTranslationCache,
) {
    suspend fun captureImage(
        imageId: String,
        imageUrl: String,
        tab: BrowserTabState,
        documentId: String? = null,
        documentUrl: String? = null,
        offlineOnly: Boolean = state.value.translationSettings.offlineOnly || tab.isOffline,
    ): CapturedImage? {
        val fromDom = geckoEngine.requestTabCommand("fetchImageBase64", tab.id, timeoutMs = FETCH_IMAGE_TIMEOUT_MS) {
            if (documentId != null) put("documentId", documentId)
            if (documentUrl != null) put("documentUrl", documentUrl)
            put("imageId", imageId)
            put("imageUrl", imageUrl)
            put("offlineOnly", offlineOnly)
        }
        if (fromDom?.optString("error") == "document_changed") return null
        val sourceUrl = fromDom?.optString("sourceUrl")?.takeIf(String::isNotBlank) ?: imageUrl
        val actualDocumentUrl = fromDom?.optString("documentUrl")?.takeIf(String::isNotBlank) ?: documentUrl
        val inline = fromDom?.optString("dataUrl").orEmpty().takeIf { it.startsWith("data:", true) }
        val result: Pair<ByteArray, String>? = when {
            inline != null -> proxyPort.fetchBytesWithProxy(inline, maxBytes = MAX_CAPTURE_BYTES)
            sourceUrl.startsWith("data:", true) -> proxyPort.fetchBytesWithProxy(sourceUrl, maxBytes = MAX_CAPTURE_BYTES)
            else -> fetchRemoteOrSiteCached(sourceUrl, tab, actualDocumentUrl, fromDom?.optString("referrerPolicy").orEmpty(), offlineOnly)
        }
        val bytes = result?.first?.takeIf(ByteArray::isNotEmpty) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val mime = bounds.outMimeType ?: return null
        return CapturedImage(
            bytes = bytes,
            mimeType = mime,
            imageId = fromDom?.optString("imageId")?.takeIf(String::isNotBlank) ?: imageId,
            sourceUrl = sourceUrl,
            documentId = fromDom?.optString("documentId")?.takeIf(String::isNotBlank) ?: documentId,
            documentUrl = actualDocumentUrl,
            version = fromDom?.takeUnless { it.isNull("imageVersion") }?.optInt("imageVersion", -1)?.takeIf { it >= 0 },
        )
    }

    private fun fetchRemoteOrSiteCached(
        sourceUrl: String,
        tab: BrowserTabState,
        actualDocumentUrl: String?,
        referrerPolicy: String,
        offlineOnly: Boolean,
    ): Pair<ByteArray, String>? {
        val docHost = runCatching {
            Uri.parse(actualDocumentUrl ?: tab.offlineSourceUrl ?: tab.url).host.orEmpty().lowercase(Locale.ROOT)
        }.getOrDefault("")
        val siteCached = if (!tab.incognito && docHost.isNotBlank() && sourceUrl.startsWith("http", true)) {
            val raw = RustBridge.cacheGet(docHost, SiteImageCacheCodec.cacheKey(sourceUrl))
            if (raw.isNotEmpty()) SiteImageCacheCodec.decode(raw)?.let { (mime, b) -> b to mime } else null
        } else {
            null
        }
        return siteCached ?: if (!offlineOnly && sourceUrl.startsWith("http", true)) {
            proxyPort.fetchBytesWithProxy(
                sourceUrl,
                incognito = tab.incognito,
                imageDocumentUrl = actualDocumentUrl ?: tab.offlineSourceUrl ?: tab.url,
                imageReferrerPolicy = referrerPolicy,
                maxBytes = MAX_CAPTURE_BYTES,
            )
        } else {
            null
        }
    }

    fun prepareModelInput(captured: CapturedImage, maxDimension: Int): Pair<ByteArray, String>? {
        if (captured.mimeType in PASSTHROUGH_IMAGE_MIMES) return captured.bytes to captured.mimeType
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(captured.bytes, 0, captured.bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h).coerceAtLeast(1)
        val aspect = longSide.toFloat() / shortSide.toFloat()
        var sampleSize = 1
        if (aspect > STRIP_ASPECT_RATIO) {
            val shortCap = maxDimension.coerceIn(MIN_SHORT_CAP, MAX_SHORT_CAP)
            while (shortSide / sampleSize / 2 >= shortCap && (w / sampleSize) * (h / sampleSize) > STRIP_PIXEL_TARGET) {
                sampleSize *= 2
            }
            while ((w / sampleSize) * (h / sampleSize) > MAX_PIXEL_BUDGET) {
                sampleSize *= 2
            }
        } else {
            while (longSide / sampleSize > maxDimension.coerceIn(MIN_DIM_FLOOR, MAX_DIM_CAP) * 2) {
                sampleSize *= 2
            }
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeByteArray(captured.bytes, 0, captured.bytes.size, options) ?: return null
        return try {
            val encoded = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.PNG, FULL_QUALITY, encoded)) encoded.toByteArray() to "image/png" else null
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun recognizeTranslationBitmap(
        bitmap: Bitmap,
        group: String,
        tab: BrowserTabState,
        settings: TranslationSettings,
    ): List<ImageTextRegion> {
        val ocr = state.value.ocrSettings
        val pack = settings.effectivePaddleRecPack()
        val det = models.installedPath("paddle-v6-det")
        val rec = models.installedPath(pack)
        val packSource = if (settings.effectiveMarianModelId(true).isNotBlank()) {
            models.packages.firstOrNull { it.id == settings.effectiveMarianModelId(true) }?.source.orEmpty()
        } else {
            ""
        }
        val effectiveOcr = resolveEffectiveOcrForLanguage(
            settings = settings,
            sourceLanguage = settings.sourceLanguage.ifBlank { packSource },
            hasPaddle = det != null || ocrManager.store.paddleStatus().ready,
        )
        val comic = if (settings.comicDetector) {
            checkNotNull(models.installedComicDetectorPath()) {
                appStr(R.string.capture_download_text_bubble_detector, "Download the text & speech-bubble detector")
            }
        } else {
            null
        }
        val fingerprint = bitmapFingerprint(bitmap)
        val signature = RustBridge.json.encodeToString(
            listOf(
                "comic-layout-v1", fingerprint, effectiveOcr.name, settings.sourceLanguage, pack, ocr.preferredEngine,
                ocr.languages.joinToString(), det?.name.orEmpty(), rec?.name.orEmpty(),
                models.installedPath("manga-ocr")?.name.orEmpty(), comic?.name.orEmpty(),
                settings.comicDetector.toString(), settings.paddleVlEndpoint,
                ocrManager.store.paddleDetFile.lastModified().toString(),
                ocrManager.store.paddleRecFile.lastModified().toString(),
            ),
        )
        val cacheScope = pageTranslationCache.imageScope(tab.profileId, "ocr", tab.id.takeIf { tab.incognito })
        pageTranslationCache.lookupOcr(cacheScope, signature)?.let { cached ->
            return cached.asImageRegions(group, settings.sourceLanguage)
                .withSoundEffects(settings.comicSoundEffects)
                .map { region -> region.atSource(fingerprint, "image", group) }
        }
        val regions = recognizeImageRegions(bitmap, group, settings.sourceLanguage) { tile ->
            recognizeTileRegions(tile, group, tab, settings, effectiveOcr, ocr, pack, det, rec, comic)
        }
        currentCoroutineContext().ensureActive()
        pageTranslationCache.storeOcr(cacheScope, signature, regions.map {
            CachedImageText(it.block.text, it.bounds, it.block.kind, it.speechBubble, it.angle)
        })
        return regions.withSoundEffects(settings.comicSoundEffects).map { it.atSource(fingerprint, "image", group) }
    }

    private suspend fun recognizeTileRegions(
        tile: Bitmap,
        group: String,
        tab: BrowserTabState,
        settings: TranslationSettings,
        effectiveOcr: TranslationOcr,
        ocr: OcrSettings,
        pack: String,
        det: java.io.File?,
        rec: java.io.File?,
        comic: java.io.File?,
    ): List<OcrLine> {
        val engine = when (val preferred = OcrEngineKind.fromWire(ocr.preferredEngine)) {
            OcrEngineKind.TESSERACT_5, OcrEngineKind.PADDLE_OCR -> preferred
            else -> ocrManager.resolvedEngine(ocr)
        }
        val comicRegions = comic?.let { detectComicRegions(tile, it) }
        val lines = when (effectiveOcr) {
            TranslationOcr.ML_KIT -> mlKitOcr(tile, settings.sourceLanguage)
            TranslationOcr.MANGA -> recognizeMangaTile(tile, comicRegions, det, directory = models.installedPath("manga-ocr"))
            TranslationOcr.PADDLE_VL -> {
                check(!settings.offlineOnly && settings.engine(true) !in setOf(TranslationEngineKind.LLM, TranslationEngineKind.LEGACY)) {
                    appStr(
                        R.string.capture_paddle_vl_requires_local_online,
                        "For PaddleOCR-VL select Local translation and turn off Offline-only mode",
                    )
                }
                val (proxy, creds) = resolveOcrProxyAndCreds(settings.paddleVlEndpoint)
                    ?: throw app.mbrowser.engine.ProxyRouteBlocked()
                paddleVlOcr(tile, settings.paddleVlEndpoint, proxy, creds)
            }
            TranslationOcr.PADDLE, TranslationOcr.PADDLE_TINY, TranslationOcr.TESSERACT ->
                recognizePaddleOrTesseractTile(tile, group, tab, effectiveOcr, ocr, pack, det, rec, comicRegions, engine)
        }
        return if (comicRegions == null) lines else attachComicLayout(lines, comicRegions)
    }

    private fun resolveOcrProxyAndCreds(
        url: String,
    ): Pair<java.net.Proxy, app.mbrowser.engine.HttpProxyCredentials?>? {
        val st = state.value
        val tab = st.activeTab
        val route = st.proxyRouting().resolve(url, tab.incognito, tab.incognitoProxyEnabled)
        if (route.blocked) return null
        val proxy = route.profile ?: return java.net.Proxy.NO_PROXY to null
        val javaProxy = java.net.Proxy(
            if (proxy.protocol == app.mbrowser.data.ProxyProtocol.SOCKS5) java.net.Proxy.Type.SOCKS else java.net.Proxy.Type.HTTP,
            java.net.InetSocketAddress.createUnresolved(app.mbrowser.engine.proxyEndpointHost(proxy.host), proxy.port),
        )
        val creds = proxy.takeIf { it.username.isNotBlank() }
            ?.let { app.mbrowser.engine.HttpProxyCredentials(it.username, it.password) }
        return javaProxy to creds
    }

    private suspend fun recognizeMangaTile(
        tile: Bitmap,
        comicRegions: List<ComicDetection>?,
        det: java.io.File?,
        directory: java.io.File?,
    ): List<OcrLine> {
        val checkedDir = checkNotNull(directory) {
            appStr(R.string.capture_download_manga_ocr, "Download Manga OCR in translation settings")
        }
        val boxes = comicRegions?.let(::comicRecognitionAreas)
            ?: ocrManager.paddle.detectTranslationRegions(
                tile,
                checkNotNull(det) { appStr(R.string.capture_download_paddle_detector, "Download the PaddleOCR detector") },
            )
        return mangaOcr(tile, boxes, checkedDir)
    }

    private suspend fun recognizePaddleOrTesseractTile(
        tile: Bitmap,
        group: String,
        tab: BrowserTabState,
        effectiveOcr: TranslationOcr,
        ocr: OcrSettings,
        pack: String,
        det: java.io.File?,
        rec: java.io.File?,
        comicRegions: List<ComicDetection>?,
        engine: OcrEngineKind,
    ): List<OcrLine> {
        val isPaddleOcr = effectiveOcr == TranslationOcr.PADDLE || effectiveOcr == TranslationOcr.PADDLE_TINY
        return when {
            isPaddleOcr && comicRegions != null && rec != null -> {
                val boxes = comicRecognitionAreas(comicRegions)
                if (boxes.isNotEmpty()) ocrManager.recognizeTranslationPaddleCrops(tile, boxes, rec, det).getOrThrow() else emptyList()
            }
            isPaddleOcr && det != null && rec != null -> ocrManager.recognizeTranslationPaddle(tile, det, rec).getOrThrow().lines
            else -> {
                val validPack = (effectiveOcr != TranslationOcr.PADDLE && effectiveOcr != TranslationOcr.PADDLE_TINY) ||
                    pack == "paddle-v6-rec"
                check(validPack) {
                    appStr(
                        R.string.capture_download_paddle_detector_and_pack,
                        "Download the PaddleOCR detector and %1\$s pack in translation settings",
                        pack,
                    )
                }
                val selected = if (effectiveOcr == TranslationOcr.TESSERACT) OcrEngineKind.TESSERACT_5 else OcrEngineKind.PADDLE_OCR
                val paddleReady = selected == OcrEngineKind.TESSERACT_5 ||
                    engine == OcrEngineKind.PADDLE_OCR || ocrManager.store.paddleStatus().ready
                check(paddleReady) {
                    appStr(R.string.capture_download_paddle_models, "Download PaddleOCR models in translation settings")
                }
                ocrManager.recognize(
                    cacheKey = "translation:${tab.profileId}:$group:${UUID.randomUUID()}",
                    bitmap = tile,
                    settings = ocr,
                    forceEngine = selected,
                    cacheResult = false,
                ).getOrThrow().lines
            }
        }
    }

    fun emitImageStatuses(
        tab: BrowserTabState,
        documentId: String?,
        documentUrl: String?,
        updates: List<ImageTranslationStatus>,
        clearAll: Boolean = false,
    ) {
        state.update { st ->
            if (st.activeTabId != tab.id || st.activeProfileId != tab.profileId) return@update st
            val nextMap = if (clearAll) LinkedHashMap<String, ImageTranslationStatus>() else LinkedHashMap(st.imageTranslationStatuses)
            updates.forEach { nextMap[it.imageId] = it }
            val activeWorkers = nextMap.values.count { it.stage.isInFlight && it.stage != ImageTranslationStage.QUEUED }
            val inFlightProgressSum = nextMap.values
                .filter { it.stage.isInFlight }
                .sumOf { it.progress.coerceIn(0, MAX_INFLIGHT_PCT) }
                .toFloat() / PCT_DIVISOR
            st.copy(
                imageTranslationStatuses = nextMap,
                translationProgress = st.translationProgress.copy(
                    activeImageWorkers = activeWorkers,
                    inFlightImageProgressSum = inFlightProgressSum,
                ),
            )
        }
        if (clearAll || updates.isNotEmpty()) {
            val payloadArr = JSONArray()
            for (u in updates) {
                payloadArr.put(
                    JSONObject()
                        .put("imageId", u.imageId)
                        .put("imageUrl", u.imageUrl)
                        .put("stage", u.stage.wire)
                        .put("progress", u.progress),
                )
            }
            geckoEngine.sendTabCommand("updateImageTranslationBadges", tab.id) {
                documentId?.takeIf(String::isNotBlank)?.let { put("documentId", it) }
                documentUrl?.takeIf(String::isNotBlank)?.let { put("documentUrl", it) }
                if (clearAll) put("clearAll", true)
                put("updates", payloadArr)
            }
        }
    }

    fun toAtlasEndpoint(rt: ResolvedAiModelRuntime?): AtlasVlmEndpoint? {
        if (rt == null || rt.effectiveSecretKey.isBlank()) return null
        val (proxy, creds) = aiResolver.resolveJavaProxyForRuntime(rt)
        return AtlasVlmEndpoint(
            modelId = rt.model.id,
            modelName = rt.model.modelId,
            baseUrl = rt.effectiveBaseUrl,
            apiKey = rt.effectiveSecretKey,
            providerName = rt.provider.name,
            proxy = proxy,
            proxyCredentials = creds,
            reasoningEffort = rt.model.reasoningEffort,
        )
    }

    fun imageBatchPayload(
        images: List<PageImageInput>,
        host: String,
        language: String,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject {
        val toDto = AiModelsCoordinator::resolvedToDtoJson
        return JSONObject()
            .put("images", JSONArray(images.map { it.payload(host) }))
            .put("targetLanguage", language)
            .put("fallbackModel", if (cfg.enableFallbackModel && fallback != null) JSONObject(toDto(fallback)) else JSONObject.NULL)
            .put("maxImageDim", cfg.maxImageDimensionPx)
            .put("webpQuality", cfg.webpQuality)
            .put("maxParallel", cfg.maxParallelAiRequests)
            .put("maxRetries", cfg.maxRetries)
            .put("imageCompressionEnabled", cfg.imageCompressionEnabled)
            .put("imageCompressionFormat", cfg.imageCompressionFormat)
    }

    fun redrawPayload(
        images: List<PageImageInput>,
        host: String,
        language: String,
        model: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject = imageBatchPayload(images, host, language, fallback, cfg)
        .put("imageModel", JSONObject(AiModelsCoordinator.resolvedToDtoJson(model)))

    fun resultFirstError(logs: List<AiRequestTelemetryDto>): String? =
        logs.firstOrNull { it.feature == "translate_image" && it.errorMessage != null }?.errorMessage

    private companion object {
        const val FETCH_IMAGE_TIMEOUT_MS = 15_000L
        const val MAX_CAPTURE_BYTES = 24 * 1024 * 1024
        const val FULL_QUALITY = 100
        const val MAX_INFLIGHT_PCT = 99
        const val PCT_DIVISOR = 100f
        const val STRIP_ASPECT_RATIO = 2.2f
        const val MIN_SHORT_CAP = 768
        const val MAX_SHORT_CAP = 1600
        const val STRIP_PIXEL_TARGET = 12_000_000
        const val MAX_PIXEL_BUDGET = 16_000_000
        const val MIN_DIM_FLOOR = 256
        const val MAX_DIM_CAP = 2048
        val PASSTHROUGH_IMAGE_MIMES = setOf("image/png", "image/jpeg", "image/webp")
    }
}
