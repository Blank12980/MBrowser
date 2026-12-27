package app.mbrowser.viewmodel

import android.net.Uri
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.CleanLinkPreviewState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.HttpProxyAuthentication
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyRouteBlocked
import app.mbrowser.engine.ProxyRouting
import app.mbrowser.engine.appStr
import app.mbrowser.engine.domainMatchesPatternApex
import app.mbrowser.engine.isValidProxyEndpoint
import app.mbrowser.engine.normalizedProxyHost
import app.mbrowser.engine.normalizedProxyPattern
import app.mbrowser.engine.proxyEndpointHost
import app.mbrowser.engine.proxySiteHost
import app.mbrowser.rust.CleanUrlResultDto
import app.mbrowser.rust.ProxyTestResultDto
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Locale


internal fun MBrowserUiState.proxyRouting() = ProxyRouting(
    proxyProfiles, siteProxyRules, globalProxyId, incognitoDefaultProxyId, proxyKillSwitch,
)

internal fun MBrowserUiState.activeProxyRoute() =
    proxyRouting().resolve(activeTab.url, activeTab.incognito, activeTab.incognitoProxyEnabled)

internal interface PrivacyEnginePort {
    fun syncEngineConfig()
    fun syncBrowserTransport(state: MBrowserUiState)
    fun reloadActivePage()
    fun bumpNetworkEpoch(reason: String)
    fun toggleIncognitoProxy(tabId: String)
    fun copyToClipboard(label: String, text: String)
    fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long)
    fun testProxy(uri: String): ProxyTestResultDto
    fun cleanUrl(rawUrl: String, isIncognito: Boolean = false): CleanUrlResultDto
    fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)?
    fun setIncognitoSitePermission(originKey: String, update: SitePermissionEntry.() -> SitePermissionEntry) = Unit
}


internal object PrivacyProxyHttpHelper {
    const     val BYTES_PER_MB = 1024L * 1024L
    const     val MAX_REDIRECT_HOPS = 4
    const     val DATA_SCHEME_LEN = 5
    const     val IMAGE_CONNECT_TIMEOUT_MS = 12_000
    const     val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
    const     val IMAGE_READ_TIMEOUT_MS = 20_000
    const     val DEFAULT_READ_TIMEOUT_MS = 16_000
    const     val HTTP_PORT = 80
    const     val HTTPS_PORT = 443
    val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    val HTTP_OK_RANGE = 200..299
    const     val DEFAULT_USER_AGENT = "Mozilla/5.0 (Android 13; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
    const     val IMAGE_ACCEPT_HEADER = "image/avif,image/webp,image/png,image/svg+xml,image/*;q=0.8,*/*;q=0.5"

