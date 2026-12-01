package app.mbrowser.engine.ocr

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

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

class OcrModelStore(private val context: Context) {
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
            tesseractInstalled = File(tessdataDir, "$code.traineddata").let { it.isFile && it.length() > 10_000L },
        )

    fun installedTesseractCodes(): List<String> =
        tessdataDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".traineddata", true) && it.length() > 10_000L }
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
        downloadAtomically(info.tesseractUrl, dest, proxy, onProgress)
    }

    suspend fun downloadPaddleOcrPack(
        languageGroup: String = "cyrillic_latin",
        proxy: Proxy = Proxy.NO_PROXY,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): Result<PaddlePackStatus> = withContext(Dispatchers.IO) {
        val detUrl = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/detection/v5/det.onnx"
        val (recUrl, dictUrl) = when (languageGroup) {
            "cjk_en" -> "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/chinese/rec.onnx" to
                "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/chinese/dict.txt"
            "english" -> "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/english/rec.onnx" to
                "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/english/dict.txt"
            else -> "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/eslav/rec.onnx" to
                "https://huggingface.co/monkt/paddleocr-onnx/resolve/main/languages/eslav/dict.txt"
        }
        onProgress("Детектор текста (det.onnx)", 0.05f)
        downloadAtomically(detUrl, paddleDetFile, proxy) { p ->
            onProgress("Детектор текста (det.onnx)", p * 0.45f)
        }.onFailure { return@withContext Result.failure(it) }

        onProgress("Распознавание (rec.onnx)", 0.45f)
        downloadAtomically(recUrl, paddleRecFile, proxy) { p ->
            onProgress("Распознавание (rec.onnx)", 0.45f + p * 0.45f)
        }.onFailure { return@withContext Result.failure(it) }

        onProgress("Словарь символов (dict.txt)", 0.90f)
        downloadAtomically(dictUrl, paddleDictFile, proxy) { p ->
            onProgress("Словарь символов (dict.txt)", 0.90f + p * 0.10f)
        }.onFailure { return@withContext Result.failure(it) }

        Result.success(paddleStatus())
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
            check(tmp.length() > 32L) { "Выбран пустой файл модели" }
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
    }

    internal fun validateModelUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    private fun downloadAtomically(
        url: String,
        dest: File,
        proxy: Proxy,
        onProgress: (Float) -> Unit,
    ): Result<File> = runCatching {
        check(validateModelUrl(url)) { "Недопустимый URL модели" }
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        var currentUrl = url
        for (hop in 0..5) {
            val conn = (URL(currentUrl).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MBrowser/1.0")
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                        ?: error("Пустой редирект при загрузке модели")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                check(code in 200..299) { "HTTP $code при загрузке ${dest.name}" }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        var readTotal = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            readTotal += n
                            if (total > 0) onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
                check(tmp.length() > 32L) { "Загружен пустой файл ${dest.name}" }
                if (dest.exists()) dest.delete()
                check(tmp.renameTo(dest)) { "Не удалось переместить ${dest.name}" }
                onProgress(1f)
                return@runCatching dest
            } finally {
                conn.disconnect()
            }
        }
        error("Слишком много редиректов при загрузке ${dest.name}")
    }.onFailure {
        File(dest.parentFile, "${dest.name}.part").delete()
    }

    companion object {
        fun buildJavaProxy(protocol: String, host: String, port: Int): Proxy =
            when {
                host.isBlank() || port <= 0 || protocol.equals("DIRECT", true) -> Proxy.NO_PROXY
                protocol.equals("SOCKS5", true) -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
                else -> Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            }
    }
}
