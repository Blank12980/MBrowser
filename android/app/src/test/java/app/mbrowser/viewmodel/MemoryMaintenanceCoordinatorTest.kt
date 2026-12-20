package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.shouldClearLiveImageCache
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
class MemoryMaintenanceCoordinatorTest {
    @Test
    fun evaluateMemoryPressureThresholdsTriggersOnAppPssAndAggressivePss() {
        val calm = MemorySnapshot(
            systemTotalBytes = 4_000_000_000L,
            systemAvailableBytes = 2_000_000_000L,
            engineBytes = 100_000_000L,
            appBytes = 200_000_000L,
        )
        assertEquals(false to false, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(calm))

        val softAppTrim = calm.copy(appBytes = 460L * 1024L * 1024L)
        assertEquals(true to false, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(softAppTrim))

        val aggressiveAppTrim = calm.copy(appBytes = 660L * 1024L * 1024L)
        assertEquals(true to true, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(aggressiveAppTrim))
    }

    @Test
    fun shouldClearLiveImageCachePreservesForegroundPagesUnlessAggressiveOrBackgrounded() {
        assertFalse(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = false,
                appInForeground = true,
                hasActiveForegroundLoad = false,
            ),
        )
        assertFalse(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = true,
                hasActiveForegroundLoad = true,
            ),
        )
        assertTrue(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = false,
                appInForeground = false,
                hasActiveForegroundLoad = false,
            ),
        )
        assertTrue(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = true,
                hasActiveForegroundLoad = false,
            ),
        )
    }

    @Test
    fun bug060And061CancelTabSessionSaveClearsPayloadAndFirstPaint() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tabA = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test")
        val tabB = BrowserTabState(id = "B", profileId = "p1", url = "https://b.test")
        val state = UiStateHolder(MBrowserUiState(activeProfileId = "p1", tabs = listOf(tabA, tabB), activeTabId = "A"))
        val saved = mutableListOf<String>()
        val persistence = object : ProfilePersistencePort {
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
        val proxy = object : ProxyResolutionPort {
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
        val logger = object : AppEventLogger {
            override fun log(category: String, level: String, message: String, metadata: Map<String, String>) = Unit
            override fun notifyStatus(message: String) = Unit
        }
        val storage = object : MaintenanceSessionStorage {
            override fun saveTabSessionState(profileId: String, tabId: String, serialized: String) {
                saved += "$profileId:$tabId"
            }
        }
        val coord = MemoryMaintenanceCoordinator(
            appContext = app,
            state = state,
            persistence = persistence,
            logger = logger,
            geckoEngine = MBrowserGeckoEngine(app),
            ocrManager = OcrEngineManager(app),
            sessionStorage = storage,
            pageLoadTracker = PageLoadTracker(state, proxy, this),
            clearDiscoveryCache = {},
            isReady = { true },
            scope = this,
            ioDispatcher = dispatcher,
        )

        coord.markFirstPaint("A")
        coord.markFirstPaint("B")
        coord.queueSessionStateSave("A", "p1", "{stateA}")
        coord.queueSessionStateSave("B", "p1", "{stateB}")

        coord.cancelTabSessionSave("A")
        assertFalse(coord.hasFirstPaint("A"))
        assertTrue(coord.hasFirstPaint("B"))

        coord.flushPendingSessionStates()
        advanceUntilIdle()
        assertEquals(listOf("p1:B"), saved)
        assertEquals(1, coord.firstPaintCount())
    }
}
