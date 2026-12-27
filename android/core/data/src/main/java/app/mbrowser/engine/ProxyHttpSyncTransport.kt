package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream

private const val SYNC_CONNECT_TIMEOUT_MS = 15_000
private const val SYNC_READ_TIMEOUT_MS = 30_000
private const val SYNC_MAX_RESPONSE_BYTES = 4 * 1024 * 1024
private const val SYNC_COPY_BUF_BYTES = 16 * 1024
private const val HTTP_OK_START = 200
private const val HTTP_OK_END = 299
private const val HASH_MULTIPLIER = 31

data class SyncHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncHttpResponse) return false
        return statusCode == other.statusCode &&
            headers == other.headers &&
            bodyBytes.contentEquals(other.bodyBytes)
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = HASH_MULTIPLIER * result + headers.hashCode()
        result = HASH_MULTIPLIER * result + bodyBytes.contentHashCode()
        return result
    }
}

data class SyncHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyBytes: ByteArray? = null,
    val maxResponseBytes: Int = SYNC_MAX_RESPONSE_BYTES,
    val connectTimeoutMs: Int = SYNC_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Int = SYNC_READ_TIMEOUT_MS,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncHttpRequest) return false
        val sameTarget = method == other.method && url == other.url
        return sameTarget && headers == other.headers && bodyBytes.contentEquals(other.bodyBytes)
    }

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = HASH_MULTIPLIER * result + url.hashCode()
        result = HASH_MULTIPLIER * result + headers.hashCode()
        result = HASH_MULTIPLIER * result + (bodyBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Bounded HTTP/HTTPS transport for GET/PUT/DELETE sync requests over per-site proxies.
 */
object ProxyHttpSyncTransport {
    private val allowedMethods = setOf("GET", "PUT", "DELETE")

    fun execute(
        request: SyncHttpRequest,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): SyncHttpResponse {
        val method = request.method.uppercase(Locale.ROOT)
        require(method in allowedMethods) {
            dataStr(R.string.proxy_sync_method, "Unsupported HTTP method: %1\$s", method)
        }
        val cleanUrl = request.url.trim()
        require(cleanUrl.startsWith("http://", true) || cleanUrl.startsWith("https://", true)) {
            dataStr(R.string.transfer_err_http_schemes, "Only HTTP and HTTPS links are supported")
        }
        val parsedUrl = URL(cleanUrl)
        val (proxy, credentials) = resolveProxy(cleanUrl)
        val cleanHeaders = LinkedHashMap<String, String>()
        request.headers.forEach { (k, v) ->
            try {
                ProxyHttpExecutor.validateHeaderPair(k, v)
            } catch (err: IOException) {
                throw IllegalArgumentException(err.message, err)
            }
            val cleanKey = k.trim()
            if (cleanKey.isNotEmpty()) cleanHeaders[cleanKey] = v.trim()
        }
        if (parsedUrl.protocol.equals("https", true) && proxy.type() == Proxy.Type.HTTP) {
            val tunnelResp = ProxyHttpExecutor.execute(
                method = method,
                url = cleanUrl,
                headers = cleanHeaders,
                bodyBytes = request.bodyBytes,
                proxy = proxy,
                proxyCredentials = credentials,
                connectTimeoutMs = request.connectTimeoutMs,
                readTimeoutMs = request.readTimeoutMs,
                maxResponseBytes = request.maxResponseBytes,
            )
            return SyncHttpResponse(
                statusCode = tunnelResp.statusCode,
                headers = tunnelResp.headers,
                bodyBytes = tunnelResp.bodyBytes,
            )
        }
        return HttpProxyAuthentication.use(proxy, credentials).use {
            val conn = parsedUrl.openConnection(proxy) as HttpURLConnection
            try {
                configureConnection(conn, method, parsedUrl, request, cleanHeaders, proxy, credentials)
                writeBodyIfPresent(conn, request.bodyBytes)
                val code = conn.responseCode
                val stream = if (code in HTTP_OK_START..HTTP_OK_END) conn.inputStream else conn.errorStream
                val rawBytes = stream?.use { readBounded(it, request.maxResponseBytes) } ?: ByteArray(0)
                val body = decodeGzipIfNeeded(conn.contentEncoding, rawBytes, request.maxResponseBytes)
                SyncHttpResponse(
                    statusCode = code,
                    headers = readLowerHeaders(conn),
                    bodyBytes = body,
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun configureConnection(
        conn: HttpURLConnection,
        method: String,
        parsedUrl: URL,
        request: SyncHttpRequest,
        cleanHeaders: Map<String, String>,
        proxy: Proxy,
        credentials: HttpProxyCredentials?,
    ) {
        conn.requestMethod = method
        conn.connectTimeout = request.connectTimeoutMs
        conn.readTimeout = request.readTimeoutMs
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("Accept-Encoding", "gzip")
        cleanHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        if (parsedUrl.protocol.equals("http", true) && proxy.type() == Proxy.Type.HTTP) {
            credentials?.let { conn.setRequestProperty("Proxy-Authorization", it.basicHeader()) }
        }
    }

    private fun writeBodyIfPresent(conn: HttpURLConnection, bodyBytes: ByteArray?) {
        if (bodyBytes == null) return
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(bodyBytes.size)
        conn.outputStream.use { out -> out.write(bodyBytes) }
    }

    private fun decodeGzipIfNeeded(encoding: String?, rawBytes: ByteArray, maxBytes: Int): ByteArray =
        if (encoding.equals("gzip", ignoreCase = true) && rawBytes.isNotEmpty()) {
            GZIPInputStream(ByteArrayInputStream(rawBytes)).use { readBounded(it, maxBytes) }
        } else {
            rawBytes
        }

    private fun readLowerHeaders(conn: HttpURLConnection): Map<String, String> = buildMap {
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

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(SYNC_COPY_BUF_BYTES)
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
}
