package app.mbrowser.engine

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * Zero-telemetry Mozilla GeckoView rendering engine coordinating runtime setup,
 * built-in WebExtension messaging, session lifecycle, offline serving, selection, and storage.
 */
class MBrowserGeckoEngine(
    context: Context,
) {
    data class ExternalDownloadRequest(
        val tabId: String,
        val url: String,
        val filenameHint: String? = null,
        val body: java.io.InputStream? = null,
        val contentLength: Long = -1L,
    )
    data class WebFilePromptRequest(
        val id: String,
        val title: String,
        val allowMultiple: Boolean,
        val mimeTypes: List<String>,
        val captureMode: Int = GeckoSession.PromptDelegate.FilePrompt.Capture.NONE,
        val onComplete: (List<Uri>?) -> Unit,
    )

    data class MediaPermissionRequest(
        val id: String,
        val host: String,
        val requestsCamera: Boolean,
        val requestsMicrophone: Boolean,
        val onDecision: (Boolean) -> Unit,
        val originKey: String = host,
        val isIncognito: Boolean = false,
    )

    data class ContentPermissionRequest(
        val id: String,
        val host: String,
        val permissionType: Int,
        val title: String,
        val detail: String,
        val onDecision: (Boolean) -> Unit,
        val originKey: String = host,
        val isIncognito: Boolean = false,
    )

    companion object {
        const val EXTRA_SHORTCUT_PROFILE_ID = "app.mbrowser.EXTRA_SHORTCUT_PROFILE_ID"
        const val EXTRA_SHORTCUT_INCOGNITO = "app.mbrowser.EXTRA_SHORTCUT_INCOGNITO"
        const val EXTRA_SHORTCUT_TOKEN = "app.mbrowser.EXTRA_SHORTCUT_TOKEN"
    }

    var onAdsBlocked: ((events: List<BlockedTrackerEvent>, count: Int) -> Unit)? = null
    var onPageStarted: ((tabId: String, url: String) -> Unit)? = null
    var onPageNavigated: ((tabId: String, url: String, title: String?) -> Unit)? = null
    var onPageLoaded: ((tabId: String) -> Unit)? = null
    var onFirstPaint: ((tabId: String) -> Unit)? = null
    var onProgressChanged: ((tabId: String, progress: Int) -> Unit)? = null
    var onSecurityChanged: ((tabId: String, isSecure: Boolean, isException: Boolean, host: String?) -> Unit)? = null
    var onLoadRetryAttempt: ((tabId: String, uri: String, attempt: Int, maxAttempts: Int, reason: String) -> Unit)? = null
    var onLongPressImage: ((tabId: String, image: PointImageContextState) -> Unit)? = null
    var onLongPressLink: ((tabId: String, link: PointLinkContextState) -> Unit)? = null
    var onLongPressAudio: ((audioUrl: String, title: String, documentId: String) -> Unit)? = null
    var onTextSelectionChanged: ((ActiveTextSelection?) -> Unit)? = null
    var onRequestAndroidPermissions: ((permissions: Array<String>, callback: GeckoSession.PermissionDelegate.Callback) -> Unit)? = null
    var onMediaPermissionRequest: ((MediaPermissionRequest) -> Unit)? = null
    var onContentPermissionRequest: ((ContentPermissionRequest) -> Unit)? = null
    var onCredentialsSubmitted: ((tabId: String, pageUrl: String, host: String, username: String, password: String) -> Unit)? = null
    var onOfflineScroll: ((tabId: String, scrollPct: Int, scrollY: Int) -> Unit)? = null
    var onArchiveProgress: ((tabId: String, operationId: String, completed: Int, total: Int) -> Unit)? = null
    var onPageScrollDirection: ((tabId: String, direction: String, scrollY: Int) -> Unit)? = null
    var onLoadError: ((tabId: String, uri: String?, errorMessage: String, isProxyError: Boolean) -> Unit)? = null
    var onHistoryStateChanged: ((tabId: String, canGoBack: Boolean?, canGoForward: Boolean?) -> Unit)? = null
    var onOfflineLink: ((tabId: String, uri: String) -> Unit)? = null
    var onExternalDownload: ((ExternalDownloadRequest) -> Unit)? = null
    var onNewTabSession: ((parentTabId: String, uri: String, incognito: Boolean) -> GeckoSession?)? = null
    var onCloseTabRequested: ((tabId: String) -> Unit)? = null
    var onFilePromptRequest: ((WebFilePromptRequest) -> Unit)? = null
    var onWebPromptRequest: ((WebPromptRequest) -> Unit)? = null
    var onWebPromptDismissed: ((promptId: String) -> Unit)? = null
    var onWebPromptDismissedByTab: ((tabId: String) -> Unit)? = null
    var onPageImagesObserved: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onLookupCachedImages: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onPageImagesDiscovered: (
        (tabId: String, documentId: String, documentUrl: String, reportId: String, images: List<JSONObject>) -> Unit
    )? = null
    var onPageTextDiscovered: (
        (tabId: String, documentId: String, documentUrl: String, reportId: String, blocks: List<JSONObject>) -> Unit
    )? = null
    var onSessionStateSaved: ((tabId: String, serialized: String?) -> Unit)? = null
    var onSessionRecreated: ((tabId: String) -> Unit)? = null
    var onPageLoadCancelled: ((tabId: String) -> Unit)? = null
    var onPdfPageDetected: ((tabId: String, isPdf: Boolean) -> Unit)? = null
    var loadPersistedSessionState: ((tabId: String) -> String?)? = null
    var onFullScreenChanged: ((tabId: String, fullScreen: Boolean) -> Unit)? = null
    var onFullScreenMediaChanged: ((tabId: String, fullScreen: Boolean, width: Long, height: Long) -> Unit)? = null

    private var hostActivityRef: WeakReference<Activity>? = null
    private var geckoViewRef: WeakReference<GeckoView>? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val uploadStagingExecutor = Executors.newSingleThreadExecutor()
    private val pluginHookExecutor = Executors.newFixedThreadPool(2)
    private val sharedState = GeckoSharedRuntimeState(mainHandler, uploadStagingExecutor, pluginHookExecutor)

    private val extensionBridge: GeckoExtensionBridge = GeckoExtensionBridge(
        engine = this,
        state = sharedState,
        runtimeProvider = { runtime },
        processRuntimeProvider = { GeckoRuntimeSupport.processRuntime },
        cancelLoadWatchdog = { tabId -> sessionController.cancelLoadWatchdog(tabId) },
        onReloadTab = { tabId, uri -> loadUrl(tabId = tabId, url = uri, replaceHistory = true, bypassCache = false) },
    )

    private val runtimeSupport = GeckoRuntimeSupport(
        context = context,
        state = sharedState,
        extensionBridge = extensionBridge,
        onBumpEpoch = ::bumpNetworkEpoch,
    )

    val actions = AndroidDeviceActions(context, sharedState, mainHandler, uploadStagingExecutor)
    val offline = GeckoOfflinePageBridge(sharedState) { tabId -> extensionBridge.onPageStartCleanup(tabId) }
    val selection = GeckoSelectionController(actions) { onTextSelectionChanged }
    val storage = GeckoStorageController(
        state = sharedState,
        runtimeProvider = { runtime },
        processRuntimeProvider = { GeckoRuntimeSupport.processRuntime },
        extensionBridge = extensionBridge,
    )
    val addons = GeckoAddonsController(
        state = sharedState,
        runtimeProvider = { runtime },
    )

    private val promptDelegate = GeckoPromptDelegate(context, this, sharedState, actions)
    private val autofillBridge = GeckoAutofillBridge(context) { geckoViewRef?.get() }
    private val printBridge = GeckoPrintBridge(context, uploadStagingExecutor, mainHandler) { hostActivityRef?.get() }
    internal val mediaBridge: GeckoMediaSessionBridge = GeckoMediaSessionBridge(
        context = context,
        isLiveSession = { tabId, session -> sharedState.sessions[tabId] === session },
    ) { tabId, _ ->
        sessionController.updateBackgroundMediaPolicy(tabId)
    }
    private val sessionController: GeckoSessionController = GeckoSessionController(
        engine = this,
        state = sharedState,
        runtimeProvider = { runtime },
        extensionBridge = extensionBridge,
        offlineBridge = offline,
        selectionController = selection,
        promptDelegate = promptDelegate,
        autofillBridge = autofillBridge,
        printBridge = printBridge,
        mediaBridge = mediaBridge,
        onBumpNetworkEpoch = ::bumpNetworkEpoch,
    )

    val pageActions = GeckoPageActionsBridge(
        sharedState = sharedState,
        sessionController = sessionController,
        printBridge = printBridge,
        actions = actions,
        mediaBridge = mediaBridge,
        activitySetter = { hostActivityRef = it },
        viewSetter = { geckoViewRef = it },
        viewGetter = { geckoViewRef?.get() },
    )

    val runtime: GeckoRuntime by lazy { runtimeSupport.createRuntime() }

    fun configureTransport(http3: Boolean, doh: String, hasPrivateTabs: Boolean) = sharedState.runOnMain {
        runtimeSupport.configureTransport(http3, doh, hasPrivateTabs)
    }

    fun warmupRuntime() = sharedState.runOnMain {
        if (!sharedState.disposed) runtime
    }

    fun setAppForeground(inForeground: Boolean) {
        sharedState.appInForeground = inForeground
    }

    fun bumpNetworkEpoch(reason: String) {
        sharedState.networkEpoch += 1
        sharedState.runOnMain {
            if (sharedState.disposed) return@runOnMain
            GeckoRuntimeSupport.processRuntime?.let(runtimeSupport::applyTransportPreferences)
            extensionBridge.broadcastNetworkEpoch(sharedState.networkEpoch, reason)
        }
    }

    fun setPreferredColorScheme(isDark: Boolean?) = runtimeSupport.setPreferredColorScheme(isDark)

    fun dispose() = sharedState.runOnMain {
        sharedState.disposed = true
        addons.dispose()
        runtimeSupport.disposeNetworkObserver()
        uploadStagingExecutor.shutdownNow()
        pluginHookExecutor.shutdownNow()
        extensionBridge.dispose()
        mainHandler.removeCallbacksAndMessages(null)
        sharedState.pendingLoads.clear()
        sharedState.loadWatchdogs.clear()
        sharedState.loadRetryCounts.clear()
        sharedState.loadPhases.clear()
        sharedState.pendingOnlineRetries.clear()
        onWebPromptDismissedByTab?.invoke("")
        sharedState.deadSessions.clear()
        sharedState.lastKnownTabs.clear()
        sharedState.sessionLoadSeq.clear()
        sharedState.sessionStartedSeq.clear()
        sharedState.savedSessionStates.clear()
        sharedState.lastPageBaseUrls.clear()
        sharedState.sessionScrollY.clear()
        sharedState.sessionScrollChangedAtMs.clear()
        sharedState.fullscreenTabs.clear()
        mediaBridge.dispose()
        printBridge.sweepTempFiles()
        actions.sweepWebUploads(maxAgeMs = 0L)
        sharedState.sessions.values.forEach { it.close() }
        sharedState.sessions.clear()
        offline.stop()
    }

    fun pushExtensionConfig(
        adBlock: AdBlockConfig,
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxyId: String,
        incognitoDefaultProxyId: String,
        proxyKillSwitch: Boolean = true,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        siteCachedImageHosts: List<String> = emptyList(),
        cachedImagesDefault: Boolean = extensionBridge.cachedImagesDefaultPref,
        subscriptionBundle: AdBlockActiveBundle? = null,
        siteZoomLevels: Map<String, Int> = emptyMap(),
    ) = extensionBridge.pushExtensionConfig(
        adBlock = adBlock,
        proxyProfiles = proxyProfiles,
        siteRules = siteRules,
        globalProxyId = globalProxyId,
        incognitoDefaultProxyId = incognitoDefaultProxyId,
        proxyKillSwitch = proxyKillSwitch,
        tabs = tabs,
        fingerprint = fingerprint,
        siteCachedImageHosts = siteCachedImageHosts,
        cachedImagesDefault = cachedImagesDefault,
        subscriptionBundle = subscriptionBundle,
        siteZoomLevels = siteZoomLevels,
    )

    fun sendTabCommand(command: String, tabId: String, extras: JSONObject.() -> Unit = {}) =
        extensionBridge.sendTabCommand(command, tabId, extras)

    suspend fun requestTabCommand(
        command: String,
        tabId: String,
        timeoutMs: Long = 4500L,
        extras: JSONObject.() -> Unit = {},
    ): JSONObject? = extensionBridge.requestTabCommand(command, tabId, timeoutMs, extras)

    fun updateSitePermissions(perms: List<SitePermissionEntry>) {
        sharedState.latestSitePermissions = perms.associateBy { it.host.lowercase() }
    }

    fun setIncognitoSitePermission(originKey: String, update: SitePermissionEntry.() -> SitePermissionEntry) {
        val clean = originKey.trim().lowercase()
        if (clean.isEmpty()) return
        sharedState.incognitoSitePermissions.compute(clean) { key, prev ->
            (prev ?: SitePermissionEntry(host = key)).update()
        }
    }

    fun clearIncognitoSitePermissions() {
        sharedState.incognitoSitePermissions.clear()
    }

    fun getOrCreateSession(tab: BrowserTabState, fingerprint: FingerprintConfig): GeckoSession =
        sessionController.getOrCreateSession(tab, fingerprint)

    fun createPopupSession(tab: BrowserTabState, fingerprint: FingerprintConfig): GeckoSession =
        sessionController.createPopupSession(tab, fingerprint)

    fun ensureActiveTabHealthy(tab: BrowserTabState, fingerprint: FingerprintConfig): Boolean =
        sessionController.ensureActiveTabHealthy(tab, fingerprint)

    fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean = false,
        tabHint: BrowserTabState? = null,
        fingerprintHint: FingerprintConfig? = null,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    ) = sessionController.loadUrl(
        tabId = tabId,
        url = url,
        replaceHistory = replaceHistory,
        tabHint = tabHint,
        fingerprintHint = fingerprintHint,
        bypassCache = bypassCache,
        forceRecycleSession = forceRecycleSession,
    )

    fun reload(tabId: String, bypassCache: Boolean = false, fallbackUrl: String? = null) =
        sessionController.reload(tabId = tabId, bypassCache = bypassCache, fallbackUrl = fallbackUrl)

    fun goBack(tabId: String) = sharedState.runOnMain { sharedState.sessions[tabId]?.goBack() }

    fun goForward(tabId: String) = sharedState.runOnMain { sharedState.sessions[tabId]?.goForward() }

    fun stopLoading(tabId: String) = sessionController.stopLoading(tabId)

    fun setDesktopMode(tabId: String, desktop: Boolean) = sessionController.setDesktopMode(tabId, desktop)

    fun setTabSuspended(tabId: String, suspended: Boolean) =
        sharedState.runOnMain { sharedState.sessions[tabId]?.setActive(!suspended) }

    fun suspendAndDiscardSession(tabId: String) = sessionController.suspendAndDiscardSession(tabId)

    fun closeTabSession(tabId: String, isIncognito: Boolean) =
        sessionController.closeTabSession(tabId, isIncognito)

    fun closeAllSessions() = sessionController.closeAllSessions()
}
