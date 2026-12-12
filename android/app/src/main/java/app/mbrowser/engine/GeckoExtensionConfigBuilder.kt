package app.mbrowser.engine

import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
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
    private var routing = ProxyRouting(emptyList(), emptyList(), "direct", "direct", true)

    @Volatile
    private var cachedAdBlock: Pair<Triple<Boolean, Boolean, List<String>>, JSONObject>? = null

    @Volatile
    private var cachedFingerprint: Pair<String, JSONObject>? = null

    fun buildConfigPayload(
        adBlock: AdBlockConfig,
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxyId: String,
        incognitoDefaultProxyId: String,
        proxyKillSwitch: Boolean,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        siteCachedImageHosts: List<String>,
        cachedImagesDefault: Boolean,
    ): JSONObject {
        val policy = ProxyRouting(proxyProfiles, siteRules, globalProxyId, incognitoDefaultProxyId, proxyKillSwitch)
        routing = policy
        return JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", buildAdblockConfigJson(adBlock))
                put("proxy", buildProxyConfigJson(policy, tabs))
                put("fingerprint", buildFingerprintConfigJson(fingerprint, tabs))
                put("cachedImageHosts", JSONArray(siteCachedImageHosts))
                put("cachedImagesDefault", cachedImagesDefault)
            })
        }
    }

    fun resolveProxy(url: String?, incognito: Boolean, incognitoProxyEnabled: Boolean): ProxyRoute =
        routing.resolve(url, incognito, incognitoProxyEnabled)

    private fun buildAdblockConfigJson(adBlock: AdBlockConfig): JSONObject {
        val key = Triple(adBlock.adGuardEnabled, adBlock.uBlockEnabled, adBlock.customRules)
        cachedAdBlock?.takeIf { it.first == key }?.let { return it.second }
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
        }.also { cachedAdBlock = key to it }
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

    private fun buildProxyConfigJson(policy: ProxyRouting, tabs: List<BrowserTabState>): JSONObject {
        val global = policy.route(policy.globalId)
        val privateRoute = policy.route(policy.privateId)
        val hasIncogProxyTabs = tabs.any { it.incognito && it.incognitoProxyEnabled }
        val activeIncogTab = state.visibleTabId?.let { vid -> tabs.firstOrNull { it.id == vid && it.incognito } }
            ?: tabs.firstOrNull { it.incognito }
        val hasRuleProxy = policy.rules.any { it.enabled && policy.route(it.proxyProfileId).required }
        hasActiveProxyConfig = global.required || (hasIncogProxyTabs && privateRoute.required) || hasRuleProxy
        return JSONObject().apply {
            put("killSwitch", policy.killSwitch)
            put("globalProxy", proxyJson(global))
            put("incognitoDefaultProxy", proxyJson(privateRoute))
            put("incognitoTabPolicies", JSONObject().apply {
                tabs.filter { it.incognito }.forEach { put(it.id, it.incognitoProxyEnabled) }
            })
            put("hasAnyIncognitoTabs", tabs.any { it.incognito })
            put("hasIncognitoTabs", hasIncogProxyTabs)
            put("incognitoActiveProxyEnabled", activeIncogTab?.incognitoProxyEnabled ?: hasIncogProxyTabs)
            put("networkEpoch", state.networkEpoch)
            put("siteRules", buildSiteRulesArray(policy))
        }
    }

    private fun buildSiteRulesArray(policy: ProxyRouting): JSONArray = JSONArray().apply {
        policy.rules.filter { it.enabled }.forEach { rule ->
            put(JSONObject().apply {
                put("domainPattern", normalizedProxyPattern(rule.domainPattern) ?: rule.domainPattern)
                put("enabled", true)
                put("proxyAllSubresources", rule.proxyAllSubresources)
                put("proxy", proxyJson(policy.route(rule.proxyProfileId)))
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
        cachedFingerprint?.takeIf { it.first == fpJson }?.let { return it.second }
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
        }.also { cachedFingerprint = fpJson to it }
    }

    private fun proxyJson(route: ProxyRoute): Any {
        if (route.blocked) return JSONObject().put("protocol", "blocked")
        val profile = route.profile ?: return JSONObject.NULL
        return JSONObject().apply {
            put("id", profile.id)
            put("protocol", if (profile.protocol == ProxyProtocol.SOCKS5) "socks" else "http")
            put("host", normalizedProxyHost(profile.host)?.let(::proxyEndpointHost))
            put("port", profile.port)
            put("username", profile.username)
            put("password", profile.password)
        }
    }
}
