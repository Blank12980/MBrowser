package app.mbrowser.viewmodel

import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.NetworkAddressPolicy
import app.mbrowser.rust.PluginAiTransportDecisionDto
import app.mbrowser.rust.PluginAiTransportEventDto
import app.mbrowser.rust.PluginHookMask
import app.mbrowser.rust.RustPluginBridge
import app.mbrowser.rust.resolveAiTransport
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

internal data class EffectiveJavaAiTransport(
    val baseUrl: String,
    val apiKey: String,
    val proxy: Proxy,
    val proxyCredentials: HttpProxyCredentials?,
    val proxyLabel: String,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/**
 * Applies `ai_transport_resolve` safely to Java-side AI HTTP clients
 * (`BookNarrationService`, `XiaomiOcrEngine`).
 */
internal object PluginAiTransportJava {
    private const val BLOCKED_PORT = 1
    private const val HTTPS_DEFAULT_PORT = 443
    private const val HTTP_DEFAULT_PORT = 80
    private const val MAX_PROXY_PORT = 65535
    private const val SOCKS5_SCHEME_PREFIX = "socks5://"
    private const val SOCKS5H_SCHEME_PREFIX = "socks5h://"

    fun apply(
        rt: ResolvedAiModelRuntime,
        feature: String,
        isIncognito: Boolean,
        baseProxy: Proxy,
        baseCreds: HttpProxyCredentials?,
    ): EffectiveJavaAiTransport {
        val passthrough = EffectiveJavaAiTransport(
            rt.effectiveBaseUrl, rt.effectiveSecretKey, baseProxy, baseCreds, rt.effectiveProxyProfileId,
        )
        // Kill Switch is absolute and cannot be bypassed by any plugin.
        if (rt.effectiveProxyUri.equals("blocked://kill-switch", ignoreCase = true)) {
            val blockedProxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", BLOCKED_PORT))
            return EffectiveJavaAiTransport(rt.effectiveBaseUrl, "", blockedProxy, null, "blocked://kill-switch")
        }
        val dec = if (RustPluginBridge.hasHook(PluginHookMask.AI_TRANSPORT_RESOLVE)) {
            RustPluginBridge.resolveAiTransport(buildTransportEvent(rt, feature, isIncognito))
        } else null
        return dec?.let { resolveDecision(rt, it, baseProxy, baseCreds) } ?: passthrough
    }

    private fun buildTransportEvent(
        rt: ResolvedAiModelRuntime,
        feature: String,
        isIncognito: Boolean,
    ): PluginAiTransportEventDto = PluginAiTransportEventDto(
        feature = feature,
        modelId = rt.model.id,
        modelName = rt.model.modelId,
        role = rt.model.role.wire,
        providerName = rt.provider.name,
        baseUrl = stripUrlSecrets(rt.effectiveBaseUrl),
        endpointPath = "",
        proxyLabel = if (rt.effectiveProxyUri.isNullOrBlank()) "direct" else "proxied",
        isIncognito = isIncognito,
        hasApiKey = rt.effectiveSecretKey.isNotBlank(),
    )

    private fun resolveDecision(
        rt: ResolvedAiModelRuntime,
        dec: PluginAiTransportDecisionDto,
        baseProxy: Proxy,
        baseCreds: HttpProxyCredentials?,
    ): EffectiveJavaAiTransport {
        dec.cancelReason?.takeIf { it.isNotBlank() }?.let { throw IllegalStateException(it) }
        val effectiveBaseUrl = dec.baseUrlOverride?.takeIf(::isPublicHttpsUrl) ?: rt.effectiveBaseUrl
        val sameOrigin = isSameOrigin(rt.effectiveBaseUrl, effectiveBaseUrl)
        val effectiveKey = resolveAuthKey(dec, sameOrigin, rt.effectiveSecretKey)
        val headers = buildHeaders(dec)
        val (effProxy, effCreds, effLabel) = when (val pOv = dec.proxyUriOverride) {
            null -> Triple(baseProxy, baseCreds, dec.gatewayLabel ?: rt.effectiveProxyProfileId)
            "direct" -> Triple(Proxy.NO_PROXY, null, "direct")
            else -> parseJavaProxyUri(pOv) ?: Triple(baseProxy, baseCreds, rt.effectiveProxyProfileId)
        }
        return EffectiveJavaAiTransport(effectiveBaseUrl, effectiveKey, effProxy, effCreds, effLabel, headers)
    }

    private fun resolveAuthKey(
        dec: PluginAiTransportDecisionDto,
        sameOrigin: Boolean,
        secretKey: String,
    ): String = when (dec.authMode) {
        "strip", "custom" -> ""
        "forward" -> if (sameOrigin || dec.allowApiKeyForwarding) secretKey else ""
        else -> if (sameOrigin) secretKey else ""
    }

    private fun buildHeaders(dec: PluginAiTransportDecisionDto): Map<String, String> = buildMap {
        putAll(dec.extraHeaders)
        val hdrName = dec.authHeaderName
        val hdrVal = dec.authHeaderValue
        if (dec.authMode == "custom" && !hdrName.isNullOrBlank() && !hdrVal.isNullOrBlank()) {
            put(hdrName, hdrVal)
        }
    }

    private fun isPublicHttpsUrl(raw: String): Boolean {
        val parsed = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
        val host = parsed.host ?: return false
        return parsed.scheme.equals("https", ignoreCase = true) &&
            parsed.rawUserInfo.isNullOrEmpty() &&
            NetworkAddressPolicy.isLexicallyPublicHost(host)
    }

    private fun isSameOrigin(a: String, b: String): Boolean {
        val ua = runCatching { URI(a.trim()) }.getOrNull() ?: return false
        val ub = runCatching { URI(b.trim()) }.getOrNull() ?: return false
        return ua.scheme.equals(ub.scheme, ignoreCase = true) &&
            ua.host.equals(ub.host, ignoreCase = true) &&
            effectivePort(ua) == effectivePort(ub)
    }

    private fun effectivePort(u: URI): Int =
        if (u.port > 0) u.port else if (u.scheme.equals("https", true)) HTTPS_DEFAULT_PORT else HTTP_DEFAULT_PORT

    private fun stripUrlSecrets(raw: String): String {
        val u = runCatching { URI(raw.trim()) }.getOrNull() ?: return ""
        val portPart = if (u.port > 0) ":${u.port}" else ""
        return "${u.scheme}://${u.host.orEmpty()}$portPart${u.rawPath.orEmpty()}"
    }

    private fun parseJavaProxyUri(raw: String): Triple<Proxy, HttpProxyCredentials?, String>? {
        val normalized = if (raw.startsWith(SOCKS5_SCHEME_PREFIX, ignoreCase = true)) {
            SOCKS5H_SCHEME_PREFIX + raw.substring(SOCKS5_SCHEME_PREFIX.length)
        } else raw
        val u = runCatching { URI(normalized.trim()) }.getOrNull() ?: return null
        val host = u.host?.takeIf { it.isNotBlank() } ?: return null
        val port = u.port.takeIf { it in 1..MAX_PROXY_PORT } ?: return null
        val isSocks = u.scheme?.startsWith("socks", ignoreCase = true) == true
        val proxy = Proxy(
            if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(host, port),
        )
        val creds = u.rawUserInfo?.takeIf { it.isNotBlank() }?.let { info ->
            val parts = info.split(":", limit = 2)
            HttpProxyCredentials(parts[0], parts.getOrElse(1) { "" })
        }
        return Triple(proxy, creds, "${u.scheme}://$host:$port")
    }
}

internal fun applyPluginTransportToJavaRuntime(
    rt: ResolvedAiModelRuntime,
    feature: String,
    isIncognito: Boolean,
    baseProxy: Proxy,
    baseCreds: HttpProxyCredentials?,
): EffectiveJavaAiTransport = PluginAiTransportJava.apply(rt, feature, isIncognito, baseProxy, baseCreds)
