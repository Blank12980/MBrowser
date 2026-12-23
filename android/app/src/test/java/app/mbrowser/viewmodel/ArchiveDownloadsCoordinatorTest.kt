package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.VaultStore
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArchiveDownloadsCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryVault : VaultStore {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun exportAllEntries(): Map<String, String> = map.toMap()
        override fun replaceAllEntries(entries: Map<String, String>) {
            map.clear()
            map.putAll(entries)
        }
    }

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class StubProxyPort : ProxyResolutionPort {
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

    private fun buildCoordinator(
        state: UiStateHolder,
        scope: TestScope,
        hooks: ArchiveWorkTestHooks = ArchiveWorkTestHooks(),
    ): Pair<ArchiveDownloadsCoordinator, MBrowserRepository> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app, InMemoryVault())
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val dlEngine = DownloadManagerEngine(
            scope = scope,
            downloadsDir = repo.downloadsDirectory(),
            onUpdate = {},
        )
        val coord = ArchiveDownloadsCoordinator(
            appContext = app,
            state = state,
            repo = repo,
            persistence = FakePersistence(),
            proxyPort = StubProxyPort(),
            geckoEngine = MBrowserGeckoEngine(app),
            downloadManager = dlEngine,
            downloadNotifications = DownloadNotifications(app),
            modelDownloadsActive = { emptySet() },
            isReady = { true },
            navigateScreen = {},
            navigateToInput = {},
            selectLibraryTab = {},
            scope = scope,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            archiveWorkHooks = hooks,
        )
        return coord to repo
    }

    @Test
    fun bug044AndBug073DeleteOwnedFilesCleansArchivesAndRangesWhileProtectingSiblings() {
        val downloadsRoot = tempFolder.newFolder("downloads")
        val archivesRoot = tempFolder.newFolder("archives")
        val exportsRoot = tempFolder.newFolder("exports")

        val itemDir = File(downloadsRoot, "dl-1").apply { mkdirs() }
        val dlFile = File(itemDir, "movie.mp4").apply { writeText("partial") }
        val dlPart = File("${dlFile.path}.mbrowser-part").apply { writeText("p") }
        val dlRanges = File("${dlFile.path}.mbrowser-part.ranges").apply { writeText("r") }
        val dlRangesNew = File("${dlFile.path}.mbrowser-part.ranges.new").apply { writeText("n") }
        val dlLegacyRanges = File("${dlFile.path}.ranges").apply { writeText("legacy") }
        val siblingDl = File(downloadsRoot, "other.bin").apply { writeText("keep") }

        deleteOwnedDownloadFiles(dlFile.absolutePath, "dl-1", downloadsRoot, archivesRoot)
        assertFalse(dlFile.exists())
        assertFalse(dlPart.exists())
        assertFalse(dlRanges.exists())
        assertFalse(dlRangesNew.exists())
        assertFalse(dlLegacyRanges.exists())
        assertFalse(itemDir.exists())
        assertTrue(siblingDl.exists())

        val archZip = File(archivesRoot, "page_1.zip").apply { writeText("zip") }
        val archTmp = File("${archZip.path}.stream_tmp").apply { writeText("tmp") }
        val archView = File(archivesRoot, "view_arch-1.html").apply { writeText("html") }
        val siblingZip = File(archivesRoot, "keep.zip").apply { writeText("keep") }
        val rlSnapshot = File(archivesRoot, "snapshot-rl-1.html").apply { writeText("snap") }
        val externalExport = File(exportsRoot, "passwords.csv").apply { writeText("ext") }

        deleteOwnedDownloadFiles(archZip.absolutePath, "arch-1", downloadsRoot, archivesRoot)
        assertFalse(archZip.exists())
        assertFalse(archTmp.exists())
        assertFalse(archView.exists())
        assertTrue(siblingZip.exists())
        assertTrue(rlSnapshot.exists())

        deleteOwnedDownloadFiles(rlSnapshot.absolutePath, "rl-1", downloadsRoot, archivesRoot)
        deleteOwnedDownloadFiles(externalExport.absolutePath, "exp-1", downloadsRoot, archivesRoot)
        assertTrue(rlSnapshot.exists())
        assertTrue(externalExport.exists())
    }

    @Test
    fun bug045DeletingInFlightArchivePreventsResurrectionOnLateSuccessOrFailure() = runTest {
        val workId = UUID.randomUUID()
        val cancelledWorks = mutableListOf<UUID>()
        val awaitGate = CompletableDeferred<ArchiveWorkOutcome?>()
        val workInputFile = tempFolder.newFile("job_arch.json")

        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.com/news", title = "News")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = "t1"))
        val (coord, repo) = buildCoordinator(
            state = state,
            scope = this,
            hooks = ArchiveWorkTestHooks(
                enqueueWork = { _, input ->
                    File(input.outputPath).apply {
                        parentFile?.mkdirs()
                        writeText("partial-zip")
                    }
                    workId to workInputFile
                },
                cancelWork = { cancelledWorks += it },
                awaitWork = { _, _ -> awaitGate.await() },
                captureSnapshot = { _, _ ->
                    JSONObject()
                        .put("htmlSnapshot", "<html><body>Hi</body></html>")
                        .put("stateJson", "{}")
                },
            ),
        )

        coord.archiveActivePageInBackground()
        advanceUntilIdle()
        val entry = state.value.downloads.single()
        val outZip = File(entry.localPath)
        assertTrue(outZip.exists())

        // Delete while worker is still running
        coord.removeDownload(entry.id)
        advanceUntilIdle()

        assertTrue(state.value.downloads.isEmpty())
        assertEquals(listOf(workId), cancelledWorks)
        assertFalse(workInputFile.exists())
        assertFalse(outZip.exists())

        // Verify the deleted archive is gone and late completion does not resurrect it
        awaitGate.complete(ArchiveWorkOutcome(succeeded = true, error = null))
        advanceUntilIdle()
        assertTrue(state.value.downloads.isEmpty())
        assertFalse(File(repo.archivesDirectory(), File(entry.localPath).name).exists())
    }

    @Test
    fun bug045DeletingArchiveDuringCaptureNeverResurrectsOnFailure() = runTest {
        val captureGate = CompletableDeferred<JSONObject>()
        var enqueueCount = 0
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.com/p2", title = "P2")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = "t1"))
        val (coord, _) = buildCoordinator(
            state = state,
            scope = this,
            hooks = ArchiveWorkTestHooks(
                enqueueWork = { _, _ ->
                    enqueueCount++
                    UUID.randomUUID() to tempFolder.newFile("unused.json")
                },
                captureSnapshot = { _, _ -> captureGate.await() },
            ),
        )

        coord.archiveActivePageInBackground()
        advanceUntilIdle()
        val entry = state.value.downloads.single()

        coord.removeDownload(entry.id)
        captureGate.completeExceptionally(IllegalStateException("late capture failure"))
        advanceUntilIdle()

        assertEquals(0, enqueueCount)
        assertTrue(state.value.downloads.isEmpty())
    }
}
