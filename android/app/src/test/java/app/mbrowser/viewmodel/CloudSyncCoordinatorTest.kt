package app.mbrowser.viewmodel

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BookShelves
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.CloudSyncConfig
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.engine.HttpFileTransfer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CloudSyncCoordinatorTest {

    private class MemoryPersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var savedToken = "tok-initial"
        var savedPass = "passphrase-initial-12"
        val passwords = mutableListOf<PasswordVaultEntry>()

        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = passwords.toList()
        override fun saveCloudSyncSecrets(profileId: String, bearerToken: String, passphrase: String) {
            if (bearerToken.isNotBlank()) savedToken = bearerToken
            if (passphrase.isNotEmpty()) savedPass = passphrase
        }
        override fun loadCloudSyncSecrets(profileId: String): Pair<String, String> = savedToken to savedPass
        override fun clearCloudSyncSecrets(profileId: String) {
            savedToken = ""
            savedPass = ""
        }
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private val stubProxy = object : ProxyResolutionPort {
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

    @Test
    fun partialSecretSavePreservesUntouchedFieldAndReconcilesBookFacetsAndConcurrentEdits() = runTest {
        val persistence = MemoryPersistence()
        val state = UiStateHolder(MBrowserUiState())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coord = CloudSyncCoordinator(
            state = state,
            persistence = persistence,
            proxyPort = stubProxy,
            syncEngineConfig = {},
            saveMergedPasswords = { _, transform -> transform(persistence.passwords) },
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
        )

        // BUG-004: saving only token keeps passphrase flag true
        coord.saveSecrets(bearerToken = "tok-updated", passphrase = "")
        advanceUntilIdle()
        assertEquals("tok-updated", persistence.savedToken)
        assertEquals("passphrase-initial-12", persistence.savedPass)
        assertTrue(coord.syncState.value.hasSavedToken)
        assertTrue(coord.syncState.value.hasSavedPassphrase)

        // BUG-005 & BUG-029: progress and metadata facets merge independently & atomically
        val localBooks = listOf(
            LibraryBookEntry(
                id = "b1",
                bookStateId = "state-1",
                title = "Novel",
                author = "Author",
                filename = "novel.fb2",
                format = "FB2",
                localPath = "/books/novel.fb2",
                shelf = BookShelves.READING,
                favorite = true,
                progressFraction = 0.8f,
                currentLocationLabel = "Chapter 8",
                lastOpenedAtMs = 100L,
                metadataUpdatedAtMs = 300L,
            ),
        )
        val syncedBooks = listOf(
            SyncedBookProgress(
                id = "b1-remote",
                bookStateId = "state-1",
                title = "Novel",
                author = "Author",
                shelf = BookShelves.WANT_TO_READ,
                favorite = false,
                progressFraction = 0.2f,
                currentLocationLabel = "Chapter 2",
                lastOpenedAtMs = 200L,
                metadataUpdatedAtMs = 50L,
            ),
        )
        val mergedBook = applySyncedBookProgress(localBooks, syncedBooks).single()
        assertEquals(0.2f, mergedBook.progressFraction, 0.001f)
        assertEquals("Chapter 2", mergedBook.currentLocationLabel)
        assertEquals(200L, mergedBook.lastOpenedAtMs)
        assertEquals(BookShelves.READING, mergedBook.shelf)
        assertTrue(mergedBook.favorite)
        assertEquals(300L, mergedBook.metadataUpdatedAtMs)

        // BUG-002 & BUG-032: 3-way reconciliation preserves concurrent local additions, deletions, and local paths
        val baseBmKeep = BookmarkEntry(id = "bm-1", title = "Keep", url = "https://keep.test", createdAtMs = 10L)
        val baseBmDel = BookmarkEntry(id = "bm-2", title = "DeleteMe", url = "https://del.test", createdAtMs = 10L)
        val baseReading = ReadingListEntry(
            id = "r-local",
            title = "Offline",
            url = "https://read.test/1",
            savedAtMs = 10L,
            offlineHtmlPath = "/data/archives/snapshot-r-local.html",
            offlineSizeKb = 42,
        )
        val baseline = MBrowserUiState(
            bookmarks = listOf(baseBmKeep, baseBmDel),
            readingList = listOf(baseReading),
            libraryBooks = localBooks,
        )
        val newLocalBm = BookmarkEntry(id = "bm-local-new", title = "New Local", url = "https://local-new.test", createdAtMs = 50L)
        val live = baseline.copy(
            bookmarks = listOf(baseBmKeep, newLocalBm), // deleted bm-2 concurrently, added bm-local-new concurrently
            readingList = listOf(baseReading),
        )
        val remoteMerged = CloudSyncPayload(
            bookmarks = listOf(
                baseBmKeep,
                baseBmDel,
                BookmarkEntry(id = "bm-remote-new", title = "Remote New", url = "https://remote-new.test", createdAtMs = 60L),
            ),
            readingList = listOf(
                baseReading.copy(id = "r-remote", offlineHtmlPath = "/other/device/path.html", offlineSizeKb = 999, savedScrollPct = 70, progressUpdatedAtMs = 80L),
                ReadingListEntry(id = "r-only-remote", title = "OnlyRemote", url = "https://remote-read.test", offlineHtmlPath = "/remote/leak.html", offlineSizeKb = 55),
            ),
            libraryBookProgress = syncedBooks,
        )
        val cfg = CloudSyncConfig(includeBookmarks = true, includeReadingList = true, includeLibraryMetadata = true)
        val reconciled = reconcileStateWithSyncedPayload(live, baseline, remoteMerged, cfg, null, "rev-2", 900L)
        val bmUrls = reconciled.bookmarks.map { it.url }.toSet()
        assertFalse("https://del.test" in bmUrls)
        assertTrue("https://local-new.test" in bmUrls)
        assertTrue("https://remote-new.test" in bmUrls)
        val keptLocalRead = reconciled.readingList.first { it.url == "https://read.test/1" }
        assertEquals("/data/archives/snapshot-r-local.html", keptLocalRead.offlineHtmlPath)
        assertEquals(70, keptLocalRead.savedScrollPct)
        val remoteOnlyRead = reconciled.readingList.first { it.url == "https://remote-read.test" }
        assertEquals("", remoteOnlyRead.offlineHtmlPath)
        assertEquals(0, remoteOnlyRead.offlineSizeKb)
    }
}
