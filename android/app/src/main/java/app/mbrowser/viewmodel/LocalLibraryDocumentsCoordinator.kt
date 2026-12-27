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
import app.mbrowser.engine.book.computeBytesContentHash
import app.mbrowser.engine.book.computeFileContentHash
import app.mbrowser.engine.book.matchesLibraryBookContent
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

internal data class LibraryImportOutcome(
    val entry: LibraryBookEntry?,
    val added: Boolean,
    val message: String,
)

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
    private data class SourceBookBinding(
        val bookId: String,
        val fileSizeBytes: Long?,
        val lastModifiedMs: Long?,
    )

    private val importedSourceBindings = ConcurrentHashMap<Pair<String, String>, SourceBookBinding>()

    @Volatile
    private var pendingTempViewerFile: File? = null

    fun isSourceInLibrary(source: LocalDocumentSource, bookStateId: String = ""): Boolean {
        val st = state.value
        val books = st.libraryBooks
        if (books.isEmpty()) return false
        return resolveMatchingBookIds(st.activeProfileId, books, source, bookStateId).isNotEmpty()
    }

    fun addLocalDocumentToLibrary(
        source: LocalDocumentSource,
        onResult: ((added: Boolean, message: String) -> Unit)? = null,
    ) {
        importBookWithOutcome(source) { outcome ->
            onResult?.invoke(outcome.added, outcome.message)
        }
    }

    internal fun importBookWithOutcome(
        source: LocalDocumentSource,
        onOutcome: ((LibraryImportOutcome) -> Unit)? = null,
    ) {
        val profileId = state.value.activeProfileId
        val existing = state.value.libraryBooks
        val srcKey = sourceBindingKey(source)
        val srcFile = source.path?.let(::File)
        val snapSize = srcFile?.takeIf { it.isFile }?.length()
        val snapMtime = srcFile?.takeIf { it.isFile }?.lastModified()
        scope.launch {
            val res = withContext(ioDispatcher) { runCatching { gateway.importBookToLibrary(source, existing) } }
            res.onSuccess { imported ->
                val msg = if (imported.alreadyExisted) {
                    appStr(R.string.lib_book_already_exists, "Book already in library: %1\$s", imported.entry.title)
                } else {
                    appStr(R.string.lib_book_added, "Added to library: %1\$s", imported.entry.title)
                }
                if (srcKey != null) {
                    importedSourceBindings[profileId to srcKey] = SourceBookBinding(
                        bookId = imported.entry.id,
                        fileSizeBytes = snapSize,
                        lastModifiedMs = snapMtime,
                    )
                }
                state.update { st ->
                    if (st.activeProfileId != profileId) return@update st
                    val nextBooks = if (imported.alreadyExisted) st.libraryBooks
                    else listOf(imported.entry) + st.libraryBooks.filterNot { it.id == imported.entry.id }
                    st.copy(libraryBooks = nextBooks, statusBanner = msg)
                }
                if (!imported.alreadyExisted) persistence.persistActiveProfile()
                val outcome = LibraryImportOutcome(imported.entry, !imported.alreadyExisted, msg)
                onOutcome?.invoke(outcome)
            }.onFailure { err ->
                val detail = err.message ?: appStr(R.string.lib_file_error_fallback, "file error")
                val msg = appStr(R.string.lib_book_add_failed, "Could not add to library: %1\$s", detail)
                state.setStatus(msg)
                onOutcome?.invoke(LibraryImportOutcome(null, false, msg))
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

    fun openLibraryBook(entry: LibraryBookEntry): Boolean {
        val file = File(entry.localPath)
        if (!file.isFile) {
            state.setStatus(appStr(R.string.lib_book_file_not_found, "Book file not found: %1\$s", entry.filename))
            return false
        }
        if (!supportsLocalDocument(entry.filename)) {
            state.setStatus(appStr(R.string.doc_unsupported_viewer_format, "This format cannot be opened in the built-in viewer"))
            return false
        }
        clearPendingTempViewerFile()
        val now = System.currentTimeMillis()
        state.update { st ->
            val updated = st.libraryBooks.map { b ->
                if (b.id == entry.id) {
                    val shelfChanged = BookShelves.matches(b.shelf, BookShelves.WANT_TO_READ)
                    b.copy(
                        lastOpenedAtMs = now,
                        shelf = if (shelfChanged) BookShelves.READING else b.shelf,
                        metadataUpdatedAtMs = if (shelfChanged) maxOf(now, b.metadataUpdatedAtMs + 1L) else b.metadataUpdatedAtMs,
                    )
                } else b
            }
            st.copy(
                libraryBooks = updated,
                localDocument = LocalDocumentSource(name = entry.filename, path = file.absolutePath),
            )
        }
        persistence.persistActiveProfile()
        return true
    }

    internal fun openTemporaryLocalDocument(file: File): Boolean {
        if (!file.isFile || !supportsLocalDocument(file.name)) {
            deleteOpdsTempFile(file)
            state.setStatus(appStr(R.string.doc_unsupported_viewer_format, "This format cannot be opened in the built-in viewer"))
            return false
        }
        clearPendingTempViewerFile()
        pendingTempViewerFile = file
        state.update { it.copy(localDocument = LocalDocumentSource(file.name, path = file.absolutePath)) }
        return true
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
            val targetIds = resolveMatchingBookIds(st.activeProfileId, st.libraryBooks, source, bookStateId)
            if (targetIds.isEmpty()) return@update st
            val next = st.libraryBooks.map { b ->
                if (b.id !in targetIds) {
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

    private fun resolveMatchingBookIds(
        profileId: String,
        books: List<LibraryBookEntry>,
        source: LocalDocumentSource,
        bookStateId: String,
    ): Set<String> {
        val exactPathIds = source.path?.let { path ->
            books.filter { it.localPath == path }.mapTo(HashSet()) { it.id }.takeIf { it.isNotEmpty() }
        }
        val key = sourceBindingKey(source)
        val matched = exactPathIds
            ?: resolveBoundBookId(profileId, key, books, source.path)?.let(::setOf)
            ?: findBooksByContentHash(profileId, key, books, source).takeIf { it.isNotEmpty() }
            ?: resolveBookIdsByState(books, source.name, bookStateId)
        return matched
    }

    private fun resolveBookIdsByState(
        books: List<LibraryBookEntry>,
        sourceName: String,
        bookStateId: String,
    ): Set<String> {
        if (bookStateId.isBlank()) return emptySet()
        val stateMatches = books.filter { it.bookStateId == bookStateId }
        val narrowed = if (stateMatches.size > 1) {
            stateMatches.filter { it.filename.equals(sourceName, ignoreCase = true) }
        } else {
            emptyList()
        }
        val chosen = if (narrowed.size == 1) narrowed else stateMatches
        return chosen.mapTo(HashSet()) { it.id }
    }

    private fun resolveBoundBookId(
        profileId: String,
        key: String?,
        books: List<LibraryBookEntry>,
        path: String?,
    ): String? {
        if (key == null) return null
        val binding = importedSourceBindings[profileId to key] ?: return null
        val match = books.firstOrNull { it.id == binding.bookId && File(it.localPath).isFile }
        if (match == null) {
            importedSourceBindings.remove(profileId to key)
            return null
        }
        val f = path?.let(::File)
        val stillSameFile = f == null || (
            f.isFile &&
                (binding.fileSizeBytes == null || f.length() == binding.fileSizeBytes) &&
                (binding.lastModifiedMs == null || f.lastModified() == binding.lastModifiedMs)
            )
        if (!stillSameFile) {
            importedSourceBindings.remove(profileId to key)
            return null
        }
        return match.id
    }

    private fun findBooksByContentHash(
        profileId: String,
        key: String?,
        books: List<LibraryBookEntry>,
        source: LocalDocumentSource,
    ): Set<String> {
        val srcFile = source.path?.let(::File)?.takeIf { it.isFile }
        val srcBytes = source.bytes
        val size = srcFile?.length() ?: srcBytes?.size?.toLong() ?: return emptySet()
        val candidates = books.filter {
            File(it.localPath).isFile && (it.fileSizeBytes <= 0L || it.fileSizeBytes == size)
        }
        if (candidates.isEmpty()) return emptySet()
        val hash = when {
            srcFile != null -> runCatching { computeFileContentHash(srcFile) }.getOrDefault("")
            srcBytes != null -> computeBytesContentHash(srcBytes)
            else -> ""
        }
        if (hash.isBlank()) return emptySet()
        val matched = candidates.filter { matchesLibraryBookContent(hash, it) }
        if (matched.isNotEmpty() && key != null) {
            importedSourceBindings[profileId to key] = SourceBookBinding(
                bookId = matched.first().id,
                fileSizeBytes = srcFile?.length(),
                lastModifiedMs = srcFile?.lastModified(),
            )
        }
        return matched.mapTo(HashSet()) { it.id }
    }

    private fun sourceBindingKey(source: LocalDocumentSource): String? {
        val bytes = source.bytes
        return when {
            !source.path.isNullOrBlank() -> "path:${source.path}"
            source.uri != null -> "uri:${source.uri}"
            bytes != null -> "bytes:${source.name}:${computeBytesContentHash(bytes)}"
            else -> null
        }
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
            val nextMetaStamp = if (book.shelf != nextShelf) maxOf(nowMs, book.metadataUpdatedAtMs + 1L) else book.metadataUpdatedAtMs
            book.copy(
                progressFraction = clamped,
                currentLocationLabel = locationLabel,
                notesCount = nextNotes,
                bookmarksCount = nextBm,
                shelf = nextShelf,
                lastOpenedAtMs = nowMs,
                metadataUpdatedAtMs = nextMetaStamp,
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
        val now = System.currentTimeMillis()
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.map { b ->
                    if (b.id == bookId) {
                        b.copy(
                            title = title.trim().ifBlank { b.title },
                            author = author.trim(),
                            shelf = shelf.trim().ifBlank { appStr(R.string.lib_shelf_reading_fallback, "Reading") },
                            favorite = favorite ?: b.favorite,
                            metadataUpdatedAtMs = maxOf(now, b.metadataUpdatedAtMs + 1L),
                        )
                    } else b
                },
                statusBanner = appStr(R.string.lib_book_updated, "Book updated"),
            )
        }
        persistence.persistActiveProfile()
    }

    fun toggleLibraryBookFavorite(bookId: String) {
        val now = System.currentTimeMillis()
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.map { b ->
                    if (b.id == bookId) {
                        b.copy(favorite = !b.favorite, metadataUpdatedAtMs = maxOf(now, b.metadataUpdatedAtMs + 1L))
                    } else b
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun markLibraryBookProgress(bookId: String, progressFraction: Float, shelf: String) {
        val now = System.currentTimeMillis()
        val clamped = progressFraction.coerceIn(0f, 1f)
        state.update { st ->
            st.copy(
                libraryBooks = st.libraryBooks.map { b ->
                    if (b.id == bookId) {
                        val shelfChanged = b.shelf != shelf
                        b.copy(
                            progressFraction = clamped,
                            shelf = shelf,
                            lastOpenedAtMs = now,
                            metadataUpdatedAtMs = if (shelfChanged) maxOf(now, b.metadataUpdatedAtMs + 1L) else b.metadataUpdatedAtMs,
                        )
                    } else b
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun deleteLibraryBook(bookId: String) {
        val st = state.value
        val target = st.libraryBooks.firstOrNull { it.id == bookId } ?: return
        val profileId = st.activeProfileId
        importedSourceBindings.entries.removeIf { (k, v) -> k.first == profileId && v.bookId == bookId }
        scope.launch(ioDispatcher) { gateway.deleteBookFiles(target) }
        state.update { cur ->
            cur.copy(
                libraryBooks = cur.libraryBooks.filterNot { it.id == bookId },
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

    fun closeLocalDocument() {
        clearPendingTempViewerFile()
        state.update { it.copy(localDocument = null) }
    }

    private fun clearPendingTempViewerFile() {
        val prev = pendingTempViewerFile ?: return
        pendingTempViewerFile = null
        scope.launch(ioDispatcher) { deleteOpdsTempFile(prev) }
    }

    private fun deleteOpdsTempFile(file: File) {
        runCatching {
            val opdsRoot = File(gateway.cacheDir, "opds_dl").canonicalFile
            val target = file.canonicalFile
            if (target.path.startsWith(opdsRoot.path + File.separator) && target.isFile) {
                target.delete()
            }
        }
    }

    suspend fun saveEditedPhotoBytesToGalleryAndDownloads(
        filename: String,
        bytes: ByteArray,
        mimeType: String,
    ): Result<String> {
        val profileId = state.value.activeProfileId
        val incognito = state.value.activeTab.incognito
        return withContext(ioDispatcher) {
            runCatching {
                val cleanName = filename.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "photo.jpg" }
                val id = "dl-${UUID.randomUUID()}"
                val dir = if (incognito) {
                    File(File(gateway.cacheDir, "incognito_media"), id).apply { mkdirs() }
                } else {
                    File(gateway.downloadsDir, id).apply { mkdirs() }
                }
                val destFile = File(dir, cleanName)
                destFile.writeBytes(bytes)
                if (!incognito) {
                    gateway.saveBytesToPublicGallery(cleanName, mimeType, bytes)
                    if (state.value.activeProfileId == profileId) {
                        val entry = DownloadTaskEntry(
                            id = id,
                            filename = cleanName,
                            sourceUrl = "local://photo-editor/$cleanName",
                            localPath = destFile.absolutePath,
                            kind = "image",
                            totalBytes = bytes.size.toLong(),
                            downloadedBytes = bytes.size.toLong(),
                            completed = true,
                            notificationPrivate = false,
                        )
                        upsertDownload(entry)
                    }
                    appStr(R.string.doc_image_saved_gallery, "Image saved to Gallery & Downloads")
                } else {
                    appStr(R.string.ai_image_saved_downloads, "Saved to Downloads · %1\$s", cleanName)
                }
            }
        }
    }

    fun openActiveWebPdfInViewer() {
        val profileId = state.value.activeProfileId
        val tab = state.value.activeTab
        val rawName = Uri.parse(tab.url).lastPathSegment?.takeIf { it.endsWith(".pdf", true) }
            ?: "${tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "document" }}.pdf"
        val outFile = File(gateway.cacheDir, "web_pdfs/${tab.id}_${System.currentTimeMillis()}.pdf")
        state.setStatus(appStr(R.string.doc_preparing_pdf, "Preparing PDF for viewing & OCR…"))
        gateway.saveActivePdfToFile(tab.id, outFile) { res ->
            if (state.value.activeProfileId != profileId) {
                outFile.delete()
                return@saveActivePdfToFile
            }
            res.onSuccess { saved ->
                state.update {
                    if (it.activeProfileId != profileId) it
                    else it.copy(statusBanner = null, localDocument = LocalDocumentSource(name = rawName, path = saved.absolutePath))
                }
            }.onFailure {
                scope.launch(ioDispatcher) {
                    val fetched = if (tab.url.startsWith("http", true)) {
                        runCatching { proxyPort.fetchBytesWithProxy(tab.url, tab.incognito)?.first }.getOrNull()
                    } else {
                        null
                    }
                    if (state.value.activeProfileId != profileId) return@launch
                    if (fetched != null && fetched.isNotEmpty()) {
                        outFile.parentFile?.mkdirs()
                        outFile.writeBytes(fetched)
                        state.update {
                            if (it.activeProfileId != profileId) {
                                it
                            } else {
                                it.copy(
                                    statusBanner = null,
                                    localDocument = LocalDocumentSource(name = rawName, path = outFile.absolutePath),
                                )
                            }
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
