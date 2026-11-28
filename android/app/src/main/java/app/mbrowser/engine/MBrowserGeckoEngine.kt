package app.mbrowser.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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

    companion object {
        private const val TAG = "MBrowserGecko"
        private const val EXT_ID = "mbrowser-core@mbrowser.app"
        private const val EXT_URI = "resource://android/assets/extensions/mbrowser_ext/"
        private const val NATIVE_APP = "mbrowser_ext"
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
    var onLongPressImage: ((tabId: String, image: PointImageContextState) -> Unit)? = null
    var onLongPressLink: ((tabId: String, link: PointLinkContextState) -> Unit)? = null
    var onLongPressAudio: ((audioUrl: String, title: String) -> Unit)? = null
    var onTextSelectionChanged: ((ActiveTextSelection?) -> Unit)? = null
    var onRequestAndroidPermissions: ((permissions: Array<String>, callback: GeckoSession.PermissionDelegate.Callback) -> Unit)? = null
    var onMediaPermissionRequest: ((MediaPermissionRequest) -> Unit)? = null
    var onPageScrollDirection: ((tabId: String, direction: String, scrollY: Int) -> Unit)? = null
    var onLoadError: ((tabId: String, uri: String?, errorMessage: String, isProxyError: Boolean) -> Unit)? = null
    var onHistoryStateChanged: ((tabId: String, canGoBack: Boolean?, canGoForward: Boolean?) -> Unit)? = null
    var onOfflineLink: ((tabId: String, uri: String) -> Unit)? = null
    var onExternalDownload: ((url: String, filenameHint: String?) -> Unit)? = null
    var onNewTabSession: ((parentTabId: String, uri: String, incognito: Boolean) -> GeckoSession?)? = null
    var onCloseTabRequested: ((tabId: String) -> Unit)? = null
    var onFilePromptRequest: ((WebFilePromptRequest) -> Unit)? = null
    var onPageImagesObserved: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onLookupCachedImages: ((tabId: String, documentId: String, documentUrl: String, images: List<Pair<String, String>>) -> Unit)? = null
    var onSessionStateSaved: ((tabId: String, serialized: String?) -> Unit)? = null
    var onSessionRecreated: ((tabId: String) -> Unit)? = null
    var onPageLoadCancelled: ((tabId: String) -> Unit)? = null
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
    private val offlineTabFiles = mutableMapOf<String, File>()
    private val pendingLoads = mutableMapOf<String, Runnable>()
    private val contentPorts = ConcurrentHashMap<String, WebExtension.Port>()
    private val portWaiters = ConcurrentHashMap<String, CompletableDeferred<WebExtension.Port>>()
    private val savedSessionStates = ConcurrentHashMap<String, GeckoSession.SessionState>()
    private val httpsFallbackAttempted = ConcurrentHashMap<Pair<String, String>, Long>()
    private val offlineTabHtml = ConcurrentHashMap<String, ByteArray>()
    private val pendingTabCommands = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val imageDocumentPorts = ConcurrentHashMap<Pair<String, String>, WebExtension.Port>()
    private data class RecentImageContext(val tabId: String, val uri: String, val time: Long)
    private var lastContentContextImage: RecentImageContext? = null
    private var lastContentContextLink: RecentImageContext? = null
    @Volatile
    private var activeSelection: GeckoSession.SelectionActionDelegate.Selection? = null
    private var nativePort: WebExtension.Port? = null
    private var installedExtension: WebExtension? = null
    private var extensionConfig: JSONObject? = null
    private var configRevision = 0
    private var appliedConfigRevision = -1
    @Volatile
    private var hasActiveProxyConfig = false
    private var visibleTabId: String? = null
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

    val runtime: GeckoRuntime by lazy {
        val cookieBehavior = resolveCookieBehavior(blockThirdPartyCookiesPref)
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.DEFAULT)
                    .cookieBehavior(cookieBehavior)
                    .cookieBehaviorPrivateMode(cookieBehavior)
                    .strictSocialTrackingProtection(false)
                    .build()
            )
            .fissionEnabled(true)
            .largeKeepaliveFactor(10)
            .glMsaaLevel(0)
            .preferredColorScheme(preferredColorScheme)
            .allowInsecureConnections(GeckoRuntimeSettings.ALLOW_ALL)
            .enterpriseRootsEnabled(true)
            .aboutConfigEnabled(false)
            .debugLogging(false)
            .consoleOutput(false)
            .build()
        val instance = processRuntime ?: GeckoRuntime.create(context.applicationContext, settings).also { processRuntime = it }
        installBuiltInExtension(instance)
        instance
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
        uploadStagingExecutor.shutdownNow()
        nativePort?.disconnect()
        nativePort = null
        mainHandler.removeCallbacksAndMessages(null)
        pendingLoads.clear()
        portWaiters.values.forEach { it.cancel() }
        portWaiters.clear()
        deadSessions.clear()
        lastKnownTabs.clear()
        sessionLoadSeq.clear()
        sessionStartedSeq.clear()
        savedSessionStates.clear()
        httpsFallbackAttempted.clear()
        pendingTabCommands.values.forEach { it.cancel() }
        pendingTabCommands.clear()
        sessions.values.forEach { it.close() }
        sessions.clear()
        contentPorts.clear()
        imageDocumentPorts.clear()
        offlineTabFiles.clear()
        offlineTabHtml.clear()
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
            "tabCommandResult" -> {
                val reqId = json.optString("requestId")
                if (reqId.isNotBlank()) {
                    val data = json.optJSONObject("data") ?: JSONObject()
                    pendingTabCommands.remove(reqId)?.complete(data)
                }
            }
            "contextAudio" -> {
                if (tabId != visibleTabId) return
                onLongPressAudio?.invoke(
                    json.optString("audioUrl"),
                    json.optString("title", "Audio")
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
    ) {
        val globalProxy = proxyProfiles.firstOrNull { it.id == globalProxyId }
        val incogProxy = proxyProfiles.firstOrNull { it.id == incognitoDefaultProxyId }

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

        val adGuardDomains = JSONArray(
            (DefaultData.defaultAdGuardRules + adBlock.customRules).mapNotNull { rule ->
                val t = rule.trim()
                if (!t.startsWith("##")) {
                    t.removePrefix("||").substringBefore("^").substringBefore("/").substringBefore("$").trim().takeIf { it.length >= 3 }
                } else null
            }.distinct()
        )
        val uBlockDomains = JSONArray(
            DefaultData.defaultUBlockRules.mapNotNull { rule ->
                val t = rule.trim()
                if (!t.startsWith("##")) {
                    t.removePrefix("||").substringBefore("^").substringBefore("/").substringBefore("$").trim().takeIf { it.length >= 3 }
                } else null
            }.distinct()
        )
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
        val hasIncognitoProxyTabs = tabs.any { it.incognito && it.incognitoProxyEnabled }
        val hasProxy = (globalProxy != null && globalProxy.protocol.name != "DIRECT") ||
            (hasIncognitoProxyTabs && incogProxy != null && incogProxy.protocol.name != "DIRECT") ||
            siteRules.any { rule ->
                rule.enabled && proxyProfiles.firstOrNull { it.id == rule.proxyProfileId }?.protocol?.name != "DIRECT"
            }
        hasActiveProxyConfig = hasProxy

        val fpJson = RustBridge.json.encodeToString(FingerprintConfig.serializer(), fingerprint)
        val antiFpJs = RustBridge.buildAntiFingerprintJs(fpJson, false)
        val incognitoAntiFpJs = RustBridge.buildAntiFingerprintJs(fpJson, true)
        blockThirdPartyCookiesPref = fingerprint.blockThirdPartyCookies

        val payload = JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", JSONObject().apply {
                    put("adGuardEnabled", adBlock.adGuardEnabled)
                    put("uBlockEnabled", adBlock.uBlockEnabled)
                    put("adGuardDomains", adGuardDomains)
                    put("uBlockDomains", uBlockDomains)
                    put("cosmeticCss", cosmeticCss)
                })
                put("proxy", JSONObject().apply {
                    put("globalProxy", proxyJson(globalProxy) ?: JSONObject.NULL)
                    put("incognitoDefaultProxy", proxyJson(incogProxy) ?: JSONObject.NULL)
                    put("hasIncognitoTabs", hasIncognitoProxyTabs)
                    put("siteRules", siteRulesArr)
                })
                put("fingerprint", JSONObject().apply {
                    put("customUserAgent", fingerprint.customUserAgent)
                    put("acceptLanguage", fingerprint.acceptLanguage)
                    put("sendClientHints", fingerprint.sendClientHints)
                    put("referrerPolicy", fingerprint.referrerPolicy)
                    put("sendDnt", fingerprint.sendDnt)
                    put("sendGpc", fingerprint.sendGpc)
                    put("blockThirdPartyCookies", fingerprint.blockThirdPartyCookies)
                    put("antiFingerprintJs", antiFpJs)
                    put("incognitoAntiFingerprintJs", incognitoAntiFpJs)
                })
                put("cachedImageHosts", JSONArray(siteCachedImageHosts))
            })
        }
        runOnMain {
            processRuntime?.settings?.contentBlocking?.let { cb ->
                val behavior = resolveCookieBehavior(fingerprint.blockThirdPartyCookies)
                cb.setCookieBehavior(behavior)
                cb.setCookieBehaviorPrivateMode(behavior)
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
        val reqId = "req-${UUID.randomUUID()}"
        val deferred = CompletableDeferred<JSONObject>()
        val msg = JSONObject().apply {
            put("type", "tabCommand")
            put("command", command)
            put("requestId", reqId)
            extras()
        }
        try {
            if (commandPort(tabId, msg) == null) {
                val waiter = portWaiters.getOrPut(tabId) { CompletableDeferred() }
                commandPort(tabId, msg)?.let { waiter.complete(it) }
                waiter.await()
            }
            pendingTabCommands[reqId] = deferred
            runOnMain {
                val port = commandPort(tabId, msg)
                if (port == null || runCatching { port.postMessage(msg) }.isFailure) {
                    deferred.complete(JSONObject())
                }
            }
            deferred.await()
        } finally {
            pendingTabCommands.remove(reqId)
            portWaiters[tabId]?.takeIf { it.isCompleted }?.let { portWaiters.remove(tabId, it) }
        }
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
            if (installedExtension == null) {
                installBuiltInExtension(runtime)
            } else if (nativePort == null) {
                attachExtension(installedExtension!!)
            }
            val existing = sessions[tab.id]
            if (existing == null || !existing.isOpen || tab.id in deadSessions) {
                sessions.remove(tab.id)?.let { stale -> runCatching { stale.close() } }
                deadSessions.remove(tab.id)
                pendingLoads.remove(tab.id)
                portWaiters.remove(tab.id)?.cancel()
                contentPorts.remove(tab.id)
                imageDocumentPorts.keys.removeAll { it.first == tab.id }
                createSessionInternal(tab, fingerprint, openImmediately = true)
                onSessionRecreated?.invoke(tab.id)
                recreated = true
            } else {
                runCatching {
                    existing.setActive(true)
                    existing.setFocused(true)
                }
                visibleTabId = tab.id
                runCatching { runtime.webExtensionController.setTabActive(existing, true) }
            }
        }
        return recreated
    }

    private fun handleSessionDeath(tab: BrowserTabState, deadSession: GeckoSession, reason: String) {
        Log.w(TAG, "Session ${tab.id} died ($reason)")
        deadSessions.add(tab.id)
        pendingLoads.remove(tab.id)
        portWaiters.remove(tab.id)?.cancel()
        contentPorts.remove(tab.id)
        imageDocumentPorts.keys.removeAll { it.first == tab.id }
        if (sessions[tab.id] === deadSession) {
            sessions.remove(tab.id)
        }
        runCatching { deadSession.close() }
        if (visibleTabId == tab.id && !disposed) {
            mainHandler.post {
                if (disposed || visibleTabId != tab.id) return@post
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
            .userAgentMode(
                if (tab.desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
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

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                val reqUri = request.uri ?: return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                val copyFile = offlineTabFiles[tab.id]
                if (copyFile != null && !request.isDirectNavigation) {
                    if (request.hasUserGesture && (reqUri.startsWith("http://") || reqUri.startsWith("https://"))) {
                        mainHandler.post { onOfflineLink?.invoke(tab.id, reqUri) }
                    }
                    val localUri = Uri.fromFile(copyFile).toString()
                    if (reqUri.substringBefore('#') != localUri) return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val decision = RustBridge.checkAdblock(reqUri, lastDocumentUrl, "document")
                if (decision.blocked) {
                    val event = BlockedTrackerEvent(
                        id = "blk-${SystemClock.elapsedRealtimeNanos()}",
                        domain = Uri.parse(reqUri).host.orEmpty(),
                        url = reqUri,
                        rule = decision.matchedRule.orEmpty(),
                        engine = decision.engine,
                    )
                    onAdsBlocked?.invoke(listOf(event), 1)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (request.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW &&
                    !request.isRedirect &&
                    reqUri.substringBefore('#') != lastDocumentUrl.substringBefore('#') &&
                    (reqUri.startsWith("http://", true) || reqUri.startsWith("https://", true))
                ) {
                    onPageStarted?.invoke(tab.id, reqUri)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (url?.startsWith("http", ignoreCase = true) == true) {
                    lastDocumentUrl = url
                    onPageNavigated?.invoke(tab.id, url, null)
                    uploadStagingExecutor.execute {
                        val css = RustBridge.cosmeticCssForUrl(url)
                        if (css.isNotBlank()) {
                            sendTabCommand("applyCosmeticCss", tab.id) { put("css", css) }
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
                val isSecurityErr = error.category == WebRequestError.ERROR_CATEGORY_SECURITY ||
                    error.code == WebRequestError.ERROR_SECURITY_SSL ||
                    error.code == WebRequestError.ERROR_SECURITY_BAD_CERT ||
                    error.code == WebRequestError.ERROR_HTTPS_ONLY ||
                    error.code == WebRequestError.ERROR_BAD_HSTS_CERT
                if (isSecurityErr && uri != null && uri.startsWith("https://", ignoreCase = true)) {
                    val now = SystemClock.elapsedRealtime()
                    val key = tab.id to uri
                    val prevAttempt = httpsFallbackAttempted[key]
                    if (prevAttempt == null || now - prevAttempt > 15_000L) {
                        httpsFallbackAttempted[key] = now
                        val httpUrl = "http://" + uri.substring(8)
                        val reason = when (error.code) {
                            WebRequestError.ERROR_SECURITY_BAD_CERT,
                            WebRequestError.ERROR_BAD_HSTS_CERT -> "неверный сертификат"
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
                if (uri?.startsWith("http", ignoreCase = true) == true) {
                    onLoadError?.invoke(tab.id, uri, msg, isProxy)
                }
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                sessionStartedSeq[tab.id] = sessionLoadSeq[tab.id] ?: 0L
                if (url.startsWith("http", ignoreCase = true)) {
                    onPageStarted?.invoke(tab.id, url)
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (success) {
                    onPageLoaded?.invoke(tab.id)
                } else {
                    val curSeq = sessionLoadSeq[tab.id] ?: 0L
                    val startedSeq = sessionStartedSeq[tab.id] ?: 0L
                    if (startedSeq == curSeq) {
                        onPageLoadCancelled?.invoke(tab.id)
                    }
                }
                onProgressChanged?.invoke(tab.id, 100)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                onProgressChanged?.invoke(tab.id, progress)
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                onSecurityChanged?.invoke(tab.id, securityInfo.isSecure, securityInfo.isException, securityInfo.host)
            }

            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState,
            ) {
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

            override fun onFirstContentfulPaint(session: GeckoSession) {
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
                            onLongPressAudio?.invoke(src, element.title ?: "Аудио на странице")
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
                val allowed = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> policy?.geolocation == true
                    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> policy?.notifications == true
                    else -> false
                }
                return GeckoResult.fromValue(
                    if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                )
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
                    offlineFile != null -> session.loadUri(Uri.fromFile(offlineFile).toString())
                    offlineHtml != null -> session.load(GeckoSession.Loader().data(offlineHtml, "text/html"))
                    tab.sleeping || tab.frozen -> session.setActive(false)
                    restoredState != null -> session.restoreState(restoredState)
                    tab.url.startsWith("http", ignoreCase = true) -> loadUrl(tab.id, tab.url)
                }
            }
            markVisible(tab.id, session)
        }
        return session
    }

    private fun markVisible(tabId: String, session: GeckoSession) {
        if (visibleTabId != tabId && session.isOpen) {
            visibleTabId?.let { prevId ->
                sessions[prevId]?.takeIf { it.isOpen }?.let { runCatching { it.setActive(false) } }
            }
            visibleTabId = tabId
            runCatching { runtime.webExtensionController.setTabActive(session, true) }
        }
    }

    fun prepareOfflineFile(tabId: String, file: File) {
        offlineTabFiles[tabId] = file
    }

    fun prepareOfflineHtml(tabId: String, htmlContent: String) {
        offlineTabHtml[tabId] = htmlContent.toByteArray(Charsets.UTF_8)
    }

    fun openCachedPage(tabId: String, file: File) = runOnMain {
        contentPorts.remove(tabId)
        sessions[tabId]?.load(GeckoSession.Loader().uri(Uri.fromFile(file)).flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY))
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
    ) = runOnMain {
        if (disposed) return@runOnMain
        if (tabHint != null) lastKnownTabs[tabId] = tabHint
        if (fingerprintHint != null) lastKnownFingerprint = fingerprintHint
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
        offlineTabFiles.remove(tabId)
        offlineTabHtml.remove(tabId)
        pendingLoads.remove(tabId)
        val nextSeq = (sessionLoadSeq[tabId] ?: 0L) + 1L
        sessionLoadSeq[tabId] = nextSeq
        val load = Runnable {
            val current = sessions[tabId]
            if (current == activeSession && current.isOpen) {
                current.stop()
                current.setActive(true)
                current.setFocused(true)
                val loader = GeckoSession.Loader().uri(url)
                if (replaceHistory) loader.flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY or GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
                current.load(loader)
            }
        }
        if (appliedConfigRevision == configRevision || !hasActiveProxyConfig) {
            load.run()
        } else {
            pendingLoads[tabId] = load
            extensionConfig?.let { runCatching { nativePort?.postMessage(it) } }
            mainHandler.postDelayed({
                if (pendingLoads[tabId] == load) {
                    pendingLoads.remove(tabId)
                    load.run()
                }
            }, 400L)
        }
    }

    fun goBack(tabId: String) = runOnMain { sessions[tabId]?.goBack() }
    fun goForward(tabId: String) = runOnMain { sessions[tabId]?.goForward() }
    fun stopLoading(tabId: String) = runOnMain {
        pendingLoads.remove(tabId)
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
            sessions[tabId]?.let { s ->
                s.settings.userAgentMode = if (desktop) {
                    GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                } else {
                    GeckoSessionSettings.USER_AGENT_MODE_MOBILE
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
            portWaiters.remove(tabId)?.cancel()
            deadSessions.remove(tabId)
            lastKnownTabs.remove(tabId)
            sessionLoadSeq.remove(tabId)
            sessionStartedSeq.remove(tabId)
            savedSessionStates.remove(tabId)
            httpsFallbackAttempted.keys.removeAll { it.first == tabId }
            contentPorts.remove(tabId)
            imageDocumentPorts.keys.removeAll { it.first == tabId }
            offlineTabFiles.remove(tabId)
            offlineTabHtml.remove(tabId)
            sessions.remove(tabId)?.close()
            if (isIncognito) {
                runCatching {
                    runtime.storageController.clearData(StorageController.ClearFlags.SITE_DATA)
                }
            }
        }
    }

    fun clearSiteStorage(host: String) {
        runCatching {
            runtime.storageController.clearDataFromHost(host, StorageController.ClearFlags.ALL)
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

    fun addHomeScreenShortcut(title: String, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage(context.packageName)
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
}
