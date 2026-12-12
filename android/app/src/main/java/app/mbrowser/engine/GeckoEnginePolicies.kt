package app.mbrowser.engine

import android.net.Uri
import android.os.Handler
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService

private const val DEFAULT_SLOW_SCRIPT_WINDOW_MS = 30_000L
private const val DEFAULT_MAX_SLOW_SCRIPT_CONTINUES = 2
private const val MIN_ADBLOCK_DOMAIN_LEN = 3

internal data class ParsedAdBlockRule(
    val domain: String,
    val pathPrefix: String = "",
    val thirdParty: Boolean = false,
    val raw: String,
)

internal fun parseAdBlockRuleForExtension(rule: String): ParsedAdBlockRule? {
    val trimmed = rule.trim()
    val unsupported = trimmed.isEmpty() || trimmed.startsWith("##") || trimmed.startsWith("!")
    if (unsupported || trimmed.startsWith("@@")) {
        return null
    }
    val beforeOptions = trimmed.substringBefore("$")
    val optionsPart = trimmed.substringAfter("$", "").lowercase()
    val thirdParty = optionsPart.split(',').any { it.trim() == "third-party" }
    val withoutPrefix = beforeOptions.removePrefix("||").trim()
    val domain = withoutPrefix.substringBefore("^").substringBefore("/").trim().lowercase()
    if (domain.length < MIN_ADBLOCK_DOMAIN_LEN || '.' !in domain) return null
    val slashIdx = withoutPrefix.indexOf('/')
    val pathPrefix = if (slashIdx >= 0) {
        withoutPrefix.substring(slashIdx).substringBefore("^").trim()
    } else ""
    return ParsedAdBlockRule(domain = domain, pathPrefix = pathPrefix, thirdParty = thirdParty, raw = trimmed)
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

internal fun parseHttpHost(url: String?): String =
    url?.let { runCatching { Uri.parse(it).host.orEmpty().lowercase() }.getOrDefault("") }.orEmpty()

internal data class RecentImageContext(val tabId: String, val uri: String, val time: Long)

internal class GeckoSharedRuntimeState(
    val mainHandler: Handler,
    val uploadStagingExecutor: ExecutorService,
) {
    val sessions = ConcurrentHashMap<String, GeckoSession>()
    val deadSessions = ConcurrentHashMap.newKeySet<String>()
    val lastKnownTabs = ConcurrentHashMap<String, app.mbrowser.data.BrowserTabState>()
    val sessionLoadSeq = ConcurrentHashMap<String, Long>()
    val sessionStartedSeq = ConcurrentHashMap<String, Long>()
    val loadWatchdogs = ConcurrentHashMap<String, Runnable>()
    val loadRetryCounts = ConcurrentHashMap<Pair<String, String>, Int>()
    val loadPhases = ConcurrentHashMap<String, PageLoadPhaseState>()
    val pendingOnlineRetries = ConcurrentHashMap<String, String>()
    val pendingLoads = mutableMapOf<String, Runnable>()
    val savedSessionStates = ConcurrentHashMap<String, GeckoSession.SessionState>()
    val httpsFallbackAttempted = ConcurrentHashMap<Pair<String, String>, Long>()
    val lastPageBaseUrls = ConcurrentHashMap<String, String>()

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