    fun fetchHttpBytesWithRedirects(
        st: MBrowserUiState,
        url: String,
        incognito: Boolean,
        imageDocumentUrl: String?,
        imageReferrerPolicy: String,
        maxBytes: Int,
        bypassCache: Boolean,
        resolveRoute: (String, Boolean, String?, Boolean, MBrowserUiState) -> ProxyProfile?,
    ): Pair<ByteArray, String>? {
        var current = url
        val originPrivateProxyEnabled = st.tabs.firstOrNull {
            it.incognito == incognito && it.url == (imageDocumentUrl ?: url)
        }?.incognitoProxyEnabled ?: st.activeTab.incognitoProxyEnabled
        var pinnedProxy: ProxyProfile? = null
        for (hop in 0..MAX_REDIRECT_HOPS) {
            val profile = pinnedProxy ?: resolveRoute(current, incognito, imageDocumentUrl, originPrivateProxyEnabled, st)
            if (st.proxyKillSwitch) pinnedProxy = profile
            val proxy = buildJavaProxy(profile)
            val conn = URL(current).openConnection(proxy) as HttpURLConnection
            val credentials = profile?.takeIf { it.username.isNotBlank() }?.let { HttpProxyCredentials(it.username, it.password) }
            val auth = HttpProxyAuthentication.use(proxy, credentials)
            try {
                configureProxyConnection(
                    conn, st, proxy, credentials, imageDocumentUrl, current, imageReferrerPolicy, bypassCache,
                    st.fingerprintConfig.referrerPolicy,
                )
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    current = resolveSafeRedirectUrl(current, conn.getHeaderField("Location")) ?: return null
                    continue
                }
                if (code !in HTTP_OK_RANGE || conn.contentLengthLong > maxBytes) return null
                val mime = conn.contentType?.substringBefore(';')?.trim().orEmpty()
                val bytes = readBoundedResponseBytes(conn, maxBytes) ?: return null
                return bytes to mime
            } finally {
                conn.disconnect()
                auth.close()
            }
        }
        return null
    }

    fun buildJavaProxy(profile: ProxyProfile?): Proxy = if (profile == null) {
        Proxy.NO_PROXY
    } else {
        Proxy(
            if (profile.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(proxyEndpointHost(profile.host), profile.port),
        )
    }

    private fun resolveSafeRedirectUrl(current: String, location: String?): String? {
        val loc = location?.takeIf(String::isNotBlank) ?: return null
        val redirect = URL(URL(current), loc)
        val targetProto = redirect.protocol.lowercase(Locale.ROOT)
        val isHttpScheme = targetProto == "http" || targetProto == "https"
        val isDowngrade = current.startsWith("https://", ignoreCase = true) && targetProto == "http"
        return if (isHttpScheme && !isDowngrade) redirect.toString() else null
    }

    private fun configureProxyConnection(
        conn: HttpURLConnection,
        st: MBrowserUiState,
        proxy: Proxy,
        credentials: HttpProxyCredentials?,
        imageDocumentUrl: String?,
        currentUrl: String,
        imageReferrerPolicy: String,
        bypassCache: Boolean,
        profileReferrerPolicy: String,
    ) {
        conn.connectTimeout = if (imageDocumentUrl != null) IMAGE_CONNECT_TIMEOUT_MS else DEFAULT_CONNECT_TIMEOUT_MS
        conn.readTimeout = if (imageDocumentUrl != null) IMAGE_READ_TIMEOUT_MS else DEFAULT_READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false
        if (bypassCache) {
            conn.useCaches = false
            conn.setRequestProperty("Cache-Control", "no-cache, no-store")
            conn.setRequestProperty("Pragma", "no-cache")
        }
        conn.setRequestProperty(
            "User-Agent",
            st.fingerprintConfig.customUserAgent.ifBlank { DEFAULT_USER_AGENT },
        )
        if (imageDocumentUrl != null) {
            conn.setRequestProperty("Accept", IMAGE_ACCEPT_HEADER)
            imageReferer(imageDocumentUrl, currentUrl, imageReferrerPolicy, profileReferrerPolicy)?.let {
                conn.setRequestProperty("Referer", it)
            }
        }
        if (conn.url.protocol == "http" && proxy.type() == Proxy.Type.HTTP) {
            credentials?.let { conn.setRequestProperty("Proxy-Authorization", it.basicHeader()) }
        }
    }

    private fun readBoundedResponseBytes(conn: HttpURLConnection, maxBytes: Int): ByteArray? = conn.inputStream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > maxBytes - output.size()) return null
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }

    fun decodeDataUrlBytes(url: String, maxBytes: Int): Pair<ByteArray, String>? {
        val comma = url.indexOf(',')
        if (comma <= 0) return null
        val header = url.substring(DATA_SCHEME_LEN, comma)
        val mime = header.substringBefore(';').ifBlank { "application/octet-stream" }
        val payload = url.substring(comma + 1)
        val bytes = if (header.contains(";base64", ignoreCase = true)) {
            runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
        } else {
            Uri.decode(payload).toByteArray(Charsets.UTF_8)
        }
        return if (bytes != null && bytes.size <= maxBytes) bytes to mime else null
    }

    fun imageReferer(documentUrl: String, targetUrl: String, imagePolicy: String, profilePolicy: String): String? {
        if (profilePolicy == "no-referrer" || imagePolicy == "no-referrer") return null
        val source = runCatching { URI(documentUrl) }.getOrNull() ?: return null
        val target = runCatching { URI(targetUrl) }.getOrNull() ?: return null
        val validScheme = source.scheme in setOf("http", "https") && !source.host.isNullOrBlank()
        val downgrade = source.scheme == "https" && target.scheme != "https"
        val authority = source.rawAuthority?.substringAfterLast('@')?.takeIf { validScheme && !downgrade } ?: return null
        val sameOrigin = isSameOrigin(source, target)
        if (imagePolicy == "same-origin" && !sameOrigin) return null
        val originOnly = !sameOrigin || imagePolicy in setOf("origin", "strict-origin") || profilePolicy == "origin"
        return if (originOnly) {
            "${source.scheme}://$authority/"
        } else {
            URI(source.scheme, authority, source.rawPath, source.rawQuery, null).toString()
        }
    }

    private fun isSameOrigin(source: URI, target: URI): Boolean {
        val srcPort = source.port.takeIf { it >= 0 } ?: if (source.scheme == "https") HTTPS_PORT else HTTP_PORT
        val dstPort = target.port.takeIf { it >= 0 } ?: if (target.scheme == "https") HTTPS_PORT else HTTP_PORT
        return source.scheme == target.scheme && source.host.equals(target.host, true) && srcPort == dstPort
    }

}
