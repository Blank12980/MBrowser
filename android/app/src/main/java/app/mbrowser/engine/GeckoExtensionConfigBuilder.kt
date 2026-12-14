package app.mbrowser.engine

import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserTabState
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
    var hasRustSubscriptions = false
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
    private var cachedAdBlock: Pair<String, JSONObject>? = null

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
        subscriptionBundle: AdBlockActiveBundle? = null,
        siteZoomLevels: Map<String, Int> = emptyMap(),
    ): JSONObject {
        val policy = ProxyRouting(proxyProfiles, siteRules, globalProxyId, incognitoDefaultProxyId, proxyKillSwitch)
        routing = policy
        return JSONObject().apply {
            put("type", "updateConfig")
            put("config", JSONObject().apply {
                put("adblock", buildAdblockConfigJson(adBlock, subscriptionBundle))
                put("proxy", buildProxyConfigJson(policy, tabs))
                put("fingerprint", buildFingerprintConfigJson(fingerprint, tabs))
                put("cachedImageHosts", JSONArray(siteCachedImageHosts))
                put("cachedImagesDefault", cachedImagesDefault)
                put("uiLang", AppLocaleManager.effectiveLanguageCode())
                put("siteZoomLevels", JSONObject().apply {
                    siteZoomLevels.forEach { (host, pct) ->
                        put(host.trim().lowercase(), pct.coerceIn(MIN_SITE_ZOOM_PCT, MAX_SITE_ZOOM_PCT))
                    }
                })
            })
        }
    }

    fun resolveProxy(url: String?, incognito: Boolean, incognitoProxyEnabled: Boolean): ProxyRoute =
        routing.resolve(url, incognito, incognitoProxyEnabled)

    private fun buildAdblockConfigJson(
        adBlock: AdBlockConfig,
        subscriptionBundle: AdBlockActiveBundle?,
    ): JSONObject {
        val listKey = adBlockCacheKey(adBlock, subscriptionBundle)
        cachedAdBlock?.takeIf { it.first == listKey }?.let { return it.second }

        val rawAdGuard = selectActiveBundledRules(adBlock, AdBlockEngineGroup.ADGUARD, subscriptionBundle?.adguardRules)
        val rawUBlock = selectActiveBundledRules(adBlock, AdBlockEngineGroup.UBLOCK, subscriptionBundle?.ublockRules)

        val parsedAdGuard = (rawAdGuard + adBlock.customRules)
            .mapNotNull(::parseAdBlockRuleForExtension)
            .distinctBy { it.raw }
        val parsedUBlock = rawUBlock.mapNotNull(::parseAdBlockRuleForExtension).distinctBy { it.raw }

        fastBlockedHosts = buildFastBlockedHosts(adBlock, parsedAdGuard, parsedUBlock)
        hasComplexCustomAdblock = adBlock.customRules.any { rule ->
            val t = rule.trim()
            t.isNotEmpty() && !t.startsWith("##") && parseAdBlockRuleForExtension(t) == null
        }
        hasRustSubscriptions = (subscriptionBundle?.hasDownloadedLists == true) || hasComplexCustomAdblock
        val cosmeticCss = buildCosmeticCss(adBlock, rawAdGuard, rawUBlock)
        lastGlobalCosmeticCss = cosmeticCss
        return JSONObject().apply {
            put("adGuardEnabled", adBlock.adGuardEnabled)
            put("uBlockEnabled", adBlock.uBlockEnabled)
            put("hasRustSubscriptions", hasRustSubscriptions)
            put("adGuardRules", toRuleJsonArray(parsedAdGuard))
            put("uBlockRules", toRuleJsonArray(parsedUBlock))
            put("adGuardDomains", JSONArray(unconditionalDomains(parsedAdGuard)))
            put("uBlockDomains", JSONArray(unconditionalDomains(parsedUBlock)))
            put("cosmeticCss", cosmeticCss)
        }.also { cachedAdBlock = listKey to it }
    }

    private fun adBlockCacheKey(adBlock: AdBlockConfig, bundle: AdBlockActiveBundle?): String = listOf(
        adBlock.adGuardEnabled,
        adBlock.uBlockEnabled,
        adBlock.adGuardBase,
        adBlock.adGuardTracking,
        adBlock.adGuardAnnoyances,
        adBlock.uBlockFilters,
        adBlock.uBlockPrivacy,
        adBlock.easyListRu,
        bundle?.fingerprint.orEmpty(),
        adBlock.customRules.joinToString("\n"),
    ).joinToString("|")

    private fun selectActiveBundledRules(
        adBlock: AdBlockConfig,
        group: AdBlockEngineGroup,
        fromBundle: List<String>?,
    ): List<String> = fromBundle ?: AdBlockSubscriptionCatalog.all
        .filter { it.engineGroup == group && it.id.isEnabled(adBlock) }
        .flatMap { it.bundledRules }
        .distinct()

    private fun buildFastBlockedHosts(
        adBlock: AdBlockConfig,
        parsedAdGuard: List<ParsedAdBlockRule>,
        parsedUBlock: List<ParsedAdBlockRule>,
    ): Set<String> {
        val exceptionHosts = parsedAdGuard
            .filter { it.isUnconditionalException() }
            .mapTo(mutableSetOf()) { it.domain }
        return buildSet {
            if (adBlock.adGuardEnabled) {
                parsedAdGuard.filter { it.isUnconditionalBlock() && it.domain !in exceptionHosts }.forEach { add(it.domain) }
            }
            if (adBlock.uBlockEnabled) {
                parsedUBlock.filter { it.isUnconditionalBlock() && it.domain !in exceptionHosts }.forEach { add(it.domain) }
            }
        }
    }

    private fun unconditionalDomains(rules: List<ParsedAdBlockRule>): List<String> =
        rules.filter { it.isUnconditionalBlock() }.map { it.domain }.distinct()

    private fun ParsedAdBlockRule.hasPlainTarget(): Boolean =
        !thirdParty && !firstPartyOnly && pathPrefix.isEmpty()

    private fun ParsedAdBlockRule.hasNoScopeFilters(): Boolean =
        types.isEmpty() && excludedTypes.isEmpty() && domains.isEmpty() && excludedDomains.isEmpty()

    private fun ParsedAdBlockRule.isUnconditionalBlock(): Boolean =
        !isException && hasPlainTarget() && hasNoScopeFilters()

    private fun ParsedAdBlockRule.isUnconditionalException(): Boolean =
        isException && hasPlainTarget() && types.isEmpty() && domains.isEmpty()

    private fun buildCosmeticCss(
        adBlock: AdBlockConfig,
        rawAdGuard: List<String>,
        rawUBlock: List<String>,
    ): String {
        val selectors = buildList {
            if (adBlock.adGuardEnabled) addAll(rawAdGuard + adBlock.customRules)
            if (adBlock.uBlockEnabled) addAll(rawUBlock)
        }.mapNotNull { rule ->
            val t = rule.trim()
            if (t.startsWith("##") && !t.startsWith("##+js") && !t.startsWith("##^")) {
                t.removePrefix("##").trim().takeIf(::isValidStandardCssSelector)
            } else null
        }.distinct()
        return formatChunkedCosmeticCss(selectors)
    }

    private fun toRuleJsonArray(rules: List<ParsedAdBlockRule>): JSONArray = JSONArray().apply {
        rules.forEach { r ->
            put(JSONObject().apply {
                put("domain", r.domain)
                put("pathPrefix", r.pathPrefix)
                put("thirdParty", r.thirdParty)
                put("firstPartyOnly", r.firstPartyOnly)
                put("isException", r.isException)
                put("important", r.important)
                put("types", JSONArray(r.types))
                put("excludedTypes", JSONArray(r.excludedTypes))
                put("domains", JSONArray(r.domains))
                put("excludedDomains", JSONArray(r.excludedDomains))
                put("raw", r.raw)
            })
        }
    }

    private companion object {
        const val MIN_SITE_ZOOM_PCT = 50
        const val MAX_SITE_ZOOM_PCT = 200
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
            val knownTab = state.lastKnownTabs[vid] ?: tabs.firstOrNull { it.id == vid }
            val permsMap = if (knownTab?.incognito == true) state.incognitoSitePermissions else state.latestSitePermissions
            lookupSitePermission(permsMap, knownTab?.url)
        }?.clipboard == false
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
