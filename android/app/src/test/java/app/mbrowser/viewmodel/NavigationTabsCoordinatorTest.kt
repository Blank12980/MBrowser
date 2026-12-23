package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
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
        val watchUpdates = mutableListOf<Pair<String, Boolean>>()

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
        override fun updateTranslationWatch(tabId: String, watchText: Boolean, watchImages: Boolean, visibleOnlyImages: Boolean) {
            watchUpdates += tabId to watchText
        }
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
        nowMs: () -> Long = { 5_000L },
    ): Triple<NavigationTabsCoordinator, FakeEnginePort, FakeHooks> {
        val proxyPort = FakeProxyPort()
        val tracker = PageLoadTracker(state, proxyPort, scope, clockMs = nowMs)
        val coord = NavigationTabsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = proxyPort,
            enginePort = engine,
            pageLoadTracker = tracker,
            hooks = hooks,
            scope = scope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            nowMs = nowMs,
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

    @Test
    fun selectTabReArmsTextWatchInHybridAndOfflineButNotCustomLegacy() = runTest {
        val tabA = BrowserTabState(
            id = "tab-a",
            profileId = "default",
            url = "https://a.test",
            title = "A",
            translationMode = TranslationMode.MODE_A_TEXT_CHUNKS,
        )
        val tabB = BrowserTabState(id = "tab-b", profileId = "default", url = "https://b.test", title = "B")
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(tabA, tabB),
                activeTabId = "tab-b",
                translationSettings = TranslationSettings(pipelineMode = TranslationPipelineMode.HYBRID),
            ),
        )
        val (coord, engine, _) = build(state, this)

        coord.selectTab("tab-a")
        assertEquals("tab-a" to true, engine.watchUpdates.last())

        state.update { it.copy(activeTabId = "tab-b", translationSettings = TranslationSettings(pipelineMode = TranslationPipelineMode.OFFLINE)) }
        coord.selectTab("tab-a")
        assertEquals("tab-a" to true, engine.watchUpdates.last())

        state.update {
            it.copy(
                activeTabId = "tab-b",
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LEGACY,
                ),
            )
        }
        coord.selectTab("tab-a")
        assertEquals("tab-a" to false, engine.watchUpdates.last())
    }

    @Test
    fun bug035And036And058And059And074KeepHomeActivePinnedAndRecentOrderAccurate() = runTest {
        var clock = 1_000L
        val tabA = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test", title = "A", pinned = true, lastActiveAtMs = 1L)
        val tabB = BrowserTabState(id = "B", profileId = "p1", url = "https://b.test", title = "B", pinned = true, lastActiveAtMs = 2L)
        val tabC = BrowserTabState(id = "C", profileId = "p1", url = "https://c.test", title = "C", pinned = false, lastActiveAtMs = 3L)
        val tabD = BrowserTabState(id = "D", profileId = "p1", url = "https://d.test", title = "D", pinned = false, lastActiveAtMs = 4L)
        val state = UiStateHolder(MBrowserUiState(activeProfileId = "p1", tabs = listOf(tabA, tabB, tabC, tabD), activeTabId = "B"))
        val hooks = FakeHooks()
        val (coord, _, _) = build(state, this, hooks = hooks, nowMs = { clock })

        // BUG-058: outgoing active tab gets updated lastActiveAtMs on tab switch
        clock = 5_000L
        coord.selectTab("D")
        assertEquals(5_000L, state.value.tabs.first { it.id == "B" }.lastActiveAtMs)

        // BUG-059: recentOpenTabsForHome sorts descending by lastActiveAtMs without reordering state.tabs
        clock = 6_000L
        coord.selectTab("A")
        val recent = recentOpenTabsForHome(state.value.tabs, activeTabId = "A", limit = 2)
        assertEquals(listOf("D", "B"), recent.map { it.id })

        // BUG-036: closeUnpinnedTabs keeps surviving active tab B active
        coord.selectTab("B")
        coord.closeUnpinnedTabs()
        assertEquals("B", state.value.activeTabId)
        assertEquals(listOf("A", "B"), state.value.tabs.map { it.id })

        // BUG-074: private new tab retains showNewTabHome and blank addressInput across switch
        coord.createTab(incognito = true)
        val privId = state.value.activeTabId
        assertTrue(state.value.showNewTabHome)
        assertEquals("", state.value.addressInput)
        coord.selectTab("A")
        coord.selectTab(privId)
        assertTrue(state.value.showNewTabHome)
        assertEquals("", state.value.addressInput)

        // BUG-035: closing home tab over regular page A restores showNewTabHome=false & A's URL
        coord.closeTab(privId, offerUndo = false)
        assertEquals("A", state.value.activeTabId)
        assertFalse(state.value.showNewTabHome)
        assertEquals("https://a.test", state.value.addressInput)
    }

    @Test
    fun bug034And041IsolateReaderArticlesPerTabAndIgnoreDelayedResponses() = runTest {
        val gateA = kotlinx.coroutines.CompletableDeferred<JSONObject?>()
        val tabA = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test/post", title = "A")
        val tabB = BrowserTabState(id = "B", profileId = "p1", url = "https://b.test/post", title = "B")
        val state = UiStateHolder(MBrowserUiState(activeProfileId = "p1", tabs = listOf(tabA, tabB), activeTabId = "A"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = object : NavigationEnginePort by FakeEnginePort() {
            override suspend fun requestExtractReader(tabId: String): JSONObject? = when (tabId) {
                "A" -> gateA.await()
                else -> JSONObject()
                    .put("title", "Article B")
                    .put("blocks", org.json.JSONArray(listOf("Paragraph from B")))
            }
        }
        val hooks = FakeHooks()
        val coord = NavigationTabsCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = FakeProxyPort(),
            enginePort = engine,
            pageLoadTracker = PageLoadTracker(state, FakeProxyPort(), this),
            hooks = hooks,
            scope = this,
            ioDispatcher = dispatcher,
            nowMs = { 100L },
        )

        // BUG-041: navigate away while A's reader extraction is in flight -> late result ignored
        coord.toggleReaderMode()
        coord.navigateToUrl("https://a.test/new")
        gateA.complete(JSONObject().put("title", "Old A").put("blocks", org.json.JSONArray(listOf("Old paragraph"))))
        advanceUntilIdle()
        assertFalse(state.value.tabs.first { it.id == "A" }.readerMode)
        assertNull(state.value.readerArticlesByTab["A"])

        // BUG-034: separate articles for A and B stay isolated across tab switches
        coord.selectTab("B")
        coord.toggleReaderMode()
        advanceUntilIdle()
        assertEquals("Article B", state.value.readerArticle?.title)
        coord.selectTab("A")
        assertNull(state.value.readerArticle)
    }

    @Test
    fun bug055And056PageCacheDefersDuringOtherTabLoadAndClearsOnNavigation() = runTest {
        val tabA = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test/doc", title = "A")
        val tabB = BrowserTabState(id = "B", profileId = "p1", url = "https://b.test/loading", title = "B")
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "p1",
                tabs = listOf(tabA, tabB),
                activeTabId = "A",
                activePageLoads = mapOf(
                    "B" to PageLoadState(
                        tabId = "B",
                        targetUrl = "https://b.test/loading",
                        host = "b.test",
                        routeLabel = "Direct",
                        startedAtMs = 0L,
                        progress = 40,
                        stageLabel = "Loading",
                    ),
                ),
            ),
        )
        val cached = mutableListOf<String>()
        val engine = object : NavigationEnginePort by FakeEnginePort() {
            override suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject =
                JSONObject().put("url", tabA.url).put("htmlSnapshot", "<html>cached</html>")
            override fun cachePutPageHtml(host: String, url: String, html: String) {
                cached += url
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = TabPageCacheTracker(state, engine, FakeHooks(), this, dispatcher)

        tracker.schedulePageSnapshot(tabA)
        testScheduler.advanceTimeBy(6_000L)
        testScheduler.runCurrent()
        assertTrue(cached.isEmpty())

        // Finish tab B's load -> deferred snapshot for A now runs automatically
        state.update { it.copy(activePageLoads = emptyMap()) }
        testScheduler.runCurrent()
        assertEquals(listOf(tabA.url), cached)
        assertEquals(tabA.url, tracker.lastCachedUrl("A"))

        // BUG-056: navigation started or clearCachedUrls clears tracking so reload can re-snapshot
        tracker.clearCachedUrls("a.test")
        assertNull(tracker.lastCachedUrl("A"))
    }
}
