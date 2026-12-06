package app.mbrowser.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.screens.normalizeMimeTypesForPicker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.SlowScriptResponse
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class ParsedAdBlockRule(
    val domain: String,
    val pathPrefix: String = "",
    val thirdParty: Boolean = false,
    val raw: String,
)

internal fun parseAdBlockRuleForExtension(rule: String): ParsedAdBlockRule? {
    val trimmed = rule.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("##") || trimmed.startsWith("!") || trimmed.startsWith("@@")) {
        return null
    }
    val beforeOptions = trimmed.substringBefore("$")
    val optionsPart = trimmed.substringAfter("$", "").lowercase()
    val thirdParty = optionsPart.split(',').any { it.trim() == "third-party" }
    val withoutPrefix = beforeOptions.removePrefix("||").trim()
    val domain = withoutPrefix.substringBefore("^").substringBefore("/").trim().lowercase()
    if (domain.length < 3 || '.' !in domain) return null
    val slashIdx = withoutPrefix.indexOf('/')
    val pathPrefix = if (slashIdx >= 0) {
        withoutPrefix.substring(slashIdx).substringBefore("^").trim()
    } else ""
    return ParsedAdBlockRule(domain = domain, pathPrefix = pathPrefix, thirdParty = thirdParty, raw = trimmed)
}

internal fun domainMatchesPatternApex(host: String, pattern: String): Boolean {
    val cleanHost = host.trim().lowercase().removePrefix("*.")
    val cleanPattern = pattern.trim().lowercase().removePrefix("*.")
    if (cleanHost.isEmpty() || cleanPattern.isEmpty()) return false
    if (cleanHost == cleanPattern || cleanHost.endsWith(".$cleanPattern")) return true
    val bareHost = cleanHost.removePrefix("www.")
    val barePattern = cleanPattern.removePrefix("www.")
    return bareHost == barePattern || bareHost.endsWith(".$barePattern")
}

private const val DEFAULT_SLOW_SCRIPT_WINDOW_MS = 30_000L
private const val DEFAULT_MAX_SLOW_SCRIPT_CONTINUES = 2

internal fun buildGeckoConfigYaml(): String = """
    prefs:
      network.http.connection-timeout: 90
      network.http.response.timeout: 300
      network.http.tls-handshake-timeout: 30
      network.http.keep-alive.timeout: 115
      network.http.tcp_keepalive.short_lived_connections: true
      network.http.tcp_keepalive.short_lived_time: 60
      network.http.tcp_keepalive.short_lived_idle_time: 30
      network.http.tcp_keepalive.long_lived_connections: true
      network.http.tcp_keepalive.long_lived_idle_time: 120
      network.http.http2.ping-timeout: 45
      network.http.http2.ping-threshold: 120
      network.http.max-persistent-connections-per-proxy: 32
      network.http.http3.enable: false
      network.trr.mode: 0
      network.android_doh.autoselect_enabled: false
      network.dns.disablePrefetch: true
      network.predictor.enabled: false
      network.http.speculative-parallel-limit: 0
      privacy.donottrackheader.enabled: false
      privacy.globalprivacycontrol.enabled: false
      browser.sessionhistory.max_total_viewers: 0
      browser.sessionhistory.max_entries: 25
      image.mem.discardable: true
      image.mem.animated.discardable: true
      image.mem.surfacecache.max_size_kb: 262144
      image.mem.surfacecache.min_expiration_ms: 60000
      image.mem.shared.unmap.min_expiration_ms: 60000
      browser.cache.memory.capacity: 98304
      browser.cache.memory.max_entry_size: 16384
      media.memory_cache_max_size: 16384
      media.memory_caches_combined_limit_kb: 65536
      javascript.options.mem.high_water_mark: 64
""".trimIndent()

internal data class NetworkObserverState(
    val networkId: String? = null,
    val hasVpn: Boolean? = null,
)

internal fun evaluateNetworkTransition(
    previous: NetworkObserverState,
    networkId: String,
    hasVpn: Boolean?,
): Pair<NetworkObserverState, Boolean> {
    val effectiveVpn = hasVpn ?: previous.hasVpn
    val next = NetworkObserverState(networkId = networkId, hasVpn = effectiveVpn)
    val networkChanged = previous.networkId != null && previous.networkId != networkId
    val vpnChanged = hasVpn != null && previous.hasVpn?.let { it != hasVpn } == true
    return next to (networkChanged || vpnChanged)
}

internal fun shouldClearLiveImageCache(
    clearImageCache: Boolean,
    aggressive: Boolean,
    appInForeground: Boolean,
    hasActiveForegroundLoad: Boolean = false,
): Boolean = when {
    appInForeground && hasActiveForegroundLoad -> false
    else -> aggressive || (clearImageCache && !appInForeground)
}

internal data class SlowScriptTracker(
    val windowStartMs: Long = 0L,
    val hits: Int = 0,
)

internal fun nextSlowScriptDecision(
    previous: SlowScriptTracker?,
    nowMs: Long,
    windowMs: Long = DEFAULT_SLOW_SCRIPT_WINDOW_MS,
    maxContinues: Int = DEFAULT_MAX_SLOW_SCRIPT_CONTINUES,
): Pair<SlowScriptTracker, Boolean> {
    if (previous == null || nowMs - previous.windowStartMs > windowMs) {
        return SlowScriptTracker(windowStartMs = nowMs, hits = 1) to false
    }
    val nextHits = previous.hits + 1
    return previous.copy(hits = nextHits) to (nextHits > maxContinues)
}

/**
 * Zero-telemetry Mozilla GeckoView rendering engine with:
 * - Built-in WebExtension (`mbrowser-core@mbrowser.app`) for per-site & Incognito SOCKS5/HTTP proxy isolation,
 *   outgoing/incoming header filtering, DOM block translation, Mode B image overlays, Mode C image swaps,
 *   snapshot capture, and audio/image long-press hooks.
 * - Rust `DualAdBlockEngine` (AdGuard + uBlock Origin) enforcement on navigation requests.
 * - Per-site runtime permission checks (Camera, Mic, Geolocation, Notifications, Clipboard).
 * - Sleeping tabs, Freeze Page suspension, and immediate private Incognito purge.
 */
