package app.mbrowser.viewmodel

import android.content.Context
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ReaderArticleContent
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.NewTabTitleUtil
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.UndoBannerState
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

internal interface NavigationEnginePort {
    fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean,
        tabHint: BrowserTabState,
        fingerprintHint: FingerprintConfig,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    )

    fun stopLoading(tabId: String)
    fun goBack(tabId: String)
    fun setTabSuspended(tabId: String, suspended: Boolean)
    fun suspendAndDiscardSession(tabId: String)
    fun closeTabSession(tabId: String, incognito: Boolean)
    fun setDesktopMode(tabId: String, desktop: Boolean)
    fun setPageFrozen(tabId: String, frozen: Boolean)
    fun updateTranslationWatch(tabId: String, watchText: Boolean, watchImages: Boolean, visibleOnlyImages: Boolean)
    fun trimMemory(clearImageCache: Boolean, aggressive: Boolean)
    suspend fun requestExtractReader(tabId: String): JSONObject?
    suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject?
    fun cachePutPageHtml(host: String, url: String, html: String)
    fun cacheGetPageHtmlFile(tabId: String, host: String, url: String): File?
    fun openCachedPage(tabId: String, file: File)
    fun deleteTabSessionState(profileId: String, tabId: String)
}

internal class AndroidNavigationEnginePort(
    private val appContext: Context,
    private val repo: MBrowserRepository,
    private val geckoEngine: MBrowserGeckoEngine,
) : NavigationEnginePort {
    override fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean,
        tabHint: BrowserTabState,
        fingerprintHint: FingerprintConfig,
        bypassCache: Boolean,
        forceRecycleSession: Boolean,
    ) = geckoEngine.loadUrl(
        tabId = tabId,
        url = url,
        replaceHistory = replaceHistory,
        tabHint = tabHint,
        fingerprintHint = fingerprintHint,
        bypassCache = bypassCache,
        forceRecycleSession = forceRecycleSession,
    )

    override fun stopLoading(tabId: String) = geckoEngine.stopLoading(tabId)
    override fun goBack(tabId: String) = geckoEngine.goBack(tabId)
    override fun setTabSuspended(tabId: String, suspended: Boolean) = geckoEngine.setTabSuspended(tabId, suspended)
    override fun suspendAndDiscardSession(tabId: String) = geckoEngine.suspendAndDiscardSession(tabId)
    override fun closeTabSession(tabId: String, incognito: Boolean) = geckoEngine.closeTabSession(tabId, incognito)
    override fun setDesktopMode(tabId: String, desktop: Boolean) = geckoEngine.setDesktopMode(tabId, desktop)

    override fun setPageFrozen(tabId: String, frozen: Boolean) {
        geckoEngine.sendTabCommand("setPageFrozen", tabId) { put("frozen", frozen) }
    }

    override fun updateTranslationWatch(
        tabId: String,
        watchText: Boolean,
        watchImages: Boolean,
        visibleOnlyImages: Boolean,
    ) {
        if (watchText) {
            geckoEngine.sendTabCommand("watchTextTranslation", tabId) { put("enabled", true) }
        }
        if (watchImages) {
            geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tabId) {
                put("enabled", true)
                put("visibleOnly", visibleOnlyImages)
            }
        }
    }

    override fun trimMemory(clearImageCache: Boolean, aggressive: Boolean) =
        geckoEngine.storage.trimMemory(clearImageCache = clearImageCache, aggressive = aggressive)

    override suspend fun requestExtractReader(tabId: String): JSONObject? =
        geckoEngine.requestTabCommand("extractReader", tabId = tabId, timeoutMs = EXTRACT_READER_TIMEOUT_MS)

    override suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject? =
        geckoEngine.requestTabCommand("captureCacheSnapshot", tabId, timeoutMs = SNAPSHOT_TIMEOUT_MS)

    override fun cachePutPageHtml(host: String, url: String, html: String) =
        RustBridge.cachePut(host, "page:$url", "page_html", html.encodeToByteArray())

    override fun cacheGetPageHtmlFile(tabId: String, host: String, url: String): File? {
        val bytes = RustBridge.cacheGet(host, "page:$url")
        if (bytes.isEmpty()) return null
        return runCatching {
            OfflinePageFiles.write(File(appContext.cacheDir, "cached-$tabId.html"), bytes.decodeToString())
        }.getOrNull()
    }

    override fun openCachedPage(tabId: String, file: File) = geckoEngine.offline.openCachedPage(tabId, file)

    override fun deleteTabSessionState(profileId: String, tabId: String) =
        repo.deleteTabSessionState(profileId, tabId)

    private companion object {
        const val EXTRACT_READER_TIMEOUT_MS = 2500L
        const val SNAPSHOT_TIMEOUT_MS = 3500L
    }
}

