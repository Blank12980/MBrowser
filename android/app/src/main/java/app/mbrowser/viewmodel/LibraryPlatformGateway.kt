package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HistoryClearPeriod
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PendingCredentialSave
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.UndoBannerState
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.ImportBookResult
import app.mbrowser.engine.book.LibraryBookImporter
import app.mbrowser.rust.NativeBookmarkDto
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.Calendar
import java.util.Locale
import java.util.UUID


internal interface LibraryPlatformGateway {
    val filesDir: File
    val cacheDir: File
    val downloadsDir: File
    val archivesDir: File

    fun queryUriNameAndMime(uri: Uri): Pair<String, String>
    fun importBookToLibrary(source: LocalDocumentSource, existingBooks: List<LibraryBookEntry>): ImportBookResult
    fun deleteBookFiles(entry: LibraryBookEntry)
    fun exportReadingZipToUri(item: ReadingListEntry, destUri: Uri): Result<Unit>
    fun buildReadingShareZip(item: ReadingListEntry): File?
    fun updatePasswords(profileId: String, transform: (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>): List<PasswordVaultEntry>
    fun exportBookmarksHtml(bookmarks: List<NativeBookmarkDto>): String
    fun importBookmarksHtml(html: String): List<NativeBookmarkDto>
    fun openLocalFile(path: String, mime: String)
    fun shareLocalFile(file: File, mime: String, title: String)
    fun shareLink(title: String, text: String)
    fun sendAutofill(tabId: String, username: String, password: String, expectedHost: String = "")
    fun saveActivePdfToFile(tabId: String, outFile: File, onDone: (Result<File>) -> Unit)
    fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri?
}

internal class AndroidLibraryPlatformGateway(
    private val appContext: Context,
    private val repo: MBrowserRepository,
    private val geckoEngine: MBrowserGeckoEngine,
) : LibraryPlatformGateway {
    override val filesDir: File get() = appContext.filesDir
    override val cacheDir: File get() = appContext.cacheDir
    override val downloadsDir: File get() = repo.downloadsDirectory()
    override val archivesDir: File get() = repo.archivesDirectory()

    override fun queryUriNameAndMime(uri: Uri): Pair<String, String> {
        val resolver = appContext.contentResolver
        val queriedName = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val mime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
        val inferredName = if ('.' !in queriedName && mime.isNotBlank()) {
            val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            if (!ext.isNullOrBlank()) "$queriedName.$ext" else queriedName
        } else {
            queriedName
        }
        return inferredName to mime
    }

    override fun importBookToLibrary(
        source: LocalDocumentSource,
        existingBooks: List<LibraryBookEntry>,
    ): ImportBookResult = LibraryBookImporter.importSourceToLibrary(
        context = appContext,
        source = source,
        filesDir = appContext.filesDir,
        existingBooks = existingBooks,
    )

    override fun deleteBookFiles(entry: LibraryBookEntry) = LibraryBookImporter.deleteLibraryBookFiles(entry, appContext.filesDir)

    override fun exportReadingZipToUri(item: ReadingListEntry, destUri: Uri): Result<Unit> = runCatching {
        val htmlFile = File(item.offlineHtmlPath)
        appContext.contentResolver.openOutputStream(destUri)?.use { out ->
            OfflinePageFiles.exportReadingHtmlAsZip(htmlFile, item.title, item.url, item.savedScrollPct, out)
        } ?: error(appStr(R.string.bm_open_file_write_failed, "Could not open file for writing"))
    }

    override fun buildReadingShareZip(item: ReadingListEntry): File? = runCatching {
        val htmlFile = File(item.offlineHtmlPath)
        val exportsDir = File(appContext.filesDir, "exports").apply { mkdirs() }
        val safe = item.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(MAX_EXPORT_PREFIX).ifBlank { "offline_page" }
        val outFile = File(exportsDir, "$safe.zip")
        outFile.outputStream().use { out ->
            OfflinePageFiles.exportReadingHtmlAsZip(htmlFile, item.title, item.url, item.savedScrollPct, out)
        }
        outFile
    }.getOrNull()

    override fun updatePasswords(
        profileId: String,
        transform: (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>,
    ): List<PasswordVaultEntry> = repo.updatePasswords(profileId, transform)

    override fun exportBookmarksHtml(bookmarks: List<NativeBookmarkDto>): String = RustBridge.exportBookmarks(bookmarks)
    override fun importBookmarksHtml(html: String): List<NativeBookmarkDto> = RustBridge.importBookmarks(html)
    override fun openLocalFile(path: String, mime: String) = geckoEngine.actions.openLocalFile(path, mime)
    override fun shareLocalFile(file: File, mime: String, title: String) = geckoEngine.actions.shareLocalFile(file, mime, title)
    override fun shareLink(title: String, text: String) = geckoEngine.actions.shareLink(title, text)

    override fun sendAutofill(tabId: String, username: String, password: String, expectedHost: String) {
        geckoEngine.sendTabCommand("autofill", tabId) {
            put("username", username)
            put("password", password)
            put("expectedHost", expectedHost)
        }
    }

    override fun saveActivePdfToFile(tabId: String, outFile: File, onDone: (Result<File>) -> Unit) =
        geckoEngine.actions.saveActivePdfToFile(tabId, outFile, onDone)

    override fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri? =
        PublicMediaStore.saveBytesToPublicGallery(appContext.contentResolver, filename, mimeType, bytes)

    private companion object {
        const val MAX_EXPORT_PREFIX = 36
    }
}

internal interface LibraryTabHooks {
    fun closeTab(tabId: String, offerUndo: Boolean)
    fun restoreLastClosedTab(targetId: String? = null)
    fun prepareRestoredOffline(tab: app.mbrowser.data.BrowserTabState, readingList: List<ReadingListEntry>)
    fun upsertDownload(entry: DownloadTaskEntry)
    fun scheduleDebouncedPersist()
}

