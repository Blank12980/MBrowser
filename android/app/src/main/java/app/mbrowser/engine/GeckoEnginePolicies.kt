package app.mbrowser.engine

import android.net.Uri
import android.os.Handler
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService

private const val DEFAULT_SLOW_SCRIPT_WINDOW_MS = 30_000L
private const val DEFAULT_MAX_SLOW_SCRIPT_CONTINUES = 2
private const val MIN_ADBLOCK_DOMAIN_LEN = 3
private const val DEFAULT_COSMETIC_CHUNK_SIZE = 64

private val extendedSelectorMarkers = listOf(
    ":-abp-",
    ":has-text(",
    ":contains(",
    ":matches-css",
    ":matches-attr(",
    ":matches-prop(",
    ":matches-path(",
    ":matches-media(",
    ":min-text-length(",
    ":upward(",
    ":xpath(",
    ":nth-ancestor(",
    ":watch-attr(",
    ":others(",
    ":style(",
    ":remove(",
    ":remove-attr(",
    ":remove-class(",
    "[-ext-",
)

private val forbiddenSelectorTokens = listOf("{", "}", ";", "@", "\n", "\r", "/*", "*/", "##", "#@#", "#?#", "#$#")

internal fun isValidStandardCssSelector(selector: String): Boolean {
    val trimmed = selector.trim()
    val hasForbiddenToken = trimmed.isEmpty() ||
        forbiddenSelectorTokens.any { it in trimmed }
    if (hasForbiddenToken) return false
    val lower = trimmed.lowercase()
    if (extendedSelectorMarkers.any { it in lower }) return false
    return hasBalancedSelectorDelimiters(trimmed)
}

private fun hasBalancedSelectorDelimiters(selector: String): Boolean {
    var parenDepth = 0
    var bracketDepth = 0
    var quote: Char? = null
    var escaped = false
    for (ch in selector) {
        if (escaped) {
            escaped = false
        } else if (quote != null) {
            if (ch == '\\') escaped = true
            else if (ch == quote) quote = null
        } else {
            when (ch) {
                '\'', '"' -> quote = ch
                '(' -> parenDepth += 1
                ')' -> if (--parenDepth < 0) return false
                '[' -> bracketDepth += 1
                ']' -> if (--bracketDepth < 0) return false
            }
        }
    }
    return quote == null && !escaped && parenDepth == 0 && bracketDepth == 0
}

internal fun formatChunkedCosmeticCss(
    selectors: List<String>,
    chunkSize: Int = DEFAULT_COSMETIC_CHUNK_SIZE,
): String {
    if (selectors.isEmpty()) return ""
    return selectors
        .chunked(chunkSize.coerceAtLeast(1))
        .joinToString("\n") { chunk -> "${chunk.joinToString(", ")} { display: none !important; }" }
}

internal data class ParsedAdBlockRule(
    val domain: String,
    val pathPrefix: String = "",
    val thirdParty: Boolean = false,
    val firstPartyOnly: Boolean = false,
    val raw: String,
    val isException: Boolean = false,
    val important: Boolean = false,
    val types: List<String> = emptyList(),
    val excludedTypes: List<String> = emptyList(),
    val domains: List<String> = emptyList(),
    val excludedDomains: List<String> = emptyList(),
)

private val supportedAdBlockResourceTypes = mapOf(
    "script" to "script",
    "image" to "image",
    "imageset" to "image",
    "stylesheet" to "stylesheet",
    "css" to "stylesheet",
    "xmlhttprequest" to "xmlhttprequest",
    "xhr" to "xmlhttprequest",
    "subdocument" to "subdocument",
    "sub_frame" to "subdocument",
    "media" to "media",
    "font" to "font",
    "object" to "object",
    "ping" to "ping",
    "beacon" to "ping",
    "websocket" to "websocket",
    "document" to "document",
    "main_frame" to "document",
)

private data class ParsedAdBlockOptions(
    val thirdParty: Boolean = false,
    val firstPartyOnly: Boolean = false,
    val important: Boolean = false,
    val types: List<String> = emptyList(),
    val excludedTypes: List<String> = emptyList(),
    val domains: List<String> = emptyList(),
    val excludedDomains: List<String> = emptyList(),
)

