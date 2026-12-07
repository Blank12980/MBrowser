package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.book.ImportBookResult
import app.mbrowser.rust.NativeBookmarkDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryBookmarksCoordinatorTest {

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var persistCount = 0
        override fun persistActiveProfile(immediate: Boolean) { persistCount++ }
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeProxyPort : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options = HttpFileTransfer.Options()
        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    private class FakeGateway : LibraryPlatformGateway {
        private val tempRoot = File(System.getProperty("java.io.tmpdir") ?: ".")
        override val filesDir: File = tempRoot
        override val cacheDir: File = tempRoot
        override val downloadsDir: File = tempRoot
        val storedPasswords = mutableListOf<PasswordVaultEntry>()
        var autofilled: Triple<String, String, String>? = null
        var sharedLink: Pair<String, String>? = null
        var deletedBooks = mutableListOf<String>()

        override fun queryUriNameAndMime(uri: Uri): Pair<String, String> = "doc.pdf" to "application/pdf"
        override fun importBookToLibrary(source: LocalDocumentSource, existingBooks: List<LibraryBookEntry>): ImportBookResult =
            error("unused")
        override fun deleteBookFiles(entry: LibraryBookEntry) { deletedBooks += entry.id }
        override fun exportReadingZipToUri(item: ReadingListEntry, destUri: Uri): Result<Unit> = Result.success(Unit)
        override fun buildReadingShareZip(item: ReadingListEntry): File? = null
        override fun updatePasswords(
            profileId: String,
            transform: (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>,
        ): List<PasswordVaultEntry> {
            val next = transform(storedPasswords)
            storedPasswords.clear()
            storedPasswords.addAll(next)
            return next
        }
        override fun exportBookmarksHtml(bookmarks: List<NativeBookmarkDto>): String =
            bookmarks.joinToString("\n") { "${it.title}|${it.url}" }
        override fun importBookmarksHtml(html: String): List<NativeBookmarkDto> =
            listOf(NativeBookmarkDto(id = "bm-imp", title = "Imported", url = "https://imported.test", folder = "Импорт"))
        override fun openLocalFile(path: String, mime: String) = Unit
        override fun shareLocalFile(file: File, mime: String, title: String) = Unit
        override fun shareLink(title: String, text: String) { sharedLink = title to text }
        override fun sendAutofill(tabId: String, username: String, password: String) {
            autofilled = Triple(tabId, username, password)
        }
        override fun saveActivePdfToFile(tabId: String, outFile: File, onDone: (Result<File>) -> Unit) = Unit
        override fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri? = null
    }

    private class FakeTabHooks : LibraryTabHooks {
        var restoreCalls = 0
        var debouncedPersists = 0
        override fun closeTab(tabId: String, offerUndo: Boolean) = Unit
        override fun restoreLastClosedTab() { restoreCalls++ }
        override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) = Unit
        override fun upsertDownload(entry: DownloadTaskEntry) = Unit
        override fun scheduleDebouncedPersist() { debouncedPersists++ }
    }

    private data class BuiltCoordinators(
        val library: LibraryBookmarksCoordinator,
        val docs: LocalLibraryDocumentsCoordinator,
        val gateway: FakeGateway,
        val hooks: FakeTabHooks,
    )

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        gateway: FakeGateway = FakeGateway(),
        hooks: FakeTabHooks = FakeTabHooks(),
    ): BuiltCoordinators {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val library = LibraryBookmarksCoordinator(
            state = state,
            persistence = FakePersistence(),
            gateway = gateway,
            hooks = hooks,
            scope = scope,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val docs = LocalLibraryDocumentsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = FakeProxyPort(),
            gateway = gateway,
            upsertDownload = { hooks.upsertDownload(it) },
            scope = scope,
            isReady = { true },
            onQueueStartupDocument = {},
            ioDispatcher = dispatcher,
        )
        return BuiltCoordinators(library, docs, gateway, hooks)
    }

    @Test
    fun bookmarksCrudFolderMoveHtmlImportExportAndUndo() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, _, _, _) = build(state, this)

        coord.addOrUpdateBookmark("Kotlin", "https://kotlinlang.org", "Docs", "kotlin, lang", "ref", pinnedOnNewTab = true)
        assertEquals(1, state.value.bookmarks.size)
        val bmId = state.value.bookmarks.single().id

        coord.moveBookmarksToFolder(setOf(bmId), "Programming")
        assertEquals("Programming", state.value.bookmarks.single().folder)

        assertTrue(coord.exportBookmarksHtml().contains("https://kotlinlang.org"))

        coord.unpinBookmarkFromHome(bmId)
        assertFalse(state.value.bookmarks.single().pinnedOnNewTab)

        coord.deleteBookmarks(setOf(bmId))
        assertTrue(state.value.bookmarks.isEmpty())

        coord.performUndo()
        assertEquals(1, state.value.bookmarks.size)

        coord.importBookmarksHtml("<a href='https://imported.test'>Imported</a>")
        assertEquals(2, state.value.bookmarks.size)
    }

    @Test
    fun historyReadingListPasswordsAndLocalDocumentsWorkCleanly() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://login.example.com/auth", title = "Login")
        val now = System.currentTimeMillis()
        val recentHistory = HistoryEntry(id = "h1", title = "Recent", url = "https://recent.test", host = "recent.test", visitedAtMs = now - 1000L)
        val oldHistory = HistoryEntry(id = "h2", title = "Old", url = "https://old.test", host = "old.test", visitedAtMs = now - 40L * 86_400_000L)
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(tab),
                activeTabId = "t1",
                history = listOf(recentHistory, oldHistory),
                readingList = listOf(ReadingListEntry(id = "r1", title = "Article", url = "https://a.test", savedAtMs = now)),
                libraryBooks = listOf(LibraryBookEntry(id = "b1", title = "Book", filename = "book.epub", format = "epub", localPath = "/tmp/book.epub")),
            ),
        )
        val (coord, docs, gw, hooks) = build(state, this)

        coord.updateReadingProgress("r1", scrollPct = 80, completed = true, scrollY = 420)
        assertEquals(80, state.value.readingList.single().savedScrollPct)
        assertEquals(1, hooks.debouncedPersists)

        docs.toggleLibraryBookFavorite("b1")
        assertTrue(state.value.libraryBooks.single().favorite)
        docs.deleteLibraryBook("b1")
        advanceUntilIdle()
        assertTrue(state.value.libraryBooks.isEmpty())
        assertEquals(listOf("b1"), gw.deletedBooks)

        coord.shareHistoryItems(setOf("h1"))
        assertTrue(gw.sharedLink?.second?.contains("https://recent.test") == true)
        coord.clearHistoryByPeriod("Последний час")
        assertEquals(listOf("h2"), state.value.history.map { it.id })

        coord.savePassword("other.org", "alice", "s3cr3t", "work")
        advanceUntilIdle()
        assertEquals(1, state.value.passwords.size)
        val savedPw = state.value.passwords.single()
        // Host mismatch (login.example.com vs other.org) blocks autofill unless forceMismatch = true
        coord.autofillPassword(savedPw, forceMismatch = false)
        assertNull(gw.autofilled)
        coord.autofillPassword(savedPw, forceMismatch = true)
        assertEquals(Triple("t1", "alice", "s3cr3t"), gw.autofilled)

        docs.openNewLocalDocument("notes.txt", "hello world")
        assertEquals("notes.txt", state.value.localDocument?.name)
        docs.closeLocalDocument()
        assertNull(state.value.localDocument)
    }
}
