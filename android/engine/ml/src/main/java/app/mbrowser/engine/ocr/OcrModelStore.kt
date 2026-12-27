package app.mbrowser.engine.ocr

import android.content.Context
import android.net.Uri
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID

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
        langInfo("rus", mlStr(R.string.ml_lang_ru, "Russian"), mlStr(R.string.ml_size_mb, "%1\$s MB", "1.3")),
        langInfo("eng", mlStr(R.string.ml_lang_en, "English"), mlStr(R.string.ml_size_mb, "%1\$s MB", "4.1")),
        langInfo("jpn", mlStr(R.string.ml_ocr_pack_ja, "Japanese (manga)"), mlStr(R.string.ml_size_mb, "%1\$s MB", "2.5")),
        langInfo("chi_sim", mlStr(R.string.ml_ocr_pack_zh_simp, "Chinese (Simpl.)"), mlStr(R.string.ml_size_mb, "%1\$s MB", "2.4")),
        langInfo("kor", mlStr(R.string.ml_lang_ko, "Korean"), mlStr(R.string.ml_size_mb, "%1\$s MB", "1.7")),
        langInfo("deu", mlStr(R.string.ml_lang_de, "German"), mlStr(R.string.ml_size_mb, "%1\$s MB", "1.5")),
        langInfo("fra", mlStr(R.string.ml_lang_fr, "French"), mlStr(R.string.ml_size_mb, "%1\$s MB", "1.1")),
        langInfo("ukr", mlStr(R.string.ml_lang_uk, "Ukrainian"), mlStr(R.string.ml_size_mb, "%1\$s MB", "1.3")),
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
        expectedSha256: String? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        val info = availableTesseractLanguages().firstOrNull { it.code == code }
            ?: return@withContext Result.failure(
                IllegalArgumentException(mlStr(R.string.ml_ocr_unknown_pack, "Unknown language pack: %1\$s", code)),
            )
        val dest = File(tessdataDir, "$code.traineddata")
        downloads.withLock { downloadAtomically(info.tesseractUrl, dest, proxy, expectedSha256 = expectedSha256, onProgress = onProgress) }
    }

    suspend fun downloadPaddleOcrPack(
        languageGroup: String = "cyrillic_latin",
        proxy: Proxy = Proxy.NO_PROXY,
        onProgress: (String, Float) -> Unit = { _, _ -> },
        expectedSha256s: Map<String, String> = emptyMap(),
    ): Result<PaddlePackStatus> = withContext(Dispatchers.IO) {
        downloads.withLock {
            val repository = "https://huggingface.co/monkt/paddleocr-onnx/resolve/main"
            val language = when (languageGroup) {
                "cjk_en" -> "chinese"
                "english" -> "english"
                else -> "eslav"
            }
            val staging = File(paddleDir, ".download-$language-${UUID.randomUUID()}")
            if (!staging.isDirectory && !staging.mkdirs()) {
                return@withLock Result.failure(
                    IllegalStateException(mlStr(R.string.ml_ocr_paddle_prep_err, "Failed to prepare PaddleOCR download")),
                )
            }
            try {
                suspend fun downloadStage(
                    path: String,
                    destination: File,
                    label: String,
                    from: Float,
                    weight: Float,
                ): Result<File> {
                    val staged = File(staging, destination.name)
                    onProgress(label, from)
                    return downloadAtomically(
                        url = "$repository/$path",
                        dest = staged,
                        proxy = proxy,
                        expectedSha256 = expectedSha256s[destination.name],
                    ) {
                        onProgress(label, from + it * weight)
                    }
                }
                val detLabel = mlStr(R.string.ml_ocr_step_det, "Text detector (det.onnx)")
                val det = downloadStage("detection/v5/det.onnx", paddleDetFile, detLabel, 0f, 0.45f)
                    .getOrElse { return@withLock Result.failure(it) }
                val recLabel = mlStr(R.string.ml_ocr_step_rec, "Recognizer (rec.onnx)")
                val rec = downloadStage("languages/$language/rec.onnx", paddleRecFile, recLabel, 0.45f, 0.45f)
                    .getOrElse { return@withLock Result.failure(it) }
                val dictLabel = mlStr(R.string.ml_ocr_step_dict, "Character dictionary (dict.txt)")
                val dict = downloadStage("languages/$language/dict.txt", paddleDictFile, dictLabel, 0.9f, 0.1f)
                    .getOrElse { return@withLock Result.failure(it) }
                swapPaddlePackAtomically(
                    listOf(det to paddleDetFile, rec to paddleRecFile, dict to paddleDictFile),
                    staging,
                )
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    private fun swapPaddlePackAtomically(
        pairs: List<Pair<File, File>>,
        staging: File,
    ): Result<PaddlePackStatus> = runCatching {
        val backupDir = File(staging, ".backup").apply { mkdirs() }
        val replaced = mutableListOf<Pair<File, File>>()
        var committed = false
        try {
            for ((staged, destination) in pairs) {
                val backup = File(backupDir, destination.name)
                if (destination.isFile) {
                    moveAtomicOrReplace(destination, backup)
                }
                replaced += destination to backup
                moveAtomicOrReplace(staged, destination)
            }
            committed = true
            paddleStatus()
        } finally {
            if (!committed) {
                replaced.asReversed().forEach { (destination, backup) ->
                    if (backup.isFile) {
                        runCatching { moveAtomicOrReplace(backup, destination) }
                    } else {
                        runCatching { destination.delete() }
                    }
                }
            }
        }
    }

    private fun moveAtomicOrReplace(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), REPLACE_EXISTING)
        }
    }

    suspend fun importModelFile(uri: Uri, targetRole: String): Result<File> = withContext(Dispatchers.IO) {
        downloads.withLock {
            runCatching {
                require(!targetRole.contains("..") && '/' !in targetRole && '\\' !in targetRole) {
                    mlStr(R.string.ml_ocr_bad_role, "Invalid model role name")
                }
                val dest = resolveImportDestination(targetRole)
                val tmp = File(dest.parentFile, ".${dest.name}.${UUID.randomUUID()}.part")
                var saved = false
                try {
                    checkNotNull(context.contentResolver.openInputStream(uri)) {
                        mlStr(R.string.ml_ocr_open_err, "Failed to open file")
                    }.use { input ->
                        copyBounded(input, tmp, MAX_IMPORTED_MODEL_BYTES)
                    }
                    check(tmp.length() > MIN_IMPORTED_MODEL_BYTES) {
                        mlStr(R.string.ml_ocr_empty_file, "Selected model file is empty")
                    }
                    moveAtomicOrReplace(tmp, dest)
                    saved = true
                    dest
                } finally {
                    if (!saved) tmp.delete()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun resolveImportDestination(targetRole: String): File = when (targetRole) {
        "paddle_det" -> paddleDetFile
        "paddle_rec" -> paddleRecFile
        "paddle_dict" -> paddleDictFile
        else -> {
            val clean = targetRole.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "custom" }
            val filename = if (clean.endsWith("_traineddata", true)) {
                clean.removeSuffix("_traineddata") + ".traineddata"
            } else {
                "$clean.traineddata"
            }
            File(tessdataDir, filename).also { target ->
                require(target.canonicalFile.parentFile == tessdataDir.canonicalFile) {
                    mlStr(R.string.ml_ocr_tess_escape, "Path escapes tessdata directory")
                }
            }
        }
    }

    private fun copyBounded(input: java.io.InputStream, dest: File, maxBytes: Long) {
        val buf = ByteArray(IMPORT_COPY_BUF_BYTES)
        var total = 0L
        dest.outputStream().use { output ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                check(total <= maxBytes) { mlStr(R.string.ml_ocr_size_128mb, "Imported model exceeds 128 MB limit") }
                output.write(buf, 0, read)
            }
        }
    }

    fun deleteTesseractLanguage(code: String) {
        if (!SAFE_OCR_CODE_REGEX.matches(code)) return
        File(tessdataDir, "$code.traineddata").delete()
    }

    fun clearPaddleModels() {
        paddleDetFile.delete()
        paddleRecFile.delete()
        paddleDictFile.delete()
        listOf("chinese", "english", "eslav").forEach { File(paddleDir, ".download-$it").deleteRecursively() }
    }

    fun validateModelUrl(url: String): Boolean =
        url.trim().startsWith("https://", ignoreCase = true)

    private suspend fun downloadAtomically(
        url: String,
        dest: File,
        proxy: Proxy,
        expectedSha256: String? = null,
        onProgress: (Float) -> Unit,
    ): Result<File> = runCatching {
        check(validateModelUrl(url)) { mlStr(R.string.ml_ocr_bad_url, "Invalid model URL") }
        val tmp = File(dest.parentFile, ".${dest.name}.${UUID.randomUUID()}.download")
        var moved = false
        try {
            transfer.download(url, tmp, transferOptions(url, proxy)) { progress ->
                if (progress.total > 0) {
                    onProgress((progress.bytes.toDouble() / progress.total).toFloat().coerceIn(0f, 1f))
                }
            }
            check(tmp.length() > MIN_IMPORTED_MODEL_BYTES) {
                mlStr(R.string.ml_ocr_empty_dl, "Downloaded file %1\$s is empty", dest.name)
            }
            val expected = expectedSha256?.trim()?.takeIf { it.isNotEmpty() }
            if (expected != null) {
                check(computeSha256(tmp).equals(expected, ignoreCase = true)) {
                    mlStr(R.string.ml_ocr_sha_failed, "Integrity check failed for %1\$s", dest.name)
                }
            }
            moveAtomicOrReplace(tmp, dest)
            moved = true
            onProgress(1f)
            dest
        } finally {
            if (!moved) {
                tmp.delete()
                File(tmp.path + ".mbrowser-part").delete()
                File(tmp.path + ".mbrowser-part.ranges").delete()
                File(tmp.path + ".mbrowser-part.ranges.new").delete()
            }
        }
    }.onFailure { failure ->
        if (failure is CancellationException) throw failure
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(IMPORT_COPY_BUF_BYTES)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val MIN_TESSDATA_BYTES = 10_000L
        private const val MIN_IMPORTED_MODEL_BYTES = 32L
        private const val MAX_IMPORTED_MODEL_BYTES = 128L * 1024L * 1024L
        private const val IMPORT_COPY_BUF_BYTES = 16 * 1024
        private val SAFE_OCR_CODE_REGEX = Regex("^[a-zA-Z0-9_-]{2,24}$")

        fun buildJavaProxy(protocol: String, host: String, port: Int): Proxy =
            when {
                host.isBlank() || port <= 0 || protocol.equals("DIRECT", true) -> Proxy.NO_PROXY
                protocol.equals("SOCKS5", true) -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
                else -> Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            }
    }
}