class MBrowserGeckoEngine(
    private val context: Context,
) {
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
    )

    data class ContentPermissionRequest(
        val id: String,
        val host: String,
        val permissionType: Int,
        val title: String,
        val detail: String,
        val onDecision: (Boolean) -> Unit,
    )

    companion object {
        private const val TAG = "MBrowserGecko"
        private const val EXT_ID = "mbrowser-core@mbrowser.app"
        private const val EXT_URI = "resource://android/assets/extensions/mbrowser_ext/"
        private const val NATIVE_APP = "mbrowser_ext"
        const val EXTRA_SHORTCUT_PROFILE_ID = "app.mbrowser.EXTRA_SHORTCUT_PROFILE_ID"
        const val EXTRA_SHORTCUT_INCOGNITO = "app.mbrowser.EXTRA_SHORTCUT_INCOGNITO"
        private const val PROXY_READY_TIMEOUT_MS = 4000L
        private const val NETWORK_RESTORE_SETTLE_MS = 400L
        private const val IMAGE_CACHE_TRIM_INTERVAL_MS = 90_000L
        private const val FALLBACK_ENTRY_TTL_MS = 60_000L
        private var processRuntime: GeckoRuntime? = null
    }

    var onAdsBlocked: ((events: List<BlockedTrackerEvent>, count: Int) -> Unit)? = null
    var onPageStarted: ((tabId: String, url: String) -> Unit)? = null
    var onPageNavigated: ((tabId: String, url: String, title: String?) -> Unit)? = null
    var onPageLoaded: ((tabId: String) -> Unit)? = null
    var onFirstPaint: ((tabId: String) -> Unit)? = null
    var onProgressChanged: ((tabId: String, progress: Int) -> Unit)? = null
    var onSecurityChanged: ((tabId: String, isSecure: Boolean, isException: Boolean, host: String?) -> Unit)? = null
    var onInsecureFallback: ((tabId: String, fromUrl: String, toUrl: String, reason: String) -> Unit)? = null
    var onLoadRetryAttempt: ((tabId: String, uri: String, attempt: Int, maxAttempts: Int, reason: String) -> Unit)? = null
    var onLongPressImage: ((tabId: String, image: PointImageContextState) -> Unit)? = null
    var onLongPressLink: ((tabId: String, link: PointLinkContextState) -> Unit)? = null
    var onLongPressAudio: ((audioUrl: String, title: String) -> Unit)? = null
    var onTextSelectionChanged: ((ActiveTextSelection?) -> Unit)? = null
    var onRequestAndroidPermissions: ((permissions: Array<String>, callback: GeckoSession.PermissionDelegate.Callback) -> Unit)? = null
    var onMediaPermissionRequest: ((MediaPermissionRequest) -> Unit)? = null
    var onContentPermissionRequest: ((ContentPermissionRequest) -> Unit)? = null
    var onCredentialsSubmitted: ((host: String, username: String, password: String) -> Unit)? = null
    var onOfflineScroll: ((tabId: String, scrollPct: Int, scrollY: Int) -> Unit)? = null
    var onArchiveProgress: ((tabId: String, operationId: String, completed: Int, total: Int) -> Unit)? = null
    var onPageScrollDirection: ((tabId: String, direction: String, scrollY: Int) -> Unit)? = null
    var onLoadError: ((tabId: String, uri: String?, errorMessage: String, isProxyError: Boolean) -> Unit)? = null
    var onHistoryStateChanged: ((tabId: String, canGoBack: Boolean?, canGoForward: Boolean?) -> Unit)? = null
    var onOfflineLink: ((tabId: String, uri: String) -> Unit)? = null
    var onExternalDownload: ((url: String, filenameHint: String?) -> Unit)? = null
    var onNewTabSession: ((parentTabId: String, uri: String, incognito: Boolean) -> GeckoSession?)? = null
    var onCloseTabRequested: ((tabId: String) -> Unit)? = null
    var onFilePromptRequest: ((WebFilePromptRequest) -> Unit)? = null
    var onWebPromptRequest: ((WebPromptRequest) -> Unit)? = null
    var onWebPromptDismissed: ((promptId: String) -> Unit)? = null
    var onWebPromptDismissedByTab: ((tabId: String) -> Unit)? = null
    var onPageImagesObserved: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onLookupCachedImages: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onPageImagesDiscovered: ((tabId: String, documentId: String, documentUrl: String, reportId: String, images: List<JSONObject>) -> Unit)? = null
    var onPageTextDiscovered: ((tabId: String, documentId: String, documentUrl: String, reportId: String, blocks: List<JSONObject>) -> Unit)? = null
    var onSessionStateSaved: ((tabId: String, serialized: String?) -> Unit)? = null
    var onSessionRecreated: ((tabId: String) -> Unit)? = null
    var onPageLoadCancelled: ((tabId: String) -> Unit)? = null
    var onPdfPageDetected: ((tabId: String, isPdf: Boolean) -> Unit)? = null
    var loadPersistedSessionState: ((tabId: String) -> String?)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val uploadStagingExecutor = Executors.newSingleThreadExecutor()
    private val sessions = ConcurrentHashMap<String, GeckoSession>()
    private val deadSessions = ConcurrentHashMap.newKeySet<String>()
    private val lastKnownTabs = ConcurrentHashMap<String, BrowserTabState>()
    private val sessionLoadSeq = ConcurrentHashMap<String, Long>()
    private val sessionStartedSeq = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastKnownFingerprint = FingerprintConfig()
    private val offlineTabFiles = ConcurrentHashMap<String, File>()
    private val offlineTabUrls = ConcurrentHashMap<String, String>()
    private val offlineServer = OfflinePageHttpServer()
    private val pendingLoads = mutableMapOf<String, Runnable>()
    private val contentPorts = ConcurrentHashMap<String, WebExtension.Port>()
    private val portWaiters = ConcurrentHashMap<String, CompletableDeferred<WebExtension.Port>>()
    private val savedSessionStates = ConcurrentHashMap<String, GeckoSession.SessionState>()
    private val httpsFallbackAttempted = ConcurrentHashMap<Pair<String, String>, Long>()
    private val loadRetryCounts = ConcurrentHashMap<Pair<String, String>, Int>()
    private val loadWatchdogs = ConcurrentHashMap<String, Runnable>()
    private val loadPhases = ConcurrentHashMap<String, PageLoadPhaseState>()
    private val pendingOnlineRetries = ConcurrentHashMap<String, String>()
    @Volatile
    private var isNetworkOnline = true
    private val offlineTabHtml = ConcurrentHashMap<String, ByteArray>()
    private data class PendingTabCommand(
        val deferred: CompletableDeferred<JSONObject>,
        @Volatile var port: WebExtension.Port? = null,
    )
    private val pendingTabCommands = ConcurrentHashMap<String, PendingTabCommand>()
    private val lastPageBaseUrls = ConcurrentHashMap<String, String>()
    private val imageDocumentPorts = ConcurrentHashMap<Pair<String, String>, WebExtension.Port>()
    private data class RecentImageContext(val tabId: String, val uri: String, val time: Long)
    private var lastContentContextImage: RecentImageContext? = null
    private var lastContentContextLink: RecentImageContext? = null
    private var lastContentContextAudio: RecentImageContext? = null
    @Volatile
    private var cachedImagesDefaultPref = true
    @Volatile
    private var activeSelection: GeckoSession.SelectionActionDelegate.Selection? = null
    private var nativePort: WebExtension.Port? = null
    private var installedExtension: WebExtension? = null
    private var extensionConfig: JSONObject? = null
    private var configRevision = 0
    private var appliedConfigRevision = -1
    @Volatile
    private var hasActiveProxyConfig = false
    @Volatile
    private var appInForeground = true
    @Volatile
    private var networkEpoch = 1
    @Volatile
    private var lastGlobalCosmeticCss = ""
    @Volatile
    private var fastBlockedHosts: Set<String> = emptySet()
    @Volatile
    private var hasComplexCustomAdblock = false
    @Volatile
    private var lastAntiFpSource: FingerprintConfig? = null
    @Volatile
    private var cachedAntiFpJs = ""
    @Volatile
    private var cachedIncognitoAntiFpJs = ""
    @Volatile
    private var lastSyncedGlobalProxy: ProxyProfile? = null
    @Volatile
    private var lastSyncedIncogProxy: ProxyProfile? = null
    @Volatile
    private var lastSyncedSiteRules: List<SiteProxyRule> = emptyList()
    @Volatile
    private var lastSyncedProxyProfiles: List<ProxyProfile> = emptyList()
    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null
    private var visibleTabId: String? = null
    private var lastImageCacheClearMs = 0L
    private var disposed = false

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    @Volatile
    private var latestSitePermissions: Map<String, SitePermissionEntry> = emptyMap()
    @Volatile
    private var blockThirdPartyCookiesPref = true

    private fun resolveCookieBehavior(blockThirdParty: Boolean): Int =
        if (blockThirdParty) ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
        else ContentBlocking.CookieBehavior.ACCEPT_ALL

    private var preferredColorScheme = GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
    private data class TransportPreferences(val http3: Boolean = false, val doh: String = "")
    private var transportPreferences = TransportPreferences()
    private var appliedTransportPreferences: TransportPreferences? = null
    private var privateTabsOpen = false

    fun configureTransport(http3: Boolean, doh: String, hasPrivateTabs: Boolean) = runOnMain {
        transportPreferences = TransportPreferences(http3, doh)
        privateTabsOpen = hasPrivateTabs
        processRuntime?.let(::applyTransportPreferences)
    }

    @androidx.annotation.OptIn(ExperimentalGeckoViewApi::class)
    private fun applyTransportPreferences(instance: GeckoRuntime) {
        if (transportPreferences == TransportPreferences() && appliedTransportPreferences == null) return
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val direct = !hasActiveProxyConfig && !privateTabsOpen && cm?.defaultProxy == null &&
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        val next = if (direct) transportPreferences else TransportPreferences()
        if (next == appliedTransportPreferences) return
        val preceding = appliedTransportPreferences
        if (next.doh.isNotBlank()) {
            instance.settings.setTrustedRecursiveResolverUri(next.doh)
            instance.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST)
        } else if (preceding?.doh?.isNotBlank() == true) {
            instance.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_OFF)
        }
        if (next.http3 != preceding?.http3) {
            GeckoPreferenceController.setGeckoPref(
                "network.http.http3.enable", next.http3, GeckoPreferenceController.PREF_BRANCH_USER,
            ).accept({}, { error ->
                Log.w(TAG, "Unable to apply HTTP/3 preference", error)
                if (appliedTransportPreferences == next) appliedTransportPreferences = null
            })
        }
        appliedTransportPreferences = next
    }

    private fun writeGeckoConfigFile(): File {
        val file = File(context.applicationContext.filesDir, "mbrowser-gecko-config.yaml")
        val yaml = buildGeckoConfigYaml()
        runCatching {
            if (!file.exists() || file.readText() != yaml) {
                file.writeText(yaml)
            }
        }
        return file
    }

    private fun registerNetworkObserver() {
        if (connectivityCallback != null) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        isNetworkOnline = cm.activeNetwork != null
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var observerState = NetworkObserverState()
            override fun onAvailable(network: Network) {
                val wasOffline = !isNetworkOnline
                isNetworkOnline = true
                val (next, shouldBump) = evaluateNetworkTransition(observerState, network.toString(), null)
                observerState = next
                if (shouldBump || wasOffline) {
                    bumpNetworkEpoch(if (wasOffline) "network-restored" else "network-available")
                    mainHandler.postDelayed({ handleNetworkRestored() }, NETWORK_RESTORE_SETTLE_MS)
                }
            }

            override fun onLost(network: Network) {
                isNetworkOnline = false
                observerState = NetworkObserverState()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                runOnMain { if (!disposed) processRuntime?.let(::applyTransportPreferences) }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val (next, shouldBump) = evaluateNetworkTransition(observerState, network.toString(), hasVpn)
                observerState = next
                if (shouldBump) {
                    bumpNetworkEpoch("network-caps-changed")
                }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) {
            connectivityCallback = cb
        }
    }

    val runtime: GeckoRuntime by lazy {
        val cookieBehavior = resolveCookieBehavior(blockThirdPartyCookiesPref)
        val configFile = writeGeckoConfigFile()
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.DEFAULT)
                    .cookieBehavior(cookieBehavior)
                    .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NONE)
                    .strictSocialTrackingProtection(false)
                    .build()
            )
            .configFilePath(configFile.absolutePath)
            .fissionEnabled(false)
            .largeKeepaliveFactor(1)
            .glMsaaLevel(0)
            .extensionsProcessEnabled(true)
            .extensionsProcessCrashThreshold(5)
            .extensionsProcessCrashTimeframe(60_000L)
            .preferredColorScheme(preferredColorScheme)
            .allowInsecureConnections(GeckoRuntimeSettings.ALLOW_ALL)
            .enterpriseRootsEnabled(true)
            .aboutConfigEnabled(false)
            .debugLogging(false)
            .consoleOutput(false)
            .build()
        DataBackupEngine.applyPendingRestoreIfPresent(context.applicationContext)
        val instance = processRuntime ?: GeckoRuntime.create(context.applicationContext, settings).also { processRuntime = it }
        instance.delegate = GeckoRuntime.Delegate {
            processRuntime = null
        }
        instance.webExtensionController.setExtensionProcessDelegate(
            object : WebExtensionController.ExtensionProcessDelegate {
                override fun onDisabledProcessSpawning() {
                    Log.w(TAG, "WebExtension process spawning disabled; re-enabling")
                    runOnMain {
                        runCatching { instance.webExtensionController.enableExtensionProcessSpawning() }
                        installedExtension?.let { attachExtension(it) } ?: installBuiltInExtension(instance)
                    }
                }
            }
        )
        registerNetworkObserver()
        appliedTransportPreferences = null
        applyTransportPreferences(instance)
        installBuiltInExtension(instance)
        instance
    }

    fun warmupRuntime() = runOnMain {
        if (!disposed) {
            runtime
        }
    }

    fun setAppForeground(inForeground: Boolean) {
        appInForeground = inForeground
    }

    fun bumpNetworkEpoch(reason: String) {
        networkEpoch += 1
        runOnMain {
            if (disposed) return@runOnMain
            processRuntime?.let(::applyTransportPreferences)
            val cur = extensionConfig ?: return@runOnMain
            val cfg = cur.optJSONObject("config") ?: return@runOnMain
            val proxy = cfg.optJSONObject("proxy") ?: return@runOnMain
            proxy.put("networkEpoch", networkEpoch)
            cur.put("revision", ++configRevision)
            Log.d(TAG, "Bumped networkEpoch=$networkEpoch ($reason)")
            nativePort?.let { port ->
                runCatching { port.postMessage(cur) }
            }
        }
    }

    fun setPreferredColorScheme(isDark: Boolean?) {
        val scheme = when (isDark) {
            true -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
            false -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            null -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
        }
        runOnMain {
            preferredColorScheme = scheme
            processRuntime?.settings?.let { s ->
                if (s.preferredColorScheme != scheme) s.setPreferredColorScheme(scheme)
            }
        }
    }

    fun dispose() = runOnMain {
        disposed = true
        connectivityCallback?.let { cb ->
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        connectivityCallback = null
        uploadStagingExecutor.shutdownNow()
        nativePort?.disconnect()
        nativePort = null
        mainHandler.removeCallbacksAndMessages(null)
        pendingLoads.clear()
        loadWatchdogs.clear()
        loadRetryCounts.clear()
        loadPhases.clear()
        pendingOnlineRetries.clear()
        onWebPromptDismissedByTab?.invoke("")
        portWaiters.values.forEach { it.cancel() }
        portWaiters.clear()
        deadSessions.clear()
        lastKnownTabs.clear()
        sessionLoadSeq.clear()
        sessionStartedSeq.clear()
        savedSessionStates.clear()
        httpsFallbackAttempted.clear()
        pendingTabCommands.values.forEach { it.deferred.cancel() }
        pendingTabCommands.clear()
        lastPageBaseUrls.clear()
        sessions.values.forEach { it.close() }
        sessions.clear()
        contentPorts.clear()
        imageDocumentPorts.clear()
        offlineTabFiles.clear()
        offlineTabUrls.clear()
        offlineTabHtml.clear()
        offlineServer.stop()
    }

    private fun installBuiltInExtension(rt: GeckoRuntime) {
        val controller = rt.webExtensionController
        controller.ensureBuiltIn(EXT_URI, EXT_ID).accept(
            { ext ->
                if (ext != null) {
                    if (ext.metaData?.allowedInPrivateBrowsing == true) {
                        attachExtension(ext)
                    } else {
                        controller.setAllowedInPrivateBrowsing(ext, true).accept(
                            { enabled -> if (enabled != null) attachExtension(enabled) },
                            { err -> Log.e(TAG, "Could not enable extension in private sessions", err) }
                        )
                    }
                }
            },
            { err -> Log.e(TAG, "Failed to install mbrowser_ext", err) }
        )
    }

    private fun attachExtension(extension: WebExtension) {
        if (disposed) return
        installedExtension = extension
        extension.setMessageDelegate(object : WebExtension.MessageDelegate {
            override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                handleExtensionMessage(message)
                return null
            }

            override fun onConnect(port: WebExtension.Port) {
                nativePort = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        handleExtensionMessage(message)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (nativePort == port) {
                            nativePort = null
                            appliedConfigRevision = -1
                        }
                    }
                })
                extensionConfig?.let { port.postMessage(it) }
            }
        }, NATIVE_APP)
        sessions.forEach { (tabId, session) -> attachContentDelegate(extension, tabId, session) }
    }

    private fun attachContentDelegate(extension: WebExtension, tabId: String, session: GeckoSession) {
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                if (port.sender.isTopLevel) {
                    contentPorts[tabId] = port
                    portWaiters.remove(tabId)?.complete(port)
                }
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        if (!port.sender.isTopLevel || contentPorts[tabId] == port) handleExtensionMessage(message, tabId, port)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        contentPorts.remove(tabId, port)
                        imageDocumentPorts.entries.removeAll { it.value == port }
                        pendingTabCommands.entries.forEach { entry ->
                            if (entry.value.port === port) {
                                entry.value.deferred.complete(JSONObject().put("_disconnected", true))
                            }
                        }
                    }
                })
            }
        }, NATIVE_APP)
    }

    private fun handleExtensionMessage(message: Any, tabId: String? = null, contentPort: WebExtension.Port? = null) {
        val json = message as? JSONObject ?: return
        when (json.optString("type")) {
            "configApplied" -> {
                if (json.optInt("revision", -1) != configRevision) return
                appliedConfigRevision = configRevision
                val loads = pendingLoads.values.toList()
                pendingLoads.clear()
                loads.forEach { it.run() }
            }
            "adBlockedBatch" -> {
                val events = json.optJSONArray("events") ?: return
                val salt = SystemClock.elapsedRealtimeNanos()
                val blocked = buildList {
                    for (index in 0 until minOf(events.length(), 80)) {
                        val event = events.optJSONObject(index) ?: continue
                        add(BlockedTrackerEvent(
                            id = "blk-$salt-$index",
                            domain = event.optString("domain"),
                            url = event.optString("url"),
                            rule = event.optString("rule"),
                            engine = event.optString("engine", "AdGuard"),
                            timestampMs = event.optLong("timestampMs", System.currentTimeMillis()),
                        ))
                    }
                }
                onAdsBlocked?.invoke(blocked, json.optInt("count", blocked.size).coerceAtLeast(blocked.size))
            }
            "contextImage" -> {
                if (tabId == null || tabId != visibleTabId || contentPort == null) return
                val id = json.optString("imageId")
                val url = json.optString("imageUrl")
                val documentId = json.optString("documentId")
                if (id.isBlank() || url.isBlank() || documentId.isBlank()) return
                imageDocumentPorts[tabId to documentId] = contentPort
                lastContentContextImage = RecentImageContext(
                    tabId, json.optString("displayedUrl").ifBlank { url }, SystemClock.elapsedRealtime(),
                )
                onLongPressImage?.invoke(tabId, PointImageContextState(
                    imageId = id,
                    imageUrl = url,
                    documentId = documentId,
                    documentUrl = json.optString("documentUrl").ifBlank { null },
                    alt = json.optString("alt"),
                    hasCachedTranslation = json.optBoolean("hasCachedTranslation"),
                    showingTranslated = json.optBoolean("showingTranslated"),
                    isCachedLocally = json.optBoolean("usingCachedImage"),
                    linkUrl = json.optString("linkUrl").ifBlank { null },
                ))
            }
            "contextLink" -> {
                if (tabId == null || tabId != visibleTabId) return
                val url = json.optString("url")
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
                lastContentContextLink = RecentImageContext(tabId, url, SystemClock.elapsedRealtime())
                onLongPressLink?.invoke(
                    tabId,
                    PointLinkContextState(
                        url = url,
                        title = json.optString("title"),
                        text = json.optString("text"),
                    )
                )
            }
            "pageImagesObserved", "lookupCachedImages" -> {
                if (tabId == null) return
                val docId = json.optString("documentId")
                val docUrl = json.optString("documentUrl")
                val arr = json.optJSONArray("images") ?: return
                if (docId.isBlank() || docUrl.isBlank() || arr.length() == 0) return
                val list = buildList {
                    for (i in 0 until minOf(arr.length(), 40)) {
                        val item = arr.optJSONObject(i) ?: continue
                        val imgId = item.optString("imageId")
                        val imgUrl = item.optString("url")
                        if (imgId.isNotBlank() && imgUrl.startsWith("http", ignoreCase = true)) {
                            add(imgId to imgUrl)
                        }
                    }
                }
                if (list.isEmpty()) return
                if (json.optString("type") == "lookupCachedImages") {
                    onLookupCachedImages?.invoke(tabId, docId, docUrl, list)
                } else {
                    onPageImagesObserved?.invoke(tabId, docId, docUrl, list)
                }
            }
            "pageImagesDiscovered", "pageTextDiscovered" -> {
                if (tabId == null) return
                val docId = json.optString("documentId")
                val docUrl = json.optString("documentUrl")
                val text = json.optString("type") == "pageTextDiscovered"
                val arr = json.optJSONArray(if (text) "blocks" else "images") ?: return
                if (docId.isBlank() || docUrl.isBlank() || arr.length() == 0) return
                val list = buildList {
                    for (i in 0 until minOf(arr.length(), 60)) {
                        arr.optJSONObject(i)?.let(::add)
                    }
                }
                if (list.isNotEmpty()) {
                    val report = json.optString("reportId")
                    if (text) onPageTextDiscovered?.invoke(tabId, docId, docUrl, report, list)
                    else onPageImagesDiscovered?.invoke(tabId, docId, docUrl, report, list)
                }
            }
            "tabCommandResult" -> {
                val reqId = json.optString("requestId")
                if (reqId.isNotBlank()) {
                    val data = json.optJSONObject("data") ?: JSONObject()
                    pendingTabCommands.remove(reqId)?.deferred?.complete(data)
                }
            }
            "contextAudio" -> {
                if (tabId == null || tabId != visibleTabId) return
                val audioUrl = json.optString("audioUrl")
                if (audioUrl.isBlank()) return
                lastContentContextAudio = RecentImageContext(tabId, audioUrl, SystemClock.elapsedRealtime())
                onLongPressAudio?.invoke(
                    audioUrl,
                    json.optString("title", "Audio")
                )
            }
            "credentialsSubmitted" -> {
                if (tabId == null) return
                val host = json.optString("host").trim().lowercase()
                val username = json.optString("username").trim()
                val password = json.optString("password")
                if (host.isNotBlank() && password.isNotEmpty()) {
                    onCredentialsSubmitted?.invoke(host, username, password)
                }
            }
            "offlineScroll" -> {
                if (tabId == null) return
                val pct = json.optInt("scrollPct", 0).coerceIn(0, 100)
                val scrollY = json.optInt("scrollY", 0).coerceAtLeast(0)
                onOfflineScroll?.invoke(tabId, pct, scrollY)
            }
            "archiveProgress" -> {
                if (tabId != null) onArchiveProgress?.invoke(
                    tabId, json.optString("operationId"), json.optInt("completed"), json.optInt("total"),
                )
            }
            "pageScroll" -> {
                if (tabId == null || tabId != visibleTabId) return
                onPageScrollDirection?.invoke(
                    tabId,
                    json.optString("direction"),
                    json.optInt("scrollY", 0)
                )
            }
            "pageContentVisible" -> handlePageContentVisible(tabId, json)
        }
    }

    private fun handlePageContentVisible(tabId: String?, json: JSONObject) {
        if (tabId != null) {
            val expectedUrl = lastPageBaseUrls[tabId] ?: lastKnownTabs[tabId]?.url
            val curSeq = sessionLoadSeq[tabId] ?: 0L
            val seqMatches = (sessionStartedSeq[tabId] ?: -1L) == curSeq
            if (seqMatches && isSameBaseHttpUrl(json.optString("documentUrl"), expectedUrl)) {
                loadPhases[tabId] = onContentVisiblyRendered(loadPhases[tabId])
                    ?: PageLoadPhaseState(seq = curSeq, url = expectedUrl.orEmpty(), committed = true, painted = true)
                cancelLoadWatchdog(tabId)
                loadRetryCounts.keys.removeAll { it.first == tabId }
                pendingOnlineRetries.remove(tabId)
                onFirstPaint?.invoke(tabId)
            }
        }
    }

    fun isDocumentCommitted(tabId: String): Boolean = loadPhases[tabId]?.committed == true

    private fun hasActiveForegroundLoad(): Boolean {
        val id = visibleTabId ?: return false
        val inProgress = loadPhases[id]?.lastProgress?.let { it in 1..PRE_COMMIT_PROGRESS_MAX } == true
        return loadWatchdogs.containsKey(id) || inProgress
    }

    private fun handleNetworkRestored() {
        if (!disposed && isNetworkOnline) {
            val msg = JSONObject().put("type", "tabCommand").put("command", "networkRestored")
            contentPorts.values.forEach { port -> runCatching { port.postMessage(msg) } }
            val activeId = if (appInForeground) visibleTabId else null
            val retryUrl = activeId?.let { pendingOnlineRetries.remove(it) }
            if (activeId != null && retryUrl != null && sessions[activeId] != null) {
                loadRetryCounts.keys.removeAll { it.first == activeId }
                loadUrl(tabId = activeId, url = retryUrl, replaceHistory = true, bypassCache = false)
            }
        }
    }

    fun pushExtensionConfig(
        adBlock: AdBlockConfig,
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxyId: String,
        incognitoDefaultProxyId: String,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        siteCachedImageHosts: List<String> = emptyList(),
        cachedImagesDefault: Boolean = cachedImagesDefaultPref,
    ) {
        cachedImagesDefaultPref = cachedImagesDefault
        val globalProxy = proxyProfiles.firstOrNull { it.id == globalProxyId }
        val incogProxy = proxyProfiles.firstOrNull { it.id == incognitoDefaultProxyId }
        lastSyncedGlobalProxy = globalProxy
        lastSyncedIncogProxy = incogProxy
        lastSyncedSiteRules = siteRules
        lastSyncedProxyProfiles = proxyProfiles

        fun proxyJson(p: ProxyProfile?): JSONObject? {
            if (p == null || p.protocol.name == "DIRECT") return null
            return JSONObject().apply {
                put("protocol", if (p.protocol.name == "SOCKS5") "socks" else "http")
                put("host", p.host)
                put("port", p.port)
                put("username", p.username)
                put("password", p.password)
            }
        }

        val siteRulesArr = JSONArray().apply {
            siteRules.forEach { r ->
                val p = proxyProfiles.firstOrNull { it.id == r.proxyProfileId }
                put(JSONObject().apply {
                    put("domainPattern", r.domainPattern)
                    put("enabled", r.enabled)
                    put("proxyAllSubresources", r.proxyAllSubresources)
                    put("proxy", proxyJson(p) ?: JSONObject.NULL)
                })
            }
        }

        val parsedAdGuardRules = (DefaultData.defaultAdGuardRules + adBlock.customRules)
            .mapNotNull(::parseAdBlockRuleForExtension)
            .distinctBy { Triple(it.domain, it.pathPrefix, it.thirdParty) }
        val parsedUBlockRules = DefaultData.defaultUBlockRules
            .mapNotNull(::parseAdBlockRuleForExtension)
            .distinctBy { Triple(it.domain, it.pathPrefix, it.thirdParty) }

        fun toRuleJsonArray(rules: List<ParsedAdBlockRule>): JSONArray = JSONArray().apply {
            rules.forEach { r ->
                put(JSONObject().apply {
                    put("domain", r.domain)
                    put("pathPrefix", r.pathPrefix)
                    put("thirdParty", r.thirdParty)
                    put("raw", r.raw)
                })
            }
        }

        val fastHosts = HashSet<String>()
        if (adBlock.adGuardEnabled) {
            parsedAdGuardRules.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.forEach { fastHosts.add(it.domain) }
        }
        if (adBlock.uBlockEnabled) {
            parsedUBlockRules.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.forEach { fastHosts.add(it.domain) }
        }
        fastBlockedHosts = fastHosts
        hasComplexCustomAdblock = adBlock.customRules.any { rule ->
            val t = rule.trim()
            t.isNotEmpty() && !t.startsWith("##") && parseAdBlockRuleForExtension(t) == null
        }

        val adGuardDomains = JSONArray(parsedAdGuardRules.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.map { it.domain }.distinct())
        val uBlockDomains = JSONArray(parsedUBlockRules.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.map { it.domain }.distinct())
        val cosmeticSelectors = buildList {
            if (adBlock.adGuardEnabled) addAll(DefaultData.defaultAdGuardRules + adBlock.customRules)
            if (adBlock.uBlockEnabled) addAll(DefaultData.defaultUBlockRules)
        }.mapNotNull { rule ->
            val t = rule.trim()
            if (t.startsWith("##")) t.removePrefix("##").trim().takeIf { it.isNotEmpty() } else null
        }.distinct()
        val cosmeticCss = if (cosmeticSelectors.isNotEmpty()) {
            "${cosmeticSelectors.joinToString(", ")} { display: none !important; }"
        } else ""
        lastGlobalCosmeticCss = cosmeticCss
        val hasAnyIncognitoTabs = tabs.any { it.incognito }
        val hasIncognitoProxyTabs = tabs.any { it.incognito && it.incognitoProxyEnabled }
        val activeIncognitoTab = visibleTabId?.let { vid -> tabs.firstOrNull { it.id == vid && it.incognito } }
            ?: tabs.firstOrNull { it.incognito }
        val incognitoActiveProxyEnabled = activeIncognitoTab?.incognitoProxyEnabled ?: hasIncognitoProxyTabs
        val hasProxy = (globalProxy != null && globalProxy.protocol.name != "DIRECT") ||
            (hasIncognitoProxyTabs && incogProxy != null && incogProxy.protocol.name != "DIRECT") ||
            siteRules.any { rule ->
                rule.enabled && proxyProfiles.firstOrNull { it.id == rule.proxyProfileId }?.protocol?.name != "DIRECT"
            }
        hasActiveProxyConfig = hasProxy

        val activeVisibleTab = visibleTabId?.let { vid -> tabs.firstOrNull { it.id == vid } }
        val activeDesktopMode = activeVisibleTab?.desktopMode == true
        val blockClipboardRead = visibleTabId?.let { vid ->
            lastKnownTabs[vid]?.url?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() }
        }?.let { host -> latestSitePermissions[host]?.clipboard == false } ?: false
        val fpJsonObj = JSONObject(RustBridge.json.encodeToString(FingerprintConfig.serializer(), fingerprint)).apply {
            put("desktopMode", activeDesktopMode)
            put("blockClipboardRead", blockClipboardRead)
        }
        val fpJson = fpJsonObj.toString()
        val regular = RustBridge.buildAntiFingerprintJs(fpJson, false)
        val privateJs = RustBridge.buildAntiFingerprintJs(fpJson, true)
        lastAntiFpSource = fingerprint
        cachedAntiFpJs = regular
        cachedIncognitoAntiFpJs = privateJs
        val (antiFpJs, incognitoAntiFpJs) = regular to privateJs
        blockThirdPartyCookiesPref = fingerprint.blockThirdPartyCookies
        val customHeadersObj = runCatching {
            val raw = fingerprint.customHeadersJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else JSONObject()
        }.getOrElse { JSONObject() }

        val payload = JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", JSONObject().apply {
                    put("adGuardEnabled", adBlock.adGuardEnabled)
                    put("uBlockEnabled", adBlock.uBlockEnabled)
                    put("adGuardRules", toRuleJsonArray(parsedAdGuardRules))
                    put("uBlockRules", toRuleJsonArray(parsedUBlockRules))
                    put("adGuardDomains", adGuardDomains)
                    put("uBlockDomains", uBlockDomains)
                    put("cosmeticCss", cosmeticCss)
                })
                put("proxy", JSONObject().apply {
                    put("globalProxy", proxyJson(globalProxy) ?: JSONObject.NULL)
                    put("incognitoDefaultProxy", proxyJson(incogProxy) ?: JSONObject.NULL)
                    put("hasAnyIncognitoTabs", hasAnyIncognitoTabs)
                    put("hasIncognitoTabs", hasIncognitoProxyTabs)
                    put("incognitoActiveProxyEnabled", incognitoActiveProxyEnabled)
                    put("networkEpoch", networkEpoch)
                    put("siteRules", siteRulesArr)
                })
                put("fingerprint", JSONObject().apply {
                    put("customUserAgent", fingerprint.customUserAgent)
                    put("desktopMode", activeDesktopMode)
                    put("acceptLanguage", fingerprint.acceptLanguage)
                    put("sendClientHints", fingerprint.sendClientHints)
                    put("referrerPolicy", fingerprint.referrerPolicy)
                    put("sendDnt", fingerprint.sendDnt)
                    put("sendGpc", fingerprint.sendGpc)
                    put("blockThirdPartyCookies", fingerprint.blockThirdPartyCookies)
                    put("customHeaders", customHeadersObj)
                    put("antiFingerprintJs", antiFpJs)
                    put("incognitoAntiFingerprintJs", incognitoAntiFpJs)
                })
                put("cachedImageHosts", JSONArray(siteCachedImageHosts))
                put("cachedImagesDefault", cachedImagesDefault)
            })
        }
        runOnMain {
            if (hasProxy && processRuntime == null && !disposed) {
                runtime
            }
            processRuntime?.settings?.contentBlocking?.let { cb ->
                val behavior = resolveCookieBehavior(fingerprint.blockThirdPartyCookies)
                cb.setCookieBehavior(behavior)
                cb.setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NONE)
            }
            sessions.forEach { (tid, session) ->
                val tabDesktop = tabs.firstOrNull { it.id == tid }?.desktopMode == true
                session.settings.userAgentOverride = if (!tabDesktop && fingerprint.customUserAgent.isNotBlank()) {
                    fingerprint.customUserAgent
                } else {
                    null
                }
            }
            if (extensionConfig?.optJSONObject("config")?.toString() != payload.optJSONObject("config")?.toString()) {
                payload.put("revision", ++configRevision)
                extensionConfig = payload
                nativePort?.postMessage(payload)
            }
        }
    }

    private fun commandPort(tabId: String, message: JSONObject): WebExtension.Port? {
        val documentId = message.optString("documentId")
        return imageDocumentPorts[tabId to documentId] ?: contentPorts[tabId]
    }

    fun sendTabCommand(command: String, tabId: String, extras: JSONObject.() -> Unit = {}) {
        val msg = JSONObject().apply {
            put("type", "tabCommand")
            put("command", command)
            extras()
        }
        runOnMain {
            commandPort(tabId, msg)?.let { runCatching { it.postMessage(msg) } }
        }
    }

    suspend fun requestTabCommand(
        command: String,
        tabId: String,
        timeoutMs: Long = 4500L,
        extras: JSONObject.() -> Unit = {},
    ): JSONObject? = withTimeoutOrNull(timeoutMs) {
        val maxAttempts = 3
        for (attempt in 0 until maxAttempts) {
            currentCoroutineContext().ensureActive()
            val reqId = "req-${UUID.randomUUID()}"
            val deferred = CompletableDeferred<JSONObject>()
            val pending = PendingTabCommand(deferred)
            val msg = JSONObject().apply {
                put("type", "tabCommand")
                put("command", command)
                put("requestId", reqId)
                extras()
            }
            var shouldRetry = false
            try {
                if (commandPort(tabId, msg) == null) {
                    val waiter = portWaiters.getOrPut(tabId) { CompletableDeferred() }
                    commandPort(tabId, msg)?.let { waiter.complete(it) }
                    try {
                        waiter.await()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        shouldRetry = true
                    }
                }
                if (!shouldRetry) {
                    pendingTabCommands[reqId] = pending
                    runOnMain {
                        val port = commandPort(tabId, msg)
                        if (port == null) {
                            deferred.complete(JSONObject().put("_disconnected", true))
                        } else {
                            pending.port = port
                            if (runCatching { port.postMessage(msg) }.isFailure) {
                                deferred.complete(JSONObject().put("_disconnected", true))
                            }
                        }
                    }
                    val result = try {
                        deferred.await()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        JSONObject().put("_disconnected", true)
                    }
                    if (!result.optBoolean("_disconnected", false)) {
                        return@withTimeoutOrNull result
                    }
                    shouldRetry = true
                }
            } finally {
                pendingTabCommands.remove(reqId)
                portWaiters[tabId]?.takeIf { it.isCompleted }?.let { portWaiters.remove(tabId, it) }
            }
            if (shouldRetry && attempt < maxAttempts - 1) {
                delay(200L)
            }
        }
        null
    }

    fun updateSitePermissions(perms: List<SitePermissionEntry>) {
        latestSitePermissions = perms.associateBy { it.host.lowercase() }
    }

    fun getOrCreateSession(
        tab: BrowserTabState,
        fingerprint: FingerprintConfig,
    ): GeckoSession {
        lastKnownTabs[tab.id] = tab
        lastKnownFingerprint = fingerprint
        sessions[tab.id]?.let { existing ->
            if (existing.isOpen && tab.id !in deadSessions) {
                if (!tab.sleeping && !tab.frozen) runCatching { existing.setActive(true) }
                markVisible(tab.id, existing)
                return existing
            }
            sessions.remove(tab.id, existing)
            runCatching { existing.close() }
            deadSessions.remove(tab.id)
        }
        return createSessionInternal(tab, fingerprint, openImmediately = true)
    }

    /** Creates an unopened session for `NavigationDelegate.onNewSession` (GeckoView opens it itself). */
    fun createPopupSession(
        tab: BrowserTabState,
        fingerprint: FingerprintConfig,
    ): GeckoSession = createSessionInternal(tab, fingerprint, openImmediately = false)

    fun ensureActiveTabHealthy(tab: BrowserTabState, fingerprint: FingerprintConfig): Boolean {
        lastKnownTabs[tab.id] = tab
        lastKnownFingerprint = fingerprint
        var recreated = false
        runOnMain {
            if (disposed) return@runOnMain
            ensureExtensionAttached()
            val existing = sessions[tab.id]
            if (existing == null || !existing.isOpen || tab.id in deadSessions) {
                sessions.remove(tab.id)?.let { stale -> runCatching { stale.close() } }
                deadSessions.remove(tab.id)
                pendingLoads.remove(tab.id)
                cancelLoadWatchdog(tab.id)
                loadPhases.remove(tab.id)
                pendingOnlineRetries.remove(tab.id)
                portWaiters.remove(tab.id)?.cancel()
                contentPorts.remove(tab.id)
                imageDocumentPorts.keys.removeAll { it.first == tab.id }
                createSessionInternal(tab, fingerprint, openImmediately = true)
                onSessionRecreated?.invoke(tab.id)
                recreated = true
            } else {
                runCatching {
                    existing.setPriorityHint(GeckoSession.PRIORITY_HIGH)
                    existing.setActive(true)
                    existing.setFocused(true)
                }
                visibleTabId = tab.id
                runCatching { runtime.webExtensionController.setTabActive(existing, true) }
            }
        }
        return recreated
    }

    private fun ensureExtensionAttached() {
        runCatching { runtime.webExtensionController.enableExtensionProcessSpawning() }
        if (installedExtension == null) {
            installBuiltInExtension(runtime)
        } else if (nativePort == null) {
            attachExtension(installedExtension!!)
        }
    }

    private fun isMandatoryProxyFor(url: String?, incognito: Boolean, incognitoProxyEnabled: Boolean = true): Boolean {
        val host = url?.let { runCatching { Uri.parse(it).host.orEmpty().lowercase() }.getOrDefault("") }.orEmpty()
        if (host.isNotBlank()) {
            val matchedRule = lastSyncedSiteRules.firstOrNull { rule ->
                rule.enabled && domainMatchesPatternApex(host, rule.domainPattern)
            }
            if (matchedRule != null) {
                val prof = lastSyncedProxyProfiles.firstOrNull { it.id == matchedRule.proxyProfileId }
                return prof != null && prof.protocol.name != "DIRECT" && prof.host.isNotBlank() && prof.port > 0
            }
        }
        if (incognito && incognitoProxyEnabled) {
            val inc = lastSyncedIncogProxy
            if (inc != null && inc.protocol.name != "DIRECT" && inc.host.isNotBlank() && inc.port > 0) return true
        }
        val gl = lastSyncedGlobalProxy
        return gl != null && gl.protocol.name != "DIRECT" && gl.host.isNotBlank() && gl.port > 0
    }

    private fun runWhenProxyReady(
        tabId: String,
        urlHint: String?,
        incognito: Boolean,
        incognitoProxyEnabled: Boolean = true,
        action: () -> Unit,
    ) {
        val task = Runnable { action() }
        val needsGate = hasActiveProxyConfig && appliedConfigRevision != configRevision
        if (!needsGate) {
            task.run()
            return
        }
        pendingLoads[tabId] = task
        ensureExtensionAttached()
        extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
        mainHandler.postDelayed({
            if (pendingLoads[tabId] !== task) return@postDelayed
            if (appliedConfigRevision == configRevision) {
                pendingLoads.remove(tabId)
                task.run()
                return@postDelayed
            }
            if (!isMandatoryProxyFor(urlHint, incognito, incognitoProxyEnabled)) {
                pendingLoads.remove(tabId)
                task.run()
                return@postDelayed
            }
            // Retry extension spawning/attach once before failing closed so mandatory VPN/proxy never leaks direct
            ensureExtensionAttached()
            extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
            mainHandler.postDelayed({
                if (pendingLoads[tabId] !== task) return@postDelayed
                pendingLoads.remove(tabId)
                if (appliedConfigRevision == configRevision) {
                    task.run()
                } else {
                    Log.w(TAG, "Blocked unproxied load for $tabId ($urlHint): proxy config not applied")
                    onLoadError?.invoke(
                        tabId,
                        urlHint,
                        "Маршрут прокси ещё не инициализирован. Повторите загрузку.",
                        true,
                    )
                }
            }, 1200L)
        }, PROXY_READY_TIMEOUT_MS)
    }

    private fun cancelLoadWatchdog(tabId: String) {
        loadWatchdogs.remove(tabId)?.let { mainHandler.removeCallbacks(it) }
    }

    private fun scheduleLoadWatchdog(tabId: String, url: String) {
        cancelLoadWatchdog(tabId)
        val phase = loadPhases[tabId]
        if (!shouldArmPreCommitWatchdog(phase)) return
        val seq = phase!!.seq
        val attempt = loadRetryCounts[tabId to url] ?: 0
        val timeoutMs = computeWatchdogTimeoutMs(attempt)
        val watchdog = Runnable {
            loadWatchdogs.remove(tabId)
            if (disposed || !appInForeground) return@Runnable
            val curPhase = loadPhases[tabId]
            if (curPhase == null || curPhase.seq != seq) return@Runnable
            val curAttempt = loadRetryCounts[tabId to url] ?: 0
            when (val decision = decideWatchdogRetry(curPhase, isNetworkOnline, curAttempt)) {
                is AutoRetryDecision.Retry -> {
                    loadRetryCounts[tabId to url] = decision.nextAttempt
                    Log.w(TAG, "Load watchdog triggered for $tabId ($url), attempt=${decision.nextAttempt}")
                    if (decision.bumpEpoch) bumpNetworkEpoch("load-watchdog")
                    onLoadRetryAttempt?.invoke(tabId, url, decision.nextAttempt, decision.maxAttempts, decision.reason)
                    loadUrl(
                        tabId = tabId,
                        url = url,
                        replaceHistory = true,
                        bypassCache = decision.bypassCache,
                        forceRecycleSession = decision.recycleSession,
                    )
                }
                is AutoRetryDecision.DeferUntilOnline -> {
                    pendingOnlineRetries[tabId] = url
                    onLoadRetryAttempt?.invoke(tabId, url, 1, MAX_AUTO_LOAD_RETRIES, decision.reason)
                }
                AutoRetryDecision.None -> Unit
            }
        }
        loadWatchdogs[tabId] = watchdog
        mainHandler.postDelayed(watchdog, timeoutMs)
    }

    private fun handleSessionDeath(tab: BrowserTabState, deadSession: GeckoSession, reason: String) {
        Log.w(TAG, "Session ${tab.id} died ($reason)")
        deadSessions.add(tab.id)
        pendingLoads.remove(tab.id)
        mainHandler.post { onWebPromptDismissedByTab?.invoke(tab.id) }
        cancelLoadWatchdog(tab.id)
        loadPhases.remove(tab.id)
        pendingOnlineRetries.remove(tab.id)
        portWaiters.remove(tab.id)?.cancel()
        contentPorts.remove(tab.id)
        imageDocumentPorts.keys.removeAll { it.first == tab.id }
        if (sessions[tab.id] === deadSession) {
            sessions.remove(tab.id)
        }
        runCatching { deadSession.close() }
        // Never spin up replacement sessions/processes while app is backgrounded (Telegram, Doze)
        if (appInForeground && visibleTabId == tab.id && !disposed) {
            mainHandler.post {
                if (disposed || !appInForeground || visibleTabId != tab.id) return@post
                val curTab = lastKnownTabs[tab.id] ?: tab
                if (sessions[tab.id] == null) {
                    deadSessions.remove(tab.id)
                    createSessionInternal(curTab, lastKnownFingerprint, openImmediately = true)
                    onSessionRecreated?.invoke(tab.id)
                }
            }
        }
    }

    private fun createSessionInternal(
        tab: BrowserTabState,
        fingerprint: FingerprintConfig,
        openImmediately: Boolean,
        skipInitialLoad: Boolean = false,
    ): GeckoSession {
        deadSessions.remove(tab.id)
        lastKnownTabs[tab.id] = tab
        lastKnownFingerprint = fingerprint

        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(tab.incognito)
            .apply {
                if (!tab.incognito && tab.profileId.isNotBlank()) {
                    contextId(tab.profileId)
                }
            }
            .userAgentMode(
                if (tab.desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(
                if (tab.desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            )
            .apply {
                if (!tab.desktopMode && fingerprint.customUserAgent.isNotBlank()) {
                    userAgentOverride(fingerprint.customUserAgent)
                }
            }
            .suspendMediaWhenInactive(true)
            .build()

        val session = GeckoSession(sessionSettings)
        var lastDocumentUrl = tab.url
        var slowScriptTracker: SlowScriptTracker? = null

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                val reqUri = request.uri ?: return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                val isOfflineLoopback = OfflinePageHttpServer.isOfflineUrl(reqUri)
                val copyFile = offlineTabFiles[tab.id]
                if (copyFile != null && !request.isDirectNavigation) {
                    if (request.hasUserGesture &&
                        (reqUri.startsWith("http://", ignoreCase = true) || reqUri.startsWith("https://", ignoreCase = true)) &&
                        !isOfflineLoopback
                    ) {
                        mainHandler.post { onOfflineLink?.invoke(tab.id, reqUri) }
                    }
                    val localUri = offlineTabUrls[tab.id] ?: Uri.fromFile(copyFile).toString()
                    if (reqUri.substringBefore('#') != localUri) return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (isOfflineLoopback) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                val isHttpUrl = reqUri.startsWith("http://", true) || reqUri.startsWith("https://", true)
                if (isHttpUrl) {
                    val host = runCatching { Uri.parse(reqUri).host.orEmpty().lowercase() }.getOrDefault("")
                    var matchedFastHost: String? = null
                    var candidate = host
                    while (candidate.isNotEmpty()) {
                        if (candidate in fastBlockedHosts) {
                            matchedFastHost = candidate
                            break
                        }
                        val dot = candidate.indexOf('.')
                        candidate = if (dot >= 0) candidate.substring(dot + 1) else ""
                    }
                    if (matchedFastHost != null) {
                        val event = BlockedTrackerEvent(
                            id = "blk-${SystemClock.elapsedRealtimeNanos()}",
                            domain = host,
                            url = reqUri,
                            rule = "||$matchedFastHost^",
                            engine = "AdGuard",
                        )
                        onAdsBlocked?.invoke(listOf(event), 1)
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    if (hasComplexCustomAdblock) {
                        val decision = RustBridge.checkAdblock(reqUri, lastDocumentUrl, "document")
                        if (decision.blocked) {
                            val event = BlockedTrackerEvent(
                                id = "blk-${SystemClock.elapsedRealtimeNanos()}",
                                domain = host,
                                url = reqUri,
                                rule = decision.matchedRule.orEmpty(),
                                engine = decision.engine,
                            )
                            onAdsBlocked?.invoke(listOf(event), 1)
                            return GeckoResult.fromValue(AllowOrDeny.DENY)
                        }
                    }
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (url?.startsWith("http", ignoreCase = true) == true && !OfflinePageHttpServer.isOfflineUrl(url)) {
                    lastDocumentUrl = url
                    lastKnownTabs[tab.id] = (lastKnownTabs[tab.id] ?: tab).copy(url = url)
                    if (sessionStartedSeq[tab.id] == (sessionLoadSeq[tab.id] ?: 0L)) {
                        val seq = sessionLoadSeq[tab.id] ?: 0L
                        loadPhases[tab.id] = onDocumentCommitted(loadPhases[tab.id], url)
                            ?: PageLoadPhaseState(seq = seq, url = url, committed = true)
                        cancelLoadWatchdog(tab.id)
                        loadRetryCounts.keys.removeAll { it.first == tab.id }
                        pendingOnlineRetries.remove(tab.id)
                    }
                    onPageNavigated?.invoke(tab.id, url, null)
                    if (hasComplexCustomAdblock) {
                        uploadStagingExecutor.execute {
                            val css = RustBridge.cosmeticCssForUrl(url)
                            if (css.isNotBlank() && css != lastGlobalCosmeticCss) {
                                sendTabCommand("applyCosmeticCss", tab.id) { put("css", css) }
                            }
                        }
                    }
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                onHistoryStateChanged?.invoke(tab.id, canGoBack, null)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                onHistoryStateChanged?.invoke(tab.id, null, canGoForward)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val child = onNewTabSession?.invoke(tab.id, uri, tab.incognito) ?: return null
                return GeckoResult.fromValue(child)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                cancelLoadWatchdog(tab.id)
                loadPhases.remove(tab.id)
                val isHttp = uri?.startsWith("http", ignoreCase = true) == true &&
                    !OfflinePageHttpServer.isOfflineUrl(uri)
                val curAttempt = if (uri != null) loadRetryCounts[tab.id to uri] ?: 0 else 0
                val retryDecision = decideLoadErrorRetry(
                    errorCode = error.code,
                    errorCategory = error.category,
                    isHttp = isHttp,
                    appInForeground = appInForeground,
                    isNetworkOnline = isNetworkOnline,
                    currentAttempt = curAttempt,
                )
                if (uri != null && retryDecision is AutoRetryDecision.Retry) {
                    loadRetryCounts[tab.id to uri] = retryDecision.nextAttempt
                    mainHandler.postDelayed({
                        if (disposed || sessions[tab.id] !== session) return@postDelayed
                        if (!isNetworkOnline) {
                            pendingOnlineRetries[tab.id] = uri
                            onLoadError?.invoke(
                                tab.id,
                                uri,
                                "Нет подключения к сети. Страница загрузится автоматически при восстановлении связи.",
                                false,
                            )
                            return@postDelayed
                        }
                        if (retryDecision.bumpEpoch) bumpNetworkEpoch("auto-retry-${retryDecision.nextAttempt}")
                        onLoadRetryAttempt?.invoke(
                            tab.id,
                            uri,
                            retryDecision.nextAttempt,
                            retryDecision.maxAttempts,
                            retryDecision.reason,
                        )
                        loadUrl(
                            tabId = tab.id,
                            url = uri,
                            replaceHistory = true,
                            bypassCache = retryDecision.bypassCache,
                            forceRecycleSession = retryDecision.recycleSession,
                        )
                    }, retryDecision.delayMs)
                    return GeckoResult.fromValue(null)
                }
                if (uri != null && retryDecision is AutoRetryDecision.DeferUntilOnline) {
                    pendingOnlineRetries[tab.id] = uri
                    onLoadError?.invoke(
                        tab.id,
                        uri,
                        "Нет подключения к сети. Страница загрузится автоматически при восстановлении связи.",
                        false,
                    )
                    return GeckoResult.fromValue(null)
                }

                val isSecurityErr = error.category == WebRequestError.ERROR_CATEGORY_SECURITY ||
                    error.code == WebRequestError.ERROR_SECURITY_SSL ||
                    error.code == WebRequestError.ERROR_SECURITY_BAD_CERT ||
                    error.code == WebRequestError.ERROR_HTTPS_ONLY
                // Never downgrade HSTS errors or first-attempt TLS resets; only fallback after retries exhausted
                if (isSecurityErr &&
                    error.code != WebRequestError.ERROR_BAD_HSTS_CERT &&
                    uri != null &&
                    uri.startsWith("https://", ignoreCase = true)
                ) {
                    val now = SystemClock.elapsedRealtime()
                    val key = tab.id to uri
                    val prevAttempt = httpsFallbackAttempted[key]
                    if (prevAttempt == null || now - prevAttempt > 15_000L) {
                        httpsFallbackAttempted[key] = now
                        val httpUrl = "http://" + uri.substring(8)
                        val reason = when (error.code) {
                            WebRequestError.ERROR_SECURITY_BAD_CERT -> "неверный сертификат"
                            WebRequestError.ERROR_HTTPS_ONLY -> "HTTPS недоступен"
                            else -> "ошибка TLS"
                        }
                        mainHandler.post {
                            onInsecureFallback?.invoke(tab.id, uri, httpUrl, reason)
                            if (sessions[tab.id] == session && session.isOpen) {
                                session.load(
                                    GeckoSession.Loader()
                                        .uri(httpUrl)
                                        .flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY)
                                )
                            }
                        }
                        return GeckoResult.fromValue(null)
                    }
                }
                val isProxy = error.category == WebRequestError.ERROR_CATEGORY_PROXY
                val msg = when {
                    isProxy -> "Прокси недоступен или отклонил соединение (${error.code})"
                    error.category == WebRequestError.ERROR_CATEGORY_NETWORK ->
                        "Ошибка сети при загрузке страницы (${error.code})"
                    error.category == WebRequestError.ERROR_CATEGORY_SECURITY ->
                        "Ошибка защищённого соединения TLS (${error.code})"
                    else -> "Не удалось открыть страницу (${error.code})"
                }
                if (isHttp) {
                    onLoadError?.invoke(tab.id, uri, msg, isProxy)
                }
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                val curSeq = sessionLoadSeq[tab.id] ?: 0L
                val prevStarted = sessionStartedSeq[tab.id] ?: -1L
                val activeSeq = if (prevStarted == curSeq) curSeq + 1L else curSeq
                sessionLoadSeq[tab.id] = activeSeq
                sessionStartedSeq[tab.id] = activeSeq
                pendingOnlineRetries.remove(tab.id)
                val baseUrl = url.substringBefore('#')
                val previousBase = lastPageBaseUrls.put(tab.id, baseUrl)
                if (previousBase != baseUrl) {
                    contentPorts.remove(tab.id)
                    imageDocumentPorts.keys.removeAll { it.first == tab.id }
                }
                onPdfPageDetected?.invoke(tab.id, false)
                if (url.startsWith("http", ignoreCase = true) && !OfflinePageHttpServer.isOfflineUrl(url)) {
                    loadPhases[tab.id] = PageLoadPhaseState(seq = activeSeq, url = url)
                    scheduleLoadWatchdog(tab.id, url)
                    onPageStarted?.invoke(tab.id, url)
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                cancelLoadWatchdog(tab.id)
                loadPhases.remove(tab.id)
                val curSeq = sessionLoadSeq[tab.id] ?: 0L
                val startedSeq = sessionStartedSeq[tab.id] ?: 0L
                if (success) {
                    loadRetryCounts.keys.removeAll { it.first == tab.id }
                    pendingOnlineRetries.remove(tab.id)
                    onPageLoaded?.invoke(tab.id)
                    onProgressChanged?.invoke(tab.id, 100)
                    runCatching {
                        session.isPdfJs().accept(
                            { isPdf -> mainHandler.post { onPdfPageDetected?.invoke(tab.id, isPdf == true) } },
                            { _ -> mainHandler.post { onPdfPageDetected?.invoke(tab.id, false) } },
                        )
                    }
                } else if (startedSeq == curSeq) {
                    onPageLoadCancelled?.invoke(tab.id)
                    onProgressChanged?.invoke(tab.id, 100)
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                val (nextPhase, action) = onNavigationProgress(loadPhases[tab.id], progress)
                if (nextPhase != null) loadPhases[tab.id] = nextPhase
                when (action) {
                    WatchdogAction.CANCEL -> cancelLoadWatchdog(tab.id)
                    WatchdogAction.RESCHEDULE -> {
                        if (loadWatchdogs.containsKey(tab.id) && nextPhase != null) {
                            scheduleLoadWatchdog(tab.id, nextPhase.url)
                        }
                    }
                    WatchdogAction.KEEP -> Unit
                }
                onProgressChanged?.invoke(tab.id, progress)
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                if (offlineTabFiles.containsKey(tab.id) || offlineTabUrls.containsKey(tab.id)) {
                    return
                }
                onSecurityChanged?.invoke(tab.id, securityInfo.isSecure, securityInfo.isException, securityInfo.host)
            }

            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState,
            ) {
                // Keep in-memory session state for all tabs (including incognito across brief backgrounding),
                // but persist to disk ONLY for non-incognito tabs.
                savedSessionStates[tab.id] = sessionState
                if (!tab.incognito) {
                    onSessionStateSaved?.invoke(tab.id, sessionState.toString())
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) {
                mainHandler.post { onCloseTabRequested?.invoke(tab.id) }
            }

            override fun onKill(session: GeckoSession) {
                handleSessionDeath(tab, session, "onKill")
            }

            override fun onCrash(session: GeckoSession) {
                handleSessionDeath(tab, session, "onCrash")
            }

            override fun onSlowScript(session: GeckoSession, scriptFileName: String): GeckoResult<SlowScriptResponse> {
                val (nextTracker, shouldStop) = nextSlowScriptDecision(
                    slowScriptTracker,
                    SystemClock.elapsedRealtime(),
                )
                slowScriptTracker = nextTracker
                return if (shouldStop) {
                    Log.w(TAG, "Stopping slow script in ${tab.id}: $scriptFileName")
                    GeckoResult.fromValue(SlowScriptResponse.STOP)
                } else {
                    Log.w(
                        TAG,
                        "Allowing slow script to continue in ${tab.id} (${nextTracker.hits}): $scriptFileName",
                    )
                    GeckoResult.fromValue(SlowScriptResponse.CONTINUE)
                }
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                val curSeq = sessionLoadSeq[tab.id] ?: 0L
                loadPhases[tab.id] = onContentVisiblyRendered(loadPhases[tab.id])
                    ?: PageLoadPhaseState(seq = curSeq, url = lastDocumentUrl, committed = true, painted = true)
                cancelLoadWatchdog(tab.id)
                loadRetryCounts.keys.removeAll { it.first == tab.id }
                pendingOnlineRetries.remove(tab.id)
                onFirstPaint?.invoke(tab.id)
            }

            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    onPageNavigated?.invoke(tab.id, "", title)
                }
            }

            override fun onContextMenu(
                session: GeckoSession,
                screenX: Int,
                screenY: Int,
                element: GeckoSession.ContentDelegate.ContextElement,
            ) {
                val src = element.srcUri
                val linkUri = element.linkUri?.takeIf {
                    it.startsWith("http://", true) || it.startsWith("https://", true)
                }
                when (element.type) {
                    GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> {
                        if (src == null) return
                        // Prefer the document event, which identifies the actual element and its frame.
                        val eventTime = SystemClock.elapsedRealtime()
                        mainHandler.postDelayed({
                            if (visibleTabId != tab.id) return@postDelayed
                            val recent = lastContentContextImage
                            if (recent?.tabId == tab.id && recent.uri == src && recent.time >= eventTime - 500L) {
                                return@postDelayed
                            }
                            onLongPressImage?.invoke(tab.id, PointImageContextState(
                                imageId = "",
                                imageUrl = src,
                                alt = element.altText.orEmpty(),
                                linkUrl = linkUri,
                            ))
                        }, 180L)
                    }
                    GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO,
                    GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> {
                        if (src != null) {
                            val eventTime = SystemClock.elapsedRealtime()
                            mainHandler.postDelayed({
                                if (visibleTabId != tab.id) return@postDelayed
                                val recent = lastContentContextAudio
                                if (recent?.tabId == tab.id && recent.uri == src && recent.time >= eventTime - 500L) {
                                    return@postDelayed
                                }
                                onLongPressAudio?.invoke(src, element.title ?: "Аудио на странице")
                            }, 180L)
                        }
                    }
                    else -> {
                        if (linkUri != null) {
                            val eventTime = SystemClock.elapsedRealtime()
                            mainHandler.postDelayed({
                                if (visibleTabId != tab.id) return@postDelayed
                                val recent = lastContentContextLink
                                if (recent?.tabId == tab.id && recent.uri == linkUri && recent.time >= eventTime - 500L) {
                                    return@postDelayed
                                }
                                onLongPressLink?.invoke(
                                    tab.id,
                                    PointLinkContextState(
                                        url = linkUri,
                                        title = element.title.orEmpty(),
                                        text = element.linkText.orEmpty(),
                                    )
                                )
                            }, 160L)
                        }
                    }
                }
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                onPageLoadCancelled?.invoke(tab.id)
                val uri = response.uri
                if (uri.isNullOrBlank()) return
                val disp = response.headers["Content-Disposition"] ?: response.headers["content-disposition"]
                val filename = disp?.let {
                    Regex("filename\\*?=(?:UTF-8''|\"?)([^\";\\r\\n]+)", RegexOption.IGNORE_CASE)
                        .find(it)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
                }
                onExternalDownload?.invoke(uri, filename)
            }
        }

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback,
            ) {
                if (permissions == null) {
                    callback.reject()
                    return
                }
                val handler = onRequestAndroidPermissions
                if (handler != null) {
                    handler(permissions.map { it }.toTypedArray(), callback)
                } else {
                    callback.reject()
                }
            }

            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                val host = runCatching { Uri.parse(perm.uri).host.orEmpty().lowercase() }.getOrDefault("")
                val policy = latestSitePermissions[host]
                val explicitDecision = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> policy?.geolocation
                    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> policy?.notifications
                    else -> false
                }
                if (explicitDecision == true) {
                    return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                }
                if (explicitDecision == false) {
                    return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                }
                val handler = onContentPermissionRequest
                    ?: return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                val result = GeckoResult<Int>()
                val decided = AtomicBoolean(false)
                val (title, detail) = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION ->
                        "Доступ к геолокации" to "Сайт $host запрашивает ваше местоположение"
                    else ->
                        "Уведомления сайта" to "Сайт $host запрашивает разрешение на отправку уведомлений"
                }
                mainHandler.post {
                    handler(
                        ContentPermissionRequest(
                            id = "perm-${UUID.randomUUID()}",
                            host = host.ifBlank { perm.uri },
                            permissionType = perm.permission,
                            title = title,
                            detail = detail,
                            onDecision = { allowed ->
                                if (!decided.compareAndSet(false, true)) return@ContentPermissionRequest
                                runOnMain {
                                    result.complete(
                                        if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                                        else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                                    )
                                }
                            },
                        )
                    )
                }
                return result
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                val host = runCatching { Uri.parse(uri).host.orEmpty().lowercase() }.getOrDefault("")
                val policy = latestSitePermissions[host]
                val videoSource = video?.firstOrNull {
                    it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
                } ?: video?.firstOrNull()
                val audioSource = audio?.firstOrNull()
                val needsVideo = videoSource != null
                val needsAudio = audioSource != null
                if (!needsVideo && !needsAudio) {
                    callback.reject()
                    return
                }
                val alreadyAllowed = (!needsVideo || policy?.camera == true) &&
                    (!needsAudio || policy?.microphone == true)
                if (alreadyAllowed) {
                    callback.grant(videoSource, audioSource)
                    return
                }
                val handler = onMediaPermissionRequest
                if (handler == null) {
                    callback.reject()
                    return
                }
                val decided = AtomicBoolean(false)
                mainHandler.post {
                    handler(
                        MediaPermissionRequest(
                            id = "media-${UUID.randomUUID()}",
                            host = host.ifBlank { uri },
                            requestsCamera = needsVideo,
                            requestsMicrophone = needsAudio,
                            onDecision = { allowed ->
                                if (!decided.compareAndSet(false, true)) return@MediaPermissionRequest
                                runOnMain {
                                    if (allowed) callback.grant(videoSource, audioSource)
                                    else callback.reject()
                                }
                            },
                        )
                    )
                }
            }
        }

        session.selectionActionDelegate = object : GeckoSession.SelectionActionDelegate {
            override fun onShowActionRequest(
                session: GeckoSession,
                selection: GeckoSession.SelectionActionDelegate.Selection,
            ) {
                val txt = selection.text?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    activeSelection = selection
                    val rect = selection.screenRect
                    val isEditable = (selection.flags and GeckoSession.SelectionActionDelegate.FLAG_IS_EDITABLE) != 0
                    onTextSelectionChanged?.invoke(
                        ActiveTextSelection(
                            text = txt,
                            rectLeft = rect?.left ?: 0f,
                            rectTop = rect?.top ?: 0f,
                            rectRight = rect?.right ?: 0f,
                            rectBottom = rect?.bottom ?: 0f,
                            isEditable = isEditable,
                        )
                    )
                } else {
                    activeSelection = null
                    onTextSelectionChanged?.invoke(null)
                }
            }

            override fun onHideAction(session: GeckoSession, reason: Int) {
                activeSelection = null
                onTextSelectionChanged?.invoke(null)
            }
        }

        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onChoicePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(
                    prompt = prompt,
                    tabId = tab.id,
                    onUpdate = { reqId, safeComplete ->
                        buildChoicePromptRequest(reqId, tab.id, prompt, safeComplete)
                    },
                ) { reqId, safeComplete ->
                    buildChoicePromptRequest(reqId, tab.id, prompt, safeComplete)
                }

            override fun onDateTimePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.DateTimePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    val dtType = when (prompt.type) {
                        GeckoSession.PromptDelegate.DateTimePrompt.Type.TIME -> WebDateTimeType.TIME
                        GeckoSession.PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL -> WebDateTimeType.DATETIME_LOCAL
                        GeckoSession.PromptDelegate.DateTimePrompt.Type.MONTH -> WebDateTimeType.MONTH
                        GeckoSession.PromptDelegate.DateTimePrompt.Type.WEEK -> WebDateTimeType.WEEK
                        else -> WebDateTimeType.DATE
                    }
                    val defaultTitle = when (dtType) {
                        WebDateTimeType.DATE -> "Выберите дату"
                        WebDateTimeType.TIME -> "Выберите время"
                        WebDateTimeType.DATETIME_LOCAL -> "Выберите дату и время"
                        WebDateTimeType.MONTH -> "Выберите месяц"
                        WebDateTimeType.WEEK -> "Выберите неделю"
                    }
                    WebPromptRequest.DateTime(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: defaultTitle,
                        type = dtType,
                        defaultValue = prompt.defaultValue.orEmpty(),
                        minValue = prompt.minValue.orEmpty(),
                        maxValue = prompt.maxValue.orEmpty(),
                        stepValue = prompt.stepValue.orEmpty(),
                        onConfirm = { value -> safeComplete { prompt.confirm(value) } },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onColorPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ColorPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.Color(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Выберите цвет",
                        defaultValue = prompt.defaultValue?.takeIf { it.isNotBlank() } ?: "#155b5d",
                        predefinedValues = prompt.predefinedValues
                            ?.mapNotNull { normalizeHexColor(it) }
                            ?.distinct()
                            .orEmpty(),
                        onConfirm = { hex -> safeComplete { prompt.confirm(hex) } },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.Alert(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Сообщение страницы",
                        message = prompt.message.orEmpty(),
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.Confirm(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Подтверждение",
                        message = prompt.message.orEmpty(),
                        onConfirm = { positive ->
                            safeComplete {
                                prompt.confirm(
                                    if (positive) GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE
                                    else GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE
                                )
                            }
                        },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onTextPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.TextInput(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Запрос страницы",
                        message = prompt.message.orEmpty(),
                        defaultValue = prompt.defaultValue.orEmpty(),
                        onConfirm = { text -> safeComplete { prompt.confirm(text) } },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onAuthPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AuthPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    val opts = prompt.authOptions
                    val flags = opts.flags
                    val isProxy = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PROXY) != 0
                    val onlyPassword = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0
                    val previousFailed = (flags and GeckoSession.PromptDelegate.AuthPrompt.AuthOptions.Flags.PREVIOUS_FAILED) != 0
                    WebPromptRequest.Auth(
                        id = reqId,
                        tabId = tab.id,
                        title = prompt.title?.takeIf { it.isNotBlank() }
                            ?: if (isProxy) "Авторизация прокси" else "Вход на сайт",
                        message = prompt.message.orEmpty(),
                        hostUri = opts.uri.orEmpty(),
                        isProxy = isProxy,
                        onlyPassword = onlyPassword,
                        previousFailed = previousFailed,
                        initialUsername = opts.username.orEmpty(),
                        initialPassword = opts.password.orEmpty(),
                        onConfirmPasswordOnly = { pwd -> safeComplete { prompt.confirm(pwd) } },
                        onConfirmCredentials = { user, pwd -> safeComplete { prompt.confirm(user, pwd) } },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onBeforeUnloadPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.AllowOrDenyPrompt(
                        id = reqId,
                        tabId = tab.id,
                        kind = WebAllowPromptKind.BEFORE_UNLOAD,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Покинуть страницу?",
                        message = "Внесённые изменения могут не сохраниться.",
                        targetUri = "",
                        onDecision = { allow ->
                            safeComplete { prompt.confirm(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
                        },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onRepostConfirmPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.RepostConfirmPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    WebPromptRequest.AllowOrDenyPrompt(
                        id = reqId,
                        tabId = tab.id,
                        kind = WebAllowPromptKind.REPOST_CONFIRM,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Повторить отправку формы?",
                        message = "При обновлении данные формы будут отправлены повторно.",
                        targetUri = "",
                        onDecision = { allow ->
                            safeComplete { prompt.confirm(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
                        },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onPopupPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.PopupPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchWebPrompt(prompt = prompt, tabId = tab.id) { reqId, safeComplete ->
                    val target = prompt.targetUri.orEmpty()
                    WebPromptRequest.AllowOrDenyPrompt(
                        id = reqId,
                        tabId = tab.id,
                        kind = WebAllowPromptKind.POPUP,
                        title = prompt.title?.takeIf { it.isNotBlank() } ?: "Всплывающее окно",
                        message = if (target.isNotBlank()) "Сайт пытается открыть новое окно: $target"
                        else "Сайт пытается открыть всплывающее окно.",
                        targetUri = target,
                        onDecision = { allow ->
                            safeComplete { prompt.confirm(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
                        },
                        onDismiss = { safeComplete { prompt.dismiss() } },
                    )
                }

            override fun onSharePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.SharePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val sharedContent = listOfNotNull(
                    prompt.text?.takeIf { it.isNotBlank() },
                    prompt.uri?.takeIf { it.isNotBlank() },
                ).joinToString("\n")
                if (sharedContent.isBlank()) {
                    return GeckoResult.fromValue(
                        prompt.confirm(GeckoSession.PromptDelegate.SharePrompt.Result.ABORT)
                    )
                }
                val launched = runCatching {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        prompt.title?.takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                        putExtra(Intent.EXTRA_TEXT, sharedContent)
                    }
                    context.startActivity(
                        Intent.createChooser(sendIntent, prompt.title?.takeIf { it.isNotBlank() } ?: "Поделиться")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.isSuccess
                val status = if (launched) GeckoSession.PromptDelegate.SharePrompt.Result.SUCCESS
                else GeckoSession.PromptDelegate.SharePrompt.Result.FAILURE
                return GeckoResult.fromValue(prompt.confirm(status))
            }

            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                val completed = AtomicBoolean(false)
                val allowMultiple = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE
                val mimeTypes = normalizeMimeTypesForPicker(prompt.mimeTypes)
                val promptTitle = prompt.title?.takeIf { it.isNotBlank() }
                    ?: if (mimeTypes.all { it.startsWith("image/", ignoreCase = true) }) "Выбор фотографий" else "Прикрепить файл"

                val handler = onFilePromptRequest
                if (handler == null) {
                    result.complete(prompt.dismiss())
                    return result
                }

                mainHandler.post {
                    handler(
                        WebFilePromptRequest(
                            id = "fp-${UUID.randomUUID()}",
                            title = promptTitle,
                            allowMultiple = allowMultiple,
                            mimeTypes = mimeTypes,
                            captureMode = prompt.capture,
                            onComplete = { uris ->
                                if (!completed.compareAndSet(false, true)) return@WebFilePromptRequest
                                if (uris.isNullOrEmpty()) {
                                    runOnMain { result.complete(prompt.dismiss()) }
                                } else {
                                    uploadStagingExecutor.execute {
                                        val staged = stageUrisForWebUpload(uris)
                                        runOnMain {
                                            if (staged.isEmpty()) {
                                                result.complete(prompt.dismiss())
                                            } else if (!allowMultiple) {
                                                result.complete(prompt.confirm(context, staged.first()))
                                            } else {
                                                result.complete(prompt.confirm(context, staged.toTypedArray()))
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    )
                }
                return result
            }
        }

        sessions[tab.id] = session
        installedExtension?.let { attachContentDelegate(it, tab.id, session) }
        if (openImmediately) {
            session.open(runtime)
            if (!skipInitialLoad) {
                val offlineFile = offlineTabFiles[tab.id]
                val offlineHtml = offlineTabHtml[tab.id]
                val restoredState = savedSessionStates[tab.id]
                    ?: if (!tab.incognito) {
                        val raw = tab.savedSessionState?.takeIf { it.isNotBlank() }
                            ?: loadPersistedSessionState?.invoke(tab.id)
                        raw?.let { runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull() }
                    } else null
                if (restoredState != null) savedSessionStates[tab.id] = restoredState
                when {
                    offlineFile != null -> session.loadUri(registerOfflineFileUrl(tab.id, offlineFile))
                    offlineHtml != null -> runCatching { registerOfflineHtmlUrl(tab.id, offlineHtml) }
                        .fold(
                            onSuccess = { session.loadUri(it) },
                            onFailure = { session.load(GeckoSession.Loader().data(offlineHtml, "text/html")) },
                        )
                    tab.sleeping || tab.frozen -> session.setActive(false)
                    restoredState != null -> {
                        val restoreUrl = tab.url.takeIf { it.startsWith("http", true) }
                        runWhenProxyReady(tab.id, restoreUrl, tab.incognito, tab.incognitoProxyEnabled) {
                            if (sessions[tab.id] === session && session.isOpen) {
                                session.restoreState(restoredState)
                            }
                        }
                    }
                    tab.url.startsWith("http", ignoreCase = true) -> loadUrl(tab.id, tab.url)
                }
            }
            markVisible(tab.id, session)
        }
        return session
    }

    private fun mapGeckoChoices(
        raw: Array<out GeckoSession.PromptDelegate.ChoicePrompt.Choice>?,
    ): List<WebChoiceOption> {
        if (raw == null || raw.isEmpty()) return emptyList()
        return raw.map { choice ->
            val children = mapGeckoChoices(choice.items)
            WebChoiceOption(
                id = choice.id.orEmpty(),
                label = choice.label.orEmpty(),
                disabled = choice.disabled,
                selected = choice.selected,
                separator = choice.separator,
                children = children,
                isGroup = choice.items != null,
            )
        }
    }

    private fun buildChoicePromptRequest(
        reqId: String,
        tabId: String,
        prompt: GeckoSession.PromptDelegate.ChoicePrompt,
        safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit,
    ): WebPromptRequest.Choice {
        val choiceType = when (prompt.type) {
            GeckoSession.PromptDelegate.ChoicePrompt.Type.MENU -> WebChoiceType.MENU
            GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE -> WebChoiceType.MULTIPLE
            else -> WebChoiceType.SINGLE
        }
        return WebPromptRequest.Choice(
            id = reqId,
            tabId = tabId,
            title = prompt.title?.takeIf { it.isNotBlank() } ?: "Выберите вариант",
            message = prompt.message.orEmpty(),
            type = choiceType,
            choices = mapGeckoChoices(prompt.choices),
            onConfirmSingle = { choiceId -> safeComplete { prompt.confirm(choiceId) } },
            onConfirmMultiple = { ids -> safeComplete { prompt.confirm(ids.toTypedArray()) } },
            onDismiss = { safeComplete { prompt.dismiss() } },
        )
    }

    private fun dispatchWebPrompt(
        prompt: GeckoSession.PromptDelegate.BasePrompt,
        tabId: String,
        onUpdate: ((reqId: String, safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit) -> WebPromptRequest)? = null,
        buildRequest: (reqId: String, safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit) -> WebPromptRequest,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val completed = AtomicBoolean(false)
        val reqId = "wp-${UUID.randomUUID()}"

        val safeComplete: (() -> GeckoSession.PromptDelegate.PromptResponse) -> Unit = { responseProvider ->
            if (completed.compareAndSet(false, true)) {
                runOnMain {
                    if (!prompt.isComplete) {
                        result.complete(responseProvider())
                    }
                }
            }
        }

        val handler = onWebPromptRequest
        if (handler == null) {
            safeComplete { prompt.dismiss() }
            return result
        }

        prompt.setDelegate(object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(p: GeckoSession.PromptDelegate.BasePrompt) {
                completed.set(true)
                mainHandler.post { onWebPromptDismissed?.invoke(reqId) }
            }

            override fun onPromptUpdate(p: GeckoSession.PromptDelegate.BasePrompt) {
                if (completed.get() || p.isComplete || onUpdate == null) return
                val updated = onUpdate(reqId, safeComplete)
                mainHandler.post {
                    if (!completed.get() && !p.isComplete) {
                        onWebPromptRequest?.invoke(updated)
                    }
                }
            }
        })

        val request = buildRequest(reqId, safeComplete)
        mainHandler.post {
            if (!completed.get() && !prompt.isComplete) {
                handler(request)
            }
        }
        return result
    }

    private fun markVisible(tabId: String, session: GeckoSession) {
        if (session.isOpen) {
            runCatching { session.setPriorityHint(GeckoSession.PRIORITY_HIGH) }
        }
        if (visibleTabId != tabId && session.isOpen) {
            visibleTabId?.let { prevId ->
                sessions[prevId]?.takeIf { it.isOpen }?.let {
                    runCatching {
                        it.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
                        it.setActive(false)
                    }
                }
            }
            visibleTabId = tabId
            runCatching { runtime.webExtensionController.setTabActive(session, true) }
        }
    }

    private fun registerOfflineFileUrl(tabId: String, file: File): String =
        runCatching { offlineServer.registerFile(tabId, file) }
            .onSuccess { offlineTabUrls[tabId] = it }
            .getOrElse { Uri.fromFile(file).toString() }

    private fun registerOfflineHtmlUrl(tabId: String, bytes: ByteArray): String {
        val url = offlineServer.registerBytes(tabId, bytes)
        offlineTabUrls[tabId] = url
        return url
    }

    fun prepareOfflineFile(tabId: String, file: File) {
        offlineTabFiles[tabId] = file
    }

    fun prepareOfflineHtml(tabId: String, htmlContent: String) {
        offlineTabHtml[tabId] = htmlContent.toByteArray(Charsets.UTF_8)
    }

    fun openCachedPage(tabId: String, file: File) = runOnMain {
        contentPorts.remove(tabId)
        val targetUrl = registerOfflineFileUrl(tabId, file)
        sessions[tabId]?.load(GeckoSession.Loader().uri(targetUrl).flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY))
    }

    fun copyActiveSelection() {
        activeSelection?.let { sel ->
            val txt = sel.text?.trim().orEmpty()
            if (txt.isNotEmpty()) copyToClipboard("Выделенный текст", txt)
            sel.copy()
            sel.hide()
        }
        onTextSelectionChanged?.invoke(null)
    }

    fun pasteActiveSelection() {
        activeSelection?.paste()
        onTextSelectionChanged?.invoke(null)
    }

    fun selectAllActiveSelection() {
        activeSelection?.selectAll()
    }

    fun clearActiveSelection() {
        activeSelection?.unselect()
        activeSelection = null
        onTextSelectionChanged?.invoke(null)
    }

    fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean = false,
        tabHint: BrowserTabState? = null,
        fingerprintHint: FingerprintConfig? = null,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    ) = runOnMain {
        if (disposed) return@runOnMain
        if (tabHint != null) lastKnownTabs[tabId] = tabHint
        if (fingerprintHint != null) lastKnownFingerprint = fingerprintHint
        if (forceRecycleSession) {
            sessions.remove(tabId)?.let { stale -> runCatching { stale.close() } }
            deadSessions.remove(tabId)
            portWaiters.remove(tabId)?.cancel()
            contentPorts.remove(tabId)
            imageDocumentPorts.keys.removeAll { it.first == tabId }
            bumpNetworkEpoch("recycle-session")
        }
        var session = sessions[tabId]
        if (session == null || !session.isOpen || tabId in deadSessions) {
            sessions.remove(tabId)?.let { stale -> runCatching { stale.close() } }
            deadSessions.remove(tabId)
            val targetTab = (tabHint ?: lastKnownTabs[tabId] ?: BrowserTabState(id = tabId, profileId = "default", url = url))
                .copy(url = url, sleeping = false, frozen = false)
            session = createSessionInternal(
                tab = targetTab,
                fingerprint = fingerprintHint ?: lastKnownFingerprint,
                openImmediately = true,
                skipInitialLoad = true,
            )
            onSessionRecreated?.invoke(tabId)
        }
        val activeSession = session
        clearTabLoadTracking(tabId)
        val nextSeq = (sessionLoadSeq[tabId] ?: 0L) + 1L
        sessionLoadSeq[tabId] = nextSeq
        val effectiveTab = tabHint ?: lastKnownTabs[tabId]
        val isHttp = url.startsWith("http://", true) || url.startsWith("https://", true)
        runWhenProxyReady(
            tabId = tabId,
            urlHint = url,
            incognito = effectiveTab?.incognito ?: false,
            incognitoProxyEnabled = effectiveTab?.incognitoProxyEnabled ?: true,
        ) {
            dispatchSessionLoad(tabId, activeSession, url, replaceHistory, bypassCache, isHttp, nextSeq)
        }
    }

    private fun clearTabLoadTracking(tabId: String) {
        offlineTabFiles.remove(tabId)
        offlineTabUrls.remove(tabId)
        offlineTabHtml.remove(tabId)
        offlineServer.unregister(tabId)
        pendingLoads.remove(tabId)
        cancelLoadWatchdog(tabId)
        loadPhases.remove(tabId)
        pendingOnlineRetries.remove(tabId)
    }

    private fun dispatchSessionLoad(
        tabId: String,
        activeSession: GeckoSession,
        url: String,
        replaceHistory: Boolean,
        bypassCache: Boolean,
        isHttp: Boolean,
        seq: Long,
    ) {
        val current = sessions[tabId]
        if (current == activeSession && current.isOpen) {
            current.stop()
            current.setPriorityHint(GeckoSession.PRIORITY_HIGH)
            current.setActive(true)
            current.setFocused(true)
            val loader = GeckoSession.Loader().uri(url)
            var flags = 0
            if (replaceHistory) flags = flags or GeckoSession.LOAD_FLAGS_REPLACE_HISTORY
            if (bypassCache) flags = flags or GeckoSession.LOAD_FLAGS_BYPASS_CACHE
            if (flags != 0) loader.flags(flags)
            if (isHttp) {
                loadPhases[tabId] = PageLoadPhaseState(seq = seq, url = url)
                scheduleLoadWatchdog(tabId, url)
            }
            current.load(loader)
        }
    }

    fun goBack(tabId: String) = runOnMain { sessions[tabId]?.goBack() }
    fun goForward(tabId: String) = runOnMain { sessions[tabId]?.goForward() }
    fun stopLoading(tabId: String) = runOnMain {
        pendingLoads.remove(tabId)
        cancelLoadWatchdog(tabId)
        loadPhases.remove(tabId)
        pendingOnlineRetries.remove(tabId)
        sessions[tabId]?.stop()
    }

    fun readClipboardText(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }

    fun setDesktopMode(tabId: String, desktop: Boolean) {
        runOnMain {
            lastKnownTabs[tabId]?.let { lastKnownTabs[tabId] = it.copy(desktopMode = desktop) }
            sessions[tabId]?.let { s ->
                s.settings.userAgentMode = if (desktop) {
                    GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                } else {
                    GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                }
                s.settings.viewportMode = if (desktop) {
                    GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                } else {
                    GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                }
                s.settings.userAgentOverride = if (!desktop && lastKnownFingerprint.customUserAgent.isNotBlank()) {
                    lastKnownFingerprint.customUserAgent
                } else {
                    null
                }
                s.reload()
            }
        }
    }

    fun setTabSuspended(tabId: String, suspended: Boolean) {
        runOnMain {
            sessions[tabId]?.setActive(!suspended)
        }
    }

    fun suspendAndDiscardSession(tabId: String) {
        runOnMain {
            pendingLoads.remove(tabId)
            cancelLoadWatchdog(tabId)
            loadPhases.remove(tabId)
            pendingOnlineRetries.remove(tabId)
            portWaiters.remove(tabId)?.cancel()
            contentPorts.remove(tabId)
            imageDocumentPorts.keys.removeAll { it.first == tabId }
            sessions.remove(tabId)?.let { session ->
                runCatching {
                    if (session.isOpen) session.setActive(false)
                    session.close()
                }
            }
        }
    }

    fun closeTabSession(tabId: String, isIncognito: Boolean) {
        runOnMain {
            pendingLoads.remove(tabId)
            cancelLoadWatchdog(tabId)
            loadPhases.remove(tabId)
            pendingOnlineRetries.remove(tabId)
            loadRetryCounts.keys.removeAll { it.first == tabId }
            portWaiters.remove(tabId)?.cancel()
            deadSessions.remove(tabId)
            lastKnownTabs.remove(tabId)
            lastPageBaseUrls.remove(tabId)
            sessionLoadSeq.remove(tabId)
            sessionStartedSeq.remove(tabId)
            savedSessionStates.remove(tabId)
            httpsFallbackAttempted.keys.removeAll { it.first == tabId }
            contentPorts.remove(tabId)
            imageDocumentPorts.keys.removeAll { it.first == tabId }
            offlineTabFiles.remove(tabId)
            offlineTabUrls.remove(tabId)
            offlineTabHtml.remove(tabId)
            offlineServer.unregister(tabId)
            sessions.remove(tabId)?.close()
            onWebPromptDismissedByTab?.invoke(tabId)
        }
    }

    fun closeAllSessions() {
        runOnMain {
            val allIds = sessions.keys.toList()
            allIds.forEach { id ->
                pendingLoads.remove(id)
                cancelLoadWatchdog(id)
                loadPhases.remove(id)
                pendingOnlineRetries.remove(id)
                portWaiters.remove(id)?.cancel()
                contentPorts.remove(id)
                imageDocumentPorts.keys.removeAll { it.first == id }
                sessions.remove(id)?.let { s ->
                    runCatching {
                        if (s.isOpen) s.setActive(false)
                        s.close()
                    }
                }
            }
            onWebPromptDismissedByTab?.invoke("")
        }
    }

    fun clearProfileSessionContext(profileId: String) {
        if (profileId.isBlank()) return
        runOnMain {
            runCatching {
                runtime.storageController.clearDataForSessionContext(profileId)
            }
        }
    }

    fun clearSiteStorage(host: String) {
        runCatching {
            runtime.storageController.clearDataFromHost(host, StorageController.ClearFlags.ALL)
        }
    }

    fun clearSiteCacheOnly(host: String) {
        runCatching {
            runtime.storageController.clearDataFromHost(host, StorageController.ClearFlags.ALL_CACHES)
        }
    }

    fun clearSiteDataOnly(host: String) {
        runCatching {
            runtime.storageController.clearDataFromHost(host, StorageController.ClearFlags.SITE_DATA)
        }
    }

    fun clearAllGeckoCaches() {
        runCatching {
            runtime.storageController.clearData(StorageController.ClearFlags.ALL_CACHES)
        }
    }

    fun trimMemory(clearImageCache: Boolean = false, aggressive: Boolean = false) = runOnMain {
        if (disposed) return@runOnMain
        val trimMsg = JSONObject()
            .put("type", "tabCommand")
            .put("command", "trimMemory")
            .put("aggressive", aggressive)
        contentPorts.values.forEach { port ->
            runCatching { port.postMessage(trimMsg) }
        }
        val now = SystemClock.elapsedRealtime()
        httpsFallbackAttempted.entries.removeAll { now - it.value > FALLBACK_ENTRY_TTL_MS }
        loadRetryCounts.keys.removeAll { it.first !in sessions.keys }
        imageDocumentPorts.keys.removeAll { it.first !in sessions.keys }
        savedSessionStates.keys.removeAll { id ->
            id !in lastKnownTabs.keys || (aggressive && id != visibleTabId)
        }
        if (shouldClearLiveImageCache(clearImageCache, aggressive, appInForeground, hasActiveForegroundLoad())) {
            if (aggressive || now - lastImageCacheClearMs >= IMAGE_CACHE_TRIM_INTERVAL_MS) {
                lastImageCacheClearMs = now
                runCatching {
                    processRuntime?.storageController?.clearData(StorageController.ClearFlags.IMAGE_CACHE)
                }
            }
        }
    }

    fun shareLocalFile(file: File, mimeType: String, title: String = file.name) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(sendIntent, "Отправить файл")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun shareLink(title: String, url: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, url)
        }
        context.startActivity(
            Intent.createChooser(sendIntent, "Поделиться ссылкой")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun shareLocalImage(file: File, mimeType: String) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "image/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(sendIntent, "Поделиться изображением")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
    }

    fun addHomeScreenShortcut(title: String, url: String, profileId: String? = null, incognito: Boolean = false) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setClassName(context.packageName, "app.mbrowser.MainActivity")
            setPackage(context.packageName)
            if (!profileId.isNullOrBlank()) putExtra(EXTRA_SHORTCUT_PROFILE_ID, profileId)
            putExtra(EXTRA_SHORTCUT_INCOGNITO, incognito)
        }
        val shortcut = ShortcutInfoCompat.Builder(context, "mb-${url.hashCode()}")
            .setShortLabel(title.take(24).ifBlank { "MBrowser" })
            .setLongLabel(title.ifBlank { url })
            .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_compass))
            .setIntent(intent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }

    fun openInExternalBrowser(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(
            Intent.createChooser(intent, "Открыть в другом браузере")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun stageUrisForWebUpload(uris: List<Uri>): List<Uri> {
        val dir = File(context.cacheDir, "web_uploads").apply { mkdirs() }
        // Clean stale upload copies older than 2 hours
        val cutoff = System.currentTimeMillis() - 2 * 3600_000L
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }

        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull()
        val mimeMap = MimeTypeMap.getSingleton()
        return uris.mapIndexedNotNull { idx, uri ->
            runCatching {
                if (uri.scheme.equals("file", ignoreCase = true)) {
                    val srcPath = uri.path ?: return@mapIndexedNotNull null
                    val src = File(srcPath)
                    if (!src.isFile || src.length() == 0L) return@mapIndexedNotNull null
                    val srcParentCanonical = runCatching { src.parentFile?.canonicalPath }.getOrNull()
                    if (dirCanonical != null && srcParentCanonical == dirCanonical) {
                        return@mapIndexedNotNull Uri.fromFile(src)
                    }
                    val clean = src.name.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(64).ifBlank { "upload" }
                    val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$clean")
                    src.inputStream().use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    return@mapIndexedNotNull if (dest.isFile && dest.length() > 0L) {
                        Uri.fromFile(dest)
                    } else null
                }

                val mime = context.contentResolver.getType(uri).orEmpty()
                var queriedName: String? = null
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (col >= 0) queriedName = c.getString(col)
                        }
                    }
                }
                val ext = mimeMap.getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
                val rawName = queriedName?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?: "upload_${System.currentTimeMillis()}"
                val clean = rawName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(64).ifBlank { "upload" }
                val filename = if ('.' !in clean && ext != null) "$clean.$ext" else clean
                val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$filename")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                if (dest.isFile && dest.length() > 0L) {
                    Uri.fromFile(dest)
                } else {
                    null
                }
            }.getOrNull()
        }
    }

    fun openLocalFile(path: String, mimeType: String = "*/*") {
        val file = File(path)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun saveActivePdfToFile(
        tabId: String,
        outFile: File,
        onComplete: (Result<File>) -> Unit,
    ) {
        val session = sessions[tabId]
        if (session == null) {
            onComplete(Result.failure(IllegalStateException("Активная вкладка не найдена")))
            return
        }
        runCatching {
            session.pdfFileSaver.save().accept(
                { response ->
                    uploadStagingExecutor.execute {
                        val res = runCatching {
                            val stream = response?.body ?: error("PDF-поток пуст")
                            outFile.parentFile?.mkdirs()
                            stream.use { input ->
                                outFile.outputStream().use { output -> input.copyTo(output) }
                            }
                            check(outFile.isFile && outFile.length() > 0L) { "PDF не сохранён" }
                            outFile
                        }
                        mainHandler.post { onComplete(res) }
                    }
                },
                { err ->
                    mainHandler.post {
                        onComplete(Result.failure(err ?: IllegalStateException("Не удалось экспортировать PDF из вкладки")))
                    }
                },
            )
        }.onFailure { err ->
            onComplete(Result.failure(err))
        }
    }

    fun findInPage(tabId: String, query: String, backward: Boolean = false) {
        val session = sessions[tabId] ?: return
        val flags = if (backward) GeckoSession.FINDER_FIND_BACKWARDS else 0
        runCatching { session.finder.find(query, flags) }
    }

    fun clearFindInPage(tabId: String) {
        val session = sessions[tabId] ?: return
        runCatching { session.finder.clear() }
    }
}