private fun parseAdBlockOptions(optionsPart: String): ParsedAdBlockOptions? {
    if (optionsPart.isBlank()) return ParsedAdBlockOptions()
    var thirdParty = false
    var firstPartyOnly = false
    var important = false
    val types = mutableListOf<String>()
    val excludedTypes = mutableListOf<String>()
    val domains = mutableListOf<String>()
    val excludedDomains = mutableListOf<String>()
    for (rawToken in optionsPart.split(',')) {
        val token = rawToken.trim().lowercase()
        when {
            token.isEmpty() -> Unit
            token == "third-party" || token == "3p" -> {
                thirdParty = true
                firstPartyOnly = false
            }
            token == "~third-party" || token == "first-party" || token == "1p" -> {
                thirdParty = false
                firstPartyOnly = true
            }
            token == "important" -> important = true
            token.startsWith("domain=") -> parseDomainListOption(token.removePrefix("domain="), domains, excludedDomains)
            token.startsWith("~") -> {
                val mapped = supportedAdBlockResourceTypes[token.removePrefix("~")] ?: return null
                excludedTypes.add(mapped)
            }
            else -> {
                val mapped = supportedAdBlockResourceTypes[token] ?: return null
                types.add(mapped)
            }
        }
    }
    return ParsedAdBlockOptions(thirdParty, firstPartyOnly, important, types, excludedTypes, domains, excludedDomains)
}

private fun parseDomainListOption(
    raw: String,
    domains: MutableList<String>,
    excludedDomains: MutableList<String>,
) {
    raw.split('|').forEach { item ->
        val clean = item.trim().lowercase().removeSuffix(".")
        when {
            clean.isEmpty() -> Unit
            clean.startsWith("~") -> clean.removePrefix("~").takeIf { it.isNotEmpty() }?.let(excludedDomains::add)
            else -> domains.add(clean)
        }
    }
}

internal fun parseAdBlockRuleForExtension(rule: String): ParsedAdBlockRule? {
    val trimmed = rule.trim()
    val cosmeticOrComment = trimmed.isEmpty() || trimmed.startsWith("##") ||
        trimmed.startsWith("#@#") || trimmed.startsWith("!") || "##" in trimmed || "#@#" in trimmed
    if (cosmeticOrComment) return null

    val isException = trimmed.startsWith("@@")
    val body = if (isException) trimmed.removePrefix("@@").trim() else trimmed
    val beforeOptions = body.substringBefore("$")
    val optionsPart = body.substringAfter("$", "")
    val opts = parseAdBlockOptions(optionsPart) ?: return null

    val withoutPrefix = beforeOptions.removePrefix("||").trim()
    val domain = withoutPrefix.substringBefore("^").substringBefore("/").trim().lowercase()
    val invalidDomain = domain.length < MIN_ADBLOCK_DOMAIN_LEN || '.' !in domain || '*' in domain
    if (invalidDomain) return null

    val slashIdx = withoutPrefix.indexOf('/')
    val pathPrefix = if (slashIdx >= 0) withoutPrefix.substring(slashIdx).substringBefore("^").trim() else ""
    return ParsedAdBlockRule(
        domain = domain,
        pathPrefix = pathPrefix,
        thirdParty = opts.thirdParty,
        firstPartyOnly = opts.firstPartyOnly,
        raw = trimmed,
        isException = isException,
        important = opts.important,
        types = opts.types,
        excludedTypes = opts.excludedTypes,
        domains = opts.domains,
        excludedDomains = opts.excludedDomains,
    )
}

internal fun domainMatchesPatternApex(host: String, pattern: String): Boolean {
    val cleanHost = host.trim().lowercase().removePrefix("*.").removeSuffix(".")
    val cleanPattern = pattern.trim().lowercase().removePrefix("*.").removeSuffix(".")
    if (cleanHost.isEmpty() || cleanPattern.isEmpty()) return false
    if (cleanHost == cleanPattern || cleanHost.endsWith(".$cleanPattern")) return true
    val bareHost = cleanHost.removePrefix("www.")
    val barePattern = cleanPattern.removePrefix("www.")
    return bareHost == barePattern || bareHost.endsWith(".$barePattern")
}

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
      media.memory_cache_max_size: 8192
      media.memory_caches_combined_limit_kb: 16384
      javascript.options.mem.high_water_mark: 32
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

