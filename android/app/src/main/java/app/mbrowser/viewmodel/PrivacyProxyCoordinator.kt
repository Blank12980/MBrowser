package app.mbrowser.viewmodel

import android.net.Uri
import android.util.Base64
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
import app.mbrowser.engine.domainMatchesPatternApex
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

internal interface PrivacyEnginePort {
    fun syncEngineConfig()
    fun syncBrowserTransport(state: MBrowserUiState)
    fun reloadActivePage()
    fun bumpNetworkEpoch(reason: String)
    fun toggleIncognitoProxy(tabId: String)
    fun copyToClipboard(label: String, text: String)
    fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long)
    fun testProxy(uri: String): ProxyTestResultDto
    fun cleanUrl(rawUrl: String): CleanUrlResultDto
    fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)?
}

class PrivacyProxyCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val enginePort: PrivacyEnginePort,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ProxyResolutionPort {
    private var lastNonDirectGlobalProxyId: String? = null

    fun updateAdBlock(update: AdBlockConfig.() -> AdBlockConfig) {
        state.update { it.copy(adBlockConfig = it.adBlockConfig.update()) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun addCustomAdBlockRule(rule: String) {
        if (rule.isBlank()) return
        updateAdBlock { copy(customRules = (customRules + rule.trim()).distinct()) }
    }

    fun addProxyProfile(
        name: String,
        protocol: ProxyProtocol,
        host: String,
        port: Int,
        user: String,
        pass: String,
        country: String,
    ): ProxyProfile {
        val profile = ProxyProfile(
            id = "proxy-${System.currentTimeMillis()}",
            name = name.ifBlank { "$protocol · $host" },
            protocol = protocol,
            host = host.trim(),
            port = port,
            username = user.trim(),
            password = pass,
            countryCode = country.ifBlank { "NET" }.uppercase(Locale.ROOT),
        )
        state.update { it.copy(proxyProfiles = it.proxyProfiles + profile) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
        return profile
    }

    fun testProxyProfile(proxyId: String) {
        val prof = state.value.proxyProfiles.firstOrNull { it.id == proxyId } ?: return
        val uri = prof.toUri() ?: "direct"
        state.update { st ->
            st.copy(
                proxyProfiles = st.proxyProfiles.map {
                    if (it.id == proxyId) it.copy(testStatus = "Проверяется") else it
                },
            )
        }
        scope.launch(ioDispatcher) {
            val res = enginePort.testProxy(uri)
            val statusLabel = when {
                prof.protocol == ProxyProtocol.DIRECT -> "Прямой"
                res.reachable -> "Проверен"
                else -> "Ошибка"
            }
            state.update { st ->
                st.copy(
                    proxyProfiles = st.proxyProfiles.map {
                        if (it.id == proxyId) it.copy(reachable = res.reachable, latencyMs = res.latencyMs, testStatus = statusLabel)
                        else it
                    },
                    statusBanner = if (res.reachable) "Прокси ответил · ${res.latencyMs} мс"
                    else "${prof.name}: недоступен (${res.error ?: "таймаут"})",
                )
            }
            persistence.persistActiveProfile()
        }
    }

    fun setGlobalProxy(proxyId: String) {
        state.update { it.copy(globalProxyId = proxyId) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun setIncognitoDefaultProxy(proxyId: String) {
        state.update { it.copy(incognitoDefaultProxyId = proxyId) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun addSiteProxyRule(domainPattern: String, proxyProfileId: String, proxyAllSubresources: Boolean) {
        if (domainPattern.isBlank()) return
        val clean = domainPattern.trim().lowercase(Locale.ROOT)
        val rule = SiteProxyRule(
            id = "rule-${System.currentTimeMillis()}",
            domainPattern = clean,
            proxyProfileId = proxyProfileId,
            proxyAllSubresources = proxyAllSubresources,
            enabled = true,
        )
        state.update {
            it.copy(siteProxyRules = listOf(rule) + it.siteProxyRules.filterNot { r -> r.domainPattern.equals(clean, ignoreCase = true) })
        }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun proxyCurrentSite(
        domainPattern: String,
        proxyProfileId: String?,
        newProtocol: ProxyProtocol?,
        newHost: String,
        newPort: Int,
        newUser: String,
        newPass: String,
        proxyAllSubresources: Boolean,
    ) {
        val targetProfileId = when {
            proxyProfileId != null -> proxyProfileId
            newProtocol != null && newProtocol != ProxyProtocol.DIRECT && newHost.isNotBlank() ->
                addProxyProfile(
                    name = "${newProtocol.label} · ${domainPattern.removePrefix("*.")}",
                    protocol = newProtocol,
                    host = newHost,
                    port = newPort,
                    user = newUser,
                    pass = newPass,
                    country = newProtocol.name,
                ).id
            else -> {
                state.update { st ->
                    st.copy(
                        siteProxyRules = st.siteProxyRules.filterNot { it.domainPattern.equals(domainPattern, ignoreCase = true) },
                        statusBanner = "$domainPattern использует маршрут по умолчанию",
                    )
                }
                enginePort.syncEngineConfig()
                persistence.persistActiveProfile()
                enginePort.reloadActivePage()
                return
            }
        }
        addSiteProxyRule(domainPattern, targetProfileId, proxyAllSubresources)
        val profName = state.value.proxyProfiles.firstOrNull { it.id == targetProfileId }?.name ?: targetProfileId
        state.setStatus("Для $domainPattern выбран прокси $profName")
        enginePort.reloadActivePage()
    }

    fun toggleSiteProxyRule(ruleId: String) {
        state.update { st ->
            st.copy(siteProxyRules = st.siteProxyRules.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it })
        }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun removeSiteProxyRule(ruleId: String) {
        state.update { st -> st.copy(siteProxyRules = st.siteProxyRules.filterNot { it.id == ruleId }) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun isProxyActiveForCurrentContext(st: MBrowserUiState = state.value): Boolean {
        val tab = st.activeTab
        if (tab.incognito) {
            val incog = st.proxyProfiles.firstOrNull { it.id == st.incognitoDefaultProxyId }
            return tab.incognitoProxyEnabled && incog != null && incog.protocol != ProxyProtocol.DIRECT
        }
        val host = parseHostLower(tab.url)
        val siteRule = if (host.isNotBlank()) {
            st.siteProxyRules.firstOrNull { domainMatchesPatternApex(host, it.domainPattern) }
        } else null
        if (siteRule != null) {
            val ruleProxy = st.proxyProfiles.firstOrNull { it.id == siteRule.proxyProfileId }
            return siteRule.enabled && ruleProxy != null && ruleProxy.protocol != ProxyProtocol.DIRECT
        }
        val global = st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }
        return global != null && global.protocol != ProxyProtocol.DIRECT
    }

    fun toggleQuickProxyForActiveContext(): Boolean {
        val st = state.value
        val tab = st.activeTab
        if (tab.incognito) {
            enginePort.toggleIncognitoProxy(tab.id)
            enginePort.bumpNetworkEpoch("incog-proxy-toggle")
            return true
        }
        val host = parseHostLower(tab.url)
        val siteRule = if (host.isNotBlank() && !st.showNewTabHome) {
            st.siteProxyRules.firstOrNull { domainMatchesPatternApex(host, it.domainPattern) }
        } else null
        if (siteRule != null) {
            val nextEnabled = !siteRule.enabled
            state.update { cur ->
                cur.copy(
                    siteProxyRules = cur.siteProxyRules.map {
                        if (it.id == siteRule.id) it.copy(enabled = nextEnabled) else it
                    },
                    statusBanner = if (nextEnabled) "Прокси для $host включён" else "Прокси для $host отключён",
                )
            }
            enginePort.syncEngineConfig()
            enginePort.bumpNetworkEpoch("site-proxy-toggle")
            persistence.persistActiveProfile()
            return true
        }
        return toggleGlobalQuickProxy(st)
    }

    private fun toggleGlobalQuickProxy(st: MBrowserUiState): Boolean {
        val currentGlobal = st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }
        if (currentGlobal != null && currentGlobal.protocol != ProxyProtocol.DIRECT) {
            lastNonDirectGlobalProxyId = currentGlobal.id
            setGlobalProxy("direct")
            state.setStatus("Прокси отключён (прямое соединение)")
            return true
        }
        val candidate = st.proxyProfiles.firstOrNull { it.id == lastNonDirectGlobalProxyId && it.protocol != ProxyProtocol.DIRECT }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT && !it.host.startsWith("127.0.0.1") }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT }
        if (candidate != null) {
            setGlobalProxy(candidate.id)
            state.setStatus("Прокси включён · ${candidate.name}")
            return true
        }
        return false
    }

    fun updateFingerprint(update: FingerprintConfig.() -> FingerprintConfig) {
        state.update { it.copy(fingerprintConfig = it.fingerprintConfig.update()) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun updateCameraPrivacy(update: CameraPrivacyConfig.() -> CameraPrivacyConfig) {
        state.update { it.copy(cameraPrivacyConfig = it.cameraPrivacyConfig.update()) }
        persistence.persistActiveProfile()
    }

    fun setSitePermission(host: String, update: SitePermissionEntry.() -> SitePermissionEntry) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        state.update { st ->
            val existing = st.sitePermissions.firstOrNull { it.host == normalized } ?: SitePermissionEntry(host = normalized)
            st.copy(sitePermissions = st.sitePermissions.filterNot { it.host == normalized } + existing.update())
        }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun respondToMediaPermission(allow: Boolean) {
        val pending = state.value.pendingMediaPermission ?: return
        state.update { it.copy(pendingMediaPermission = null) }
        if (allow && pending.host.isNotBlank()) {
            setSitePermission(pending.host) {
                copy(
                    camera = if (pending.requestsCamera) true else camera,
                    microphone = if (pending.requestsMicrophone) true else microphone,
                )
            }
        }
        pending.onDecision(allow)
    }

    fun respondToContentPermission(allow: Boolean) {
        val pending = state.value.pendingContentPermission ?: return
        val cb = enginePort.consumePendingContentPermissionCallback()
        state.update { it.copy(pendingContentPermission = null) }
        if (pending.host.isNotBlank()) {
            setSitePermission(pending.host) {
                when (pending.permissionType) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> copy(geolocation = allow)
                    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> copy(notifications = allow)
                    else -> this
                }
            }
        }
        cb?.invoke(allow)
    }

    fun resetSitePermissions(host: String) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        state.update { st ->
            st.copy(
                sitePermissions = st.sitePermissions.filterNot { it.host == normalized },
                statusBanner = "Разрешения для $normalized сброшены",
            )
        }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun updateConcurrency(update: ConcurrencyAndCacheSettings.() -> ConcurrencyAndCacheSettings) {
        state.update { st ->
            val next = st.concurrencySettings.update()
            enginePort.updateCacheBudgets(
                next.maxCacheBudgetMb.coerceAtLeast(1).toLong() * BYTES_PER_MB,
                next.perSiteQuotaMb.coerceAtLeast(1).toLong() * BYTES_PER_MB,
            )
            st.copy(concurrencySettings = next)
        }
        enginePort.syncBrowserTransport(state.value)
        persistence.persistActiveProfile()
    }

    fun updateBrowserDohResolver(url: String): Boolean {
        val value = url.trim()
        if (value.isNotEmpty()) {
            val parsed = runCatching { URI(value) }.getOrNull() ?: return false
            val validHttpsUrl = parsed.scheme.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()
            if (!validHttpsUrl || parsed.userInfo != null || parsed.fragment != null) {
                return false
            }
        }
        updateConcurrency { copy(browserDohResolver = value) }
        return true
    }

    fun resetConcurrencyToRecommended() {
        updateConcurrency { ConcurrencyAndCacheSettings() }
        state.setStatus("Параметры сброшены к рекомендуемым")
    }

    fun openCleanLinkPreview(url: String, title: String = "") {
        val clean = enginePort.cleanUrl(url)
        state.update {
            it.copy(
                cleanLinkPreview = CleanLinkPreviewState(
                    originalUrl = url,
                    cleanUrl = clean.cleanUrl.ifBlank { url },
                    removedParams = clean.removedParams,
                    title = title,
                ),
            )
        }
    }

    fun dismissCleanLinkPreview() {
        state.update { it.copy(cleanLinkPreview = null) }
    }

    fun copyCleanLink(url: String, stripTracking: Boolean = true) {
        val target = if (stripTracking) enginePort.cleanUrl(url).cleanUrl.ifBlank { url } else url
        enginePort.copyToClipboard("Ссылка", target)
        state.update {
            it.copy(
                cleanLinkPreview = null,
                statusBanner = if (stripTracking) "Очищенная ссылка скопирована" else "Ссылка скопирована",
            )
        }
    }

    override fun resolveEffectiveProxyForUrl(
        url: String,
        incognito: Boolean,
        documentUrl: String?,
        privateProxyEnabled: Boolean,
        state: MBrowserUiState,
    ): ProxyProfile? {
        val host = parseHostLower(url)
        val documentHost = documentUrl?.let(::parseHostLower).orEmpty()
        val rule = state.siteProxyRules.firstOrNull { rule ->
            val pattern = rule.domainPattern.lowercase(Locale.ROOT).trim().removePrefix("*.")
            rule.enabled && pattern.isNotEmpty() &&
                (documentUrl == null || rule.proxyAllSubresources) &&
                (host == pattern || host.endsWith(".$pattern") ||
                    documentHost == pattern || documentHost.endsWith(".$pattern"))
        }
        val proxyId = when {
            rule != null -> rule.proxyProfileId
            incognito && privateProxyEnabled -> state.incognitoDefaultProxyId
            incognito && documentUrl != null -> "direct"
            else -> state.globalProxyId
        }
        return state.proxyProfiles.firstOrNull {
            it.id == proxyId && it.protocol != ProxyProtocol.DIRECT && it.host.isNotBlank() && it.port > 0
        }
    }

    override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options {
        val activeRoute = resolveEffectiveProxyForUrl(
            url = url,
            incognito = state.activeTab.incognito,
            privateProxyEnabled = state.activeTab.incognitoProxyEnabled,
            state = state,
        )
        val proxy = activeRoute?.let {
            Proxy(
                if (it.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved(it.host, it.port),
            )
        } ?: Proxy.NO_PROXY
        return HttpFileTransfer.Options(
            proxy = proxy,
            proxyCredentials = activeRoute?.takeIf { it.username.isNotBlank() }
                ?.let { HttpProxyCredentials(it.username, it.password) },
            routeKey = "$proxy|${activeRoute?.id}|${activeRoute?.username}|${activeRoute?.password}|" +
                "${state.activeProfileId}|${state.activeTab.incognito}",
            unmeteredOnly = state.concurrencySettings.modelDownloadsUnmeteredOnly,
            maxConnections = state.concurrencySettings.downloadConnections,
            allowMobileSegments = state.concurrencySettings.downloadOverWifiAndMobile && !state.activeTab.incognito,
        )
    }

    fun resolveOcrJavaProxy(): Proxy {
        val st = state.value
        val tab = st.activeTab
        val proxy = resolveEffectiveProxyForUrl(
            url = "https://huggingface.co",
            incognito = tab.incognito,
            privateProxyEnabled = tab.incognitoProxyEnabled,
            state = st,
        ) ?: return Proxy.NO_PROXY
        return Proxy(
            if (proxy.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress(proxy.host, proxy.port),
        )
    }

    override fun fetchBytesWithProxy(
        url: String,
        incognito: Boolean,
        imageDocumentUrl: String?,
        imageReferrerPolicy: String,
        maxBytes: Int,
        bypassCache: Boolean,
    ): Pair<ByteArray, String>? {
        if (url.startsWith("data:", ignoreCase = true)) {
            return decodeDataUrlBytes(url, maxBytes)
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        return runCatching {
            fetchHttpBytesWithRedirects(url, incognito, imageDocumentUrl, imageReferrerPolicy, maxBytes, bypassCache)
        }.getOrNull()
    }

    private fun fetchHttpBytesWithRedirects(
        url: String,
        incognito: Boolean,
        imageDocumentUrl: String?,
        imageReferrerPolicy: String,
        maxBytes: Int,
        bypassCache: Boolean,
    ): Pair<ByteArray, String>? {
        var current = url
        val st = state.value
        for (hop in 0..MAX_REDIRECT_HOPS) {
            val profile = resolveEffectiveProxyForUrl(
                url = current,
                incognito = incognito,
                documentUrl = imageDocumentUrl,
                privateProxyEnabled = st.activeTab.incognitoProxyEnabled,
                state = st,
            )
            val proxy = if (profile == null) Proxy.NO_PROXY else Proxy(
                if (profile.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                InetSocketAddress(profile.host, profile.port),
            )
            val conn = URL(current).openConnection(proxy) as HttpURLConnection
            val credentials = profile?.takeIf { it.username.isNotBlank() }?.let { HttpProxyCredentials(it.username, it.password) }
            val auth = HttpProxyAuthentication.use(proxy, credentials)
            try {
                configureProxyConnection(conn, st, proxy, credentials, imageDocumentUrl, current, imageReferrerPolicy, bypassCache)
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val loc = conn.getHeaderField("Location")?.takeIf(String::isNotBlank) ?: return null
                    val redirect = URL(URL(current), loc)
                    if (redirect.protocol !in setOf("http", "https")) return null
                    current = redirect.toString()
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

    private fun configureProxyConnection(
        conn: HttpURLConnection,
        st: MBrowserUiState,
        proxy: Proxy,
        credentials: HttpProxyCredentials?,
        imageDocumentUrl: String?,
        currentUrl: String,
        imageReferrerPolicy: String,
        bypassCache: Boolean,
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
            imageReferer(imageDocumentUrl, currentUrl, imageReferrerPolicy)?.let {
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

    private fun decodeDataUrlBytes(url: String, maxBytes: Int): Pair<ByteArray, String>? {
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

    private fun imageReferer(documentUrl: String, targetUrl: String, imagePolicy: String): String? {
        val profilePolicy = state.value.fingerprintConfig.referrerPolicy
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

    private fun parseHostLower(rawUrl: String): String =
        runCatching { URI(rawUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
        const val MAX_REDIRECT_HOPS = 4
        const val DATA_SCHEME_LEN = 5
        const val IMAGE_CONNECT_TIMEOUT_MS = 12_000
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val IMAGE_READ_TIMEOUT_MS = 20_000
        const val DEFAULT_READ_TIMEOUT_MS = 16_000
        const val HTTP_PORT = 80
        const val HTTPS_PORT = 443
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val HTTP_OK_RANGE = 200..299
        const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Android 13; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
        const val IMAGE_ACCEPT_HEADER = "image/avif,image/webp,image/png,image/svg+xml,image/*;q=0.8,*/*;q=0.5"
    }
}
