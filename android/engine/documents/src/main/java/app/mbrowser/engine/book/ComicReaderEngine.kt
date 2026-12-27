package app.mbrowser.engine.book

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.annotation.StringRes
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.writeFileAtomically
import app.mbrowser.engine.writeTextAtomically
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val COMIC_ID_HASH_BYTES = 8
private const val DEFAULT_CACHE_MAX_BYTES = 128L * 1024 * 1024
private const val CACHE_JPEG_QUALITY = 90
private const val EXPORT_JPEG_QUALITY = 88
private const val EXPORT_WEBP_QUALITY = 85
private const val EXPORT_PNG_QUALITY = 100

enum class ComicReadingMode(
    val wire: String,
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    SINGLE_LTR("ltr", R.string.doc_comic_ltr, "Pages (left to right)"),
    MANGA_RTL("rtl", R.string.doc_comic_rtl, "Manga (right to left)"),
    WEBTOON("webtoon", R.string.doc_comic_webtoon, "Webtoon (scroll)"),
    ;

    val label: String
        get() = docStr(labelRes, fallbackLabel)

    companion object {
        fun fromWire(raw: String?): ComicReadingMode =
            entries.firstOrNull { it.wire == raw } ?: SINGLE_LTR
    }
}

enum class ComicExportFormat(
    val wire: String,
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
    val ext: String,
    val quality: Int,
) {
    JPEG("jpeg", R.string.doc_comic_exp_jpeg, "JPEG (compact)", "jpg", EXPORT_JPEG_QUALITY),
    WEBP("webp", R.string.doc_comic_exp_webp, "WebP (smallest size)", "webp", EXPORT_WEBP_QUALITY),
    PNG("png", R.string.doc_comic_exp_png, "PNG (lossless)", "png", EXPORT_PNG_QUALITY),
    ;

    val label: String
        get() = docStr(labelRes, fallbackLabel)

    internal fun compressFormat(): Bitmap.CompressFormat = when (this) {
        JPEG -> Bitmap.CompressFormat.JPEG
        PNG -> Bitmap.CompressFormat.PNG
        WEBP -> Bitmap.CompressFormat.valueOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "WEBP_LOSSY" else "WEBP",
        )
    }
}

@Serializable
data class ComicReadingState(
    val comicId: String,
    val title: String = "",
    val lastPageIndex: Int = 0,
    val totalPages: Int = 0,
    val readingModeWire: String = ComicReadingMode.SINGLE_LTR.wire,
    val updatedAtMs: Long = 0L,
)