private const val HTTP_DEFAULT_PORT = 80
private const val HTTPS_DEFAULT_PORT = 443

internal fun parseHttpHost(url: String?): String =
    url?.let { runCatching { Uri.parse(it).host.orEmpty().lowercase().trimEnd('.') }.getOrDefault("") }.orEmpty()

internal fun parseHttpOriginKey(url: String?): String {
    if (url.isNullOrBlank()) return ""
    val parsed = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return ""
    val scheme = parsed.scheme.orEmpty().lowercase()
    val host = parsed.host.orEmpty().lowercase().trimEnd('.')
    if (host.isEmpty()) return ""
    if (scheme != "http" && scheme != "https") return host
    val port = parsed.port
    val isDefaultPort = port <= 0 ||
        (scheme == "http" && port == HTTP_DEFAULT_PORT) ||
        (scheme == "https" && port == HTTPS_DEFAULT_PORT)
    return if (isDefaultPort) "$scheme://$host" else "$scheme://$host:$port"
}

internal fun lookupSitePermission(
    perms: Map<String, app.mbrowser.data.SitePermissionEntry>,
    url: String?,
): app.mbrowser.data.SitePermissionEntry? {
    val originKey = parseHttpOriginKey(url)
    if (originKey.isNotEmpty()) perms[originKey]?.let { return it }
    val host = parseHttpHost(url)
    if (host.isNotEmpty()) perms[host]?.let { return it }
    return null
}

internal data class RecentImageContext(val tabId: String, val uri: String, val time: Long)

internal class GeckoSharedRuntimeState(
    val mainHandler: Handler,
    val uploadStagingExecutor: ExecutorService,
    val pluginHookExecutor: ExecutorService = uploadStagingExecutor,
) {
    val sessions = ConcurrentHashMap<String, GeckoSession>()
    val sessionTouchOrder = ConcurrentHashMap<String, Long>()
    val deadSessions = ConcurrentHashMap.newKeySet<String>()
    val lastKnownTabs = ConcurrentHashMap<String, app.mbrowser.data.BrowserTabState>()
    val committedUrls = ConcurrentHashMap<String, String>()
    val sessionLoadSeq = ConcurrentHashMap<String, Long>()
    val sessionStartedSeq = ConcurrentHashMap<String, Long>()
    val loadWatchdogs = ConcurrentHashMap<String, Runnable>()
    val loadRetryCounts = ConcurrentHashMap<Pair<String, String>, Int>()
    val loadPhases = ConcurrentHashMap<String, PageLoadPhaseState>()
    val pendingOnlineRetries = ConcurrentHashMap<String, String>()
    val pendingLoads = mutableMapOf<String, Runnable>()
    val savedSessionStates = ConcurrentHashMap<String, GeckoSession.SessionState>()
    val lastPageBaseUrls = ConcurrentHashMap<String, String>()
    val sessionScrollY = ConcurrentHashMap<String, Int>()
    val sessionScrollChangedAtMs = ConcurrentHashMap<String, Long>()
    val fullscreenTabs = ConcurrentHashMap.newKeySet<String>()

    fun scrollYReset(tabId: String) {
        sessionScrollY[tabId] = 0
    }

    @Volatile
    var inPictureInPicture = false

    @Volatile
    var pipTabId: String? = null

    @Volatile
    var lastKnownFingerprint = app.mbrowser.data.FingerprintConfig()

    @Volatile
    var isNetworkOnline = true

    @Volatile
    var appInForeground = true

    @Volatile
    var networkEpoch = 1

    @Volatile
    var visibleTabId: String? = null

    @Volatile
    var disposed = false

    @Volatile
    var latestSitePermissions: Map<String, app.mbrowser.data.SitePermissionEntry> = emptyMap()

    val incognitoSitePermissions = ConcurrentHashMap<String, app.mbrowser.data.SitePermissionEntry>()

    @Volatile
    var blockThirdPartyCookiesPref = true

    fun runOnMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun hasActiveForegroundLoad(): Boolean {
        val id = visibleTabId ?: return false
        val inProgress = loadPhases[id]?.lastProgress?.let { it in 1..PRE_COMMIT_PROGRESS_MAX } == true
        return loadWatchdogs.containsKey(id) || inProgress
    }
}
