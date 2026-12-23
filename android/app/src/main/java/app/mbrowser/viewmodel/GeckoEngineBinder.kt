package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ContentPermissionPromptState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.PageLoadLogEntry
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.AdBlockActiveBundle
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal interface EngineBinderCallbacks {
    fun hasActiveTranslation(): Boolean
    fun abortTranslation()
    fun handleDiscoveredTranslationImages(tabId: String, docId: String, docUrl: String, reportId: String, images: List<JSONObject>): Job?
    fun handleDiscoveredTranslationText(
        tabId: String,
        docId: String,
        docUrl: String,
        reportId: String,
        blocks: List<JSONObject>,
    ): Job?
    fun acknowledgeTranslationDiscovery(tabId: String, docId: String, docUrl: String, reportId: String, job: Job?)
}

/**
 * Binds [MBrowserGeckoEngine] session, WebExtension, permission, and download callbacks
 * to the corresponding ViewModel coordinators and synchronizes Rust/Gecko configuration.
 */
internal class GeckoEngineBinder(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageLoadTracker: PageLoadTracker,
    private val chrome: BrowserChromeCoordinator,
    private val tabs: NavigationTabsCoordinator,
    private val maintenance: MemoryMaintenanceCoordinator,
    private val library: LibraryBookmarksCoordinator,
    private val downloads: ArchiveDownloadsCoordinator,
    private val siteImageCache: SiteImageCacheCoordinator,
    private val activeWebPrompt: MutableStateFlow<WebPromptRequest?>,
    private val loadPersistedSession: (String, String) -> String?,
    private val callbacks: EngineBinderCallbacks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val subscriptionStore: AdBlockSubscriptionStore? = null,
) {
    private val popupParentTabs = mutableMapOf<String, String>()
    private var appliedAdBlockFingerprint: String? = null
    private var preloadedSession: Pair<String, String?>? = null
    private var pendingContentPermCallback: ((Boolean) -> Unit)? = null

    fun setPreloadedSession(tabId: String, sessionState: String?) {
        preloadedSession = tabId to sessionState
    }

    fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)? {
        val cb = pendingContentPermCallback
        pendingContentPermCallback = null
        return cb
    }

    fun removePopupParent(tabId: String) {
        popupParentTabs.remove(tabId)
    }

    fun syncInitialEngineConfig(bundle: AdBlockActiveBundle) {
        // The startup loader already used this exact snapshot to initialize Rust on IO.
        appliedAdBlockFingerprint = bundle.fingerprint
        applyEngineConfig(state.value, bundle)
    }

    fun syncEngineConfig() {
        val st = state.value
        applyEngineConfig(st, subscriptionStore?.activeRulesAndFiles(st.adBlockConfig))
    }

    private fun applyEngineConfig(st: MBrowserUiState, bundle: AdBlockActiveBundle?) {
        geckoEngine.updateSitePermissions(st.sitePermissions)
        geckoEngine.pushExtensionConfig(
            adBlock = st.adBlockConfig,
            proxyProfiles = st.proxyProfiles,
            siteRules = st.siteProxyRules,
            globalProxyId = st.globalProxyId,
            incognitoDefaultProxyId = st.incognitoDefaultProxyId,
            proxyKillSwitch = st.proxyKillSwitch,
            tabs = st.tabs,
            fingerprint = st.fingerprintConfig,
            siteCachedImageHosts = st.siteCachedImageHosts,
            cachedImagesDefault = st.customization.cacheSiteImagesByDefault,
            subscriptionBundle = bundle,
            siteZoomLevels = st.siteZoomLevels,
        )
        syncBrowserTransport(st)
        val fp = bundle?.fingerprint ?: fallbackAdBlockFingerprint(st.adBlockConfig)
        if (fp != appliedAdBlockFingerprint) {
            appliedAdBlockFingerprint = fp
            if (bundle != null) {
                RustBridge.reloadAdblockFromFiles(
                    RustBridge.AdBlockFilesReloadRequest(
                        adguardRules = bundle.adguardRules,
                        ublockRules = bundle.ublockRules,
                        adguardFiles = bundle.adguardFiles,
                        ublockFiles = bundle.ublockFiles,
                        customRules = st.adBlockConfig.customRules,
                        adguardEnabled = st.adBlockConfig.adGuardEnabled,
                        ublockEnabled = st.adBlockConfig.uBlockEnabled,
                        cacheDir = bundle.cacheDirPath,
                        fingerprint = bundle.fingerprint,
                    ),
                )
            } else {
                RustBridge.reloadAdblockRules(
                    adguardRules = DefaultData.defaultAdGuardRules + st.adBlockConfig.customRules,
                    ublockRules = DefaultData.defaultUBlockRules,
                    adguardEnabled = st.adBlockConfig.adGuardEnabled,
                    ublockEnabled = st.adBlockConfig.uBlockEnabled,
                )
            }
        }
    }

    fun syncBrowserTransport(st: MBrowserUiState) {
        geckoEngine.configureTransport(
            st.concurrencySettings.browserHttp3Experiment,
            st.concurrencySettings.browserDohResolver,
            st.tabs.any { it.incognito },
        )
    }

    fun wireCallbacks() {
        wirePageLifecycleCallbacks()
        wireSessionAndHistoryCallbacks()
        wireContextAndExtensionCallbacks()
        wirePermissionAndPopupCallbacks()
    }

    private fun wirePageLifecycleCallbacks() {
        geckoEngine.onAdsBlocked = pageLoadTracker::recordAdsBlocked
        geckoEngine.onPageStarted = { tabId, url ->
            if (state.value.activeTabId == tabId && callbacks.hasActiveTranslation()) {
                callbacks.abortTranslation()
            }
            tabs.pageCache.resetPerNavigationCaches(tabId, clearUiStatuses = true)
            val currentUrl = state.value.tabs.firstOrNull { it.id == tabId }?.url
            if (currentUrl?.substringBefore('#') != url.substringBefore('#')) {
                tabs.readerTracker.invalidate(tabId)
            }
            maintenance.clearFirstPaint(tabId)
            pageLoadTracker.beginOrUpdatePageLoad(
                tabId,
                url,
                appStr(R.string.binder_connecting, "Connecting"),
                appStr(R.string.binder_requesting_resource, "Requesting resource: %1\$s", url),
            )
        }
        geckoEngine.onLoadRetryAttempt = pageLoadTracker::updateRetryAttempt
        geckoEngine.onFirstPaint = { tabId ->
            maintenance.markFirstPaint(tabId)
            pageLoadTracker.finishPageLoad(tabId)
        }
        geckoEngine.onPageLoaded = ::handlePageLoaded
        geckoEngine.onProgressChanged = pageLoadTracker::updateProgress
        geckoEngine.onSecurityChanged = pageLoadTracker::updateSecurity
        geckoEngine.onPageLoadCancelled = { tabId -> pageLoadTracker.finishPageLoad(tabId) }
        geckoEngine.onLoadError = { tabId, uri, message, isProxyError ->
            val tab = state.value.tabs.firstOrNull { it.id == tabId }
            if (tab != null) {
                logger.log(appStr(R.string.common_errors, "Errors"), "ERROR", message, mapOf("proxy" to isProxyError.toString()))
                pageLoadTracker.recordLoadError(tabId, uri ?: tab.url, message, isProxyError)
            }
        }
        geckoEngine.onOfflineLink = { tabId, url ->
            if (state.value.activeTabId == tabId) tabs.navigateToUrl(url, replaceHistory = true)
        }
        geckoEngine.onExternalDownload = { req ->
            val tab = state.value.tabs.firstOrNull { it.id == req.tabId }
            if (tab != null) {
                downloads.startDownload(
                    url = req.url,
                    filenameHint = req.filenameHint,
                    sourceTab = tab,
                    responseBody = req.body,
                    expectedBytes = req.contentLength,
                )
            } else {
                runCatching { req.body?.close() }
            }
        }
        geckoEngine.onArchiveProgress = ::updateArchiveProgressState
    }

    private fun updateArchiveProgressState(tabId: String, operationId: String, completed: Int, total: Int) {
        val fraction = if (total > 0) completed.toFloat().div(total).coerceIn(0f, 1f) else 1f
        state.update { st ->
            val progress = st.archiveProgress[operationId]
            if (progress == null || progress.tabId != tabId || progress.progress > ARCHIVE_STAGE_CAP) {
                st
            } else {
                st.copy(
                    archiveProgress = st.archiveProgress + (operationId to progress.copy(
                        phase = appStr(
                            R.string.binder_collecting_resources,
                            "Collecting resources · %1\$d of %2\$d",
                            completed,
                            total,
                        ),
                        progress = ARCHIVE_BASE_PROGRESS + ARCHIVE_SPAN_PROGRESS * fraction,
                    )),
                )
            }
        }
    }

    private fun handlePageLoaded(tabId: String) {
        maintenance.markFirstPaint(tabId)
        pageLoadTracker.flushAdBlockedBuffer()
        pageLoadTracker.finishPageLoad(tabId)
        val cur = state.value
        val tab = cur.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.offlineEntryId != null) {
            val entry = cur.readingList.firstOrNull { it.id == tab.offlineEntryId }
            if (entry != null && (entry.savedScrollPct > 0 || entry.savedScrollY > 0)) {
                geckoEngine.sendTabCommand("restoreScroll", tabId) {
                    put("scrollPct", entry.savedScrollPct)
                    put("scrollY", entry.savedScrollY)
                }
            }
        }
        val isStorableHttp = !tab.incognito && tab.lastLoadError == null && tab.url.startsWith("http", true)
        if (isStorableHttp && !tabs.pageCache.isCachedPageTab(tabId)) {
            val item = HistoryEntry(
                id = "hist-${UUID.randomUUID()}",
                title = tab.title.ifBlank { tab.url },
                url = tab.url,
                host = Uri.parse(tab.url).host.orEmpty(),
            )
            state.update { it.copy(history = (listOf(item) + it.history).take(MAX_HISTORY_ITEMS)) }
            persistence.persistActiveProfile()
            if (tabs.pageCache.lastCachedUrl(tabId) != tab.url) tabs.pageCache.schedulePageSnapshot(tab)
        }
    }

    private fun wireSessionAndHistoryCallbacks() {
        geckoEngine.onPageNavigated = ::handlePageNavigated
        geckoEngine.onPdfPageDetected = { tabId, isPdf ->
            state.update { st ->
                st.copy(tabs = st.tabs.map { t -> if (t.id == tabId && t.isPdfPage != isPdf) t.copy(isPdfPage = isPdf) else t })
            }
        }
        geckoEngine.onHistoryStateChanged = { tabId, back, fwd ->
            state.update { st ->
                st.copy(
                    tabs = st.tabs.map { t ->
                        if (t.id == tabId) t.copy(canGoBack = back ?: t.canGoBack, canGoForward = fwd ?: t.canGoForward) else t
                    },
                )
            }
        }
        geckoEngine.loadPersistedSessionState = { tabId ->
            val preloaded = preloadedSession
            if (preloaded?.first == tabId) {
                preloadedSession = null
                preloaded.second
            } else {
                loadPersistedSession(state.value.activeProfileId, tabId)
            }
        }
        geckoEngine.onSessionRecreated = { tabId ->
            state.update { st ->
                st.copy(sessionVersions = st.sessionVersions + (tabId to (st.sessionVersions[tabId] ?: 0) + 1))
            }
        }
        geckoEngine.onSessionStateSaved = { tabId, serialized ->
            if (!serialized.isNullOrBlank()) {
                val target = state.value.tabs.firstOrNull { it.id == tabId }
                if (target != null && !target.incognito) {
                    maintenance.queueSessionStateSave(tabId, state.value.activeProfileId, serialized)
                }
            }
        }
    }

    private fun handlePageNavigated(tabId: String, url: String, title: String?) {
        var urlChanged = false
        state.update { st ->
            val old = st.tabs.firstOrNull { it.id == tabId }
            val changed = old != null && url.isNotBlank() && url != old.url
            if (changed) urlChanged = true
            if (old == null) st else applyNavigatedTabUpdate(st, tabId, old, url, title, changed)
        }
        if (urlChanged) {
            tabs.readerTracker.invalidate(tabId)
            tabs.pageCache.resetPerNavigationCaches(tabId, clearUiStatuses = false)
        }
        persistence.persistActiveProfile()
    }

    private fun applyNavigatedTabUpdate(
        st: MBrowserUiState,
        tabId: String,
        old: BrowserTabState,
        url: String,
        title: String?,
        changed: Boolean,
    ): MBrowserUiState {
        val nextUrl = if (url.isNotBlank() && old.lastLoadError == null) url else old.url
        val nextTitle = title ?: if (changed) Uri.parse(nextUrl).host.orEmpty() else old.title
        if (nextUrl == old.url && nextTitle == old.title) return st
        val next = old.copy(
            url = nextUrl,
            title = nextTitle,
            readerMode = if (changed) false else old.readerMode,
            isNewTabHome = if (changed || !title.isNullOrBlank()) false else old.isNewTabHome,
            translationMode = if (changed) TranslationMode.OFF else old.translationMode,
            translationShowingOriginal = if (changed) false else old.translationShowingOriginal,
            lastActiveAtMs = System.currentTimeMillis(),
        )
        return applyNavigatedChromeAndAddress(st, tabId, old.url, old.incognito, next, title, changed)
    }

    private fun applyNavigatedChromeAndAddress(
        st: MBrowserUiState,
        tabId: String,
        previousUrl: String,
        incognito: Boolean,
        next: BrowserTabState,
        title: String?,
        changed: Boolean,
    ): MBrowserUiState {
        val active = st.activeTabId == tabId
        val keepChromeHidden = ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
            customization = st.customization,
            currentlyHidden = st.chromeHidden,
            manuallyHidden = st.chromeManualHidden,
            previousUrl = previousUrl,
            nextUrl = next.url,
        )
        val resetChrome = active && changed && !keepChromeHidden
        val updateAddress = active && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR && !st.showNewTabHome
        return st.copy(
            tabs = st.tabs.map { if (it.id == tabId) next else it },
            readerArticlesByTab = if (changed) st.readerArticlesByTab - tabId else st.readerArticlesByTab,
            history = updateNavigatedHistory(st.history, incognito, next.url, title),
            activePageLoads = updateNavigatedPageLoad(st.activePageLoads, tabId, next.url, title, changed),
            chromeHidden = if (resetChrome) false else st.chromeHidden,
            chromeManualHidden = if (resetChrome) false else st.chromeManualHidden,
            addressInput = if (updateAddress) next.url else st.addressInput,
        )
    }

    private fun updateNavigatedHistory(
        history: List<HistoryEntry>,
        incognito: Boolean,
        nextUrl: String,
        title: String?,
    ): List<HistoryEntry> {
        val first = history.firstOrNull()
        val canRetitle = !incognito && title != null && first?.url == nextUrl
        return if (canRetitle && first.title != title) {
            listOf(first.copy(title = title)) + history.drop(1)
        } else {
            history
        }
    }

    private fun updateNavigatedPageLoad(
        loads: Map<String, PageLoadState>,
        tabId: String,
        nextUrl: String,
        title: String?,
        changed: Boolean,
    ): Map<String, PageLoadState> {
        val curLoad = loads[tabId] ?: return loads
        return when {
            changed -> {
                val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                val host = runCatching { Uri.parse(nextUrl).host.orEmpty() }.getOrDefault("").ifBlank { nextUrl }
                val isHttp = nextUrl.startsWith("http://", true)
                loads + (tabId to curLoad.copy(
                    targetUrl = nextUrl,
                    host = host,
                    protocolLabel = if (isHttp) {
                        appStr(R.string.tracker_http_insecure, "HTTP (not secure)")
                    } else {
                        "HTTPS"
                    },
                    isInsecureWarning = isHttp || curLoad.isInsecureWarning,
                    redirectedCount = curLoad.redirectedCount + 1,
                    stageLabel = appStr(R.string.binder_fetching_document, "Fetching document"),
                    logs = (
                        curLoad.logs + PageLoadLogEntry(
                            elapsed,
                            "URL",
                            appStr(R.string.binder_url_updated, "URL updated → %1\$s", nextUrl),
                            isWarning = isHttp,
                        )
                        ).takeLast(MAX_PAGE_LOGS),
                ))
            }
            !title.isNullOrBlank() -> {
                val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                loads + (tabId to curLoad.copy(
                    logs = (
                        curLoad.logs + PageLoadLogEntry(
                            elapsed,
                            "DOM",
                            appStr(R.string.binder_dom_title, "Title: %1\$s", title),
                        )
                        ).takeLast(MAX_PAGE_LOGS),
                ))
            }
            else -> loads
        }
    }

    private fun wireContextAndExtensionCallbacks() {
        geckoEngine.onPageScrollDirection = { tabId, direction, _ ->
            when (direction) {
                "down" -> chrome.onBrowserVerticalScroll(tabId, scrollingDown = true)
                "up", "top" -> chrome.onBrowserVerticalScroll(tabId, scrollingDown = false)
                "tap" -> chrome.onBrowserPageSingleTap(tabId)
                "doubleTap" -> chrome.onBrowserPageMultiTap(DOUBLE_TAP_COUNT)
                "tripleTap" -> chrome.onBrowserPageMultiTap(TRIPLE_TAP_COUNT)
            }
        }
        geckoEngine.onTextSelectionChanged = { sel ->
            state.update { it.copy(activeTextSelection = sel) }
        }
        geckoEngine.onLongPressLink = { tabId, link ->
            if (tabId == state.value.activeTabId) {
                state.update { st -> if (tabId != st.activeTabId) st else st.copy(pointLinkContext = link) }
            }
        }
        geckoEngine.onLongPressImage = ::handleLongPressImage
        geckoEngine.onLongPressAudio = { audioUrl, title, documentId ->
            state.update {
                it.copy(audioTranscriptState = AudioTranscriptState(audioUrl, title, documentId = documentId, tabId = it.activeTabId))
            }
        }
        geckoEngine.onCredentialsSubmitted = { tabId, pageUrl, host, username, password ->
            library.handleCapturedCredentials(tabId, pageUrl, host, username, password)
        }
        geckoEngine.onOfflineScroll = { tabId, pct, scrollY ->
            val readingId = state.value.tabs.firstOrNull { it.id == tabId }?.offlineEntryId
            if (!readingId.isNullOrBlank()) library.updateReadingProgress(readingId, pct, scrollY = scrollY)
        }
        geckoEngine.onLookupCachedImages = siteImageCache::handleLookupCachedImages
        geckoEngine.onPageImagesObserved = siteImageCache::handlePageImagesObserved
        geckoEngine.onPageImagesDiscovered = { tabId, docId, docUrl, reportId, images ->
            val job = callbacks.handleDiscoveredTranslationImages(tabId, docId, docUrl, reportId, images)
            callbacks.acknowledgeTranslationDiscovery(tabId, docId, docUrl, reportId, job)
        }
        geckoEngine.onPageTextDiscovered = { tabId, docId, docUrl, reportId, blocks ->
            val job = callbacks.handleDiscoveredTranslationText(tabId, docId, docUrl, reportId, blocks)
            callbacks.acknowledgeTranslationDiscovery(tabId, docId, docUrl, reportId, job)
        }
    }

    private fun handleLongPressImage(tabId: String, image: app.mbrowser.data.PointImageContextState) {
        val stNow = state.value
        if (tabId != stNow.activeTabId) return
        val lang = stNow.activeTab.targetLanguage.ifBlank { "ru" }
        val translatedLang = if (image.hasCachedTranslation || image.showingTranslated) lang else null
        val docHost = runCatching { Uri.parse(image.documentUrl ?: stNow.activeTab.url).host.orEmpty().lowercase(Locale.ROOT) }
            .getOrDefault("")
        val cacheEnabled = !stNow.activeTab.incognito && docHost.isNotBlank() && siteImageCache.isSiteCachedImagesEnabled(docHost)
        val ctxId = UUID.randomUUID().toString()
        state.update { st ->
            if (tabId != st.activeTabId) st
            else st.copy(
                pointImageContext = image.copy(
                    contextId = ctxId,
                    targetLanguage = lang,
                    translatedLanguage = translatedLang,
                    useCachedImagesEnabled = cacheEnabled,
                ),
            )
        }
        if (!stNow.activeTab.incognito && docHost.isNotBlank() && image.imageUrl.startsWith("http", true)) {
            loadCachedPointImagePreview(docHost, image.imageUrl, ctxId)
        }
    }

    private fun loadCachedPointImagePreview(docHost: String, imageUrl: String, ctxId: String) {
        scope.launch(ioDispatcher) {
            val raw = RustBridge.cacheGet(docHost, SiteImageCacheCodec.cacheKey(imageUrl))
            val decoded = if (raw.isNotEmpty()) SiteImageCacheCodec.decode(raw) else null
            if (decoded != null) {
                val dataUrl = SiteImageCacheCodec.dataUrl(decoded.first, decoded.second)
                state.update { st ->
                    val cur = st.pointImageContext
                    if (cur?.contextId != ctxId) st
                    else st.copy(
                        pointImageContext = cur.copy(
                            isCachedLocally = true,
                            originalPreviewUrl = cur.originalPreviewUrl ?: dataUrl,
                        ),
                    )
                }
            }
        }
    }

    private fun wirePermissionAndPopupCallbacks() {
        wirePermissionRequestCallbacks()
        geckoEngine.onNewTabSession = { parentTabId, uri, incognito -> openPopupTabSession(parentTabId, uri, incognito) }
        geckoEngine.onCloseTabRequested = { tabId ->
            val parentId = popupParentTabs.remove(tabId)
            tabs.closeTab(tabId, offerUndo = false)
            if (parentId != null && state.value.tabs.any { it.id == parentId }) tabs.selectTab(parentId)
        }
    }

    private fun wirePermissionRequestCallbacks() {
        geckoEngine.onFilePromptRequest = { req ->
            val previous = state.value.pendingWebFilePrompt
            if (previous != null && previous.id != req.id) previous.onComplete(null)
            state.update { it.copy(pendingWebFilePrompt = req) }
        }
        geckoEngine.onWebPromptRequest = { req ->
            val previous = activeWebPrompt.value
            if (previous != null && previous.id != req.id) previous.onDismiss()
            activeWebPrompt.value = req
        }
        geckoEngine.onWebPromptDismissed = { promptId ->
            if (activeWebPrompt.value?.id == promptId) activeWebPrompt.value = null
        }
        geckoEngine.onWebPromptDismissedByTab = { tabId ->
            val cur = activeWebPrompt.value
            if (cur != null && (tabId.isEmpty() || cur.tabId == tabId)) {
                activeWebPrompt.value = null
                cur.onDismiss()
            }
        }
        geckoEngine.onMediaPermissionRequest = { req ->
            val previous = state.value.pendingMediaPermission
            if (previous != null && previous.id != req.id) previous.onDecision(false)
            state.update { it.copy(pendingMediaPermission = req) }
        }
        geckoEngine.onContentPermissionRequest = { req ->
            val previous = state.value.pendingContentPermission
            if (previous != null && previous.id != req.id) pendingContentPermCallback?.invoke(false)
            pendingContentPermCallback = req.onDecision
            state.update {
                it.copy(
                    pendingContentPermission = ContentPermissionPromptState(
                        id = req.id,
                        host = req.host,
                        permissionType = req.permissionType,
                        title = req.title,
                        detail = req.detail,
                        originKey = req.originKey,
                        isIncognito = req.isIncognito,
                    ),
                )
            }
        }
    }

    private fun openPopupTabSession(parentTabId: String, uri: String, incognito: Boolean): org.mozilla.geckoview.GeckoSession {
        val stNow = state.value
        val parent = stNow.tabs.firstOrNull { it.id == parentTabId }
        val childId = (if (incognito) "incog-" else "tab-") + UUID.randomUUID().toString().take(TAB_UUID_PREFIX_LEN)
        val safeUri = uri.ifBlank { "about:blank" }
        val childHost = runCatching { Uri.parse(safeUri).host.orEmpty() }.getOrDefault("")
        val ts = System.currentTimeMillis()
        val child = BrowserTabState(
            id = childId,
            profileId = parent?.profileId ?: stNow.activeProfileId,
            url = safeUri,
            title = childHost.ifBlank { appStr(R.string.common_auth, "Sign in") },
            incognito = incognito,
            incognitoProxyEnabled = parent?.incognitoProxyEnabled ?: true,
            targetLanguage = parent?.targetLanguage ?: "ru",
            lastActiveAtMs = ts,
        )
        popupParentTabs[childId] = parentTabId
        val popupSession = geckoEngine.createPopupSession(child, stNow.fingerprintConfig)
        val outgoingId = stNow.activeTabId
        state.update { st ->
            val updatedExisting = st.tabs.map { if (it.id == outgoingId) it.copy(lastActiveAtMs = ts) else it }
            st.copy(
                tabs = listOf(child) + updatedExisting,
                activeTabId = child.id,
                addressInput = if (safeUri == "about:blank") "" else safeUri,
                showNewTabHome = false,
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                activeTabsCollection = if (incognito) 1 else 0,
            )
        }
        if (incognito) syncEngineConfig()
        return popupSession
    }

    private fun fallbackAdBlockFingerprint(config: AdBlockConfig): String = listOf(
        config.adGuardEnabled,
        config.uBlockEnabled,
        config.adGuardBase,
        config.adGuardTracking,
        config.adGuardAnnoyances,
        config.uBlockFilters,
        config.uBlockPrivacy,
        config.easyListRu,
        config.customRules.joinToString("\n"),
    ).joinToString("|")

    private companion object {
        const val DOUBLE_TAP_COUNT = 2
        const val TRIPLE_TAP_COUNT = 3
        const val TAB_UUID_PREFIX_LEN = 8
        const val MAX_HISTORY_ITEMS = 400
        const val MAX_PAGE_LOGS = 40
        const val ARCHIVE_STAGE_CAP = 0.75f
        const val ARCHIVE_BASE_PROGRESS = 0.20f
        const val ARCHIVE_SPAN_PROGRESS = 0.55f
    }
}
