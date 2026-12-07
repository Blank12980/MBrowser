package app.mbrowser.engine

import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.rust.RustBridge
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds `mbrowser_ext` JSON configuration payloads (adblock, proxy routing, anti-fingerprint)
 * and evaluates fail-closed mandatory proxy policies.
 */
internal class GeckoExtensionConfigBuilder(
    private val state: GeckoSharedRuntimeState,
) {
    @Volatile
    var fastBlockedHosts: Set<String> = emptySet()
        private set

    @Volatile
    var hasComplexCustomAdblock = false
        private set

    @Volatile
    var lastGlobalCosmeticCss = ""
        private set

    @Volatile
    var hasActiveProxyConfig = false
        private set

    @Volatile
    private var lastSyncedGlobalProxy: ProxyProfile? = null

    @Volatile
    private var lastSyncedIncogProxy: ProxyProfile? = null

    @Volatile
    private var lastSyncedSiteRules: List<SiteProxyRule> = emptyList()

    @Volatile
    private var lastSyncedProxyProfiles: List<ProxyProfile> = emptyList()

    fun buildConfigPayload(
        adBlock: AdBlockConfig,
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxyId: String,
        incognitoDefaultProxyId: String,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        siteCachedImageHosts: List<String>,
        cachedImagesDefault: Boolean,
    ): JSONObject {
        val globalProxy = proxyProfiles.firstOrNull { it.id == globalProxyId }
        val incogProxy = proxyProfiles.firstOrNull { it.id == incognitoDefaultProxyId }
        lastSyncedGlobalProxy = globalProxy
        lastSyncedIncogProxy = incogProxy
        lastSyncedSiteRules = siteRules
        lastSyncedProxyProfiles = proxyProfiles

        return JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", buildAdblockConfigJson(adBlock))
                put("proxy", buildProxyConfigJson(proxyProfiles, siteRules, globalProxy, incogProxy, tabs))
                put("fingerprint", buildFingerprintConfigJson(fingerprint, tabs))
                put("cachedImageHosts", JSONArray(siteCachedImageHosts))
                put("cachedImagesDefault", cachedImagesDefault)
            })
        }
    }

    fun isMandatoryProxyFor(
        url: String?,
        incognito: Boolean,
        incognitoProxyEnabled: Boolean = true,
    ): Boolean {
        val host = parseHttpHost(url)
        val matchedRule = if (host.isNotBlank()) {
            lastSyncedSiteRules.firstOrNull { it.enabled && domainMatchesPatternApex(host, it.domainPattern) }
        } else null
        return when {
            matchedRule != null -> isConfiguredProxy(lastSyncedProxyProfiles.firstOrNull { it.id == matchedRule.proxyProfileId })
            incognito && incognitoProxyEnabled && isConfiguredProxy(lastSyncedIncogProxy) -> true
            else -> isConfiguredProxy(lastSyncedGlobalProxy)
        }
    }

    private fun buildAdblockConfigJson(adBlock: AdBlockConfig): JSONObject {
        val parsedAdGuard = (DefaultData.defaultAdGuardRules + adBlock.customRules)
            .mapNotNull(::parseAdBlockRuleForExtension)
            .distinctBy { Triple(it.domain, it.pathPrefix, it.thirdParty) }
        val parsedUBlock = DefaultData.defaultUBlockRules
            .mapNotNull(::parseAdBlockRuleForExtension)
            .distinctBy { Triple(it.domain, it.pathPrefix, it.thirdParty) }
        fastBlockedHosts = buildSet {
            if (adBlock.adGuardEnabled) {
                parsedAdGuard.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.forEach { add(it.domain) }
            }
            if (adBlock.uBlockEnabled) {
                parsedUBlock.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.forEach { add(it.domain) }
            }
        }
        hasComplexCustomAdblock = adBlock.customRules.any { rule ->
            val t = rule.trim()
            t.isNotEmpty() && !t.startsWith("##") && parseAdBlockRuleForExtension(t) == null
        }
        val cosmeticCss = buildCosmeticCss(adBlock)
        lastGlobalCosmeticCss = cosmeticCss
        return JSONObject().apply {
            put("adGuardEnabled", adBlock.adGuardEnabled)
            put("uBlockEnabled", adBlock.uBlockEnabled)
            put("adGuardRules", toRuleJsonArray(parsedAdGuard))
            put("uBlockRules", toRuleJsonArray(parsedUBlock))
            put(
                "adGuardDomains",
                JSONArray(parsedAdGuard.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.map { it.domain }.distinct()),
            )
            put("uBlockDomains", JSONArray(parsedUBlock.filter { !it.thirdParty && it.pathPrefix.isEmpty() }.map { it.domain }.distinct()))
            put("cosmeticCss", cosmeticCss)
        }
    }

    private fun buildCosmeticCss(adBlock: AdBlockConfig): String {
        val selectors = buildList {
            if (adBlock.adGuardEnabled) addAll(DefaultData.defaultAdGuardRules + adBlock.customRules)
            if (adBlock.uBlockEnabled) addAll(DefaultData.defaultUBlockRules)
        }.mapNotNull { rule ->
            val t = rule.trim()
            if (t.startsWith("##")) t.removePrefix("##").trim().takeIf { it.isNotEmpty() } else null
        }.distinct()
        return if (selectors.isNotEmpty()) "${selectors.joinToString(", ")} { display: none !important; }" else ""
    }

    private fun toRuleJsonArray(rules: List<ParsedAdBlockRule>): JSONArray = JSONArray().apply {
        rules.forEach { r ->
            put(JSONObject().apply {
                put("domain", r.domain)
                put("pathPrefix", r.pathPrefix)
                put("thirdParty", r.thirdParty)
                put("raw", r.raw)
            })
        }
    }

    private fun buildProxyConfigJson(
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxy: ProxyProfile?,
        incogProxy: ProxyProfile?,
        tabs: List<BrowserTabState>,
    ): JSONObject {
        val siteRulesArr = buildSiteRulesArray(proxyProfiles, siteRules)
        val hasIncogProxyTabs = tabs.any { it.incognito && it.incognitoProxyEnabled }
        val activeIncogTab = state.visibleTabId?.let { vid -> tabs.firstOrNull { it.id == vid && it.incognito } }
            ?: tabs.firstOrNull { it.incognito }
        val hasRuleProxy = siteRules.any { rule ->
            rule.enabled && isConfiguredProxy(proxyProfiles.firstOrNull { it.id == rule.proxyProfileId })
        }
        hasActiveProxyConfig =
            isConfiguredProxy(globalProxy) || (hasIncogProxyTabs && isConfiguredProxy(incogProxy)) || hasRuleProxy
        return JSONObject().apply {
            put("globalProxy", proxyJson(globalProxy) ?: JSONObject.NULL)
            put("incognitoDefaultProxy", proxyJson(incogProxy) ?: JSONObject.NULL)
            put("hasAnyIncognitoTabs", tabs.any { it.incognito })
            put("hasIncognitoTabs", hasIncogProxyTabs)
            put("incognitoActiveProxyEnabled", activeIncogTab?.incognitoProxyEnabled ?: hasIncogProxyTabs)
            put("networkEpoch", state.networkEpoch)
            put("siteRules", siteRulesArr)
        }
    }

    private fun buildSiteRulesArray(
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
    ): JSONArray = JSONArray().apply {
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

    private fun buildFingerprintConfigJson(
        fingerprint: FingerprintConfig,
        tabs: List<BrowserTabState>,
    ): JSONObject {
        val activeDesktopMode = state.visibleTabId?.let { vid -> tabs.firstOrNull { it.id == vid } }?.desktopMode == true
        val blockClipboardRead = state.visibleTabId?.let { vid ->
            parseHttpHost(state.lastKnownTabs[vid]?.url).takeIf { it.isNotBlank() }
        }?.let { host -> state.latestSitePermissions[host]?.clipboard == false } ?: false
        val fpJson = JSONObject(RustBridge.json.encodeToString(FingerprintConfig.serializer(), fingerprint)).apply {
            put("desktopMode", activeDesktopMode)
            put("blockClipboardRead", blockClipboardRead)
        }.toString()
        state.blockThirdPartyCookiesPref = fingerprint.blockThirdPartyCookies
        val customHeadersObj = runCatching {
            val raw = fingerprint.customHeadersJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else JSONObject()
        }.getOrElse { JSONObject() }
        return JSONObject().apply {
            put("customUserAgent", fingerprint.customUserAgent)
            put("desktopMode", activeDesktopMode)
            put("acceptLanguage", fingerprint.acceptLanguage)
            put("sendClientHints", fingerprint.sendClientHints)
            put("referrerPolicy", fingerprint.referrerPolicy)
            put("sendDnt", fingerprint.sendDnt)
            put("sendGpc", fingerprint.sendGpc)
            put("blockThirdPartyCookies", fingerprint.blockThirdPartyCookies)
            put("customHeaders", customHeadersObj)
            put("antiFingerprintJs", RustBridge.buildAntiFingerprintJs(fpJson, false))
            put("incognitoAntiFingerprintJs", RustBridge.buildAntiFingerprintJs(fpJson, true))
        }
    }

    private fun isConfiguredProxy(profile: ProxyProfile?): Boolean {
        if (profile == null || profile.protocol.name == "DIRECT") return false
        return profile.host.isNotBlank() && profile.port > 0
    }

    private fun proxyJson(profile: ProxyProfile?): JSONObject? {
        if (profile == null || profile.protocol.name == "DIRECT") return null
        return JSONObject().apply {
            put("protocol", if (profile.protocol.name == "SOCKS5") "socks" else "http")
            put("host", profile.host)
            put("port", profile.port)
            put("username", profile.username)
            put("password", profile.password)
        }
    }
}
