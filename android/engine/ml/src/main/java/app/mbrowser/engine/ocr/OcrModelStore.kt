package app.mbrowser.engine.ocr

import android.content.Context
import android.net.Uri
import app.mbrowser.engine.HttpFileTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

data class OcrLanguagePackInfo(
    val code: String,
    val label: String,
    val tesseractUrl: String,
    val approxSizeMb: String,
    val tesseractInstalled: Boolean,
)

data class PaddlePackStatus(
    val detInstalled: Boolean,
    val recInstalled: Boolean,
    val dictInstalled: Boolean,
) {
    val ready: Boolean get() = detInstalled && recInstalled && dictInstalled
}

class OcrModelStore(
    private val context: Context,
    private val transfer: HttpFileTransfer,
    private val transferOptions: (String, Proxy) -> HttpFileTransfer.Options,
) {
    constructor(context: Context) : this(context, HttpFileTransfer(), { _, proxy ->
        HttpFileTransfer.Options(proxy = proxy, routeKey = proxy.toString())
    })

    private val downloads = Mutex()
    private val rootDir: File get() = File(context.filesDir, "ocr_models").apply { mkdirs() }
    val tesseractRootDir: File get() = File(rootDir, "tesseract").apply { mkdirs() }
    val tessdataDir: File get() = File(tesseractRootDir, "tessdata").apply { mkdirs() }
    val paddleDir: File get() = File(rootDir, "paddle").apply { mkdirs() }

    val paddleDetFile: File get() = File(paddleDir, "det.onnx")
    val paddleRecFile: File get() = File(paddleDir, "rec.onnx")
    val paddleDictFile: File get() = File(paddleDir, "dict.txt")

    fun paddleStatus(): PaddlePackStatus = PaddlePackStatus(
        detInstalled = paddleDetFile.isFile && paddleDetFile.length() > 100_000L,
        recInstalled = paddleRecFile.isFile && paddleRecFile.length() > 100_000L,
        dictInstalled = paddleDictFile.isFile && paddleDictFile.length() > 64L,
    )

    fun availableTesseractLanguages(): List<OcrLanguagePackInfo> = listOf(
        langInfo("rus", "Русский", "1.3 МБ"),
        langInfo("eng", "English", "4.1 МБ"),
        langInfo("jpn", "Японский (манга)", "2.5 МБ"),
        langInfo("chi_sim", "Китайский (упр.)", "2.4 МБ"),
        langInfo("kor", "Корейский", "1.7 МБ"),
        langInfo("deu", "Немецкий", "1.5 МБ"),
        langInfo("fra", "Французский", "1.1 МБ"),
        langInfo("ukr", "Украинский", "1.3 МБ"),
    )

    private fun langInfo(code: String, label: String, sizeMb: String): OcrLanguagePackInfo =
        OcrLanguagePackInfo(
            code = code,
            label = label,
            tesseractUrl = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/$code.traineddata",
            approxSizeMb = sizeMb,
            tesseractInstalled = File(tessdataDir, "$code.traineddata").let {
                it.isFile && it.length() > MIN_TESSDATA_BYTES
            },
        )

    fun installedTesseractCodes(): List<String> =
        tessdataDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".traineddata", true) && it.length() > MIN_TESSDATA_BYTES }
            ?.map { it.name.removeSuffix(".traineddata") }
            ?.sorted()
            ?: emptyList()

    fun isTesseractReady(preferredLanguages: List<String>): Boolean {
        val installed = installedTesseractCodes()
        if (installed.isEmpty()) return false
        return preferredLanguages.any { it in installed } || installed.isNotEmpty()
    }

    fun resolveTesseractLanguageSpec(preferredLanguages: List<String>): String {
        val installed = installedTesseractCodes().toSet()
        val matched = preferredLanguages.filter { it in installed }
        return (matched.ifEmpty { installed.take(2) }).joinToString("+")
    }

    suspend fun downloadTesseractLanguage(
        code: String,
        proxy: Proxy = Proxy.NO_PROXY,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        val info = availableTesseractLanguages().firstOrNull { it.code == code }
            ?: return@withContext Result.failure(IllegalArgumentException("Неизвестный языковой пакет: $code"))
        val dest = File(tessdataDir, "$code.traineddata")
        downloads.withLock { downloadAtomically(info.tesseractUrl, dest, proxy, onProgress = onProgress) }
    }

    suspend fun downloadPaddleOcrPack(
        languageGroup: String = "cyrillic_latin",
        proxy: Proxy = Proxy.NO_PROXY,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): Result<PaddlePackStatus> = withContext(Dispatchers.IO) {
        downloads.withLock {
            val repository = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main"
            val language = when (languageGroup) {
                "cjk_en" -> "chinese"
                "english" -> "english"
                else -> "eslav"
            }
            val staging = File(paddleDir, ".download-$language")
            if (!staging.isDirectory && !staging.mkdir()) {
                return@withLock Result.failure(IllegalStateException("Не удалось подготовить загрузку PaddleOCR"))
            }
            suspend fun downloadStage(path: String, destination: File, label: String, from: Float, weight: Float): Result<File> {
                val staged = File(staging, destination.name)
                if (staged.isFile) return Result.success(staged)
                onProgress(label, from)
                return downloadAtomically("$repository/$path", staged, proxy, scratch = paddleDir) {
                    onProgress(label, from + it * weight)
                }
            }
            val det = downloadStage("detection/v5/det.onnx", paddleDetFile, "Детектор текста (det.onnx)", 0f, 0.45f)
                .getOrElse { return@withLock Result.failure(it) }
            val rec = downloadStage("languages/$language/rec.onnx", paddleRecFile, "Распознавание (rec.onnx)", 0.45f, 0.45f)
                .getOrElse { return@withLock Result.failure(it) }
            val dict = downloadStage("languages/$language/dict.txt", paddleDictFile, "Словарь символов (dict.txt)", 0.9f, 0.1f)
                .getOrElse { return@withLock Result.failure(it) }

            runCatching {
                for ((staged, destination) in listOf(det to paddleDetFile, rec to paddleRecFile, dict to paddleDictFile)) {
                    val ready = staged.copyTo(File(staging, ".${staged.name}.install"), overwrite = true)
                    Files.move(ready.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                }
                staging.deleteRecursively()
                paddleStatus()
            }
        }
    }

    suspend fun importModelFile(uri: Uri, targetRole: String): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = when (targetRole) {
                "paddle_det" -> paddleDetFile
                "paddle_rec" -> paddleRecFile
                "paddle_dict" -> paddleDictFile
                else -> {
                    val clean = targetRole.replace(Regex("[^a-zA-Z0-9_.-]"), "_").ifBlank { "custom" }
                    val filename = if (clean.endsWith(".traineddata", true)) clean else "$clean.traineddata"
                    File(tessdataDir, filename)
                }
            }
            val tmp = File(dest.parentFile, "${dest.name}.part")
            checkNotNull(context.contentResolver.openInputStream(uri)) { "Не удалось открыть файл" }.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            check(tmp.length() > MIN_IMPORTED_MODEL_BYTES) { "Выбран пустой файл модели" }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "Не удалось сохранить модель" }
            dest
        }
    }

    fun deleteTesseractLanguage(code: String) {
        File(tessdataDir, "$code.traineddata").delete()
    }

    fun clearPaddleModels() {
        paddleDetFile.delete()
        paddleRecFile.delete()
        paddleDictFile.delete()
        listOf("chinese", "english", "eslav").forEach { File(paddleDir, ".download-$it").deleteRecursively() }
    }

    fun validateModelUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    private suspend fun downloadAtomically(
        url: String,
        dest: File,
        proxy: Proxy,
        scratch: File? = null,
        onProgress: (Float) -> Unit,
    ): Result<File> = runCatching {
        check(validateModelUrl(url)) { "Недопустимый URL модели" }
        val tmp = File(scratch ?: dest.parentFile, ".${dest.name}.download")
        if (scratch != null || !tmp.isFile) {
            transfer.download(url, tmp, transferOptions(url, proxy)) { progress ->
                if (progress.total > 0) onProgress((progress.bytes.toDouble() / progress.total).toFloat().coerceIn(0f, 1f))
            }
        }
        if (tmp.length() <= MIN_IMPORTED_MODEL_BYTES) {
            tmp.delete()
            error("Загружен пустой файл ${dest.name}")
        }
        Files.move(tmp.toPath(), dest.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        onProgress(1f)
        dest
    }.onFailure { failure ->
        if (failure is CancellationException) throw failure
    }

    companion object {
        private const val MIN_TESSDATA_BYTES = 10_000L
        private const val MIN_IMPORTED_MODEL_BYTES = 32L

        fun buildJavaProxy(protocol: String, host: String, port: Int): Proxy =
            when {
                host.isBlank() || port <= 0 || protocol.equals("DIRECT", true) -> Proxy.NO_PROXY
                protocol.equals("SOCKS5", true) -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
                else -> Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            }
    }
}
