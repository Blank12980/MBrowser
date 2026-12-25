package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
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
    ): ProxyHttpResponse {
        val parsedUrl = URL(url)
        val protocol = parsedUrl.protocol.lowercase(Locale.ROOT)
        check(protocol == "http" || protocol == "https") {
            dataStr(R.string.proxy_err_scheme, "Only HTTP and HTTPS protocols are allowed: %1\$s", protocol)
        }
        validateOutboundHeaders(headers)

        if (protocol == "https" && proxy.type() == Proxy.Type.HTTP) {
            return executeHttpsViaHttpConnect(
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

        return executeViaHttpUrlConnection(
            parsedUrl = parsedUrl,
            headers = headers,
            bodyBytes = bodyBytes,
            proxy = proxy,
            proxyCredentials = proxyCredentials,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
        )
    }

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
        validateOutboundHeaders(headers)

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
        )
    }

    private data class TunnelSession(
        val statusCode: Int,
        val headers: Map<String, String>,
        val input: BufferedInputStream,
        val closeSockets: () -> Unit,
    )

    private fun executeHttpsViaHttpConnect(
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyHttpResponse {
        val tunnel = openTunnelAndReadHead(
            parsedUrl, headers, bodyBytes, proxy, proxyCredentials,
            connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
        )
        try {
            val isChunked = tunnel.headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLength = tunnel.headers["content-length"]?.toLongOrNull()
            val rawBody = when {
                tunnel.statusCode == HTTP_NO_CONTENT || tunnel.statusCode == HTTP_NOT_MODIFIED -> ByteArray(0)
                isChunked -> readChunkedBody(tunnel.input)
                contentLength != null -> readExactBytes(tunnel.input, contentLength)
                else -> readStreamBounded(tunnel.input, MAX_HTTP_RESPONSE_BYTES)
            }
            val finalBody = if (isGzipEncoded(tunnel.headers["content-encoding"], rawBody.isNotEmpty())) {
                GZIPInputStream(ByteArrayInputStream(rawBody)).use { readStreamBounded(it, MAX_HTTP_RESPONSE_BYTES) }
            } else {
                rawBody
            }
            return ProxyHttpResponse(statusCode = tunnel.statusCode, headers = tunnel.headers, bodyBytes = finalBody)
        } finally {
            tunnel.closeSockets()
        }
    }

    private fun executeViaHttpUrlConnection(
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): ProxyHttpResponse {
        HttpProxyAuthentication.use(proxy, proxyCredentials).use {
            val conn = openConfiguredConnection(parsedUrl, headers, proxy, proxyCredentials, connectTimeoutMs, readTimeoutMs)
            try {
                writeRequestBody(conn, bodyBytes)
                val code = conn.responseCode
                val rawStream = if (code in HTTP_OK_MIN..HTTP_OK_MAX) conn.inputStream else conn.errorStream
                val rawBody = rawStream?.use { readStreamBounded(it, MAX_HTTP_RESPONSE_BYTES) } ?: ByteArray(0)
                val finalBody = if (isGzipEncoded(conn.contentEncoding, rawBody.isNotEmpty())) {
                    GZIPInputStream(ByteArrayInputStream(rawBody)).use { readStreamBounded(it, MAX_HTTP_RESPONSE_BYTES) }
                } else {
                    rawBody
                }
                return ProxyHttpResponse(statusCode = code, headers = collectConnectionHeaders(conn), bodyBytes = finalBody)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun openTunnelAndReadHead(
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): TunnelSession {
        val proxyAddr = proxy.address() as? InetSocketAddress
            ?: throw IOException(dataStr(R.string.proxy_err_addr, "Invalid HTTP proxy address"))
        val targetHost = parsedUrl.host.takeIf { it.isNotBlank() && isValidHeaderTokenHost(it) }
            ?: throw IOException(dataStr(R.string.proxy_err_target_host, "Invalid target host"))
        val targetPort = if (parsedUrl.port > 0) parsedUrl.port else DEFAULT_HTTPS_PORT
        val authority = if (':' in targetHost && !targetHost.startsWith('[')) "[$targetHost]:$targetPort" else "$targetHost:$targetPort"
        if (!isValidHeaderTokenHost(authority)) {
            throw IOException(dataStr(R.string.proxy_err_target_auth, "Invalid target authority"))
        }

        val rawSocket = Socket()
        var activeSocket: Socket = rawSocket
        fun closeSockets() {
            runCatching { activeSocket.close() }
            if (activeSocket !== rawSocket) runCatching { rawSocket.close() }
        }
        var handedOff = false
        try {
            rawSocket.connect(InetSocketAddress(proxyAddr.hostString, proxyAddr.port), connectTimeoutMs)
            rawSocket.soTimeout = readTimeoutMs
            sendConnectAndVerify(rawSocket, authority, proxyCredentials)
            val sslSocket = upgradeSocketToTls(rawSocket, targetHost, targetPort, readTimeoutMs, sslSocketFactory, hostnameVerifier)
            activeSocket = sslSocket
            writeTunnelPostRequest(sslSocket, parsedUrl, targetHost, targetPort, authority, headers, bodyBytes)
            val tlsIn = BufferedInputStream(sslSocket.inputStream)
            val statusCode = readFinalStatusCode(tlsIn)
            val respHeaders = readResponseHeaders(tlsIn)
            handedOff = true
            return TunnelSession(statusCode, respHeaders, tlsIn, ::closeSockets)
        } finally {
            if (!handedOff) closeSockets()
        }
    }

    private fun sendConnectAndVerify(
        rawSocket: Socket,
        authority: String,
        proxyCredentials: HttpProxyCredentials?,
    ) {
        val connectReq = buildString {
            append("CONNECT ").append(authority).append(" HTTP/1.1\r\n")
            append("Host: ").append(authority).append("\r\n")
            append("Proxy-Connection: Keep-Alive\r\n")
            append("User-Agent: MBrowser/1.0\r\n")
            if (proxyCredentials != null) {
                append("Proxy-Authorization: ").append(proxyCredentials.basicHeader()).append("\r\n")
            }
            append("\r\n")
        }
        val rawOut = rawSocket.getOutputStream()
        rawOut.write(connectReq.toByteArray(Charsets.US_ASCII))
        rawOut.flush()
        val proxyIn = rawSocket.getInputStream()
        val connectStatusLine = readAsciiLine(proxyIn)
            ?: throw IOException(dataStr(R.string.proxy_err_connect_closed, "Proxy closed connection during CONNECT"))
        val connectCode = parseHttpStatusCode(connectStatusLine)
        drainHeadersUntilEmpty(proxyIn)
        if (connectCode !in HTTP_OK_MIN..HTTP_OK_MAX) {
            throw IOException(
                dataStr(R.string.proxy_err_connect_rejected, "Proxy rejected CONNECT (%1\$s)", connectStatusLine),
            )
        }
    }

    private fun upgradeSocketToTls(
        rawSocket: Socket,
        targetHost: String,
        targetPort: Int,
        readTimeoutMs: Int,
        sslSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): SSLSocket {
        val sslSocket = sslSocketFactory.createSocket(rawSocket, targetHost, targetPort, true) as SSLSocket
        var succeeded = false
        try {
            sslSocket.soTimeout = readTimeoutMs
            runCatching {
                val params = sslSocket.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                sslSocket.sslParameters = params
            }
            sslSocket.startHandshake()
            if (!hostnameVerifier.verify(targetHost, sslSocket.session)) {
                throw SSLPeerUnverifiedException(
                    dataStr(R.string.proxy_err_cert, "Failed to verify certificate for %1\$s", targetHost),
                )
            }
            succeeded = true
            return sslSocket
        } finally {
            if (!succeeded) runCatching { sslSocket.close() }
        }
    }

    private fun writeTunnelPostRequest(
        sslSocket: SSLSocket,
        parsedUrl: URL,
        targetHost: String,
        targetPort: Int,
        authority: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray,
    ) {
        val rawPath = parsedUrl.file
        val pathAndQuery = when {
            rawPath.isEmpty() -> "/"
            rawPath.startsWith('?') -> "/$rawPath"
            else -> rawPath
        }
        if (containsControlOrCrLf(pathAndQuery) || pathAndQuery.any { it.isWhitespace() }) {
            throw IOException(dataStr(R.string.proxy_err_req_path, "Invalid HTTP request path"))
        }
        if (!isValidHeaderTokenHost(authority) || !isValidHeaderTokenHost(targetHost)) {
            throw IOException(dataStr(R.string.proxy_err_req_host, "Invalid Host header"))
        }
        val hostHeader = if (targetPort == DEFAULT_HTTPS_PORT) {
            if (':' in targetHost && !targetHost.startsWith('[')) "[$targetHost]" else targetHost
        } else {
            authority
        }
        val reqHead = buildString {
            append("POST ").append(pathAndQuery).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Connection: close\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            headers.forEach { (k, v) ->
                val cleanKey = k.trim()
                val cleanVal = v.trim()
                validateHeaderPair(cleanKey, cleanVal)
                if (cleanKey.isNotEmpty() && cleanKey.lowercase(Locale.ROOT) !in SKIP_REQUEST_HEADERS) {
                    append(cleanKey).append(": ").append(cleanVal).append("\r\n")
                }
            }
            append("\r\n")
        }
        val tlsOut = sslSocket.outputStream
        tlsOut.write(reqHead.toByteArray(Charsets.US_ASCII))
        if (bodyBytes.isNotEmpty()) tlsOut.write(bodyBytes)
        tlsOut.flush()
    }

    private fun containsCrLf(text: String): Boolean = '\r' in text || '\n' in text

    private fun containsControlOrCrLf(text: String): Boolean =
        text.any { ch -> ch == '\r' || ch == '\n' || ch.code < ASCII_SPACE_CODE || ch.code == ASCII_DEL_CODE }

    private fun isValidHeaderTokenHost(value: String): Boolean =
        value.isNotEmpty() && !containsControlOrCrLf(value) && value.none { it.isWhitespace() }

    private fun parseChunkSizeHex(sizeLine: String): Int {
        val hex = sizeLine.substringBefore(';').trim()
        if (!CHUNK_HEX_REGEX.matches(hex)) {
            throw IOException(
                dataStr(R.string.proxy_err_chunk_size, "Invalid chunk size: %1\$s", sizeLine.take(STATUS_PREVIEW_LEN)),
            )
        }
        val parsed = hex.toIntOrNull(HEX_RADIX)
            ?: throw IOException(
                dataStr(R.string.proxy_err_chunk_size, "Invalid chunk size: %1\$s", sizeLine.take(STATUS_PREVIEW_LEN)),
            )
        if (parsed < 0) throw IOException(dataStr(R.string.proxy_err_chunk_neg, "Negative chunk size"))
        return parsed
    }

    private fun validateHeaderPair(key: String, value: String) {
        val cleanKey = key.trim()
        val keyInvalid = cleanKey.isEmpty() || containsControlOrCrLf(cleanKey) ||
            ':' in cleanKey || cleanKey.any { it.isWhitespace() }
        val valInvalid = '\u0000' in value || containsCrLf(value)
        if (keyInvalid || valInvalid) {
            throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
        }
    }

    private fun validateOutboundHeaders(headers: Map<String, String>) {
        headers.forEach { (k, v) -> validateHeaderPair(k, v) }
    }

    private fun readFinalStatusCode(input: InputStream): Int {
        var statusLine = readAsciiLine(input)
            ?: throw IOException(dataStr(R.string.proxy_err_empty_resp, "Empty response from server via proxy"))
        var statusCode = parseHttpStatusCode(statusLine)
        while (statusCode in HTTP_INFO_MIN..HTTP_INFO_MAX) {
            drainHeadersUntilEmpty(input)
            statusLine = readAsciiLine(input)
                ?: throw IOException(dataStr(R.string.proxy_err_empty_resp, "Empty response from server via proxy"))
            statusCode = parseHttpStatusCode(statusLine)
        }
        return statusCode
    }

    private fun drainHeadersUntilEmpty(input: InputStream) {
        var line = readAsciiLine(input)
        var count = 0
        while (!line.isNullOrEmpty()) {
            count++
            if (count > MAX_RESPONSE_HEADERS) {
                throw IOException(dataStr(R.string.proxy_err_too_many_headers, "Too many HTTP headers in response"))
            }
            line = readAsciiLine(input)
        }
    }

    private fun readResponseHeaders(input: InputStream): Map<String, String> {
        val respHeaders = linkedMapOf<String, String>()
        var line = readAsciiLine(input)
        while (!line.isNullOrEmpty()) {
            if (respHeaders.size >= MAX_RESPONSE_HEADERS) {
                throw IOException(dataStr(R.string.proxy_err_too_many_headers, "Too many HTTP headers in response"))
            }
            val colonIdx = line.indexOf(':')
            if (colonIdx > 0) {
                val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                val value = line.substring(colonIdx + 1).trim()
                respHeaders[key] = respHeaders[key]?.let { "$it, $value" } ?: value
            }
            line = readAsciiLine(input)
        }
        return respHeaders
    }

    private fun openConfiguredConnection(
        parsedUrl: URL,
        headers: Map<String, String>,
        proxy: Proxy,
        proxyCredentials: HttpProxyCredentials?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        headers.forEach { (k, v) -> validateHeaderPair(k, v) }
        return (parsedUrl.openConnection(proxy) as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            instanceFollowRedirects = false
            useCaches = false
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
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

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(ASCII_LINE_BUF_SIZE)
        var b = input.read()
        if (b == -1) return null
        while (b != -1 && b != '\n'.code) {
            if (b != '\r'.code) {
                if (out.size() >= MAX_ASCII_LINE_CHARS) {
                    throw IOException(dataStr(R.string.proxy_err_header_limit, "HTTP header line exceeds limit"))
                }
                out.write(b)
            }
            b = input.read()
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private fun parseHttpStatusCode(statusLine: String): Int {
        val parts = statusLine.trim().split(Regex("\\s+"), limit = STATUS_PARTS_LIMIT)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/", ignoreCase = true)) {
            throw IOException(
                dataStr(
                    R.string.proxy_err_status_line,
                    "Unexpected HTTP status line: %1\$s",
                    statusLine.take(STATUS_PREVIEW_LEN),
                ),
            )
        }
        return parts[1].toIntOrNull()
            ?: throw IOException(
                dataStr(
                    R.string.proxy_err_status_code,
                    "Invalid HTTP status code: %1\$s",
                    statusLine.take(STATUS_PREVIEW_LEN),
                ),
            )
    }

    private fun readExactBytes(input: InputStream, totalBytes: Long): ByteArray {
        if (totalBytes <= 0L) return ByteArray(0)
        if (totalBytes > MAX_HTTP_RESPONSE_BYTES) {
            throw IOException(dataStr(R.string.proxy_err_resp_limit, "Response exceeds size limit"))
        }
        val target = totalBytes.toInt()
        val buf = ByteArray(target)
        var offset = 0
        while (offset < target) {
            val read = input.read(buf, offset, target - offset)
            if (read < 0) {
                throw EOFException(
                    dataStr(R.string.proxy_err_eof_count, "Unexpected end of stream (%1\$d of %2\$d B)", offset, target),
                )
            }
            offset += read
        }
        return buf
    }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_COPY_BUF_SIZE)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            if (read > maxBytes - out.size()) {
                throw IOException(dataStr(R.string.proxy_err_resp_limit, "Response exceeds size limit"))
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val result = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input)
                ?: throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
            val chunkSize = parseChunkSizeHex(sizeLine)
            if (chunkSize == 0) {
                drainHeadersUntilEmpty(input)
                break
            }
            if (chunkSize > MAX_HTTP_RESPONSE_BYTES - result.size()) {
                throw IOException(dataStr(R.string.proxy_err_resp_limit, "Response exceeds size limit"))
            }
            result.write(readExactBytes(input, chunkSize.toLong()))
            // Consume trailing CRLF after chunk payload
            readAsciiLine(input)
        }
        return result.toByteArray()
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
        val tunnel = openTunnelAndReadHead(
            parsedUrl, headers, bodyBytes, proxy, proxyCredentials,
            connectTimeoutMs, readTimeoutMs, sslSocketFactory, hostnameVerifier,
        )
        var handedOff = false
        try {
            val isChunked = tunnel.headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLength = tunnel.headers["content-length"]?.toLongOrNull()
            val rawStream: InputStream = when {
                tunnel.statusCode == HTTP_NO_CONTENT || tunnel.statusCode == HTTP_NOT_MODIFIED -> ByteArrayInputStream(ByteArray(0))
                isChunked -> ChunkedBodyInputStream(tunnel.input)
                contentLength != null -> FixedLengthInputStream(tunnel.input, contentLength)
                else -> tunnel.input
            }
            val hasBody = tunnel.statusCode != HTTP_NO_CONTENT &&
                tunnel.statusCode != HTTP_NOT_MODIFIED &&
                contentLength != 0L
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
    ): ProxyHttpStreamResponse {
        var opened: HttpURLConnection? = null
        var handedOff = false
        try {
            val (conn, code) = HttpProxyAuthentication.use(proxy, proxyCredentials).use {
                val c = openConfiguredConnection(parsedUrl, headers, proxy, proxyCredentials, connectTimeoutMs, readTimeoutMs)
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

    private class FixedLengthInputStream(
        private val source: InputStream,
        totalBytes: Long,
    ) : InputStream() {
        private var remaining = totalBytes.coerceAtLeast(0L)

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = source.read()
            if (b < 0) throw EOFException(dataStr(R.string.proxy_err_eof_count, "Unexpected end of stream (%1\$d remaining)", remaining))
            remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = source.read(b, off, toRead)
            if (n < 0) throw EOFException(dataStr(R.string.proxy_err_eof_count, "Unexpected end of stream (%1\$d remaining)", remaining))
            remaining -= n.toLong()
            return n
        }
    }

    private class ChunkedBodyInputStream(
        private val source: InputStream,
    ) : InputStream() {
        private var currentChunkRemaining = 0
        private var eof = false

        private fun ensureChunk(): Boolean {
            if (eof) return false
            if (currentChunkRemaining > 0) return true
            val sizeLine = readAsciiLine(source)
                ?: throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
            val chunkSize = parseChunkSizeHex(sizeLine)
            if (chunkSize == 0) {
                drainHeadersUntilEmpty(source)
                eof = true
                return false
            }
            currentChunkRemaining = chunkSize
            return true
        }

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n <= 0) -1 else single[0].toInt() and BYTE_MASK
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (!ensureChunk()) return -1
            val toRead = minOf(len, currentChunkRemaining)
            val n = source.read(b, off, toRead)
            if (n < 0) {
                throw EOFException(dataStr(R.string.proxy_err_eof_chunk, "Unexpected end of chunk block"))
            }
            currentChunkRemaining -= n
            if (currentChunkRemaining == 0) {
                readAsciiLine(source)
            }
            return n
        }
    }

    private const val DEFAULT_HTTPS_PORT = 443
    private const val HTTP_OK_MIN = 200
    private const val HTTP_OK_MAX = 299
    private const val HTTP_INFO_MIN = 100
    private const val HTTP_INFO_MAX = 199
    private const val HTTP_NO_CONTENT = 204
    private const val HTTP_NOT_MODIFIED = 304
    private const val STATUS_PREVIEW_LEN = 120
    private const val STATUS_PARTS_LIMIT = 3
    private const val ASCII_LINE_BUF_SIZE = 64
    private const val MAX_ASCII_LINE_CHARS = 8_192
    private const val MAX_RESPONSE_HEADERS = 128
    private const val MAX_HTTP_RESPONSE_BYTES = 32 * 1024 * 1024
    private const val STREAM_COPY_BUF_SIZE = 8_192
    private const val HEX_RADIX = 16
    private const val BYTE_MASK = 0xFF
    private const val ASCII_SPACE_CODE = 0x20
    private const val ASCII_DEL_CODE = 0x7F
    private val CHUNK_HEX_REGEX = Regex("^[0-9a-fA-F]{1,8}$")
    private val SKIP_REQUEST_HEADERS = setOf("host", "content-length", "connection", "proxy-authorization")
}
