package app.mbrowser.engine.book

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.Fb2Parser
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.readLocalDocument
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

enum class BookLibrarySort(val label: String) {
    RECENT("Недавние"),
    TITLE("По названию"),
    AUTHOR("По автору"),
    PROGRESS("По прогрессу"),
    ADDED("По дате добавления"),
}

val DEFAULT_BOOK_SHELVES: List<String> = listOf("Читаю", "Хочу прочитать", "Прочитано")

data class ImportBookResult(
    val entry: LibraryBookEntry,
    val alreadyExisted: Boolean,
)

fun inferBookFormatLabel(filename: String): String {
    val lower = filename.trim().lowercase(Locale.ROOT)
    if (lower.endsWith(".fb2.zip")) return "FB2"
    return when (lower.substringAfterLast('.', "")) {
        "fb2", "fbz" -> "FB2"
        "epub" -> "EPUB"
        "pdf" -> "PDF"
        "mobi", "prc", "azw", "azw3" -> "MOBI"
        "cbz", "cbr" -> "Комикс"
        "docx", "docm", "dotx", "dotm", "odt", "rtf" -> "Документ"
        "xlsx", "xlsm", "ods", "csv", "tsv", "tab" -> "Таблица"
        "pptx", "pptm", "odp" -> "Презентация"
        "md", "mdown", "markdown", "mdx" -> "Markdown"
        "html", "htm", "xhtml" -> "HTML"
        "txt", "log" -> "Текст"
        "" -> "Файл"
        else -> lower.substringAfterLast('.').uppercase(Locale.ROOT)
    }
}

fun cleanTitleFromFilename(filename: String): String {
    val base = if (filename.endsWith(".fb2.zip", ignoreCase = true)) {
        filename.dropLast(8)
    } else {
        val dot = filename.lastIndexOf('.')
        if (dot > 0) filename.substring(0, dot) else filename
    }
    return base.replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifBlank { filename }
}

fun computeFileContentHash(file: File): String {
    if (!file.isFile) return ""
    val digest = MessageDigest.getInstance("SHA-256")
    val len = file.length()
    digest.update(len.toString().toByteArray(Charsets.UTF_8))
    val window = 64 * 1024
    RandomAccessFile(file, "r").use { raf ->
        val buf = ByteArray(minOf(window.toLong(), len).toInt())
        if (buf.isNotEmpty()) {
            raf.readFully(buf)
            digest.update(buf)
        }
        if (len > window) {
            val tailSize = minOf(window.toLong(), len - window).toInt()
            val tailBuf = ByteArray(tailSize)
            raf.seek(len - tailSize)
            raf.readFully(tailBuf)
            digest.update(tailBuf)
        }
    }
    return digest.digest().take(8).joinToString("") { "%02x".format(it) }
}

