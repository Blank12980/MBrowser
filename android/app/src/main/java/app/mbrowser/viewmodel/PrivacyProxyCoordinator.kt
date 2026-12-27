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
        require(isValidProxyEndpoint(host, port)) {
            appStr(R.string.proxy_enter_host_port, "Enter a server host and port from 1 to 65535")
        }
        val profile = ProxyProfile(
            id = "proxy-${System.currentTimeMillis()}",
            name = name.ifBlank { "$protocol · $host" },
            protocol = protocol,
            host = requireNotNull(normalizedProxyHost(host)),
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
                    if (it.id == proxyId) it.copy(testStatus = appStr(R.string.proxy_status_checking, "Checking")) else it
                },
            )
        }
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            val res = enginePort.testProxy(uri)
            val statusLabel = when {
                prof.protocol == ProxyProtocol.DIRECT -> appStr(R.string.proxy_route_direct_label, "Direct")
                res.reachable -> appStr(R.string.proxy_status_verified, "Verified")
                else -> appStr(R.string.common_error, "Error")
            }
            state.update { st ->
                if (st.activeProfileId != profileId) return@update st
                st.copy(
                    proxyProfiles = st.proxyProfiles.map {
                        if (it.id == proxyId) it.copy(reachable = res.reachable, latencyMs = res.latencyMs, testStatus = statusLabel)
                        else it
                    },
                    statusBanner = if (res.reachable) {
                        appStr(R.string.proxy_responded_ms, "Proxy responded · %1\$d ms", res.latencyMs)
                    } else {
                        appStr(
                            R.string.proxy_unreachable_err,
                            "%1\$s: unreachable (%2\$s)",
                            prof.name,
                            res.error ?: appStr(R.string.proxy_timeout_label, "timeout"),
                        )
                    },
                )
            }
            if (state.value.activeProfileId == profileId) persistence.persistActiveProfile()
        }
    }

    fun setProxyKillSwitch(enabled: Boolean) {
        if (state.value.proxyKillSwitch == enabled) return
        state.update { it.copy(proxyKillSwitch = enabled) }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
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
        val clean = normalizedProxyPattern(domainPattern)
            ?: return state.setStatus(appStr(R.string.proxy_check_site_domain, "Check the site domain"))
        val rule = SiteProxyRule(
            id = "rule-${System.currentTimeMillis()}",
            domainPattern = clean,
            proxyProfileId = proxyProfileId,
            proxyAllSubresources = proxyAllSubresources,
            enabled = true,
        )
        state.update {
            it.copy(
                siteProxyRules = listOf(rule) + it.siteProxyRules.filterNot { r ->
                    (normalizedProxyPattern(r.domainPattern) ?: r.domainPattern).equals(clean, ignoreCase = true)
                },
            )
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
        reloadCurrentPage: Boolean = true,
    ) {
        val clean = normalizedProxyPattern(domainPattern)
            ?: return state.setStatus(appStr(R.string.proxy_check_site_domain, "Check the site domain"))
        val targetProfileId = when {
            proxyProfileId != null -> proxyProfileId
            newProtocol != null && newProtocol != ProxyProtocol.DIRECT && !isValidProxyEndpoint(newHost, newPort) ->
                return state.setStatus(appStr(R.string.proxy_check_host_port, "Check the proxy address and port"))
            newProtocol != null && newProtocol != ProxyProtocol.DIRECT ->
                addProxyProfile(
                    name = "${newProtocol.label} · ${clean.removePrefix("*.")}",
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
                        siteProxyRules = st.siteProxyRules.filterNot {
                            (normalizedProxyPattern(it.domainPattern) ?: it.domainPattern).equals(clean, ignoreCase = true)
                        },
                        statusBanner = appStr(R.string.proxy_site_uses_default, "%1\$s uses the default route", clean),
                    )
                }
                enginePort.syncEngineConfig()
                persistence.persistActiveProfile()
                if (reloadCurrentPage) enginePort.reloadActivePage()
                return
            }
        }
        addSiteProxyRule(clean, targetProfileId, proxyAllSubresources)
        val profName = state.value.proxyProfiles.firstOrNull { it.id == targetProfileId }?.name ?: targetProfileId
        state.setStatus(appStr(R.string.proxy_site_selected, "Selected proxy %2\$s for %1\$s", clean, profName))
        if (reloadCurrentPage) enginePort.reloadActivePage()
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

    fun toggleQuickProxyForActiveContext(): Boolean {
        val st = state.value
        val tab = st.activeTab
        if (tab.incognito) {
            enginePort.toggleIncognitoProxy(tab.id)
            enginePort.bumpNetworkEpoch("incog-proxy-toggle")
            return true
        }
        val host = proxySiteHost(tab.url).orEmpty()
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
                    statusBanner = if (nextEnabled) {
                        appStr(R.string.proxy_site_enabled, "Proxy enabled for %1\$s", host)
                    } else {
                        appStr(R.string.proxy_site_disabled, "Proxy disabled for %1\$s", host)
                    },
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
            state.setStatus(appStr(R.string.proxy_global_disabled, "Proxy disabled (direct connection)"))
            return true
        }
        val candidate = st.proxyProfiles.firstOrNull { it.id == lastNonDirectGlobalProxyId && it.protocol != ProxyProtocol.DIRECT }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT && !it.host.startsWith("127.0.0.1") }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT }
        if (candidate != null) {
            setGlobalProxy(candidate.id)
            state.setStatus(appStr(R.string.proxy_global_enabled_named, "Proxy enabled · %1\$s", candidate.name))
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
        val key = pending.originKey.ifBlank { pending.host }
        if (allow && key.isNotBlank()) {
            val updater: SitePermissionEntry.() -> SitePermissionEntry = {
                copy(
                    camera = if (pending.requestsCamera) true else camera,
                    microphone = if (pending.requestsMicrophone) true else microphone,
                )
            }
            if (pending.isIncognito) {
                enginePort.setIncognitoSitePermission(key, updater)
            } else {
                setSitePermission(key, updater)
            }
        }
        pending.onDecision(allow)
    }

    fun respondToContentPermission(allow: Boolean) {
        val pending = state.value.pendingContentPermission ?: return
        val cb = enginePort.consumePendingContentPermissionCallback()
        state.update { it.copy(pendingContentPermission = null) }
        val key = pending.originKey.ifBlank { pending.host }
        if (key.isNotBlank()) {
            val updater: SitePermissionEntry.() -> SitePermissionEntry = {
                when (pending.permissionType) {
                    GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> copy(geolocation = allow)
                    GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> copy(notifications = allow)
                    else -> this
                }
            }
            if (pending.isIncognito) {
                enginePort.setIncognitoSitePermission(key, updater)
            } else {
                setSitePermission(key, updater)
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
                statusBanner = appStr(R.string.site_permissions_reset, "Permissions reset for %1\$s", normalized),
            )
        }
        enginePort.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun updateConcurrency(update: ConcurrencyAndCacheSettings.() -> ConcurrencyAndCacheSettings) {
        state.update { st ->
            val next = st.concurrencySettings.update().sanitized()
            enginePort.updateCacheBudgets(
                next.maxCacheBudgetMb.coerceAtLeast(1).toLong() * PrivacyProxyHttpHelper.BYTES_PER_MB,
                next.perSiteQuotaMb.coerceAtLeast(1).toLong() * PrivacyProxyHttpHelper.BYTES_PER_MB,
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
        updateConcurrency { withRecommendedLimits() }
        state.setStatus(appStr(R.string.settings_reset_recommended, "Settings reset to recommended defaults"))
    }

    fun openCleanLinkPreview(url: String, title: String = "") {
        val clean = enginePort.cleanUrl(url, state.value.activeTab.incognito)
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
        val target = if (stripTracking) {
            enginePort.cleanUrl(url, state.value.activeTab.incognito).cleanUrl.ifBlank { url }
        } else {
            url
        }
        enginePort.copyToClipboard(appStr(R.string.common_link, "Link"), target)
        state.update {
            it.copy(
                cleanLinkPreview = null,
                statusBanner = if (stripTracking) {
                    appStr(R.string.link_clean_copied, "Clean link copied")
                } else {
                    appStr(R.string.common_link_copied, "Link copied")
                },
            )
        }
    }

    override fun resolveEffectiveProxyForUrl(
        url: String,
        incognito: Boolean,
        documentUrl: String?,
        privateProxyEnabled: Boolean,
        state: MBrowserUiState,
    ): ProxyProfile? = state.proxyRouting().resolve(url, incognito, privateProxyEnabled, documentUrl).checkedProfile()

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
                InetSocketAddress.createUnresolved(proxyEndpointHost(it.host), it.port),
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
            checkDestination = if (activeRoute != null) null else state.proxyRouting().checkDirectDestination(
                state.activeTab.incognito, state.activeTab.incognitoProxyEnabled,
            ),
        )
    }

    fun resolveOcrJavaProxy(url: String): Proxy? {
        val st = state.value
        val tab = st.activeTab
        val route = st.proxyRouting().resolve(url, tab.incognito, tab.incognitoProxyEnabled)
        if (route.blocked) return null
        val proxy = route.profile ?: return Proxy.NO_PROXY
        return Proxy(
            if (proxy.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(proxyEndpointHost(proxy.host), proxy.port),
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
            return PrivacyProxyHttpHelper.decodeDataUrlBytes(url, maxBytes)
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        return runCatching {
            PrivacyProxyHttpHelper.fetchHttpBytesWithRedirects(
                state.value, url, incognito, imageDocumentUrl, imageReferrerPolicy, maxBytes, bypassCache, ::resolveEffectiveProxyForUrl,
            )
        }.onFailure { if (it is ProxyRouteBlocked) state.setStatus(it.message) }.getOrNull()
    }

    override fun fetchHttpGetWithProxy(
        url: String,
        headers: Map<String, String>,
        incognito: Boolean,
        maxBytes: Int,
    ): app.mbrowser.engine.ProxyHttpGetResponse {
        val st = state.value
        val userAgent = st.fingerprintConfig.customUserAgent.ifBlank { PrivacyProxyHttpHelper.DEFAULT_USER_AGENT }
        val reqHeaders = headers + mapOf("User-Agent" to userAgent)
        return app.mbrowser.engine.ProxyHttpGetClient.executeGet(
            url = url,
            headers = reqHeaders,
            maxBytes = maxBytes,
            pinFirstProxy = st.proxyKillSwitch,
        ) { targetUrl ->
            val privateEnabled = st.tabs.firstOrNull { it.incognito == incognito }?.incognitoProxyEnabled
                ?: st.activeTab.incognitoProxyEnabled
            val profile = resolveEffectiveProxyForUrl(targetUrl, incognito, null, privateEnabled, st)
            val creds = profile?.takeIf { it.username.isNotBlank() }?.let { HttpProxyCredentials(it.username, it.password) }
            PrivacyProxyHttpHelper.buildJavaProxy(profile) to creds
        }
    }

}