internal interface NavigationCoordinatorHooks {
    fun isReady(): Boolean
    fun queueStartupUrl(url: String, profileId: String?, incognito: Boolean?)
    fun switchProfile(profileId: String)
    fun syncEngineConfig()
    fun restoreChrome()
    fun navigateBack()
    fun abortTranslation()
    fun clearMissingOfflineEntry()
    fun takeOfflineOrigin(tabId: String): OfflineOrigin?
    fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>)
    fun dismissActiveWebPromptIf(predicate: (WebPromptRequest?) -> Boolean)
    fun cancelSiteImageJobs(tabId: String)
    fun cancelTabSessionSave(tabId: String)
    fun clearPrivateTranslationCache(tabId: String)
    fun clearDiscoveryCacheIfNeeded()
    fun removePopupParent(tabId: String)
    fun evictTabPreview(tabId: String) {}
    fun clearFirstPaint(tabId: String) {}
    fun onBeforeActiveTabChanged(outgoingTabId: String) {}
}

/**
 * Owns browser navigation commands, URL normalization, tab CRUD, pinning, sleeping,
 * freezing, reader mode, cached page snapshots, and tab group management.
 */
class NavigationTabsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val enginePort: NavigationEnginePort,
    private val pageLoadTracker: PageLoadTracker,
    private val hooks: NavigationCoordinatorHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    val groups = TabGroupsController(state, persistence, nowMs)
    internal val pageCache = TabPageCacheTracker(state, enginePort, hooks, scope, ioDispatcher)
    internal val readerTracker = TabReaderTracker()

    fun setAddressInput(value: String) = state.update { it.copy(addressInput = value) }

    fun openExternalUrl(url: String, profileId: String? = null, incognito: Boolean? = null) {
        if (!hooks.isReady()) {
            hooks.queueStartupUrl(url, profileId, incognito)
            return
        }
        val clean = url.trim()
        val lower = clean.lowercase(Locale.ROOT)
        val isBlockedScheme = lower.startsWith("javascript:") || lower.startsWith("file:") ||
            lower.startsWith("content:") || lower.startsWith("data:")
        if (clean.isEmpty() || isBlockedScheme) return
        if (!profileId.isNullOrBlank() && profileId != state.value.activeProfileId) {
            hooks.switchProfile(profileId)
        }
        val targetUrl = normalizeUrl(clean, state.value.activeSearchEngine)
        if (incognito == true && !state.value.activeTab.incognito) {
            createTab(incognito = true, url = targetUrl)
            enginePort.loadUrl(
                tabId = state.value.activeTabId,
                url = targetUrl,
                replaceHistory = false,
                tabHint = state.value.activeTab,
                fingerprintHint = state.value.fingerprintConfig,
            )
            return
        }
        if (incognito == false && state.value.activeTab.incognito) {
            createTab(incognito = false, url = targetUrl)
            enginePort.loadUrl(
                tabId = state.value.activeTabId,
                url = targetUrl,
                replaceHistory = false,
                tabHint = state.value.activeTab,
                fingerprintHint = state.value.fingerprintConfig,
            )
            return
        }
        navigateToUrl(targetUrl, replaceHistory = state.value.activeTab.isOffline)
    }

    fun navigateToInput(raw: String = state.value.addressInput, searchEngineOverride: SearchEngineEntry? = null) {
        val st = state.value
        val normalized = normalizeUrl(raw, searchEngineOverride ?: st.activeSearchEngine)
        navigateToUrl(normalized, replaceHistory = st.activeTab.isOffline)
    }

    fun reloadActivePage() {
        val tab = state.value.activeTab
        if (!tab.isOffline && tab.url.startsWith("http", true)) {
            val hadError = !tab.lastLoadError.isNullOrBlank() || tab.id in state.value.activePageLoads
            navigateToUrl(
                url = tab.url,
                replaceHistory = tab.lastLoadError == null,
                bypassCache = true,
                forceRecycleSession = hadError,
            )
        }
    }

    internal fun navigateToUrl(
        url: String,
        replaceHistory: Boolean = false,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    ) {
        val curState = state.value
        val activeId = curState.activeTab.id
        if (curState.activeTab.frozen) enginePort.setTabSuspended(activeId, false)
        val isHttp = url.startsWith("http://", true)
        val insecureWarn = if (isHttp) appStr(R.string.tracker_http_insecure, "HTTP (not secure)") else null
        val tab = buildNavigatedTab(curState.activeTab, url, hostOf(url).ifBlank { url }, nowMs(), insecureWarn)
        hooks.abortTranslation()
        hooks.takeOfflineOrigin(tab.id)
        readerTracker.invalidate(tab.id)
        pageCache.onNavigationStarted(tab.id)
        state.update { st ->
            st.copy(
                showNewTabHome = false,
                missingOfflineEntry = null,
                addressInput = url,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                pageProgress = INITIAL_NAV_PROGRESS,
                tabPageProgress = st.tabPageProgress + (tab.id to INITIAL_NAV_PROGRESS),
                readerArticlesByTab = st.readerArticlesByTab - tab.id,
                activeTextSelection = null,
                tabs = st.tabs.map { if (it.id == tab.id) tab else it },
            )
        }
        pageLoadTracker.beginOrUpdatePageLoad(
            activeId,
            url,
            appStr(R.string.nav_preparing, "Preparing navigation"),
            appStr(R.string.nav_starting, "Navigating → %1\$s", url),
        )
        enginePort.loadUrl(
            tabId = tab.id,
            url = url,
            replaceHistory = replaceHistory,
            tabHint = tab,
            fingerprintHint = state.value.fingerprintConfig,
            bypassCache = bypassCache,
            forceRecycleSession = forceRecycleSession,
        )
    }

    fun stopLoadingActivePage() {
        val tabId = state.value.activeTab.id
        enginePort.stopLoading(tabId)
        state.update { st ->
            st.copy(
                activePageLoads = st.activePageLoads - tabId,
                tabPageProgress = st.tabPageProgress - tabId,
                pageProgress = FULL_PROGRESS,
            )
        }
    }

    fun dismissActivePageLoadOverlay() = pageLoadTracker.finishPageLoad(state.value.activeTabId)

    fun dismissInsecureWarningForHost(host: String) {
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return
        state.update { it.copy(dismissedInsecureHosts = it.dismissedInsecureHosts + clean) }
    }

    fun browserBack() {
        val st = state.value
        val tab = st.activeTab
        when {
            st.missingOfflineEntry != null -> {
                hooks.clearMissingOfflineEntry()
                hooks.navigateBack()
            }
            tab.readerMode -> toggleReaderMode()
            tab.isOffline -> leaveOfflinePage(tab)
            st.chromeHidden -> hooks.restoreChrome()
            !st.showNewTabHome && tab.canGoBack -> {
                state.update { now ->
                    now.copy(tabs = now.tabs.map {
                        if (it.id == tab.id) it.copy(lastLoadError = null, lastErrorIsProxy = false) else it
                    })
                }
                readerTracker.invalidate(tab.id)
                enginePort.goBack(tab.id)
            }
            !st.showNewTabHome -> openNewTabHome()
        }
    }

    private fun leaveOfflinePage(tab: BrowserTabState) {
        val origin = hooks.takeOfflineOrigin(tab.id)
        closeTab(tab.id, offerUndo = false)
        val next = state.value
        val previous = next.tabs.firstOrNull { it.id == origin?.tabId } ?: next.activeTab
        hooks.prepareRestoredOffline(previous, next.readingList)
        val defaultLibraryTab = if (tab.offlineEntryId != null) LibrarySubTab.READING_LIST else LibrarySubTab.DOWNLOADS
        state.update {
            val nextShowHome = origin?.wasHome ?: NewTabTitleUtil.isNewTabHome(previous, it.customization.homepageUrl)
            it.copy(
                activeTabId = previous.id,
                showNewTabHome = nextShowHome,
                addressInput = if (nextShowHome) "" else previous.url,
                pageProgress = resolveTabPageProgress(previous.id, it.activePageLoads, it.tabPageProgress),
                chromeHidden = false,
                chromeManualHidden = false,
                activeScreen = origin?.screen ?: MBrowserScreen.LIBRARY,
                backStack = origin?.stack ?: listOf(MBrowserScreen.BROWSER),
                activeLibraryTab = origin?.libraryTab ?: defaultLibraryTab,
            )
        }
        persistence.persistActiveProfile()
    }

    fun openNewTabHome() {
        state.update {
            it.copy(
                showNewTabHome = true,
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                addressInput = "",
            )
        }
    }

    fun goHome() {
        val cust = state.value.customization
        if (cust.openHomepageUrlOnHomeButton && cust.homepageUrl.isNotBlank()) navigateToInput(cust.homepageUrl) else openNewTabHome()
    }

    internal fun normalizeUrl(raw: String, engine: SearchEngineEntry): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return state.value.customization.homepageUrl
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        val host = trimmed.substringBefore('/').substringBefore(':')
        val looksLikeHost = host.contains('.') || host.equals("localhost", true) || trimmed.startsWith("[")
        if (trimmed.none(Char::isWhitespace) && looksLikeHost) {
            return "https://$trimmed"
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        return engine.buildSearchUrl(trimmed, encoded)
    }

    fun createTab(incognito: Boolean = false, url: String = state.value.customization.homepageUrl, groupId: String? = null) {
        val outgoingId = state.value.activeTabId
        if (outgoingId.isNotBlank()) hooks.onBeforeActiveTabChanged(outgoingId)
        val ts = nowMs()
        val isHome = url == state.value.customization.homepageUrl
        val next = BrowserTabState(
            id = (if (incognito) "incog-" else "tab-") + UUID.randomUUID().toString().take(TAB_UUID_PREFIX_LEN),
            profileId = state.value.activeProfileId,
            url = url,
            title = if (incognito) {
                appStr(R.string.common_incognito, "Incognito")
            } else {
                appStr(R.string.nav_new_tab, "New tab")
            },
            incognito = incognito,
            incognitoProxyEnabled = true,
            groupId = groupId,
            lastActiveAtMs = ts,
            isNewTabHome = isHome,
        )
        val display = resolveTabDisplayState(next, state.value.customization.homepageUrl)
        state.update { st ->
            val updatedExisting = st.tabs.map { if (it.id == outgoingId) it.copy(lastActiveAtMs = ts) else it }
            st.copy(
                tabs = listOf(next) + updatedExisting,
                activeTabId = next.id,
                agentPendingAttachments = if (st.activeTab.incognito != next.incognito) emptyList() else st.agentPendingAttachments,
                pendingQuote = if (st.activeTab.incognito != next.incognito) null else st.pendingQuote,
                pendingAttachment = if (st.activeTab.incognito != next.incognito) null else st.pendingAttachment,
                addressInput = display.addressInput,
                showNewTabHome = display.showNewTabHome,
                pageProgress = resolveTabPageProgress(next.id, st.activePageLoads, st.tabPageProgress),
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                activeTabsCollection = if (incognito) 1 else 0,
            )
        }
        hooks.syncEngineConfig()
        if (!isHome && url.startsWith("http", true)) {
            pageLoadTracker.beginOrUpdatePageLoad(
                next.id,
                url,
                appStr(R.string.nav_opening_new_tab, "Opening new tab"),
                appStr(R.string.nav_new_tab_url, "New tab → %1\$s", url),
            )
        }
        persistence.persistActiveProfile()
    }

    fun selectTab(tabId: String) {
        val target = state.value.tabs.firstOrNull { it.id == tabId } ?: return
        val outgoingId = state.value.activeTabId
        val changed = outgoingId != tabId
        if (changed) {
            hooks.onBeforeActiveTabChanged(outgoingId)
            hooks.abortTranslation()
            hooks.dismissActiveWebPromptIf { it?.tabId != tabId }
        }
        val ts = nowMs()
        val woken = target.copy(sleeping = false, lastActiveAtMs = ts)
        if (target.sleeping) enginePort.setTabSuspended(tabId, false)
        hooks.prepareRestoredOffline(woken, state.value.readingList)
        val display = resolveTabDisplayState(woken, state.value.customization.homepageUrl)
        state.update { st ->
            st.copy(
                tabs = st.tabs.map { tab ->
                    when (tab.id) {
                        tabId -> woken
                        outgoingId -> if (changed) tab.copy(lastActiveAtMs = ts) else tab
                        else -> tab
                    }
                },
                activeTabId = tabId,
                agentPendingAttachments = if (st.activeTab.incognito != target.incognito) emptyList() else st.agentPendingAttachments,
                pendingQuote = if (st.activeTab.incognito != target.incognito) null else st.pendingQuote,
                pendingAttachment = if (st.activeTab.incognito != target.incognito) null else st.pendingAttachment,
                addressInput = display.addressInput,
                showNewTabHome = display.showNewTabHome,
                pageProgress = resolveTabPageProgress(tabId, st.activePageLoads, st.tabPageProgress),
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
        if (changed && !woken.translationShowingOriginal && woken.translationMode != TranslationMode.OFF) {
            val settings = state.value.translationSettings
            enginePort.updateTranslationWatch(
                tabId = tabId,
                watchText = settings.effectivePipelineMode() != TranslationPipelineMode.CUSTOM ||
                    settings.engine(false) != TranslationEngineKind.LEGACY,
                watchImages = woken.translationMode != TranslationMode.MODE_A_TEXT_CHUNKS,
                visibleOnlyImages = settings.engine(true) != TranslationEngineKind.LEGACY,
            )
        }
        persistence.persistActiveProfile()
    }

    fun closeTab(tabId: String, offerUndo: Boolean = true) {
        hooks.dismissActiveWebPromptIf { it?.tabId == tabId }
        if (state.value.activeTabId == tabId) hooks.abortTranslation()
        val st = state.value
        val target = st.tabs.firstOrNull { it.id == tabId } ?: return
        if (target.pinned && offerUndo) return
        cleanupClosedTabResources(st.activeProfileId, target)
        val closingActive = st.activeTabId == tabId
        if (closingActive) hooks.onBeforeActiveTabChanged(tabId)
        val remaining = st.tabs.filterNot { it.id == tabId }.ifEmpty {
            listOf(
                BrowserTabState(
                    id = "tab-new-${nowMs()}",
                    profileId = st.activeProfileId,
                    url = st.customization.homepageUrl,
                    isNewTabHome = true,
                ),
            )
        }
        state.update {
            applyCloseTabState(
                current = it,
                target = target,
                remaining = remaining,
                offerUndo = offerUndo,
                undoBanner = resolveCloseUndoBanner(it.undoBanner, offerUndo, target.incognito, target.id),
            )
        }
        if (target.incognito) hooks.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    private fun cleanupClosedTabResources(profileId: String, target: BrowserTabState) {
        if (target.incognito) hooks.clearPrivateTranslationCache(target.id)
        hooks.evictTabPreview(target.id)
        hooks.clearFirstPaint(target.id)
        hooks.removePopupParent(target.id)
        hooks.takeOfflineOrigin(target.id)
        readerTracker.clearTab(target.id)
        pageCache.clearTab(target.id)
        hooks.cancelSiteImageJobs(target.id)
        hooks.cancelTabSessionSave(target.id)
        enginePort.closeTabSession(target.id, target.incognito)
        if (!target.incognito) {
            scope.launch(ioDispatcher) { enginePort.deleteTabSessionState(profileId, target.id) }
        }
    }

    private fun resolveCloseUndoBanner(
        current: UndoBannerState?,
        offerUndo: Boolean,
        incognito: Boolean,
        tabId: String,
    ): UndoBannerState? = when {
        !offerUndo -> current
        incognito -> UndoBannerState(appStr(R.string.nav_private_tab_closed, "Private tab closed"))
        else -> UndoBannerState(
            appStr(R.string.nav_tab_closed, "Tab closed"),
            appStr(R.string.common_undo, "Undo"),
            "undo-tab",
            targetId = tabId,
        )
    }

    fun closeUnpinnedTabs() {
        val st = state.value
        val toClose = st.tabs.filterNot { it.pinned || it.incognito }
        val closeIds = toClose.map { it.id }.toSet()
        val kept = st.tabs.filter { it.pinned || it.incognito }.ifEmpty {
            listOf(
                BrowserTabState(
                    id = "tab-home-${nowMs()}",
                    profileId = st.activeProfileId,
                    url = st.customization.homepageUrl,
                    isNewTabHome = true,
                ),
            )
        }
        val nextActive = kept.firstOrNull { it.id == st.activeTabId } ?: kept.first()
        val activeChanged = nextActive.id != st.activeTabId
        if (activeChanged) {
            hooks.onBeforeActiveTabChanged(st.activeTabId)
            hooks.abortTranslation()
            hooks.dismissActiveWebPromptIf { it?.tabId in closeIds }
        }
        toClose.forEach { cleanupClosedTabResources(st.activeProfileId, it) }
        val nextDisplay = if (activeChanged) resolveTabDisplayState(nextActive, st.customization.homepageUrl) else null
        state.update {
            val nextLoads = it.activePageLoads - closeIds
            val nextTabProgress = it.tabPageProgress - closeIds
            val nextUndo = if (it.undoBanner?.undoType == "undo-tab") null else it.undoBanner
            it.copy(
                tabs = kept,
                closedTabs = (toClose.map { c -> ClosedTabRecord(c) } + it.closedTabs).take(MAX_CLOSED_TABS),
                activeTabId = nextActive.id,
                addressInput = nextDisplay?.addressInput ?: it.addressInput,
                showNewTabHome = nextDisplay?.showNewTabHome ?: it.showNewTabHome,
                pageProgress = if (activeChanged) resolveTabPageProgress(nextActive.id, nextLoads, nextTabProgress) else it.pageProgress,
                activePageLoads = nextLoads,
                tabPageProgress = nextTabProgress,
                readerArticlesByTab = it.readerArticlesByTab - closeIds,
                sessionVersions = it.sessionVersions - closeIds,
                undoBanner = nextUndo,
                statusBanner = appStr(R.string.nav_unpinned_closed, "Unpinned regular tabs closed"),
            )
        }
        persistence.persistActiveProfile()
    }

    @JvmOverloads
    fun restoreLastClosedTab(targetId: String? = null) {
        val st = state.value
        val first = if (!targetId.isNullOrBlank()) {
            st.closedTabs.firstOrNull { it.tab.id == targetId }
        } else {
            st.closedTabs.firstOrNull()
        } ?: return
        if (st.activeTabId.isNotBlank() && st.activeTabId != first.tab.id) {
            hooks.onBeforeActiveTabChanged(st.activeTabId)
        }
        hooks.prepareRestoredOffline(first.tab, st.readingList)
        state.update { applyRestoredClosedTabState(it, first, nowMs(), clearUndoAlways = true) }
        persistence.persistActiveProfile()
    }

    fun togglePinTab(tabId: String) {
        state.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(pinned = !it.pinned) else it }) }
        persistence.persistActiveProfile()
    }

    fun toggleSleepTab(tabId: String) {
        val target = state.value.tabs.firstOrNull { it.id == tabId } ?: return
        val nextSleep = !target.sleeping
        if (nextSleep) enginePort.suspendAndDiscardSession(tabId) else enginePort.setTabSuspended(tabId, false)
        state.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(sleeping = nextSleep) else it }) }
        persistence.persistActiveProfile()
    }

    fun toggleFreezeActiveTab() {
        val tab = state.value.activeTab
        val nextFrozen = !tab.frozen
        enginePort.setPageFrozen(tab.id, nextFrozen)
        state.update { st ->
            st.copy(
                tabs = st.tabs.map { if (it.id == tab.id) it.copy(frozen = nextFrozen) else it },
                statusBanner = if (nextFrozen) {
                    appStr(R.string.nav_tab_frozen, "Page frozen · scripts & timers paused")
                } else {
                    appStr(R.string.nav_tab_unfrozen, "Page resumed")
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun toggleDesktopMode() {
        val tab = state.value.activeTab
        val nextDesktop = !tab.desktopMode
        enginePort.setDesktopMode(tab.id, nextDesktop)
        state.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(desktopMode = nextDesktop) else it }) }
        persistence.persistActiveProfile()
    }

    fun openCachedActivePage() {
        val tab = state.value.activeTab
        scope.launch {
            val file = withContext(ioDispatcher) { enginePort.cacheGetPageHtmlFile(tab.id, hostOf(tab.url), tab.url) }
            if (state.value.activeTab != tab) return@launch
            if (file == null) {
                state.update { it.copy(statusBanner = appStr(R.string.nav_no_cached_copy, "No cached copy available for this page")) }
            } else {
                pageCache.markCachedPageTab(tab.id)
                state.update { st ->
                    st.copy(
                        tabs = st.tabs.map { if (it.id == tab.id) it.copy(lastLoadError = null, lastErrorIsProxy = false) else it },
                        statusBanner = appStr(R.string.nav_opened_from_cache, "Page opened from cache"),
                    )
                }
                enginePort.openCachedPage(tab.id, file)
            }
        }
    }

    fun toggleReaderMode() {
        val snapshot = state.value
        val tab = snapshot.activeTab
        if (tab.readerMode) {
            readerTracker.invalidate(tab.id)
            state.update { st ->
                st.copy(
                    readerArticlesByTab = st.readerArticlesByTab - tab.id,
                    tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = false) else it },
                )
            }
            persistence.persistActiveProfile()
            return
        }
        val profileId = snapshot.activeProfileId
        val gen = readerTracker.beginRequest(tab.id)
        val job = scope.launch(ioDispatcher) {
            val (title, blocks) = resolveReaderContent(tab)
            var applied = false
            state.update { st ->
                if (st.activeProfileId != profileId || !readerTracker.isCurrent(tab.id, gen)) return@update st
                val cur = st.tabs.firstOrNull { it.id == tab.id } ?: return@update st
                val samePage = cur.url == tab.url && cur.offlineEntryId == tab.offlineEntryId && !cur.sleeping
                if (!samePage) return@update st
                applied = true
                val article = ReaderArticleContent(title = title, url = tab.url, blocks = blocks)
                st.copy(
                    readerArticlesByTab = st.readerArticlesByTab + (tab.id to article),
                    chromeHidden = false,
                    chromeManualHidden = false,
                    tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = true) else it },
                )
            }
            if (applied) persistence.persistActiveProfile()
        }
        readerTracker.trackJob(tab.id, job)
    }

    fun toggleIncognitoProxy(tabId: String) {
        state.update { st ->
            st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(incognitoProxyEnabled = !it.incognitoProxyEnabled) else it })
        }
        hooks.syncEngineConfig()
    }

    private suspend fun resolveReaderContent(tab: BrowserTabState): Pair<String, List<String>> {
        val extracted = if (tab.offlineEntryId == null) enginePort.requestExtractReader(tab.id) else null
        val arr = extracted?.optJSONArray("blocks")
        var blocks = if (arr != null) {
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
        } else {
            emptyList()
        }
        var title = extracted?.optString("title").orEmpty().ifBlank { tab.title }
        if (blocks.isEmpty()) {
            val offlinePath = tab.offlineEntryId?.let { id -> state.value.readingList.firstOrNull { it.id == id }?.offlineHtmlPath }
            val offlineHtml = offlinePath?.let(::File)?.takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
            if (!offlineHtml.isNullOrBlank()) {
                val (parsedTitle, parsedBlocks) = ReaderArticleExtractor.extractArticleBlocksFromHtml(offlineHtml)
                if (parsedTitle.isNotBlank()) title = parsedTitle
                blocks = parsedBlocks
            }
        }
        if (blocks.isEmpty() && tab.url.startsWith("http")) {
            val host = hostOf(tab.url)
            val htmlText = proxyPort.fetchBytesWithProxy(tab.url, tab.incognito)?.first?.let { String(it, Charsets.UTF_8) }
                ?: if (host.isNotBlank()) enginePort.cacheGetPageHtmlFile(tab.id, host, tab.url)?.readText() else null
            if (!htmlText.isNullOrBlank()) {
                val (parsedTitle, parsedBlocks) = ReaderArticleExtractor.extractArticleBlocksFromHtml(htmlText)
                if (parsedTitle.isNotBlank()) title = parsedTitle
                blocks = parsedBlocks
            }
        }
        return title to blocks
    }

    private fun hostOf(url: String): String = runCatching { URI(url).host.orEmpty() }.getOrDefault("")

    private companion object {
        const val INITIAL_NAV_PROGRESS = 5
        const val FULL_PROGRESS = 100
        const val TAB_UUID_PREFIX_LEN = 8
    }
}
