package app.mbrowser.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.rust.RustBridge
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
    companion object {
        private const val TAG = "MBrowserGecko"
        private const val EXT_ID = "mbrowser-core@mbrowser.app"
        private const val EXT_URI = "resource://android/assets/extensions/mbrowser_ext/"
        private const val NATIVE_APP = "mbrowser_ext"
    }

    var onAdBlocked: ((domain: String, url: String, rule: String, engine: String) -> Unit)? = null
    var onPageNavigated: ((tabId: String, url: String, title: String?) -> Unit)? = null
    var onProgressChanged: ((tabId: String, progress: Int) -> Unit)? = null
    var onLongPressImage: ((imageId: String, imageUrl: String, alt: String, hasCached: Boolean, showingTranslated: Boolean) -> Unit)? = null
    var onLongPressAudio: ((audioUrl: String, title: String) -> Unit)? = null
    var onTextSelectionChanged: ((ActiveTextSelection?) -> Unit)? = null
    var onRequestAndroidPermissions: ((permissions: Array<String>, callback: GeckoSession.PermissionDelegate.Callback) -> Unit)? = null
    var onReaderArticleExtracted: ((title: String, url: String, blocks: List<String>) -> Unit)? = null
    var onPageScrollDirection: ((direction: String, scrollY: Int) -> Unit)? = null
    var onLoadError: ((tabId: String, uri: String?, errorMessage: String, isProxyError: Boolean) -> Unit)? = null
    var onHistoryStateChanged: ((tabId: String, canGoBack: Boolean?, canGoForward: Boolean?) -> Unit)? = null

    private val sessions = ConcurrentHashMap<String, GeckoSession>()
    private val offlineTabHtml = ConcurrentHashMap<String, String>()
    @Volatile
    private var activeSelection: GeckoSession.SelectionActionDelegate.Selection? = null
    private var nativePort: WebExtension.Port? = null
    private var installedExtension: WebExtension? = null

    @Volatile
    private var latestSitePermissions: Map<String, SitePermissionEntry> = emptyMap()

    val runtime: GeckoRuntime by lazy {
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.STRICT)
                    .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
                    .strictSocialTrackingProtection(true)
                    .build()
            )
            .consoleOutput(false)
            .build()
        GeckoRuntime.create(context, settings).also { rt ->
            installBuiltInExtension(rt)
        }
    }

    private fun installBuiltInExtension(rt: GeckoRuntime) {
        rt.webExtensionController
            .ensureBuiltIn(EXT_URI, EXT_ID)
            .accept(
                { ext ->
                    installedExtension = ext
                    ext?.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onMessage(
                                nativeApp: String,
                                message: Any,
                                sender: WebExtension.MessageSender,
                            ): GeckoResult<Any>? {
                                handleExtensionMessage(message)
                                return GeckoResult.fromValue(JSONObject().put("ok", true))
                            }

                            override fun onConnect(port: WebExtension.Port) {
                                nativePort = port
                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        handleExtensionMessage(message)
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        if (nativePort == port) nativePort = null
                                    }
                                })
                            }
                        },
                        NATIVE_APP
                    )
                },
                { err -> Log.e(TAG, "Failed to install mbrowser_ext", err) }
            )
    }

    private fun handleExtensionMessage(message: Any) {
        val json = message as? JSONObject ?: return
        when (json.optString("type")) {
            "adBlocked" -> {
                onAdBlocked?.invoke(
                    json.optString("domain"),
                    json.optString("url"),
                    json.optString("rule"),
                    json.optString("engine", "AdGuard")
                )
            }
            "contextImage" -> {
                onLongPressImage?.invoke(
                    json.optString("imageId"),
                    json.optString("imageUrl"),
                    json.optString("alt"),
                    json.optBoolean("hasCachedTranslation", false),
                    json.optBoolean("showingTranslated", false)
                )
            }
            "contextAudio" -> {
                onLongPressAudio?.invoke(
                    json.optString("audioUrl"),
                    json.optString("title", "Audio")
                )
            }
            "readerArticle" -> {
                val arr = json.optJSONArray("blocks")
                val blocks = if (arr != null) {
                    (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
                } else emptyList()
                onReaderArticleExtracted?.invoke(
                    json.optString("title"),
                    json.optString("url"),
                    blocks
                )
            }
            "pageScroll" -> {
                onPageScrollDirection?.invoke(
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
    ) {
        val port = nativePort ?: return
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

        val customBlockedDomains = adBlock.customRules.mapNotNull { rule ->
            val cleaned = rule.removePrefix("||").substringBefore("^").trim()
            cleaned.takeIf { it.length >= 3 }
        }
        val blockedDomains = JSONArray(
            listOf(
                "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
                "mc.yandex.ru", "an.yandex.ru", "adfox.yandex.ru", "google-analytics.com",
                "googletagmanager.com", "connect.facebook.net", "pixel.facebook.com", "hotjar.com",
                "cdn.segment.com", "api.segment.io", "mixpanel.com", "amplitude.com", "clarity.ms",
                "taboola.com", "outbrain.com", "criteo.com"
            ) + customBlockedDomains
        )

        val antiFpJs = RustBridge.buildAntiFingerprintJs(
            RustBridge.json.encodeToString(FingerprintConfig.serializer(), fingerprint),
            tabs.any { it.incognito }
        )

        val payload = JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", JSONObject().apply {
                    put("adGuardEnabled", adBlock.adGuardEnabled)
                    put("uBlockEnabled", adBlock.uBlockEnabled)
                    put("blockedDomains", blockedDomains)
                })
                put("proxy", JSONObject().apply {
                    put("globalProxy", proxyJson(globalProxy) ?: JSONObject.NULL)
                    put("incognitoDefaultProxy", proxyJson(incogProxy) ?: JSONObject.NULL)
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
                })
            })
        }
        runCatching { port.postMessage(payload) }
    }

    fun sendTabCommand(command: String, extras: JSONObject.() -> Unit = {}) {
        val port = nativePort ?: return
        val msg = JSONObject().apply {
            put("type", "tabCommand")
            put("command", command)
            extras()
        }
        runCatching { port.postMessage(msg) }
    }

    fun updateSitePermissions(perms: List<SitePermissionEntry>) {
        latestSitePermissions = perms.associateBy { it.host.lowercase() }
    }

    fun getOrCreateSession(
        tab: BrowserTabState,
        fingerprint: FingerprintConfig,
    ): GeckoSession {
        sessions[tab.id]?.let { existing ->
            return existing
        }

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

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                val reqUri = request.uri ?: return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                val decision = RustBridge.checkAdblock(reqUri, tab.url, "document")
                if (decision.blocked) {
                    val host = runCatching { Uri.parse(reqUri).host.orEmpty() }.getOrDefault("")
                    onAdBlocked?.invoke(host, reqUri, decision.matchedRule ?: "", decision.engine)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (!url.isNullOrBlank()) {
                    onPageNavigated?.invoke(tab.id, url, null)
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                onHistoryStateChanged?.invoke(tab.id, canGoBack, null)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                onHistoryStateChanged?.invoke(tab.id, null, canGoForward)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: org.mozilla.geckoview.WebRequestError,
            ): GeckoResult<String>? {
                val isProxy = error.category == org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_PROXY
                val msg = when {
                    isProxy -> "Прокси недоступен или отклонил соединение (${error.code})"
                    error.category == org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_NETWORK ->
                        "Ошибка сети при загрузке страницы (${error.code})"
                    error.category == org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SECURITY ->
                        "Ошибка защищённого соединения TLS (${error.code})"
                    else -> "Не удалось открыть страницу (${error.code})"
                }
                onLoadError?.invoke(tab.id, uri, msg, isProxy)
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                onProgressChanged?.invoke(tab.id, progress)
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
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
                val src = element.srcUri ?: return
                when (element.type) {
                    GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> {
                        onLongPressImage?.invoke(
                            "ctx-${src.hashCode()}",
                            src,
                            element.altText ?: "",
                            false,
                            false
                        )
                    }
                    GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO,
                    GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> {
                        onLongPressAudio?.invoke(src, element.title ?: "Аудио на странице")
                    }
                }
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

        session.open(runtime)
        val offlineHtml = offlineTabHtml[tab.id]
        if (!offlineHtml.isNullOrBlank()) {
            session.load(GeckoSession.Loader().data(offlineHtml, "text/html"))
        } else if (!tab.sleeping && !tab.frozen && tab.url.startsWith("http")) {
            session.loadUri(tab.url)
        } else if (tab.sleeping || tab.frozen) {
            session.setActive(false)
        }
        sessions[tab.id] = session
        return session
    }

    fun openOfflineArchiveHtml(tabId: String, htmlContent: String) {
        offlineTabHtml[tabId] = htmlContent
        sessions[tabId]?.let { s ->
            s.setActive(true)
            s.load(GeckoSession.Loader().data(htmlContent, "text/html"))
        }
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

    fun loadUrl(tabId: String, url: String) {
        offlineTabHtml.remove(tabId)
        sessions[tabId]?.let { s ->
            s.setActive(true)
            s.loadUri(url)
        }
    }

    fun goBack(tabId: String) = sessions[tabId]?.goBack()
    fun goForward(tabId: String) = sessions[tabId]?.goForward()
    fun reload(tabId: String) = sessions[tabId]?.reload()
    fun stopLoading(tabId: String) = sessions[tabId]?.stop()
    fun requestReaderArticle() = sendTabCommand("extractReader")

    fun readClipboardText(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }

    fun setDesktopMode(tabId: String, desktop: Boolean) {
        sessions[tabId]?.let { s ->
            s.settings.userAgentMode = if (desktop) {
                GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            } else {
                GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            }
            s.reload()
        }
    }

    fun setTabSuspended(tabId: String, suspended: Boolean) {
        sessions[tabId]?.setActive(!suspended)
    }

    fun closeTabSession(tabId: String, isIncognito: Boolean) {
        sessions.remove(tabId)?.close()
        if (isIncognito) {
            runCatching {
                runtime.storageController.clearData(StorageController.ClearFlags.SITE_DATA)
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
