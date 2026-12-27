package app.mbrowser.engine.book

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.annotation.StringRes
import app.mbrowser.data.BookShelves
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.Fb2Parser
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.moveFileAtomically
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.engine.writeFileAtomically
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

enum class BookLibrarySort(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    RECENT(R.string.doc_sort_recent, "Recent"),
    TITLE(R.string.doc_sort_title, "By title"),
    AUTHOR(R.string.doc_sort_author, "By author"),
    PROGRESS(R.string.doc_sort_progress, "By progress"),
    ADDED(R.string.doc_sort_added, "By date added");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

val DEFAULT_BOOK_SHELVES: List<String> = listOf(
    BookShelves.READING,
    BookShelves.WANT_TO_READ,
    BookShelves.READ,
)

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
        "cbz", "cbr" -> docStr(R.string.doc_fmt_comic, "Comic")
        "docx", "docm", "dotx", "dotm", "odt", "rtf" -> docStr(R.string.doc_fmt_document, "Document")
        "xlsx", "xlsm", "ods", "csv", "tsv", "tab" -> docStr(R.string.doc_fmt_spreadsheet, "Spreadsheet")
        "pptx", "pptm", "odp" -> docStr(R.string.doc_fmt_presentation, "Presentation")
        "md", "mdown", "markdown", "mdx" -> "Markdown"
        "html", "htm", "xhtml" -> "HTML"
        "txt", "log" -> docStr(R.string.doc_fmt_text, "Text")
        "" -> docStr(R.string.doc_fmt_file, "File")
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
    val buf = ByteArray(DEFAULT_BUFFER_SIZE)
    file.inputStream().use { input ->
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun computeBytesContentHash(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

fun matchesLibraryBookContent(candidateHash: String, existing: LibraryBookEntry): Boolean {
    if (candidateHash.isBlank() || existing.contentHash.isBlank()) return false
    if (!File(existing.localPath).isFile) return false
    if (existing.contentHash.length == candidateHash.length) {
        return existing.contentHash.equals(candidateHash, ignoreCase = true)
    }
    return computeFileContentHash(File(existing.localPath)) == candidateHash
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
        val matchShelf = selectedShelf == null || BookShelves.matches(b.shelf, selectedShelf)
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
    private const val MAX_IMPORT_FILE_BYTES = 256L * 1024 * 1024L
    private const val IMPORT_COPY_BUF_BYTES = 32 * 1024
    private const val BOOK_ID_RANDOM_CHARS = 12
    private const val MAX_SAFE_FILENAME_CHARS = 80
    private const val FINISHED_PROGRESS_FRACTION = 0.99f
    private const val COVER_PRE_SAMPLE_MAX_W = 480
    private const val COVER_PRE_SAMPLE_MAX_H = 720
    private const val COVER_SCALE_EPSILON = 0.98f
    private const val COVER_JPEG_QUALITY = 86
    private const val PDF_COVER_JPEG_QUALITY = 85

    fun libraryBooksDir(filesDir: File): File = File(filesDir, "library_books").apply { mkdirs() }
    private fun coversDir(filesDir: File): File = File(libraryBooksDir(filesDir), "covers").apply { mkdirs() }

    private data class ImportedBookMeta(
        val title: String,
        val author: String,
        val bookStateId: String,
        val coverPath: String?,
        val locationLabel: String,
    )

    fun importSourceToLibrary(
        context: Context,
        source: LocalDocumentSource,
        filesDir: File,
        existingBooks: List<LibraryBookEntry>,
    ): ImportBookResult {
        val booksDir = libraryBooksDir(filesDir)
        val id = UUID.randomUUID().toString().replace("-", "").take(BOOK_ID_RANDOM_CHARS)
        val safeName = source.name.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_")
            .ifBlank { "book_${System.currentTimeMillis()}" }
            .takeLast(MAX_SAFE_FILENAME_CHARS)
        val destFile = File(booksDir, "${id}_$safeName")
        val tmpFile = File.createTempFile("mb_imp_${id}_", ".tmp", booksDir)
        try {
            source.open(context).use { input ->
                copyBoundedBookStream(input, tmpFile)
            }
            check(tmpFile.isFile && tmpFile.length() > 0L) {
                docStr(R.string.doc_book_err_empty, "File is empty or unavailable")
            }

            val contentHash = computeFileContentHash(tmpFile)
            val existing = existingBooks.firstOrNull { matchesLibraryBookContent(contentHash, it) }
            if (existing != null) {
                return ImportBookResult(existing, alreadyExisted = true)
            }

            check(moveFileAtomically(tmpFile, destFile)) {
                docStr(R.string.doc_book_err_save, "Failed to save book to library")
            }
            val entry = buildImportedBookEntry(context, source, destFile, filesDir, id, contentHash)
            return ImportBookResult(entry, alreadyExisted = false)
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun copyBoundedBookStream(input: InputStream, dest: File) {
        val buf = ByteArray(IMPORT_COPY_BUF_BYTES)
        var written = 0L
        FileOutputStream(dest).use { output ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                written += read
                check(written <= MAX_IMPORT_FILE_BYTES) {
                    docStr(R.string.doc_doc_too_large, "File exceeds built-in viewer limit")
                }
                output.write(buf, 0, read)
            }
            output.flush()
            output.fd.sync()
        }
    }

    private fun buildImportedBookEntry(
        context: Context,
        source: LocalDocumentSource,
        destFile: File,
        filesDir: File,
        id: String,
        contentHash: String,
    ): LibraryBookEntry {
        val meta = extractImportedMetadata(context, source, destFile, filesDir, id)
        var progress = 0f
        var notesCount = 0
        var bookmarksCount = 0
        var shelf = BookShelves.READING
        if (meta.bookStateId.isNotBlank()) {
            val saved = BookStateStore(File(filesDir, "book_state")).load(meta.bookStateId, meta.title)
            progress = saved.overallProgressFraction.coerceIn(0f, 1f)
            notesCount = saved.notes.size
            bookmarksCount = saved.bookmarks.size
            if (progress >= FINISHED_PROGRESS_FRACTION) shelf = BookShelves.READ
        }
        return LibraryBookEntry(
            id = "lib-$id",
            bookStateId = meta.bookStateId,
            title = meta.title,
            author = meta.author,
            filename = source.name,
            format = inferBookFormatLabel(source.name),
            localPath = destFile.absolutePath,
            coverPath = meta.coverPath,
            fileSizeBytes = destFile.length(),
            shelf = shelf,
            progressFraction = progress,
            currentLocationLabel = meta.locationLabel,
            notesCount = notesCount,
            bookmarksCount = bookmarksCount,
            contentHash = contentHash,
            addedAtMs = System.currentTimeMillis(),
            lastOpenedAtMs = System.currentTimeMillis(),
        )
    }

    private fun extractImportedMetadata(
        context: Context,
        source: LocalDocumentSource,
        destFile: File,
        filesDir: File,
        id: String,
    ): ImportedBookMeta {
        val defaultMeta = ImportedBookMeta(
            title = cleanTitleFromFilename(source.name),
            author = "",
            bookStateId = "",
            coverPath = null,
            locationLabel = "",
        )
        val coverDest = File(coversDir(filesDir), "$id.jpg")
        return when {
            source.extension == "fb2" && destFile.length() <= MAX_DIRECT_READ_BYTES ->
                extractFb2Metadata(source, destFile, coverDest, defaultMeta)
            source.extension == "pdf" -> {
                val (pdfCover, pageCount) = renderPdfFirstPageCover(destFile, coverDest)
                val label = if (pageCount > 0) docStr(R.string.doc_book_page_of, "Page 1 / %1\$d", pageCount) else ""
                defaultMeta.copy(coverPath = pdfCover, locationLabel = label)
            }
            else -> extractPackagedBookMetadata(context, source, destFile, coverDest, defaultMeta)
        }
    }

    private fun extractFb2Metadata(
        source: LocalDocumentSource,
        destFile: File,
        coverDest: File,
        fallback: ImportedBookMeta,
    ): ImportedBookMeta = runCatching {
        val parsed = Fb2Parser.parse(destFile.readBytes())
        applyParsedBookMetadata(source, destFile, coverDest, fallback, parsed)
    }.getOrElse { fallback }

    private fun extractPackagedBookMetadata(
        context: Context,
        source: LocalDocumentSource,
        destFile: File,
        coverDest: File,
        fallback: ImportedBookMeta,
    ): ImportedBookMeta = runCatching {
        val parsed = readLocalDocument(context, LocalDocumentSource(source.name, path = destFile.absolutePath))
        if (parsed.format == DocumentFormat.BOOK) {
            applyParsedBookMetadata(source, destFile, coverDest, fallback, parsed)
        } else {
            fallback
        }
    }.getOrElse { fallback }

    private fun applyParsedBookMetadata(
        source: LocalDocumentSource,
        destFile: File,
        coverDest: File,
        fallback: ImportedBookMeta,
        parsed: LocalDocument,
    ): ImportedBookMeta {
        val meta = parsed.bookMeta
        val resolvedTitle = meta?.title?.takeIf { it.isNotBlank() } ?: fallback.title
        val resolvedAuthor = meta?.authors?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: fallback.author
        val totalChars = meta?.totalChars ?: parsed.sections.sumOf { it.charCount }
        val bookStateId = computeBookId(
            docName = source.name,
            sourcePathOrUri = destFile.absolutePath,
            bookTitle = meta?.title,
            totalChars = totalChars,
            bookAuthors = meta?.authors.orEmpty(),
            contentFingerprint = computeBookContentFingerprint(parsed),
        )
        val coverImg = parsed.images.firstOrNull { it.id == meta?.coverImageId } ?: parsed.images.firstOrNull()
        val coverPath = coverImg?.let { saveScaledCoverBytes(it.bytes, coverDest) }
        return fallback.copy(
            title = resolvedTitle,
            author = resolvedAuthor,
            bookStateId = bookStateId,
            coverPath = coverPath,
        )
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
        while (bounds.outWidth / sample > COVER_PRE_SAMPLE_MAX_W || bounds.outHeight / sample > COVER_PRE_SAMPLE_MAX_H) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val maxW = 240
        val maxH = 360
        val scale = minOf(maxW.toFloat() / raw.width.coerceAtLeast(1), maxH.toFloat() / raw.height.coerceAtLeast(1), 1f)
        val scaled = if (scale < COVER_SCALE_EPSILON) {
            val targetW = (raw.width * scale).toInt().coerceAtLeast(1)
            val targetH = (raw.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(raw, targetW, targetH, true).also { if (it !== raw) raw.recycle() }
        } else raw
        writeFileAtomically(dest) { out -> scaled.compress(Bitmap.CompressFormat.JPEG, COVER_JPEG_QUALITY, out) }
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
                        writeFileAtomically(dest) { out -> bmp.compress(Bitmap.CompressFormat.JPEG, PDF_COVER_JPEG_QUALITY, out) }
                        bmp.recycle()
                        dest.takeIf { it.isFile && it.length() > 0L }?.absolutePath
                    }
                }
            }
        }.getOrNull()
        return path to pageCount
    }
}
