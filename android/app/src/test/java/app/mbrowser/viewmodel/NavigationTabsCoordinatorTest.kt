package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.WebPromptRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationTabsCoordinatorTest {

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

    private class FakeEnginePort : NavigationEnginePort {
        val loadedUrls = mutableListOf<Pair<String, String>>()
        val closedSessions = mutableListOf<Pair<String, Boolean>>()
        val deletedSessionFiles = mutableListOf<String>()
        var desktopToggled: Pair<String, Boolean>? = null
        var frozenToggled: Pair<String, Boolean>? = null

        override fun loadUrl(
            tabId: String,
            url: String,
            replaceHistory: Boolean,
            tabHint: BrowserTabState,
            fingerprintHint: FingerprintConfig,
            bypassCache: Boolean,
            forceRecycleSession: Boolean,
        ) { loadedUrls += tabId to url }
        override fun stopLoading(tabId: String) = Unit
        override fun goBack(tabId: String) = Unit
        override fun setTabSuspended(tabId: String, suspended: Boolean) = Unit
        override fun suspendAndDiscardSession(tabId: String) = Unit
        override fun closeTabSession(tabId: String, incognito: Boolean) { closedSessions += tabId to incognito }
        override fun setDesktopMode(tabId: String, desktop: Boolean) { desktopToggled = tabId to desktop }
        override fun setPageFrozen(tabId: String, frozen: Boolean) { frozenToggled = tabId to frozen }
        override fun updateTranslationWatch(tabId: String, watchText: Boolean, watchImages: Boolean, visibleOnlyImages: Boolean) = Unit
        override fun trimMemory(clearImageCache: Boolean, aggressive: Boolean) = Unit
        override suspend fun requestExtractReader(tabId: String): JSONObject? = null
        override suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject? = null
        override fun cachePutPageHtml(host: String, url: String, html: String) = Unit
        override fun cacheGetPageHtmlFile(tabId: String, host: String, url: String): File? = null
        override fun openCachedPage(tabId: String, file: File) = Unit
        override fun deleteTabSessionState(profileId: String, tabId: String) { deletedSessionFiles += tabId }
    }

    private class FakeHooks : NavigationCoordinatorHooks {
        var ready = true
        var queuedStartup: Triple<String, String?, Boolean?>? = null
        val closedPrivateCaches = mutableListOf<String>()
        val removedPopupParents = mutableListOf<String>()

        override fun isReady(): Boolean = ready
        override fun queueStartupUrl(url: String, profileId: String?, incognito: Boolean?) {
            queuedStartup = Triple(url, profileId, incognito)
        }
        override fun switchProfile(profileId: String) = Unit
        override fun syncEngineConfig() = Unit
        override fun restoreChrome() = Unit
        override fun navigateBack() = Unit
        override fun abortTranslation() = Unit
        override fun clearMissingOfflineEntry() = Unit
        override fun takeOfflineOrigin(tabId: String): OfflineOrigin? = null
        override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) = Unit
        override fun dismissActiveWebPromptIf(predicate: (WebPromptRequest?) -> Boolean) = Unit
        override fun cancelSiteImageJobs(tabId: String) = Unit
        override fun cancelTabSessionSave(tabId: String) = Unit
        override fun clearPrivateTranslationCache(tabId: String) { closedPrivateCaches += tabId }
        override fun clearDiscoveryCacheIfNeeded() = Unit
        override fun removePopupParent(tabId: String) { removedPopupParents += tabId }
    }

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        engine: FakeEnginePort = FakeEnginePort(),
        hooks: FakeHooks = FakeHooks(),
    ): Triple<NavigationTabsCoordinator, FakeEnginePort, FakeHooks> {
        val proxyPort = FakeProxyPort()
        val tracker = PageLoadTracker(state, proxyPort, scope, clockMs = { 5_000L })
        val coord = NavigationTabsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxyPort,
            enginePort = engine,
            pageLoadTracker = tracker,
            hooks = hooks,
            scope = scope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            nowMs = { 5_000L },
        )
        return Triple(coord, engine, hooks)
    }

    @Test
    fun normalizeUrlResolvesDomainsSchemesAndSearchQueries() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, _, _) = build(state, this)
        val engine = SearchEngineEntry(id = "ddg", name = "DDG", urlTemplate = "https://duckduckgo.com/?q={query}")

        assertEquals("https://example.org/path", coord.normalizeUrl("example.org/path", engine))
        assertEquals("https://already.secured/x", coord.normalizeUrl("https://already.secured/x", engine))
        assertEquals("http://localhost:8080/api", coord.normalizeUrl("http://localhost:8080/api", engine))
        assertEquals("https://localhost:8080/api", coord.normalizeUrl("localhost:8080/api", engine))
        assertEquals("https://duckduckgo.com/?q=kotlin%20multiplatform", coord.normalizeUrl("kotlin multiplatform", engine))
        assertEquals("https://duckduckgo.com/?q=justaword", coord.normalizeUrl("justaword", engine))
    }

    @Test
    fun tabLifecycleCreateSelectCloseRestorePinSleepAndGroupsWork() = runTest {
        val initialTab = BrowserTabState(id = "tab-1", profileId = "default", url = "https://a.test", title = "A")
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(initialTab),
                activeTabId = "tab-1",
                customization = CustomizationConfig(homepageUrl = "https://home.test"),
            ),
        )
        val (coord, engine, hooks) = build(state, this)

        coord.createTab(incognito = true, url = "https://priv.test")
        assertEquals(2, state.value.tabs.size)
        val privTab = state.value.tabs.first { it.incognito }
        assertEquals(privTab.id, state.value.activeTabId)
        assertEquals("https://priv.test", privTab.url)

        coord.toggleIncognitoProxy(privTab.id)
        assertFalse(state.value.tabs.first { it.id == privTab.id }.incognitoProxyEnabled)

        coord.toggleDesktopMode()
        assertEquals(privTab.id to true, engine.desktopToggled)

        coord.toggleFreezeActiveTab()
        assertEquals(privTab.id to true, engine.frozenToggled)

        coord.closeTab(privTab.id, offerUndo = true)
        assertEquals(1, state.value.tabs.size)
        assertTrue(state.value.closedTabs.isEmpty())
        assertTrue(hooks.closedPrivateCaches.contains(privTab.id))

        coord.createTab(incognito = false, url = "https://pub.test")
        val pubTab = state.value.tabs.last()
        coord.closeTab(pubTab.id, offerUndo = true)
        assertEquals(1, state.value.closedTabs.size)
        coord.restoreLastClosedTab()
        assertEquals(2, state.value.tabs.size)
        assertTrue(state.value.closedTabs.isEmpty())

        coord.groups.createTabGroup("Research", "green")
        val grpId = state.value.tabGroups.single().id
        coord.groups.assignTabToGroup("tab-1", grpId)
        assertEquals(grpId, state.value.tabs.first { it.id == "tab-1" }.groupId)
        coord.togglePinTab("tab-1")
        assertTrue(state.value.tabs.first { it.id == "tab-1" }.pinned)
        coord.closeUnpinnedTabs()
        assertEquals(listOf("tab-1"), state.value.tabs.map { it.id })
    }

    @Test
    fun externalUrlQueuesWhenNotReadyAndOpensWhenReady() = runTest {
        val t1 = BrowserTabState(id = "tab-1", profileId = "default", url = "https://a.test", title = "A")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(t1), activeTabId = "tab-1"))
        val hooks = FakeHooks().apply { ready = false }
        val (coord, engine, _) = build(state, this, hooks = hooks)

        coord.openExternalUrl("https://incoming.test/doc", profileId = "default", incognito = false)
        assertEquals(Triple("https://incoming.test/doc", "default", false), hooks.queuedStartup)
        assertTrue(engine.loadedUrls.isEmpty())

        hooks.ready = true
        coord.openExternalUrl("https://incoming.test/doc", incognito = false)
        assertTrue(engine.loadedUrls.any { it.second == "https://incoming.test/doc" })

        coord.openExternalUrl("https://priv-incoming.test/doc", incognito = true)
        assertEquals(2, state.value.tabs.size)
        assertTrue(engine.loadedUrls.any { it.second == "https://priv-incoming.test/doc" })
    }
}
