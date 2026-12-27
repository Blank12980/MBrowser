package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

private const val DEFAULT_GET_CONNECT_TIMEOUT_MS = 15_000
private const val DEFAULT_GET_READ_TIMEOUT_MS = 30_000
private const val DEFAULT_GET_MAX_BYTES = 8 * 1024 * 1024
private const val DEFAULT_GET_MAX_REDIRECTS = 5
private const val HTTP_OK_START = 200
private const val HTTP_OK_END = 299
private const val HTTP_REDIRECT_301 = 301
private const val HTTP_REDIRECT_302 = 302
private const val HTTP_REDIRECT_303 = 303
private const val HTTP_REDIRECT_307 = 307
private const val HTTP_REDIRECT_308 = 308
private const val GET_COPY_BUF_BYTES = 16 * 1024
private const val HASH_MULTIPLIER = 31

data class ProxyHttpGetResponse(
    val statusCode: Int,
    val finalUrl: String,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProxyHttpGetResponse) return false
        return statusCode == other.statusCode &&
            finalUrl == other.finalUrl &&
            headers == other.headers &&
            bodyBytes.contentEquals(other.bodyBytes)
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = HASH_MULTIPLIER * result + finalUrl.hashCode()
        result = HASH_MULTIPLIER * result + headers.hashCode()
        result = HASH_MULTIPLIER * result + bodyBytes.contentHashCode()
        return result
    }
}

/**
 * Proxy-aware HTTP/HTTPS GET client supporting bounded downloads, gzip decompression,
 * CRLF-safe request headers, Basic Auth pass-through, and safe redirect following.
 */
object ProxyHttpGetClient {
    private val redirectCodes = setOf(
        HTTP_REDIRECT_301,
        HTTP_REDIRECT_302,
        HTTP_REDIRECT_303,
        HTTP_REDIRECT_307,
        HTTP_REDIRECT_308,
    )

    fun executeGet(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Int = DEFAULT_GET_MAX_BYTES,
        connectTimeoutMs: Int = DEFAULT_GET_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_GET_READ_TIMEOUT_MS,
        maxRedirects: Int = DEFAULT_GET_MAX_REDIRECTS,
        pinFirstProxy: Boolean = false,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): ProxyHttpGetResponse {
        var currentUrl = url.trim()
        require(currentUrl.startsWith("http://", true) || currentUrl.startsWith("https://", true)) {
            dataStr(R.string.transfer_err_http_schemes, "Only HTTP and HTTPS links are supported")
        }
        var pinnedRoute: Pair<Proxy, HttpProxyCredentials?>? = null
        var hasPinnedRoute = false
        val startedPublicHost = NetworkAddressPolicy.isLexicallyPublicHost(URL(currentUrl).host.orEmpty())
        var activeHeaders = headers
        for (hop in 0..maxRedirects) {
            val route = if (hasPinnedRoute) pinnedRoute!! else resolveProxy(currentUrl)
            if (pinFirstProxy && !hasPinnedRoute) {
                pinnedRoute = route
                hasPinnedRoute = true
            }
            val (proxy, proxyCredentials) = route
            val parsedUrl = URL(currentUrl)
            val response = performSingleGet(
                parsedUrl = parsedUrl,
                headers = activeHeaders,
                proxy = proxy,
                proxyCredentials = proxyCredentials,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                maxBytes = maxBytes,
            )
            if (response.statusCode in redirectCodes) {
                val location = response.headers["location"]?.takeIf { it.isNotBlank() } ?: return response
                val next = resolveSafeRedirect(currentUrl, location, startedPublicHost) ?: return response
                if (!isSameHttpOrigin(parsedUrl, URL(next))) {
                    activeHeaders = activeHeaders.filterKeys { key ->
                        val lower = key.lowercase(Locale.ROOT)
                        lower != "authorization" && lower != "proxy-authorization" && lower != "cookie"
                    }
                }
                currentUrl = next
                continue
            }
            return response
        }
        throw IOException(
            dataStr(R.string.proxy_get_redirects, "Redirect limit exceeded (%1\$d)", maxRedirects),
        )
    }