fun filterAndSortLibraryBooks(
    books: List<LibraryBookEntry>,
    query: String = "",
    selectedShelf: String? = null,
    favoritesOnly: Boolean = false,
    selectedFormat: String? = null,
    sort: BookLibrarySort = BookLibrarySort.RECENT,
): List<LibraryBookEntry> {
    val q = query.trim().lowercase(Locale.ROOT)
    val filtered = books.filter { b ->
        val matchShelf = selectedShelf == null || b.shelf.equals(selectedShelf, ignoreCase = true)
        val matchFav = !favoritesOnly || b.favorite
        val matchFormat = selectedFormat == null || b.format.equals(selectedFormat, ignoreCase = true)
        val matchQuery = q.isEmpty() ||
            b.title.lowercase(Locale.ROOT).contains(q) ||
            b.author.lowercase(Locale.ROOT).contains(q) ||
            b.filename.lowercase(Locale.ROOT).contains(q) ||
            b.format.lowercase(Locale.ROOT).contains(q) ||
            b.shelf.lowercase(Locale.ROOT).contains(q)
        matchShelf && matchFav && matchFormat && matchQuery
    }
    return when (sort) {
        BookLibrarySort.RECENT -> filtered.sortedWith(
            compareByDescending<LibraryBookEntry> { maxOf(it.lastOpenedAtMs, it.addedAtMs) }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
        BookLibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
        BookLibrarySort.AUTHOR -> filtered.sortedWith(
            compareBy<LibraryBookEntry> { it.author.ifBlank { "\uFFFF" }.lowercase(Locale.ROOT) }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
        BookLibrarySort.PROGRESS -> filtered.sortedWith(
            compareByDescending<LibraryBookEntry> { it.progressFraction }
                .thenByDescending { it.lastOpenedAtMs }
        )
        BookLibrarySort.ADDED -> filtered.sortedByDescending { it.addedAtMs }
    }
}

object LibraryBookImporter {
    private const val MAX_DIRECT_READ_BYTES = 32 * 1024 * 1024L

    fun libraryBooksDir(filesDir: File): File = File(filesDir, "library_books").apply { mkdirs() }
    private fun coversDir(filesDir: File): File = File(libraryBooksDir(filesDir), "covers").apply { mkdirs() }

    fun importSourceToLibrary(
        context: Context,
        source: LocalDocumentSource,
        filesDir: File,
        existingBooks: List<LibraryBookEntry>,
    ): ImportBookResult {
        val booksDir = libraryBooksDir(filesDir)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val safeName = source.name.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_")
            .ifBlank { "book_${System.currentTimeMillis()}" }
            .takeLast(80)
        val destFile = File(booksDir, "${id}_$safeName")
        val tmpFile = File(booksDir, "${id}_$safeName.tmp")

        try {
            source.open(context).use { input ->
                tmpFile.outputStream().use { output -> input.copyTo(output) }
            }
            check(tmpFile.isFile && tmpFile.length() > 0L) { "Файл пуст или недоступен" }

            val contentHash = computeFileContentHash(tmpFile)
            val existing = existingBooks.firstOrNull {
                it.contentHash.isNotBlank() && it.contentHash == contentHash && File(it.localPath).isFile
            }
            if (existing != null) {
                tmpFile.delete()
                return ImportBookResult(existing, alreadyExisted = true)
            }

            if (destFile.exists()) destFile.delete()
            check(tmpFile.renameTo(destFile)) { "Не удалось сохранить книгу в библиотеку" }

            val format = inferBookFormatLabel(source.name)
            val ext = source.extension
            var title = cleanTitleFromFilename(source.name)
            var author = ""
            var bookStateId = ""
            var coverPath: String? = null
            var locationLabel = ""

            if (ext == "fb2" && destFile.length() <= MAX_DIRECT_READ_BYTES) {
                runCatching {
                    val parsed = Fb2Parser.parse(destFile.readBytes())
                    val meta = parsed.bookMeta
                    if (meta != null) {
                        if (meta.title.isNotBlank()) title = meta.title
                        if (meta.authors.isNotEmpty()) author = meta.authors.joinToString(", ")
                        bookStateId = computeBookId(
                            docName = source.name,
                            sourcePathOrUri = destFile.absolutePath,
                            bookTitle = meta.title,
                            totalChars = meta.totalChars,
                        )
                    }
                    val coverImg = parsed.images.firstOrNull { it.id == meta?.coverImageId }
                        ?: parsed.images.firstOrNull()
                    if (coverImg != null) {
                        coverPath = saveScaledCoverBytes(coverImg.bytes, File(coversDir(filesDir), "$id.jpg"))
                    }
                }
            } else if (ext == "pdf") {
                val (pdfCover, pageCount) = renderPdfFirstPageCover(destFile, File(coversDir(filesDir), "$id.jpg"))
                coverPath = pdfCover
                if (pageCount > 0) locationLabel = "Стр. 1 / $pageCount"
            } else {
                runCatching {
                    val parsed = readLocalDocument(context, LocalDocumentSource(source.name, path = destFile.absolutePath))
                    if (parsed.format == DocumentFormat.BOOK) {
                        val meta = parsed.bookMeta
                        if (meta != null) {
                            if (meta.title.isNotBlank()) title = meta.title
                            if (meta.authors.isNotEmpty()) author = meta.authors.joinToString(", ")
                        }
                        val totalChars = meta?.totalChars ?: parsed.sections.sumOf { it.charCount }
                        bookStateId = computeBookId(
                            docName = source.name,
                            sourcePathOrUri = destFile.absolutePath,
                            bookTitle = meta?.title,
                            totalChars = totalChars,
                        )
                        val coverImg = parsed.images.firstOrNull { it.id == meta?.coverImageId }
                            ?: parsed.images.firstOrNull()
                        if (coverImg != null) {
                            coverPath = saveScaledCoverBytes(coverImg.bytes, File(coversDir(filesDir), "$id.jpg"))
                        }
                    }
                }
            }

            // Hydrate existing reading progress / notes / bookmarks if previously opened
            var progress = 0f
            var notesCount = 0
            var bookmarksCount = 0
            var shelf = "Читаю"
            if (bookStateId.isNotBlank()) {
                val stateStore = BookStateStore(File(filesDir, "book_state"))
                val saved = stateStore.load(bookStateId, title)
                progress = saved.overallProgressFraction.coerceIn(0f, 1f)
                notesCount = saved.notes.size
                bookmarksCount = saved.bookmarks.size
                if (progress >= 0.99f) shelf = "Прочитано"
            }

            val entry = LibraryBookEntry(
                id = "lib-$id",
                bookStateId = bookStateId,
                title = title,
                author = author,
                filename = source.name,
                format = format,
                localPath = destFile.absolutePath,
                coverPath = coverPath,
                fileSizeBytes = destFile.length(),
                shelf = shelf,
                progressFraction = progress,
                currentLocationLabel = locationLabel,
                notesCount = notesCount,
                bookmarksCount = bookmarksCount,
                contentHash = contentHash,
                addedAtMs = System.currentTimeMillis(),
                lastOpenedAtMs = System.currentTimeMillis(),
            )
            return ImportBookResult(entry, alreadyExisted = false)
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }

    fun deleteLibraryBookFiles(entry: LibraryBookEntry, filesDir: File) {
        val root = libraryBooksDir(filesDir).canonicalFile
        listOfNotNull(entry.localPath, entry.coverPath).forEach { path ->
            runCatching {
                val target = File(path).canonicalFile
                if (target.path.startsWith(root.path + File.separator) && target.isFile) {
                    target.delete()
                }
            }
        }
    }

    private fun saveScaledCoverBytes(bytes: ByteArray, dest: File): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 480 || bounds.outHeight / sample > 720) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val maxW = 240
        val maxH = 360
        val scale = minOf(maxW.toFloat() / raw.width.coerceAtLeast(1), maxH.toFloat() / raw.height.coerceAtLeast(1), 1f)
        val scaled = if (scale < 0.98f) {
            Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt().coerceAtLeast(1), (raw.height * scale).toInt().coerceAtLeast(1), true)
                .also { if (it !== raw) raw.recycle() }
        } else raw
        dest.parentFile?.mkdirs()
        dest.outputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 86, out) }
        scaled.recycle()
        dest.takeIf { it.isFile && it.length() > 0L }?.absolutePath
    }.getOrNull()

    private fun renderPdfFirstPageCover(pdfFile: File, dest: File): Pair<String?, Int> {
        var pageCount = 0
        val path = runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    pageCount = renderer.pageCount
                    if (pageCount <= 0) return@runCatching null
                    renderer.openPage(0).use { page ->
                        val targetW = 240
                        val targetH = ((targetW.toFloat() / page.width.coerceAtLeast(1)) * page.height.coerceAtLeast(1))
                            .toInt().coerceIn(120, 420)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                        bmp.recycle()
                        dest.takeIf { it.isFile && it.length() > 0L }?.absolutePath
                    }
                }
            }
        }.getOrNull()
        return path to pageCount
    }
}