fun computeComicId(name: String, sourcePathOrUri: String?, pageCount: Int): String {
    val cleanName = name.trim()
    val seed = when {
        !sourcePathOrUri.isNullOrBlank() -> "src:${sourcePathOrUri.trim()}|pages:$pageCount"
        else -> "name:$cleanName|pages:$pageCount"
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
    return digest.take(COMIC_ID_HASH_BYTES).joinToString("") { "%02x".format(it) }
}

/**
 * Atomic JSON store for per-comic last page and reading mode (`ltr`, `rtl`, `webtoon`).
 */
class ComicStateStore(private val baseDir: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun fileFor(comicId: String): File {
        val safeId = comicId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").ifBlank { "default" }
        if (!baseDir.exists()) baseDir.mkdirs()
        return File(baseDir, "$safeId.json").also { target ->
            require(target.canonicalFile.parentFile == baseDir.canonicalFile) {
                docStr(R.string.doc_comic_err_state_dir, "Path escapes comic state directory")
            }
        }
    }

    @Synchronized
    fun load(comicId: String, defaultTitle: String = ""): ComicReadingState {
        val file = fileFor(comicId)
        if (!file.isFile) return ComicReadingState(comicId = comicId, title = defaultTitle)
        return runCatching {
            json.decodeFromString<ComicReadingState>(file.readText(Charsets.UTF_8))
        }.getOrElse { ComicReadingState(comicId = comicId, title = defaultTitle) }
    }

    @Synchronized
    fun save(state: ComicReadingState) {
        val file = fileFor(state.comicId)
        val payload = json.encodeToString(state.copy(updatedAtMs = System.currentTimeMillis()))
        writeTextAtomically(file, payload, Charsets.UTF_8)
    }
}

/**
 * Bounded LRU-by-mtime disk cache for translated comic pages so flipping back and exporting
 * reuse prior translations instantly without hitting translation quotas again.
 */
class ComicTranslatedPageCache(
    private val baseDir: File,
    private val maxTotalBytes: Long = DEFAULT_CACHE_MAX_BYTES,
) {
    private val lock = Any()

    private fun dirFor(comicId: String): File {
        val safeId = comicId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").ifBlank { "default" }
        return File(baseDir, safeId).also { target ->
            require(target.canonicalFile.parentFile == baseDir.canonicalFile) {
                docStr(R.string.doc_comic_err_cache_dir, "Path escapes comic page cache directory")
            }
        }
    }

    private fun safeLangPrefix(targetLang: String): String {
        val clean = targetLang.trim().lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9_-]"""), "").take(16)
        return if (clean.isEmpty()) "" else "${clean}_"
    }

    private fun pageFile(comicId: String, pageIndex: Int, targetLang: String = ""): File =
        File(dirFor(comicId), String.format(Locale.ROOT, "%spage_%05d.jpg", safeLangPrefix(targetLang), pageIndex))

    fun has(comicId: String, pageIndex: Int, targetLang: String = ""): Boolean =
        synchronized(lock) { pageFile(comicId, pageIndex, targetLang).isFile }

    fun get(comicId: String, pageIndex: Int, targetLang: String = ""): Bitmap? {
        val file = synchronized(lock) {
            pageFile(comicId, pageIndex, targetLang).takeIf { it.isFile }?.also {
                it.setLastModified(System.currentTimeMillis())
            }
        } ?: return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    fun put(comicId: String, pageIndex: Int, bitmap: Bitmap, targetLang: String = "") {
        synchronized(lock) {
            val dir = dirFor(comicId).apply { if (!exists()) mkdirs() }
            val target = pageFile(comicId, pageIndex, targetLang)
            runCatching {
                writeFileAtomically(target) { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, CACHE_JPEG_QUALITY, out.buffered())) {
                        docStr(R.string.doc_comic_err_compress, "Failed to compress page %1\$d", pageIndex + 1)
                    }
                }
            }
            pruneOldestLocked(protectedFile = target)
        }
    }

    fun clearForComic(comicId: String, targetLang: String = "") {
        synchronized(lock) {
            val dir = dirFor(comicId)
            if (targetLang.isBlank()) {
                dir.deleteRecursively()
            } else {
                val prefix = safeLangPrefix(targetLang)
                dir.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
            }
        }
    }

    private fun pruneOldestLocked(protectedFile: File? = null) {
        if (!baseDir.exists()) return
        val protectedCanon = protectedFile?.canonicalFile
        val allFiles = baseDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
        var total = allFiles.sumOf { it.length() }
        if (total <= maxTotalBytes) return
        val sorted = allFiles
            .filter { protectedCanon == null || it.canonicalFile != protectedCanon }
            .sortedBy { it.lastModified() }
        for (file in sorted) {
            if (total <= maxTotalBytes) break
            val len = file.length()
            if (file.delete()) total -= len
        }
    }
}

/**
 * Streams comic pages into a CBZ ZIP archive using JPEG, WebP, or PNG compression.
 */
object ComicCbzExporter {
    suspend fun export(
        outputStream: OutputStream,
        pageCount: Int,
        format: ComicExportFormat,
        loadPage: suspend (Int) -> Bitmap,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        recycleBitmaps: Boolean = false,
    ) {
        val compressFmt = format.compressFormat()
        ZipOutputStream(outputStream.buffered()).use { zip ->
            for (idx in 0 until pageCount) {
                currentCoroutineContext().ensureActive()
                val bitmap = loadPage(idx)
                try {
                    zip.putNextEntry(ZipEntry(String.format(Locale.ROOT, "%04d.%s", idx + 1, format.ext)))
                    check(bitmap.compress(compressFmt, format.quality, zip)) {
                        docStr(R.string.doc_comic_err_compress, "Failed to compress page %1\$d", idx + 1)
                    }
                    zip.closeEntry()
                } finally {
                    if (recycleBitmaps && !bitmap.isRecycled) bitmap.recycle()
                }
                onProgress(idx + 1, pageCount)
            }
        }
    }
}