    private fun isSameHttpOrigin(a: URL, b: URL): Boolean =
        a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            effectiveUrlPort(a) == effectiveUrlPort(b)

    private fun effectiveUrlPort(url: URL): Int =
        if (url.port > 0) url.port else url.defaultPort

    private fun performSingleGet(
        parsedUrl: URL,
        headers: Map<String, String>,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxBytes: Int,
    ): ProxyHttpGetResponse {
        return HttpProxyAuthentication.use(proxy, proxyCredentials).use {
            val conn = parsedUrl.openConnection(proxy) as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept-Encoding", "gzip")
                applyRequestHeaders(conn, parsedUrl, headers, proxy, proxyCredentials)
                val code = conn.responseCode
                val rawStream = if (code in HTTP_OK_START..HTTP_OK_END) conn.inputStream else conn.errorStream
                val rawBytes = rawStream?.use { readBoundedBytes(it, maxBytes) } ?: ByteArray(0)
                val finalBytes = decodeResponseBody(conn.contentEncoding, rawBytes, maxBytes)
                ProxyHttpGetResponse(
                    statusCode = code,
                    finalUrl = parsedUrl.toString(),
                    headers = collectLowerHeaders(conn),
                    bodyBytes = finalBytes,
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun applyRequestHeaders(
        conn: HttpURLConnection,
        parsedUrl: URL,
        headers: Map<String, String>,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
    ) {
        headers.forEach { (k, v) ->
            try {
                ProxyHttpExecutor.validateHeaderPair(k, v)
            } catch (err: IOException) {
                throw IllegalArgumentException(err.message, err)
            }
            val cleanKey = k.trim()
            val cleanVal = v.trim()
            if (cleanKey.isNotEmpty()) conn.setRequestProperty(cleanKey, cleanVal)
        }
        if (parsedUrl.protocol.equals("http", true) && proxy.type() == Proxy.Type.HTTP) {
            proxyCredentials?.let { conn.setRequestProperty("Proxy-Authorization", it.basicHeader()) }
        }
    }

    private fun decodeResponseBody(contentEncoding: String?, rawBytes: ByteArray, maxBytes: Int): ByteArray =
        if (contentEncoding.equals("gzip", ignoreCase = true) && rawBytes.isNotEmpty()) {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { readBoundedBytes(it, maxBytes) }
        } else {
            rawBytes
        }

    private fun collectLowerHeaders(conn: HttpURLConnection): Map<String, String> = buildMap {
        var idx = 0
        while (true) {
            val value = conn.getHeaderField(idx) ?: break
            val key = conn.getHeaderFieldKey(idx)
            if (key != null) {
                val lower = key.lowercase(Locale.ROOT)
                val existing = this[lower]
                put(lower, if (existing == null) value else "$existing, $value")
            }
            idx++
        }
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(GET_COPY_BUF_BYTES)
        while (true) {
            val read = input.read(buf)
            if (read < 0) return out.toByteArray()
            if (read > maxBytes - out.size()) {
                throw IOException(
                    dataStr(R.string.proxy_get_max_bytes, "Server response exceeds %1\$d byte limit", maxBytes),
                )
            }
            out.write(buf, 0, read)
        }
    }

    private fun resolveSafeRedirect(current: String, location: String, startedPublicHost: Boolean): String? = runCatching {
        val target = URL(URL(current), location)
        val proto = target.protocol.lowercase(Locale.ROOT)
        val isHttp = proto == "http" || proto == "https"
        val downgrade = current.startsWith("https://", true) && proto == "http"
        val publicToPrivate = startedPublicHost && !NetworkAddressPolicy.isLexicallyPublicHost(target.host.orEmpty())
        val allowed = isHttp && !downgrade && !publicToPrivate
        if (allowed) target.toString() else null
    }.getOrNull()
}
