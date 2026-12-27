package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

data class ProxyHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
)

class ProxyHttpStreamResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyStream: InputStream,
    private val closeAction: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { bodyStream.close() }
            runCatching { closeAction() }
        }
    }
}

/**
 * Executes HTTP/HTTPS POST requests cleanly through authenticated HTTP, SOCKS5, or direct proxies.
 *
 * Uses a manual preemptive `CONNECT` handshake with `Proxy-Authorization` when tunneling HTTPS
 * through an HTTP proxy, avoiding Android `HttpURLConnection` (OkHttp 2.x) 407 retry bugs where an
 * un-drained 407 HTML body corrupts the retry's HTTP status line.
 */
object ProxyHttpExecutor {
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray? = null,
        proxy: Proxy = Proxy.NO_PROXY,
        proxyCredentials: HttpProxyCredentials? = null,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 90_000,
        maxResponseBytes: Int = MAX_HTTP_RESPONSE_BYTES,
        sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
    ): ProxyHttpResponse {
        val upperMethod = method.uppercase(Locale.ROOT)
        val parsedUrl = URL(url)
        val protocol = parsedUrl.protocol.lowercase(Locale.ROOT)
        check(protocol == "http" || protocol == "https") {
            dataStr(R.string.proxy_err_scheme, "Only HTTP and HTTPS protocols are allowed: %1\$s", protocol)
        }
        ProxyHttpTunnel.validateOutboundHeaders(headers)
        if (protocol == "https" && proxy.type() == Proxy.Type.HTTP) {
            return executeHttpsViaHttpConnect(
                method = upperMethod,
                parsedUrl = parsedUrl,
                headers = headers,
                bodyBytes = bodyBytes,
                proxy = proxy,
                proxyCredentials = proxyCredentials,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                maxResponseBytes = maxResponseBytes,
                sslSocketFactory = sslSocketFactory,
                hostnameVerifier = hostnameVerifier,
            )
        }
        return executeViaHttpUrlConnection(
            method = upperMethod,
            parsedUrl = parsedUrl,
            headers = headers,
            bodyBytes = bodyBytes,
            proxy = proxy,
            proxyCredentials = proxyCredentials,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            maxResponseBytes = maxResponseBytes,
            sslSocketFactory = sslSocketFactory,
            hostnameVerifier = hostnameVerifier,
        )
    }

    fun post(
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy = Proxy.NO_PROXY,
        proxyCredentials: HttpProxyCredentials? = null,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 90_000,
        sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
    ): ProxyHttpResponse = execute(
        method = "POST",
        url = url,
        headers = headers,
        bodyBytes = bodyBytes,
        proxy = proxy,
        proxyCredentials = proxyCredentials,
        connectTimeoutMs = connectTimeoutMs,
        readTimeoutMs = readTimeoutMs,
        sslSocketFactory = sslSocketFactory,
        hostnameVerifier = hostnameVerifier,
    )

    /**
     * Executes an HTTP/HTTPS POST request and returns a live streaming response body without
     * buffering the entire payload in memory first. Caller MUST close the returned response.
     */
    fun postStream(
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy = Proxy.NO_PROXY,
        proxyCredentials: HttpProxyCredentials? = null,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 90_000,
        sslSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
    ): ProxyHttpStreamResponse {
        val parsedUrl = URL(url)
        val protocol = parsedUrl.protocol.lowercase(Locale.ROOT)
        check(protocol == "http" || protocol == "https") {
            dataStr(R.string.proxy_err_scheme, "Only HTTP and HTTPS protocols are allowed: %1\$s", protocol)
        }
        ProxyHttpTunnel.validateOutboundHeaders(headers)

        if (protocol == "https" && proxy.type() == Proxy.Type.HTTP) {
            return executeHttpsViaHttpConnectStream(
                parsedUrl = parsedUrl,
                headers = headers,
                bodyBytes = bodyBytes,
                proxy = proxy,
                proxyCredentials = proxyCredentials,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                sslSocketFactory = sslSocketFactory,
                hostnameVerifier = hostnameVerifier,
            )
        }

        return executeViaHttpUrlConnectionStream(
            parsedUrl = parsedUrl,
            headers = headers,
            bodyBytes = bodyBytes,
            proxy = proxy,
            proxyCredentials = proxyCredentials,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            sslSocketFactory = sslSocketFactory,
            hostnameVerifier = hostnameVerifier,
        )
    }

    private fun executeHttpsViaHttpConnect(
        method: String,
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxResponseBytes: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyHttpResponse {
        val tunnel = ProxyHttpTunnel.openTunnelAndReadHead(
            method, parsedUrl, headers, bodyBytes, proxy, proxyCredentials,
            connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
        )
        try {
            val framing = parseResponseFraming(tunnel.headers)
            val rawBody = when {
                method == "HEAD" || tunnel.statusCode == HTTP_NO_CONTENT || tunnel.statusCode == HTTP_NOT_MODIFIED -> ByteArray(0)
                framing.isChunked -> readChunkedBody(tunnel.input, maxResponseBytes)
                framing.contentLength != null -> readExactBytes(tunnel.input, framing.contentLength, maxResponseBytes)
                else -> readStreamBounded(tunnel.input, maxResponseBytes)
            }
            val finalBody = if (isGzipEncoded(tunnel.headers["content-encoding"], rawBody.isNotEmpty())) {
                GZIPInputStream(ByteArrayInputStream(rawBody)).use { readStreamBounded(it, maxResponseBytes) }
            } else {
                rawBody
            }
            return ProxyHttpResponse(statusCode = tunnel.statusCode, headers = tunnel.headers, bodyBytes = finalBody)
        } finally {
            tunnel.closeSockets()
        }
    }

    private fun executeViaHttpUrlConnection(
        method: String,
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        maxResponseBytes: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyHttpResponse {
        HttpProxyAuthentication.use(proxy, proxyCredentials).use {
            val conn = openConfiguredConnection(
                method, parsedUrl, headers, bodyBytes != null, proxy, proxyCredentials,
                connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
            )
            try {
                if (bodyBytes != null) writeRequestBody(conn, bodyBytes)
                val code = conn.responseCode
                val rawStream = if (code in HTTP_OK_MIN..HTTP_OK_MAX) conn.inputStream else conn.errorStream
                val rawBody = rawStream?.use { readStreamBounded(it, maxResponseBytes) } ?: ByteArray(0)
                val finalBody = if (isGzipEncoded(conn.contentEncoding, rawBody.isNotEmpty())) {
                    GZIPInputStream(ByteArrayInputStream(rawBody)).use { readStreamBounded(it, maxResponseBytes) }
                } else {
                    rawBody
                }
                return ProxyHttpResponse(statusCode = code, headers = collectConnectionHeaders(conn), bodyBytes = finalBody)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun openConfiguredConnection(
        method: String,
        parsedUrl: URL,
        headers: Map<String, String>,
        hasBody: Boolean,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): HttpURLConnection {
        headers.forEach { (k, v) -> validateHeaderPair(k, v) }
        return (parsedUrl.openConnection(proxy) as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                this.sslSocketFactory = sslSocketFactory
                this.hostnameVerifier = hostnameVerifier
            }
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = hasBody
            instanceFollowRedirects = false
            useCaches = false
            headers.forEach { (k, v) ->
                if (k.trim().lowercase(Locale.ROOT) !in ProxyHttpTunnel.SKIP_REQUEST_HEADERS) {
                    setRequestProperty(k, v)
                }
            }
            if (parsedUrl.protocol.equals("http", ignoreCase = true) &&
                proxy.type() == Proxy.Type.HTTP &&
                proxyCredentials != null
            ) {
                setRequestProperty("Proxy-Authorization", proxyCredentials.basicHeader())
            }
        }
    }

    private fun writeRequestBody(conn: HttpURLConnection, bodyBytes: ByteArray) {
        conn.outputStream.use { out ->
            out.write(bodyBytes)
            out.flush()
        }
    }

    private fun collectConnectionHeaders(conn: HttpURLConnection): Map<String, String> {
        val respHeaders = linkedMapOf<String, String>()
        conn.headerFields?.forEach { (k, vals) ->
            if (!k.isNullOrBlank() && !vals.isNullOrEmpty()) {
                respHeaders[k.trim().lowercase(Locale.ROOT)] = vals.joinToString(", ")
            }
        }
        return respHeaders
    }

    private fun isGzipEncoded(contentEncoding: String?, hasPayload: Boolean): Boolean =
        contentEncoding?.equals("gzip", ignoreCase = true) == true && hasPayload

    private fun wrapGzipIfNonEmpty(rawStream: InputStream): InputStream {
        val pushback = PushbackInputStream(rawStream, 1)
        val first = pushback.read()
        if (first < 0) return ByteArrayInputStream(ByteArray(0))
        pushback.unread(first)
        return GZIPInputStream(pushback)
    }

    private fun executeHttpsViaHttpConnectStream(
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyHttpStreamResponse {
        val tunnel = ProxyHttpTunnel.openTunnelAndReadHead(
            "POST", parsedUrl, headers, bodyBytes, proxy, proxyCredentials,
            connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
        )
        var handedOff = false
        try {
            val framing = parseResponseFraming(tunnel.headers)
            val rawStream: InputStream = when {
                tunnel.statusCode == HTTP_NO_CONTENT || tunnel.statusCode == HTTP_NOT_MODIFIED -> ByteArrayInputStream(ByteArray(0))
                framing.isChunked -> ChunkedBodyInputStream(tunnel.input)
                framing.contentLength != null -> FixedLengthInputStream(tunnel.input, framing.contentLength)
                else -> tunnel.input
            }
            val hasBody = tunnel.statusCode != HTTP_NO_CONTENT &&
                tunnel.statusCode != HTTP_NOT_MODIFIED &&
                framing.contentLength != 0L
            val finalStream: InputStream =
                if (isGzipEncoded(tunnel.headers["content-encoding"], hasBody)) {
                    wrapGzipIfNonEmpty(rawStream)
                } else {
                    rawStream
                }
            val response = ProxyHttpStreamResponse(tunnel.statusCode, tunnel.headers, finalStream, tunnel.closeSockets)
            handedOff = true
            return response
        } finally {
            if (!handedOff) tunnel.closeSockets()
        }
    }

    private fun executeViaHttpUrlConnectionStream(
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyHttpStreamResponse {
        var opened: HttpURLConnection? = null
        var handedOff = false
        try {
            val (conn, code) = HttpProxyAuthentication.use(proxy, proxyCredentials).use {
                val c = openConfiguredConnection(
                    "POST", parsedUrl, headers, true, proxy, proxyCredentials,
                    connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
                )
                opened = c
                writeRequestBody(c, bodyBytes)
                c to c.responseCode
            }
            val rawStream: InputStream = (if (code in HTTP_OK_MIN..HTTP_OK_MAX) conn.inputStream else conn.errorStream)
                ?: ByteArrayInputStream(ByteArray(0))
            val finalStream: InputStream =
                if (isGzipEncoded(conn.contentEncoding, code != HTTP_NO_CONTENT && code != HTTP_NOT_MODIFIED)) {
                    wrapGzipIfNonEmpty(rawStream)
                } else {
                    rawStream
                }
            val response = ProxyHttpStreamResponse(
                statusCode = code,
                headers = collectConnectionHeaders(conn),
                bodyStream = finalStream,
                closeAction = { runCatching { conn.disconnect() } },
            )
            handedOff = true
            return response
        } finally {
            if (!handedOff) runCatching { opened?.disconnect() }
        }
    }

    internal fun validateHeaderPair(key: String, value: String) = ProxyHttpTunnel.validateHeaderPair(key, value)

    private const val HTTP_OK_MIN = ProxyHttpTunnel.HTTP_OK_MIN
    private const val HTTP_OK_MAX = ProxyHttpTunnel.HTTP_OK_MAX
    private const val HTTP_NO_CONTENT = ProxyHttpTunnel.HTTP_NO_CONTENT
    private const val HTTP_NOT_MODIFIED = ProxyHttpTunnel.HTTP_NOT_MODIFIED
    private const val MAX_HTTP_RESPONSE_BYTES = ProxyHttpTunnel.MAX_HTTP_RESPONSE_BYTES
}
