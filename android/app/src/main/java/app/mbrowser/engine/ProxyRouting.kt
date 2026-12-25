package app.mbrowser.engine

import app.mbrowser.R
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SiteProxyRule
import java.io.IOException
import java.net.IDN
import java.net.URI
import java.net.URL

internal val PROXY_BLOCKED_MESSAGE: String
    get() = appStr(
        R.string.proxy_blocked_message,
        "Kill Switch blocked the request. Check the proxy profile and retry.",
    )

internal fun normalizedProxyHost(raw: String): String? {
    val host = raw.trim().removeSuffix(".").lowercase()
    if (host.isEmpty()) return null
    return runCatching {
        if (':' in host) {
            val ip = host.removeSurrounding("[", "]")
            URI("http://[$ip]").host?.takeIf { it == "[$ip]" }
        } else {
            IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).takeIf { it.isNotEmpty() && !it.endsWith('.') }
        }
    }.getOrNull()
}

internal fun proxySiteHost(url: String?): String? {
    if (url == null || '\\' in url) return null
    val parsed = runCatching { URL(url) }.getOrNull() ?: return null
    if (parsed.protocol !in setOf("http", "https") || parsed.port !in -1..65535) return null
    return normalizedProxyHost(parsed.host)
}

internal fun normalizedProxyPattern(raw: String): String? {
    val pattern = raw.trim()
    val host = normalizedProxyHost(pattern.removePrefix("*.")) ?: return null
    return if (pattern.startsWith("*.")) "*.$host" else host
}

internal fun proxyEndpointHost(raw: String): String = raw.trim().removeSurrounding("[", "]")

internal fun isLoopbackProxyHost(host: String): Boolean = host in LOOPBACK_HOSTS

private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]")

internal fun isValidProxyEndpoint(host: String, port: Int): Boolean =
    port in 1..65535 && normalizedProxyHost(host) != null

internal class ProxyRouteBlocked : IOException() {
    override val message: String get() = PROXY_BLOCKED_MESSAGE
}

internal data class ProxyRoute(val profile: ProxyProfile? = null, val blocked: Boolean = false) {
    val required: Boolean get() = blocked || profile != null
    val label: String
        get() = if (blocked) {
            appStr(R.string.proxy_route_blocked_label, "Blocked · Kill Switch")
        } else {
            profile?.name ?: appStr(R.string.proxy_route_direct_label, "Direct")
        }

    fun checkedProfile(): ProxyProfile? {
        if (blocked) throw ProxyRouteBlocked()
        return profile
    }
}

/** Keep precedence in sync with selectProxy in the built-in extension. */
internal class ProxyRouting(
    private val profiles: List<ProxyProfile>,
    val rules: List<SiteProxyRule>,
    val globalId: String,
    val privateId: String,
    val killSwitch: Boolean,
) {
    fun route(id: String): ProxyRoute {
        if (id == "direct") return ProxyRoute()
        val profile = profiles.firstOrNull { it.id == id }
        return when {
            profile == null -> ProxyRoute(blocked = killSwitch)
            profile.protocol == ProxyProtocol.DIRECT -> ProxyRoute()
            !isValidProxyEndpoint(profile.host, profile.port) -> ProxyRoute(blocked = killSwitch)
            else -> ProxyRoute(profile)
        }
    }

    fun resolve(url: String?, incognito: Boolean, privateEnabled: Boolean, documentUrl: String? = null): ProxyRoute {
        val host = proxySiteHost(url).orEmpty()
        val parentHost = documentUrl?.let(::proxySiteHost).orEmpty()
        if (isLoopbackProxyHost(host) && (documentUrl == null || isLoopbackProxyHost(parentHost))) {
            return ProxyRoute()
        }
        val parent = documentUrl?.let { matchingRule(parentHost, resourcesOnly = true) }
        val target = matchingRule(host, resourcesOnly = documentUrl != null)
        val rule = when {
            parent == null -> target
            killSwitch && route(parent.proxyProfileId).required -> parent
            else -> target ?: parent
        }
        return when {
            rule != null -> route(rule.proxyProfileId)
            incognito -> if (privateEnabled) route(privateId) else ProxyRoute()
            else -> route(globalId)
        }
    }

    fun downloadRoute(url: String, tab: app.mbrowser.data.BrowserTabState): ProxyRoute {
        val parent = matchingRule(proxySiteHost(tab.url).orEmpty(), resourcesOnly = true)
        if (killSwitch && parent != null) {
            val inherited = route(parent.proxyProfileId)
            if (inherited.required) return inherited
        }
        return resolve(url, tab.incognito, tab.incognitoProxyEnabled)
    }

    // The transfer engine retains the same transport for redirects and parallel byte ranges.
    fun checkDirectDestination(incognito: Boolean, privateEnabled: Boolean): ((String) -> Unit)? =
        if (!killSwitch) null else { target ->
            if (resolve(target, incognito, privateEnabled).required) throw ProxyRouteBlocked()
        }

    private fun matchingRule(host: String, resourcesOnly: Boolean) = rules.firstOrNull {
        it.enabled && (!resourcesOnly || it.proxyAllSubresources) && domainMatchesPatternApex(host, asciiPattern(it.domainPattern))
    }

    // Profiles saved before normalization can contain Unicode domains.
    private fun asciiPattern(pattern: String): String =
        if (pattern.all { it <= '\u007f' }) pattern else normalizedProxyPattern(pattern) ?: pattern
}
