package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DiagnosticCheckItem
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.engine.AppLocaleManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserChromeCoordinatorTest {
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
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeRefreshPort : LibraryRefreshPort {
        var passwords = listOf(PasswordVaultEntry(id = "pw-1", domain = "example.com", username = "user", password = "secret"))
        override fun loadBookSummary(bookStateId: String, title: String): LibraryBookSummary =
            LibraryBookSummary(overallProgressFraction = 0.75f, notesCount = 4, bookmarksCount = 2)
        override fun restoreDownload(item: DownloadTaskEntry): DownloadTaskEntry = item.copy(paused = true)
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = passwords
    }

    private class FakeDiagnosticsPort : ChromeDiagnosticsPort {
        var cacheRefreshes = 0
        var diagnosticsRuns = 0
        val logs = mutableListOf<Triple<String, String, String>>()
        override fun log(category: String, level: String, message: String, metadata: Map<String, String>) {
            logs += Triple(category, level, message)
        }
        override fun refreshCacheStats() { cacheRefreshes++ }
        override fun runDiagnosticsChecks() { diagnosticsRuns++ }
    }

    private fun createCoordinator(
        state: UiStateHolder,
        scope: TestScope,
        clock: () -> Long = { 10_000L },
        refreshPort: FakeRefreshPort = FakeRefreshPort(),
        diagnosticsPort: FakeDiagnosticsPort = FakeDiagnosticsPort(),
    ): Triple<BrowserChromeCoordinator, FakeRefreshPort, FakeDiagnosticsPort> {
        val persistence = FakePersistence()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val coordinator = BrowserChromeCoordinator(
            state = state,
            persistence = persistence,
            refreshPort = refreshPort,
            diagnosticsPort = diagnosticsPort,
            updateCustomization = { block ->
                state.update { it.copy(customization = it.customization.block()) }
            },
            scope = scope,
            ioDispatcher = dispatcher,
            elapsedRealtimeMs = clock,
        )
        return Triple(coordinator, refreshPort, diagnosticsPort)
    }

    @Test
    fun navigateScreenBuildsBackStackAndTriggersSideEffects() = runTest {
        val state = UiStateHolder(MBrowserUiState(chromeHidden = true, chromeManualHidden = true))
        val (chrome, _, diag) = createCoordinator(state, this)

        chrome.navigateScreen(MBrowserScreen.STORAGE)
        assertEquals(MBrowserScreen.STORAGE, state.value.activeScreen)
        assertEquals(listOf(MBrowserScreen.BROWSER), state.value.backStack)
        assertFalse(state.value.chromeHidden)
        assertFalse(state.value.chromeManualHidden)
        assertEquals(1, diag.cacheRefreshes)

        chrome.navigateScreen(MBrowserScreen.DEVELOPER_DIAGNOSTICS)
        assertEquals(1, diag.diagnosticsRuns)

        state.update { it.copy(diagnosticChecks = listOf(DiagnosticCheckItem("c", "Check", passed = true, detail = "ok"))) }
        chrome.navigateScreen(MBrowserScreen.MODELS)
        chrome.navigateScreen(MBrowserScreen.DEVELOPER_DIAGNOSTICS)
        assertEquals(1, diag.diagnosticsRuns)

        chrome.navigateScreen(MBrowserScreen.BROWSER)
        assertEquals(MBrowserScreen.BROWSER, state.value.activeScreen)
        assertTrue(state.value.backStack.isEmpty())
    }

    @Test
    fun navigateBackClosesAgentSheetBeforePoppingBackStack() = runTest {
        val state = UiStateHolder(
            MBrowserUiState(
                activeScreen = MBrowserScreen.MODELS,
                backStack = listOf(MBrowserScreen.BROWSER, MBrowserScreen.LIBRARY),
                showAgentSheet = true,
                showAgentHistory = true,
            ),
        )
        val (chrome, _, _) = createCoordinator(state, this)

        chrome.navigateBack()
        assertFalse(state.value.showAgentSheet)
        assertFalse(state.value.showAgentHistory)
        assertEquals(MBrowserScreen.MODELS, state.value.activeScreen)

        chrome.navigateBack()
        assertEquals(MBrowserScreen.LIBRARY, state.value.activeScreen)
        assertEquals(listOf(MBrowserScreen.BROWSER), state.value.backStack)

        chrome.navigateBack()
        chrome.navigateBack()
        assertEquals(MBrowserScreen.BROWSER, state.value.activeScreen)
        assertTrue(state.value.backStack.isEmpty())
    }

    @Test
    fun hideAndRestoreChromeRespectsPinnedAndNewTabHome() = runTest {
        var now = 10_000L
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.org", title = "Example")
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(tab),
                activeTabId = "t1",
                showNewTabHome = false,
                customization = CustomizationConfig(chromePinned = false, chromeRevealMode = ChromeRevealMode.DOUBLE_TAP_ONLY),
            ),
        )
        val (chrome, _, _) = createCoordinator(state, this, clock = { now })

        chrome.hideBrowserChrome()
        assertTrue(state.value.chromeHidden)
        assertTrue(state.value.chromeManualHidden)
        assertTrue(state.value.statusBanner.orEmpty().contains("double tap"))

        now += 5_000L
        chrome.onBrowserPageMultiTap(2)
        assertFalse(state.value.chromeHidden)
        assertFalse(state.value.chromeManualHidden)

        chrome.toggleBrowserChromePin()
        assertTrue(state.value.customization.chromePinned)
        chrome.hideBrowserChrome()
        assertFalse(state.value.chromeHidden)
    }

    @Test
    fun cycleRevealModeAndTabsCollectionsUpdateState() = runTest {
        val state = UiStateHolder(
            MBrowserUiState(customization = CustomizationConfig(chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP)),
        )
        val (chrome, _, _) = createCoordinator(state, this)

        chrome.cycleChromeRevealMode()
        assertEquals(ChromeRevealMode.DOUBLE_TAP_ONLY, state.value.customization.chromeRevealMode)

        chrome.selectTabsCollection(2)
        assertEquals(2, state.value.activeTabsCollection)

        chrome.selectPrivacyTab(3)
        assertEquals(3, state.value.activePrivacyTab)

        chrome.openAiRequestDetail("log-9")
        assertEquals("log-9", state.value.selectedAiLogId)
        assertEquals(MBrowserScreen.AI_REQUEST_DETAIL, state.value.activeScreen)
    }

    @Test
    fun refreshLibraryTabUpdatesBooksDownloadsAndPasswords() = runTest {
        val books = listOf(
            LibraryBookEntry(id = "b1", title = "Novel", filename = "novel.fb2", format = "fb2", localPath = "/tmp/novel.fb2", bookStateId = "bs-1"),
        )
        val dl = listOf(
            DownloadTaskEntry(id = "d1", filename = "a.bin", sourceUrl = "https://a.test/a.bin", localPath = "/tmp/a.bin", kind = "file"),
        )
        val persistence = object : ProfilePersistencePort {
            override var suppressPersistenceForPendingRestart: Boolean = false
            override fun persistActiveProfile(immediate: Boolean) = Unit
            override fun cancelPendingPersist() = Unit
            override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
            override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
                PersistedProfileState(libraryBooks = books, downloads = dl)
            override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
            override fun deleteProfileFiles(profileId: String) = Unit
            override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
            override fun cacheDirectoryPath(profileId: String): String = ""
        }
        val refreshPort = FakeRefreshPort()
        val diagPort = FakeDiagnosticsPort()
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = app.mbrowser.data.DefaultData.defaultProfiles.first().id,
                activeLibraryTab = LibrarySubTab.BOOKS,
                libraryBooks = books,
                downloads = dl,
            ),
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val chrome = BrowserChromeCoordinator(
            state = state,
            persistence = persistence,
            refreshPort = refreshPort,
            diagnosticsPort = diagPort,
            updateCustomization = {},
            scope = this,
            ioDispatcher = dispatcher,
            elapsedRealtimeMs = { 10_000L },
        )

        chrome.refreshLibraryTab()
        advanceUntilIdle()
        assertEquals(0.75f, state.value.libraryBooks.single().progressFraction, 0.001f)
        assertEquals(4, state.value.libraryBooks.single().notesCount)

        chrome.selectLibraryTab(LibrarySubTab.DOWNLOADS)
        chrome.refreshLibraryTab()
        advanceUntilIdle()
        assertTrue(state.value.downloads.single().paused)

        chrome.selectLibraryTab(LibrarySubTab.PASSWORDS)
        advanceUntilIdle()
        assertEquals(LibrarySubTab.PASSWORDS, state.value.activeLibraryTab)
        assertEquals("pw-1", state.value.passwords.single().id)
        assertEquals(null, state.value.refreshingLibraryTab)
        assertTrue(state.value.libraryRefreshVersion >= 3)
    }
}
