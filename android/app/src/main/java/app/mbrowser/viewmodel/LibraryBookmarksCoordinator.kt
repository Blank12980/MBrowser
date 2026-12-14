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

internal interface LibraryPlatformGateway {
    val filesDir: File
    val cacheDir: File
    val downloadsDir: File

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
    fun sendAutofill(tabId: String, username: String, password: String)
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

    override fun sendAutofill(tabId: String, username: String, password: String) {
        geckoEngine.sendTabCommand("autofill", tabId) {
            put("username", username)
            put("password", password)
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
    fun restoreLastClosedTab()
    fun prepareRestoredOffline(tab: app.mbrowser.data.BrowserTabState, readingList: List<ReadingListEntry>)
    fun upsertDownload(entry: DownloadTaskEntry)
    fun scheduleDebouncedPersist()
}

class LibraryBookmarksCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val gateway: LibraryPlatformGateway,
    private val hooks: LibraryTabHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private var lastUndoSavedPasswordId: String? = null

    fun addOrUpdateBookmark(
        title: String,
        url: String,
        folder: String,
        tagsCsv: String,
        note: String,
        pinnedOnNewTab: Boolean,
        existingId: String? = null,
    ) {
        val tags = tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val entry = BookmarkEntry(
            id = existingId ?: "bm-${System.currentTimeMillis()}",
            title = title.ifBlank { url },
            url = url.trim(),
            folder = folder.ifBlank { appStr(R.string.bm_folder_general, "General") },
            tags = tags,
            note = note.trim(),
            pinnedOnNewTab = pinnedOnNewTab,
        )
        state.update { st ->
            val list = if (existingId != null) st.bookmarks.map { if (it.id == existingId) entry else it } else listOf(entry) + st.bookmarks
            st.copy(bookmarks = list, statusBanner = appStr(R.string.bm_saved_status, "Bookmark saved"))
        }
        persistence.persistActiveProfile()
    }

    fun moveBookmarksToFolder(ids: Set<String>, targetFolder: String) {
        if (ids.isEmpty() || targetFolder.isBlank()) return
        state.update { st ->
            st.copy(bookmarks = st.bookmarks.map { if (it.id in ids) it.copy(folder = targetFolder.trim()) else it })
        }
        persistence.persistActiveProfile()
    }

    fun deleteBookmarks(ids: Set<String>) {
        state.update { st ->
            st.copy(
                deletedBookmarksBackup = st.bookmarks,
                bookmarks = st.bookmarks.filterNot { it.id in ids },
                undoBanner = UndoBannerState(
                    appStr(R.string.bm_selected_deleted, "Selected bookmarks deleted"),
                    appStr(R.string.common_undo, "Undo"),
                    "undo-bookmarks",
                ),
            )
        }
        persistence.persistActiveProfile()
    }

    fun exportBookmarksHtml(): String = gateway.exportBookmarksHtml(
        state.value.bookmarks.map { NativeBookmarkDto(it.id, it.title, it.url, it.folder, it.tags, it.note, it.createdAtMs) },
    )

    fun importBookmarksHtml(html: String) {
        val imported = gateway.importBookmarksHtml(html)
        if (imported.isEmpty()) return
        val mapped = imported.map {
            BookmarkEntry(
                id = "bm-${System.currentTimeMillis()}-${it.url.hashCode()}",
                title = it.title,
                url = it.url,
                folder = it.folder,
                tags = it.tags,
                note = it.note,
                createdAtMs = it.createdAtMs,
            )
        }
        state.update { st ->
            st.copy(
                bookmarks = mapped + st.bookmarks,
                statusBanner = appStr(R.string.bm_imported_count, "Bookmarks imported: %1\$d", mapped.size),
            )
        }
        persistence.persistActiveProfile()
    }

    fun unpinBookmarkFromHome(bookmarkId: String) {
        state.update { st ->
            st.copy(
                bookmarks = st.bookmarks.map { if (it.id == bookmarkId) it.copy(pinnedOnNewTab = false) else it },
                statusBanner = appStr(R.string.bm_removed_from_home, "Site removed from start page"),
            )
        }
        persistence.persistActiveProfile()
    }

    fun updateReadingProgress(id: String, scrollPct: Int, completed: Boolean? = null, scrollY: Int? = null) {
        state.update { st ->
            st.copy(
                readingList = st.readingList.map {
                    if (it.id == id) {
                        it.copy(
                            savedScrollPct = scrollPct.coerceIn(0, MAX_PCT),
                            savedScrollY = scrollY ?: it.savedScrollY,
                            completed = completed ?: (scrollPct >= COMPLETE_PCT || it.completed),
                        )
                    } else it
                },
            )
        }
        hooks.scheduleDebouncedPersist()
    }

    fun exportOfflineReadingToUri(item: ReadingListEntry, destUri: Uri) {
        scope.launch(ioDispatcher) {
            val result = gateway.exportReadingZipToUri(item, destUri)
            withContext(mainDispatcher) {
                state.setStatus(
                    if (result.isSuccess) {
                        appStr(R.string.archive_exported_named, "Archive \"%1\$s\" exported", item.title)
                    } else {
                        result.exceptionOrNull()?.message
                            ?: appStr(R.string.archive_export_failed, "Could not export archive")
                    },
                )
            }
        }
    }

    fun shareOfflineReadingArchive(item: ReadingListEntry) {
        scope.launch(ioDispatcher) {
            val zipFile = gateway.buildReadingShareZip(item)
            withContext(mainDispatcher) {
                if (zipFile != null && zipFile.isFile) gateway.shareLocalFile(zipFile, "application/zip", item.title)
                else state.setStatus(appStr(R.string.archive_prepare_zip_failed, "Could not prepare ZIP archive"))
            }
        }
    }

    fun dismissContinueReadingItem(offlineId: String? = null, tabId: String? = null) {
        if (!offlineId.isNullOrBlank()) {
            removeReadingItem(offlineId)
            state.setStatus(appStr(R.string.reading_list_removed, "Removed from reading list"))
        } else if (!tabId.isNullOrBlank()) {
            hooks.closeTab(tabId, true)
        }
    }

    fun dismissClosedTabRecord(tabId: String) {
        state.update { st -> st.copy(closedTabs = st.closedTabs.filterNot { it.tab.id == tabId }) }
        persistence.persistActiveProfile()
    }

    fun restoreClosedTabById(tabId: String) {
        val st = state.value
        val record = st.closedTabs.firstOrNull { it.tab.id == tabId } ?: return
        hooks.prepareRestoredOffline(record.tab, st.readingList)
        state.update {
            it.copy(
                tabs = listOf(record.tab) + it.tabs,
                closedTabs = it.closedTabs.filterNot { c -> c.tab.id == tabId },
                activeTabId = record.tab.id,
                addressInput = record.tab.url,
                showNewTabHome = false,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
            )
        }
        persistence.persistActiveProfile()
    }

    fun removeReadingItem(id: String) {
        state.update { st -> st.copy(readingList = st.readingList.filterNot { it.id == id }) }
        persistence.persistActiveProfile()
    }

    fun deleteHistoryItem(id: String) = deleteHistoryItems(setOf(id))

    fun deleteHistoryItems(ids: Set<String>) {
        state.update { it.copy(history = it.history.filterNot { entry -> entry.id in ids }) }
        persistence.persistActiveProfile()
    }

    fun shareHistoryItems(ids: Set<String>) {
        val urls = state.value.history.filter { it.id in ids }.map { it.url }.distinct()
        if (urls.isNotEmpty()) {
            gateway.shareLink(appStr(R.string.history_share_title, "Links from MBrowser history"), urls.joinToString("\n"))
        }
    }

    fun clearHistory() {
        state.update { it.copy(history = emptyList(), statusBanner = appStr(R.string.history_cleared, "History cleared")) }
        persistence.persistActiveProfile()
    }

    fun clearHistoryByPeriod(period: String) {
        val kind = HistoryClearPeriod.fromRaw(period)
        val now = System.currentTimeMillis()
        val cutoff = when (kind) {
            HistoryClearPeriod.LAST_HOUR -> now - ONE_HOUR_MS
            HistoryClearPeriod.TODAY -> Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            HistoryClearPeriod.ALL -> 0L
        }
        state.update { st ->
            val next = if (cutoff == 0L) emptyList() else st.history.filter { it.visitedAtMs < cutoff }
            st.copy(
                history = next,
                statusBanner = appStr(R.string.history_cleared_period, "History cleared for \"%1\$s\"", period),
            )
        }
        persistence.persistActiveProfile()
    }

    fun performUndo() {
        val banner = state.value.undoBanner ?: return
        when (banner.undoType) {
            "undo-tab" -> hooks.restoreLastClosedTab()
            "undo-bookmarks" -> {
                state.update { st ->
                    val restored = st.deletedBookmarksBackup
                    if (restored.isEmpty()) st.copy(undoBanner = null)
                    else st.copy(
                        bookmarks = restored,
                        deletedBookmarksBackup = emptyList(),
                        undoBanner = null,
                        statusBanner = appStr(R.string.bm_restored, "Bookmarks restored"),
                    )
                }
                persistence.persistActiveProfile()
            }
            "undo-password" -> {
                val pwdId = lastUndoSavedPasswordId
                lastUndoSavedPasswordId = null
                state.update { it.copy(undoBanner = null) }
                if (!pwdId.isNullOrBlank()) deletePassword(pwdId)
            }
            else -> dismissUndoBanner()
        }
    }

    fun dismissUndoBanner() = state.update { it.copy(undoBanner = null) }

    fun handleCapturedCredentials(
        tabId: String,
        pageUrl: String,
        host: String,
        username: String,
        password: String,
    ) {
        val st = state.value
        val tab = st.tabs.firstOrNull { it.id == tabId }
        if (tab == null || tab.incognito || password.isEmpty()) return
        if (!pageUrl.startsWith("https://", ignoreCase = true)) return
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        val uriHost = runCatching { URI(pageUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (normalizedHost.isEmpty() || uriHost != normalizedHost) return
        val pending = PendingCredentialSave(
            tabId = tabId,
            pageUrl = pageUrl,
            host = normalizedHost,
            username = username.trim(),
            password = password,
        )
        state.update { it.copy(pendingCredentialSave = pending) }
    }

    fun confirmPendingCredentialSave(save: Boolean) {
        val pending = state.value.pendingCredentialSave ?: return
        state.update { it.copy(pendingCredentialSave = null) }
        if (!save) return
        val st = state.value
        val tab = st.tabs.firstOrNull { it.id == pending.tabId }
        if (tab == null || tab.incognito) return
        val profileId = st.activeProfileId
        val normalizedHost = pending.host
        val username = pending.username
        val password = pending.password
        scope.launch {
            var changed = false
            var savedId: String? = null
            val updated = withContext(ioDispatcher) {
                gateway.updatePasswords(profileId) { existing ->
                    val exact = existing.firstOrNull {
                        it.domain.equals(normalizedHost, ignoreCase = true) && it.username.equals(username, ignoreCase = true)
                    }
                    when {
                        exact != null && exact.password == password -> existing
                        exact != null -> {
                            changed = true
                            savedId = exact.id
                            existing.map { if (it.id == exact.id) it.copy(password = password) else it }
                        }
                        else -> {
                            changed = true
                            val newEntry = PasswordVaultEntry(
                                id = "pwd-${System.currentTimeMillis()}",
                                domain = normalizedHost,
                                username = username,
                                password = password,
                                note = appStr(R.string.pass_saved_confirmed, "Saved with verification"),
                            )
                            savedId = newEntry.id
                            listOf(newEntry) + existing
                        }
                    }
                }
            }
            if (changed && state.value.activeProfileId == profileId) {
                lastUndoSavedPasswordId = savedId
                state.update { cur ->
                    cur.copy(
                        passwords = updated,
                        undoBanner = UndoBannerState(
                            appStr(R.string.pass_saved_for_host, "Password saved for %1\$s", normalizedHost),
                            appStr(R.string.common_cancel, "Cancel"),
                            "undo-password",
                        ),
                    )
                }
            }
        }
    }

    fun savePassword(domain: String, username: String, password: String, note: String, existingId: String? = null) {
        val profileId = state.value.activeProfileId
        val entry = PasswordVaultEntry(
            id = existingId ?: "pwd-${System.currentTimeMillis()}",
            domain = domain.trim().lowercase(Locale.ROOT),
            username = username.trim(),
            password = password,
            note = note.trim(),
        )
        scope.launch {
            val passwords = withContext(ioDispatcher) {
                gateway.updatePasswords(profileId) { existing ->
                    if (existingId == null) listOf(entry) + existing
                    else existing.map { if (it.id == existingId) entry else it }
                }
            }
            if (state.value.activeProfileId == profileId) {
                state.update {
                    it.copy(
                        passwords = passwords,
                        statusBanner = appStr(R.string.pass_saved_in_vault, "Password saved to encrypted vault"),
                    )
                }
            }
        }
    }

    fun deletePassword(id: String) {
        val profileId = state.value.activeProfileId
        scope.launch {
            val passwords = withContext(ioDispatcher) {
                gateway.updatePasswords(profileId) { entries -> entries.filterNot { it.id == id } }
            }
            if (state.value.activeProfileId == profileId) state.update { it.copy(passwords = passwords) }
        }
    }

    fun autofillPassword(entry: PasswordVaultEntry, forceMismatch: Boolean = false) {
        val activeUrl = state.value.activeTab.url
        val isHttps = activeUrl.startsWith("https://", ignoreCase = true)
        if (!forceMismatch && !isHttps) {
            state.setStatus(appStr(R.string.pass_autofill_https_only, "Autofill is only allowed on HTTPS pages"))
            return
        }
        val activeHost = runCatching { URI(activeUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val entryHost = entry.domain.trim().lowercase(Locale.ROOT)
        val domainMatches = entryHost.isBlank() ||
            activeHost == entryHost ||
            (entryHost.contains('.') && activeHost.endsWith(".$entryHost"))
        if (!forceMismatch && activeHost.isNotBlank() && !domainMatches) {
            state.setStatus(
                appStr(
                    R.string.pass_autofill_domain_mismatch,
                    "Page domain (%1\$s) does not match %2\$s",
                    activeHost,
                    entry.domain,
                ),
            )
            return
        }
        gateway.sendAutofill(state.value.activeTabId, entry.username, entry.password)
        state.setStatus(appStr(R.string.pass_autofill_applied, "Credentials filled for %1\$s", entry.domain))
    }

    private companion object {
        const val MAX_PCT = 100
        const val COMPLETE_PCT = 95
        const val ONE_HOUR_MS = 3_600_000L
    }
}
