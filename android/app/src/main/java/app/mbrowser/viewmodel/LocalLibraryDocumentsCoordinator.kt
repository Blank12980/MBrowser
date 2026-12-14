package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.BookShelves
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.computeFileContentHash
import app.mbrowser.engine.isSupportedImageFilename
import app.mbrowser.engine.isSupportedImageMime
import app.mbrowser.engine.supportsLocalDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs

class LocalLibraryDocumentsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val gateway: LibraryPlatformGateway,
    private val upsertDownload: (DownloadTaskEntry) -> Unit,
    private val scope: CoroutineScope,
    private val isReady: () -> Boolean,
    private val onQueueStartupDocument: (Uri) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun isSourceInLibrary(source: LocalDocumentSource, bookStateId: String = ""): Boolean {
        val books = state.value.libraryBooks
        if (books.isEmpty()) return false
        val path = source.path
        if (path != null && books.any { it.localPath == path }) return true
        if (bookStateId.isNotBlank() && books.any { it.bookStateId == bookStateId }) return true
        if (path != null) {
            val f = File(path)
            if (f.isFile) {
                val hash = runCatching { computeFileContentHash(f) }.getOrDefault("")
                if (hash.isNotBlank() && books.any { it.contentHash == hash && File(it.localPath).isFile }) return true
            }
        }
        val srcBytes = source.bytes
        return books.any {
            it.filename.equals(source.name, ignoreCase = true) &&
                (srcBytes == null || it.fileSizeBytes == srcBytes.size.toLong()) &&
                File(it.localPath).isFile
        }
    }

    fun addLocalDocumentToLibrary(
        source: LocalDocumentSource,
        onResult: ((added: Boolean, message: String) -> Unit)? = null,
    ) {
        val profileId = state.value.activeProfileId
        val existing = state.value.libraryBooks
        scope.launch {
            val res = withContext(ioDispatcher) { runCatching { gateway.importBookToLibrary(source, existing) } }
            res.onSuccess { imported ->
                val msg = if (imported.alreadyExisted) {
                    appStr(R.string.lib_book_already_exists, "Book already in library: %1\$s", imported.entry.title)
                } else {
                    appStr(R.string.lib_book_added, "Added to library: %1\$s", imported.entry.title)
                }
                state.update { st ->
                    if (st.activeProfileId != profileId) return@update st
                    val nextBooks = if (imported.alreadyExisted) st.libraryBooks
                    else listOf(imported.entry) + st.libraryBooks.filterNot { it.id == imported.entry.id }
                    st.copy(libraryBooks = nextBooks, statusBanner = msg)
                }
                if (!imported.alreadyExisted) persistence.persistActiveProfile()
                onResult?.invoke(!imported.alreadyExisted, msg)
            }.onFailure { err ->
                val detail = err.message ?: appStr(R.string.lib_file_error_fallback, "file error")
                val msg = appStr(R.string.lib_book_add_failed, "Could not add to library: %1\$s", detail)
                state.setStatus(msg)
                onResult?.invoke(false, msg)
            }
        }
    }

    fun importBookFromUriToLibrary(uri: Uri) {
        val profileId = state.value.activeProfileId
        scope.launch {
            val inferredName = withContext(ioDispatcher) {
                gateway.queryUriNameAndMime(uri).first.ifBlank { "book" }
            }
            if (state.value.activeProfileId == profileId) {
                addLocalDocumentToLibrary(LocalDocumentSource(inferredName, uri = uri))
            }
        }
    }

    fun addDownloadToLibrary(item: DownloadTaskEntry) {
        val file = File(item.localPath)
        if (!file.isFile) {
            state.setStatus(appStr(R.string.file_not_found_named, "File not found: %1\$s", item.filename))
            return
        }
        addLocalDocumentToLibrary(LocalDocumentSource(item.filename, path = file.absolutePath))
    }

    fun openLibraryBook(entry: LibraryBookEntry) {
        val file = File(entry.localPath)
        if (!file.isFile) {
            state.setStatus(appStr(R.string.lib_book_file_not_found, "Book file not found: %1\$s", entry.filename))
            return
        }
        val now = System.currentTimeMillis()
        state.update { st ->
            val updated = st.libraryBooks.map { b ->
                if (b.id == entry.id) {
                    b.copy(
                        lastOpenedAtMs = now,
                        shelf = if (BookShelves.matches(b.shelf, BookShelves.WANT_TO_READ)) BookShelves.READING else b.shelf,
                    )
                } else b
            }
            st.copy(
                libraryBooks = updated,
                localDocument = LocalDocumentSource(name = entry.filename, path = file.absolutePath),
            )
        }
        persistence.persistActiveProfile()
    }

    fun syncLibraryBookProgress(
        source: LocalDocumentSource,
        bookStateId: String = "",
        progressFraction: Float,
        locationLabel: String,
        notesCount: Int? = null,
        bookmarksCount: Int? = null,
    ) {
        val clamped = progressFraction.coerceIn(0f, 1f)
        val now = System.currentTimeMillis()
        var changed = false
        state.update { st ->
            val next = st.libraryBooks.map { b ->
                val matches = (source.path != null && b.localPath == source.path) ||
                    (bookStateId.isNotBlank() && b.bookStateId == bookStateId)
                if (!matches) {
                    b
                } else {
                    val updated = buildUpdatedBookProgress(b, clamped, locationLabel, notesCount, bookmarksCount, now)
                    if (updated !== b) changed = true
                    updated
                }
            }
            if (changed) st.copy(libraryBooks = next) else st
        }
        if (changed) persistence.persistActiveProfile()
    }

    private fun buildUpdatedBookProgress(
        book: LibraryBookEntry,
        clamped: Float,
        locationLabel: String,
        notesCount: Int?,
        bookmarksCount: Int?,
        nowMs: Long,
    ): LibraryBookEntry {
        val nextShelf = if (clamped >= COMPLETE_BOOK_THRESHOLD && BookShelves.matches(book.shelf, BookShelves.READING)) {
            BookShelves.READ
        } else {
            book.shelf
        }
        val nextNotes = notesCount ?: book.notesCount
        val nextBm = bookmarksCount ?: book.bookmarksCount
        val dirty = abs(book.progressFraction - clamped) > PROGRESS_DELTA_EPSILON ||
            book.currentLocationLabel != locationLabel ||
            book.notesCount != nextNotes ||
            book.bookmarksCount != nextBm ||
            book.shelf != nextShelf
        return if (dirty) {
            book.copy(
                progressFraction = clamped,
                currentLocationLabel = locationLabel,
                notesCount = nextNotes,
                bookmarksCount = nextBm,
                shelf = nextShelf,
                lastOpenedAtMs = nowMs,
            )
        } else {
            book
        }
    }

    fun updateLibraryBookMetadata(
        bookId: String,
        title: String,
        author: String,
        shelf: String,
        favorite: Boolean? = null,
    ) {
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.map { b ->
                    if (b.id == bookId) {
                        b.copy(
                            title = title.trim().ifBlank { b.title },
                            author = author.trim(),
                            shelf = shelf.trim().ifBlank { appStr(R.string.lib_shelf_reading_fallback, "Reading") },
                            favorite = favorite ?: b.favorite,
                        )
                    } else b
                },
                statusBanner = appStr(R.string.lib_book_updated, "Book updated"),
            )
        }
        persistence.persistActiveProfile()
    }

    fun toggleLibraryBookFavorite(bookId: String) {
        state.update { st ->
            st.copy(libraryBooks = st.libraryBooks.map { b -> if (b.id == bookId) b.copy(favorite = !b.favorite) else b })
        }
        persistence.persistActiveProfile()
    }

    fun markLibraryBookProgress(bookId: String, progressFraction: Float, shelf: String) {
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.map { b ->
                    if (b.id == bookId) b.copy(progressFraction = progressFraction.coerceIn(0f, 1f), shelf = shelf) else b
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun deleteLibraryBook(bookId: String) {
        val target = state.value.libraryBooks.firstOrNull { it.id == bookId } ?: return
        scope.launch(ioDispatcher) { gateway.deleteBookFiles(target) }
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.filterNot { it.id == bookId },
                statusBanner = appStr(R.string.lib_book_removed, "Removed from library: %1\$s", target.title),
            )
        }
        persistence.persistActiveProfile()
    }

    fun openDocumentFromUri(uri: Uri) {
        if (uri.scheme != "content") return
        if (!isReady()) {
            onQueueStartupDocument(uri)
            return
        }
        val profileId = state.value.activeProfileId
        scope.launch {
            val (inferredName, mime) = withContext(ioDispatcher) { gateway.queryUriNameAndMime(uri) }
            state.update {
                when {
                    it.activeProfileId != profileId -> it
                    isSupportedImageFilename(inferredName) || isSupportedImageMime(mime) -> it.copy(
                        localMedia = LocalMediaSource(
                            title = inferredName.ifBlank { appStr(R.string.common_image, "Image") },
                            uri = uri,
                            mimeType = mime.ifBlank { "image/jpeg" },
                        ),
                    )
                    supportsLocalDocument(inferredName) -> it.copy(localDocument = LocalDocumentSource(inferredName, uri = uri))
                    mime.equals("application/pdf", true) -> it.copy(localDocument = LocalDocumentSource("$inferredName.pdf", uri = uri))
                    mime.startsWith("text/", true) -> it.copy(localDocument = LocalDocumentSource("$inferredName.txt", uri = uri))
                    else -> it.copy(
                        statusBanner = appStr(
                            R.string.doc_unsupported_viewer_format,
                            "This format cannot be opened in the built-in viewer",
                        ),
                    )
                }
            }
        }
    }

    fun openAgentAttachment(attachment: AgentAttachment) {
        val bytes = attachment.memoryBytes
        val localPath = attachment.localPath.takeIf { bytes == null }
        when {
            attachment.isImage || isSupportedImageFilename(attachment.filename) -> state.update {
                it.copy(localMedia = LocalMediaSource(attachment.filename, localPath, bytes = bytes))
            }
            supportsLocalDocument(attachment.filename) -> state.update {
                it.copy(localDocument = LocalDocumentSource(attachment.filename, localPath, bytes = bytes))
            }
            bytes == null && File(attachment.localPath).isFile -> gateway.openLocalFile(attachment.localPath, "*/*")
            else -> state.setStatus(
                appStr(R.string.doc_preview_unavailable, "Built-in preview is unavailable for this format"),
            )
        }
    }

    fun openLocalMedia(media: LocalMediaSource) = state.update { it.copy(localMedia = media) }

    fun closeLocalMedia() = state.update { it.copy(localMedia = null) }

    fun openNewLocalDocument(name: String, initialText: String, initialBytes: ByteArray? = null) {
        state.update {
            it.copy(
                localDocument = if (initialBytes != null) LocalDocumentSource(name = name, bytes = initialBytes, startInEditMode = true)
                else LocalDocumentSource.blank(name, initialText),
            )
        }
    }

    fun closeLocalDocument() = state.update { it.copy(localDocument = null) }

    suspend fun saveEditedPhotoBytesToGalleryAndDownloads(
        filename: String,
        bytes: ByteArray,
        mimeType: String,
    ): Result<String> = withContext(ioDispatcher) {
        runCatching {
            val cleanName = filename.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "photo.jpg" }
            val destFile = File(gateway.downloadsDir, cleanName)
            destFile.parentFile?.mkdirs()
            destFile.writeBytes(bytes)
            gateway.saveBytesToPublicGallery(cleanName, mimeType, bytes)
            val entry = DownloadTaskEntry(
                id = "dl-${UUID.randomUUID()}",
                filename = cleanName,
                sourceUrl = "local://photo-editor/$cleanName",
                localPath = destFile.absolutePath,
                kind = "image",
                totalBytes = bytes.size.toLong(),
                downloadedBytes = bytes.size.toLong(),
                completed = true,
                notificationPrivate = state.value.activeTab.incognito,
            )
            upsertDownload(entry)
            appStr(R.string.doc_image_saved_gallery, "Image saved to Gallery & Downloads")
        }
    }

    fun openActiveWebPdfInViewer() {
        val tab = state.value.activeTab
        val rawName = Uri.parse(tab.url).lastPathSegment?.takeIf { it.endsWith(".pdf", true) }
            ?: "${tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "document" }}.pdf"
        val outFile = File(gateway.cacheDir, "web_pdfs/${tab.id}_${System.currentTimeMillis()}.pdf")
        state.setStatus(appStr(R.string.doc_preparing_pdf, "Preparing PDF for viewing & OCR…"))
        gateway.saveActivePdfToFile(tab.id, outFile) { res ->
            res.onSuccess { saved ->
                state.update {
                    it.copy(statusBanner = null, localDocument = LocalDocumentSource(name = rawName, path = saved.absolutePath))
                }
            }.onFailure {
                scope.launch(ioDispatcher) {
                    val fetched = if (tab.url.startsWith("http", true)) {
                        runCatching { proxyPort.fetchBytesWithProxy(tab.url, tab.incognito)?.first }.getOrNull()
                    } else {
                        null
                    }
                    if (fetched != null && fetched.isNotEmpty()) {
                        outFile.parentFile?.mkdirs()
                        outFile.writeBytes(fetched)
                        state.update {
                            it.copy(statusBanner = null, localDocument = LocalDocumentSource(name = rawName, path = outFile.absolutePath))
                        }
                    } else {
                        state.setStatus(
                            appStr(R.string.doc_open_web_pdf_failed, "Could not open web PDF in the built-in viewer"),
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val COMPLETE_BOOK_THRESHOLD = 0.99f
        const val PROGRESS_DELTA_EPSILON = 0.002f
    }
}
