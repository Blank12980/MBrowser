package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.UndoBannerState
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

    private class FakeGateway(root: File = File(System.getProperty("java.io.tmpdir") ?: ".")) : LibraryPlatformGateway {
        override val filesDir: File = root
        override val cacheDir: File = root
        override val downloadsDir: File = root
        override val archivesDir: File = File(root, "archives")
        val storedPasswords = mutableListOf<PasswordVaultEntry>()
        var importedBookmarksOverride: List<NativeBookmarkDto>? = null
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
            importedBookmarksOverride
                ?: listOf(NativeBookmarkDto(id = "bm-imp", title = "Imported", url = "https://imported.test", folder = "Импорт"))
        override fun openLocalFile(path: String, mime: String) = Unit
        override fun shareLocalFile(file: File, mime: String, title: String) = Unit
        override fun shareLink(title: String, text: String) { sharedLink = title to text }
        override fun sendAutofill(tabId: String, username: String, password: String, expectedHost: String) {
            autofilled = Triple(tabId, username, password)
        }
        override fun saveActivePdfToFile(tabId: String, outFile: File, onDone: (Result<File>) -> Unit) = Unit
        override fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri? = null
    }

    private class FakeTabHooks : LibraryTabHooks {
        var restoreCalls = 0
        var lastRestoredTargetId: String? = null
        var debouncedPersists = 0
        override fun closeTab(tabId: String, offerUndo: Boolean) = Unit
        override fun restoreLastClosedTab(targetId: String?) {
            restoreCalls++
            lastRestoredTargetId = targetId
        }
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

    @Test
    fun undoRestoresEditsWithoutClobberingAndRemovesSnapshotFilesOnDelete() = runTest {
        val tempRoot = java.nio.file.Files.createTempDirectory("bm-lib-undo").toFile()
        try {
            val gw = FakeGateway(tempRoot)
            gw.archivesDir.mkdirs()
            val snapOwned = File(gw.archivesDir, "snapshot-r1.html").apply { writeText("<html>1</html>") }
            val viewerCache = File(gw.archivesDir, "view_r1.html").apply { writeText("<html>v1</html>") }
            val otherSnap = File(gw.archivesDir, "snapshot-r2.html").apply { writeText("<html>2</html>") }
            val zipArchive = File(gw.archivesDir, "keep.zip").apply { writeText("zip") }

            val bm1 = BookmarkEntry(id = "bm-1", title = "One", url = "https://1.test", folder = "A", createdAtMs = 100L)
            val bm2 = BookmarkEntry(id = "bm-2", title = "Two", url = "https://2.test", folder = "A", createdAtMs = 100L)
            val state = UiStateHolder(
                MBrowserUiState(
                    tabs = listOf(BrowserTabState(id = "t1", profileId = "default", url = "https://x.test", title = "T")),
                    activeTabId = "t1",
                    bookmarks = listOf(bm1, bm2),
                    readingList = listOf(
                        ReadingListEntry(id = "r1", title = "R1", url = "https://r1.test", offlineHtmlPath = snapOwned.absolutePath),
                        ReadingListEntry(id = "r2", title = "R2", url = "https://r2.test", offlineHtmlPath = otherSnap.absolutePath),
                    ),
                ),
            )
            val (coord, docs, _, hooks) = build(state, this, gw)

            // BUG-018: empty HTML import shows status message without mutating bookmarks
            coord.importBookmarksHtml("   ")
            assertEquals(2, state.value.bookmarks.size)
            assertFalse(state.value.statusBanner.isNullOrBlank())

            // BUG-011: delete bm1, move/edit bm2 + add bm3 concurrently, then undo restores bm1 & preserves bm2/bm3
            coord.deleteBookmarks(setOf("bm-1"))
            coord.moveBookmarksToFolder(setOf("bm-2"), "EditedFolder")
            coord.addOrUpdateBookmark("Three", "https://3.test", "B", "", "", false)
            coord.performUndo()
            assertTrue(state.value.bookmarks.any { it.id == "bm-1" })
            assertEquals("EditedFolder", state.value.bookmarks.first { it.id == "bm-2" }.folder)
            assertTrue(state.value.bookmarks.any { it.url == "https://3.test" })

            // BUG-010: password edit undo restores old password without deleting entry or clobbering concurrent entry
            val pwOrig = PasswordVaultEntry(id = "pw-1", domain = "login.test", username = "alice", password = "old")
            val pwOther = PasswordVaultEntry(id = "pw-2", domain = "other.test", username = "bob", password = "keep")
            gw.storedPasswords += listOf(pwOrig, pwOther)
            state.update { it.copy(passwords = gw.storedPasswords.toList()) }
            coord.handleCapturedCredentials("t1", "https://login.test/form", "login.test", "alice", "new-pw")
            coord.confirmPendingCredentialSave(true)
            advanceUntilIdle()
            assertEquals("new-pw", gw.storedPasswords.first { it.id == "pw-1" }.password)
            gw.storedPasswords += PasswordVaultEntry(id = "pw-3", domain = "late.test", username = "carol", password = "p3")
            coord.performUndo()
            advanceUntilIdle()
            assertEquals("old", gw.storedPasswords.first { it.id == "pw-1" }.password)
            assertTrue(gw.storedPasswords.any { it.id == "pw-3" })

            // BUG-012: removing r1 deletes unreferenced snapshot-r1 & view_r1 while keeping snapshot-r2 & keep.zip
            coord.removeReadingItem("r1")
            advanceUntilIdle()
            assertFalse(snapOwned.exists())
            assertFalse(viewerCache.exists())
            assertTrue(otherSnap.exists())
            assertTrue(zipArchive.exists())

            // BUG-003 & BUG-063: fromRestore=true does NOT auto-complete at 99%, manual scroll bumps progressUpdatedAtMs
            val beforeProg = state.value.readingList.first { it.id == "r2" }.progressUpdatedAtMs
            coord.updateReadingProgress("r2", scrollPct = 99, fromRestore = true)
            assertFalse(state.value.readingList.first { it.id == "r2" }.completed)
            coord.updateReadingProgress("r2", scrollPct = 50, completed = false)
            assertTrue(state.value.readingList.first { it.id == "r2" }.progressUpdatedAtMs > beforeProg)

            // BUG-063 / BUG-051: missing targeted undo tab dismisses banner without restoring; present target restores it
            state.update { it.copy(undoBanner = UndoBannerState("Closed", "Undo", "undo-tab", targetId = "tab-99")) }
            coord.performUndo()
            assertNull(state.value.undoBanner)
            assertNull(hooks.lastRestoredTargetId)
            val tab99 = ClosedTabRecord(BrowserTabState(id = "tab-99", profileId = "default", url = "https://99.test", title = "99"))
            state.update {
                it.copy(
                    closedTabs = listOf(tab99),
                    undoBanner = UndoBannerState("Closed", "Undo", "undo-tab", targetId = "tab-99"),
                )
            }
            coord.performUndo()
            assertNull(state.value.undoBanner)
            assertTrue(state.value.tabs.any { it.id == "tab-99" })

            // BUG-104 & BUG-098: unsupported DjVu refused in openLibraryBook; same-name different bytes not in library
            val djvuFile = File(tempRoot, "scan.djvu").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val pdfA = File(tempRoot, "a").apply { mkdirs() }.let { File(it, "same.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) } }
            val pdfB = File(tempRoot, "b").apply { mkdirs() }.let { File(it, "same.pdf").apply { writeBytes(byteArrayOf(9, 8, 7)) } }
            state.update {
                it.copy(
                    libraryBooks = listOf(
                        LibraryBookEntry(id = "dj", title = "Scan", filename = "scan.djvu", format = "DJVU", localPath = djvuFile.absolutePath),
                        LibraryBookEntry(
                            id = "pa",
                            title = "A",
                            filename = "same.pdf",
                            format = "PDF",
                            localPath = pdfA.absolutePath,
                            fileSizeBytes = pdfA.length(),
                            contentHash = app.mbrowser.engine.book.computeFileContentHash(pdfA),
                        ),
                    ),
                )
            }
            assertFalse(docs.openLibraryBook(state.value.libraryBooks.first { it.id == "dj" }))
            assertNull(state.value.localDocument)
            assertFalse(docs.isSourceInLibrary(LocalDocumentSource("same.pdf", path = pdfB.absolutePath)))
            assertTrue(docs.isSourceInLibrary(LocalDocumentSource("copy.pdf", path = pdfA.absolutePath)))

            // BUG-051: dismissing or restoring targeted closed tab clears its undo banner and never restores another tab
            val recB = ClosedTabRecord(BrowserTabState(id = "tab-b", profileId = "default", url = "https://b.test", title = "B"))
            val recC = ClosedTabRecord(BrowserTabState(id = "tab-c", profileId = "default", url = "https://c.test", title = "C"))
            hooks.lastRestoredTargetId = null
            state.update {
                it.copy(
                    closedTabs = listOf(recC, recB),
                    undoBanner = UndoBannerState("Tab closed", "Undo", "undo-tab", targetId = "tab-c"),
                )
            }
            coord.dismissClosedTabRecord("tab-c")
            assertNull(state.value.undoBanner)
            coord.performUndo()
            assertNull(hooks.lastRestoredTargetId)

            state.update {
                it.copy(
                    closedTabs = listOf(recC, recB),
                    undoBanner = UndoBannerState("Tab closed", "Undo", "undo-tab", targetId = "tab-c"),
                )
            }
            coord.restoreClosedTabById("tab-c")
            assertNull(state.value.undoBanner)
            assertTrue(state.value.tabs.any { it.id == "tab-c" })
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun autofillPasswordFailsClosedOnMalformedUrlOrBlankEntryDomain() = runTest {
        val tempRoot = java.nio.file.Files.createTempDirectory("bm-autofill-sec").toFile()
        try {
            val gw = FakeGateway(tempRoot)
            val state = UiStateHolder(
                MBrowserUiState(
                    tabs = listOf(
                        BrowserTabState(
                            id = "t1",
                            profileId = "default",
                            url = "https://evil.com/login?a={1}",
                            title = "Login",
                        ),
                    ),
                    activeTabId = "t1",
                ),
            )
            val (coord, _, _, _) = build(state, this, gw)
            coord.autofillPassword(PasswordVaultEntry(id = "pw", domain = "bank.com", username = "u", password = "p"))
            assertNull(gw.autofilled)

            coord.autofillPassword(PasswordVaultEntry(id = "pw2", domain = "", username = "u", password = "p"))
            assertNull(gw.autofilled)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
