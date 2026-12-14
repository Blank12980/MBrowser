package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.DeviceStorageBreakdown
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.rust.CacheStatsDto
import app.mbrowser.rust.SiteStorageUsageDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class DataMemoryDiagnosticsCoordinatorTest {
    private lateinit var prevLocale: Locale

    @Before
    fun setUpLocale() {
        prevLocale = Locale.getDefault()
        AppLocaleManager.resetForTests()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDownLocale() {
        Locale.setDefault(prevLocale)
        AppLocaleManager.resetForTests()
    }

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
        override fun cacheDirectoryPath(profileId: String): String = "/tmp/cache/$profileId"
    }

    private class FakeEnv : DiagnosticsEnvironmentPort {
        override val appVersionName: String = "1.1.3-test"
        override val sdkInt: Int = 36
        override val deviceModel: String = "Pixel Test"
        override val supportedAbis: String = "arm64-v8a"
        override val isRustNativeLoaded: Boolean = true

        var clearedHosts = mutableListOf<String>()
        var clearedAll = false
        var suspendedTabs = mutableListOf<String>()
        var prunedCount = 2L
        var tempCleaned = 3L
        var cacheStats = CacheStatsDto(
            totalBytes = 2048L,
            entryCount = 2,
            sites = listOf(SiteStorageUsageDto(host = "example.com", cacheBytes = 2048L, entryCount = 2)),
        )

        override fun cacheDirectoryPath(profileId: String): String = "/tmp/cache/$profileId"
        override fun readCacheStats(): CacheStatsDto = cacheStats
        override fun clearSiteRustCache(host: String) { clearedHosts += "rust:$host" }
        override fun clearAllRustCache() { clearedAll = true }
        override fun clearSiteGeckoCache(host: String) { clearedHosts += "geckoCache:$host" }
        override fun clearSiteGeckoStorage(host: String) { clearedHosts += "geckoStorage:$host" }
        override fun clearSiteGeckoDataOnly(host: String) { clearedHosts += "geckoData:$host" }
        override fun clearAllGeckoCaches() { clearedAll = true }
        override fun suspendGeckoTabSession(tabId: String) { suspendedTabs += tabId }
        override fun measureStorageBreakdown(profileId: String): DeviceStorageBreakdown =
            DeviceStorageBreakdown(deviceTotalBytes = 10_000L, deviceFreeBytes = 5_000L, rustCacheBytes = 2048L)
        override fun measureStorage(previous: DataMemoryReport): DataMemoryReport =
            previous.copy(appBytes = 2048L)
        override fun measureMemory(): MemorySnapshot =
            MemorySnapshot(javaUsedBytes = 64_000_000L, javaMaxBytes = 512_000_000L, nativeHeapBytes = 40_000_000L, engineBytes = 80_000_000L, appBytes = 140_000_000L)
        override fun pruneStaleSessionStates(profileId: String, validIds: Set<String>): Long = prunedCount
        override fun clearTemporaryFiles(nowMs: Long): Long = tempCleaned
        override fun isGeckoRuntimeInitialized(): Boolean = true
        override fun runStressOp(mode: String, iteration: Int) = Unit
        override fun cleanUrlCheck(url: String): String = url.substringBefore("?")
    }

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        env: FakeEnv = FakeEnv(),
    ): Triple<DataMemoryDiagnosticsCoordinator, FakeEnv, FakePersistence> {
        val persistence = FakePersistence()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val coord = DataMemoryDiagnosticsCoordinator(
            state = state,
            persistence = persistence,
            pageTranslationCache = PageTranslationCache(),
            env = env,
            scope = scope,
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
        )
        return Triple(coord, env, persistence)
    }

    @Test
    fun loggingAndExportsProduceExpectedFormats() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, _, _) = build(state, this)

        coord.log("Сеть", "INFO", "Запрос выполнен", mapOf("host" to "example.org"))
        assertEquals(1, state.value.appLogs.size)
        val txt = coord.exportAppLogsTxt(state.value.appLogs)
        val json = coord.exportAppLogsJson(state.value.appLogs)
        assertTrue(txt.contains("Запрос выполнен"))
        assertTrue(json.contains("example.org"))

        coord.notifyStatus("Тест уведомления")
        assertEquals("Тест уведомления", state.value.statusBanner)
        coord.dismissBanner()
        assertNull(state.value.statusBanner)

        coord.clearAppLogs()
        assertTrue(state.value.appLogs.isEmpty())
        assertTrue(state.value.statusBanner.orEmpty().contains("cleared"))
    }

    @Test
    fun cacheAndMemoryMaintenanceOperationsUpdateStateAndCallEnv() = runTest {
        val tActive = BrowserTabState(id = "t1", profileId = "default", url = "https://a.test", pinned = false)
        val tBg = BrowserTabState(id = "t2", profileId = "default", url = "https://b.test", pinned = false, sleeping = false)
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tActive, tBg), activeTabId = "t1"))
        val (coord, env, _) = build(state, this)

        coord.refreshCacheStats()
        advanceUntilIdle()
        assertEquals(2048L, state.value.cacheTotalBytes)
        assertEquals(1, state.value.siteStorageUsage.size)

        coord.refreshDeviceStorageBreakdown()
        advanceUntilIdle()
        assertEquals(5_000L, state.value.deviceStorageBreakdown.deviceFreeBytes)

        coord.clearSiteCacheAndData("example.com", clearSiteData = true, clearCache = true)
        advanceUntilIdle()
        assertTrue(env.clearedHosts.contains("rust:example.com"))
        assertTrue(env.clearedHosts.contains("geckoStorage:example.com"))

        coord.releaseBackgroundTabMemory()
        assertTrue(env.suspendedTabs.contains("t2"))
        assertTrue(state.value.tabs.first { it.id == "t2" }.sleeping)

        coord.removeStaleTabSessionStates()
        advanceUntilIdle()
        assertTrue(state.value.statusBanner.orEmpty().contains("2"))

        coord.clearTemporaryFiles()
        advanceUntilIdle()
        assertTrue(state.value.statusBanner.orEmpty().contains("3"))

        coord.clearAllCache()
        advanceUntilIdle()
        assertTrue(env.clearedAll)
    }

    @Test
    fun diagnosticsAndStressTestsCompleteAndBuildSnapshots() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, _, _) = build(state, this)

        coord.runDiagnosticsChecks()
        advanceUntilIdle()
        assertTrue(state.value.diagnosticChecks.isNotEmpty())
        assertTrue(coord.buildDiagnosticsSnapshotJson().contains("Pixel Test"))

        coord.startStressTest(scenario = "URL-чистка", load = "Лёгкая", rounds = 3)
        advanceUntilIdle()
        assertFalse(state.value.stressRunning)
        assertNotNull(state.value.stressResult)
        assertTrue(coord.buildStressReportJson().orEmpty().contains("URL-чистка"))
    }
}
