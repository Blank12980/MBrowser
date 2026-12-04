package app.mbrowser.engine

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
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

internal data class ProxyHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray,
)

internal class ProxyHttpStreamResponse(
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
internal object ProxyHttpExecutor {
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
            "Допустимы только протоколы HTTP и HTTPS: $protocol"
        }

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
            "Допустимы только протоколы HTTP и HTTPS: $protocol"
        }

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
        val proxyAddr = proxy.address() as? InetSocketAddress
            ?: throw IOException("Некорректный адрес HTTP-прокси")
        val targetHost = parsedUrl.host.takeIf { it.isNotBlank() }
            ?: throw IOException("Некорректный хост назначения")
        val targetPort = if (parsedUrl.port > 0) parsedUrl.port else 443
        val authority = if (':' in targetHost && !targetHost.startsWith('[')) {
            "[$targetHost]:$targetPort"
        } else {
            "$targetHost:$targetPort"
        }

        val rawSocket = Socket()
        var activeSocket: Socket = rawSocket
        try {
            rawSocket.connect(InetSocketAddress(proxyAddr.hostString, proxyAddr.port), connectTimeoutMs)
            rawSocket.soTimeout = readTimeoutMs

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
                ?: throw IOException("Прокси закрыл соединение при CONNECT")
            val connectCode = parseHttpStatusCode(connectStatusLine)
            while (true) {
                val hdr = readAsciiLine(proxyIn) ?: break
                if (hdr.isEmpty()) break
            }
            if (connectCode !in 200..299) {
                throw IOException("Прокси отклонил CONNECT ($connectStatusLine)")
            }

            val sslSocket = sslSocketFactory.createSocket(rawSocket, targetHost, targetPort, true) as SSLSocket
            activeSocket = sslSocket
            sslSocket.soTimeout = readTimeoutMs
            runCatching {
                val params = sslSocket.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                sslSocket.sslParameters = params
            }
            sslSocket.startHandshake()
            if (!hostnameVerifier.verify(targetHost, sslSocket.session)) {
                throw SSLPeerUnverifiedException("Не удалось проверить сертификат для $targetHost")
            }

            val pathAndQuery = parsedUrl.file.ifEmpty { "/" }
            val hostHeader = if (targetPort == 443) {
                if (':' in targetHost && !targetHost.startsWith('[')) "[$targetHost]" else targetHost
            } else {
                authority
            }
            val skipHeaders = setOf("host", "content-length", "connection", "proxy-authorization")
            val reqHead = buildString {
                append("POST ").append(pathAndQuery).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Connection: close\r\n")
                append("Accept-Encoding: identity\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                headers.forEach { (k, v) ->
                    val cleanKey = k.trim()
                    if (cleanKey.isNotEmpty() && cleanKey.lowercase(Locale.ROOT) !in skipHeaders) {
                        append(cleanKey).append(": ").append(v.trim()).append("\r\n")
                    }
                }
                append("\r\n")
            }

            val tlsOut = sslSocket.outputStream
            tlsOut.write(reqHead.toByteArray(Charsets.US_ASCII))
            if (bodyBytes.isNotEmpty()) {
                tlsOut.write(bodyBytes)
            }
            tlsOut.flush()

            val tlsIn = BufferedInputStream(sslSocket.inputStream)
            var statusLine: String
            var statusCode: Int
            while (true) {
                statusLine = readAsciiLine(tlsIn)
                    ?: throw IOException("Пустой ответ от сервера через прокси")
                statusCode = parseHttpStatusCode(statusLine)
                if (statusCode in 100..199) {
                    while (true) {
                        val interimHdr = readAsciiLine(tlsIn) ?: break
                        if (interimHdr.isEmpty()) break
                    }
                    continue
                }
                break
            }

            val respHeaders = linkedMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(tlsIn) ?: break
                if (line.isEmpty()) break
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                    val value = line.substring(colonIdx + 1).trim()
                    respHeaders[key] = respHeaders[key]?.let { "$it, $value" } ?: value
                }
            }

            val isChunked = respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLength = respHeaders["content-length"]?.toLongOrNull()
            val rawBody = when {
                statusCode == 204 || statusCode == 304 -> ByteArray(0)
                isChunked -> readChunkedBody(tlsIn)
                contentLength != null -> readExactBytes(tlsIn, contentLength)
                else -> tlsIn.readBytes()
            }

            val finalBody = if (respHeaders["content-encoding"]?.equals("gzip", ignoreCase = true) == true && rawBody.isNotEmpty()) {
                GZIPInputStream(ByteArrayInputStream(rawBody)).use { it.readBytes() }
            } else {
                rawBody
            }

            return ProxyHttpResponse(
                statusCode = statusCode,
                headers = respHeaders,
                bodyBytes = finalBody,
            )
        } finally {
            runCatching { activeSocket.close() }
            if (activeSocket !== rawSocket) {
                runCatching { rawSocket.close() }
            }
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
            val conn = (parsedUrl.openConnection(proxy) as HttpURLConnection).apply {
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
            try {
                conn.outputStream.use { out ->
                    out.write(bodyBytes)
                    out.flush()
                }
                val code = conn.responseCode
                val rawBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.use { it.readBytes() }
                    ?: ByteArray(0)
                val finalBody = if (conn.contentEncoding?.equals("gzip", ignoreCase = true) == true && rawBody.isNotEmpty()) {
                    GZIPInputStream(ByteArrayInputStream(rawBody)).use { it.readBytes() }
                } else {
                    rawBody
                }
                val respHeaders = linkedMapOf<String, String>()
                conn.headerFields?.forEach { (k, vals) ->
                    if (!k.isNullOrBlank() && !vals.isNullOrEmpty()) {
                        respHeaders[k.trim().lowercase(Locale.ROOT)] = vals.joinToString(", ")
                    }
                }
                return ProxyHttpResponse(
                    statusCode = code,
                    headers = respHeaders,
                    bodyBytes = finalBody,
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(64)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                out.write(b)
            }
            b = input.read()
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    private fun parseHttpStatusCode(statusLine: String): Int {
        val parts = statusLine.trim().split(Regex("\\s+"), limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/", ignoreCase = true)) {
            throw IOException("Неожиданная строка статуса HTTP: ${statusLine.take(120)}")
        }
        return parts[1].toIntOrNull()
            ?: throw IOException("Некорректный код HTTP-ответа: ${statusLine.take(120)}")
    }

    private fun readExactBytes(input: InputStream, totalBytes: Long): ByteArray {
        if (totalBytes <= 0L) return ByteArray(0)
        if (totalBytes > Int.MAX_VALUE) throw IOException("Ответ превышает допустимый размер")
        val target = totalBytes.toInt()
        val buf = ByteArray(target)
        var offset = 0
        while (offset < target) {
            val read = input.read(buf, offset, target - offset)
            if (read < 0) throw EOFException("Неожиданный конец потока ($offset из $target Б)")
            offset += read
        }
        return buf
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val result = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input)
                ?: throw EOFException("Неожиданный конец chunked-ответа")
            val hex = sizeLine.substringBefore(';').trim()
            val chunkSize = hex.toIntOrNull(16)
                ?: throw IOException("Некорректный размер chunked-блока: $sizeLine")
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            val chunk = readExactBytes(input, chunkSize.toLong())
            result.write(chunk)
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
        val proxyAddr = proxy.address() as? InetSocketAddress
            ?: throw IOException("Некорректный адрес HTTP-прокси")
        val targetHost = parsedUrl.host.takeIf { it.isNotBlank() }
            ?: throw IOException("Некорректный хост назначения")
        val targetPort = if (parsedUrl.port > 0) parsedUrl.port else 443
        val authority = if (':' in targetHost && !targetHost.startsWith('[')) {
            "[$targetHost]:$targetPort"
        } else {
            "$targetHost:$targetPort"
        }

        val rawSocket = Socket()
        var activeSocket: Socket = rawSocket
        fun closeSockets() {
            runCatching { activeSocket.close() }
            if (activeSocket !== rawSocket) {
                runCatching { rawSocket.close() }
            }
        }
        try {
            rawSocket.connect(InetSocketAddress(proxyAddr.hostString, proxyAddr.port), connectTimeoutMs)
            rawSocket.soTimeout = readTimeoutMs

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
                ?: throw IOException("Прокси закрыл соединение при CONNECT")
            val connectCode = parseHttpStatusCode(connectStatusLine)
            while (true) {
                val hdr = readAsciiLine(proxyIn) ?: break
                if (hdr.isEmpty()) break
            }
            if (connectCode !in 200..299) {
                throw IOException("Прокси отклонил CONNECT ($connectStatusLine)")
            }

            val sslSocket = sslSocketFactory.createSocket(rawSocket, targetHost, targetPort, true) as SSLSocket
            activeSocket = sslSocket
            sslSocket.soTimeout = readTimeoutMs
            runCatching {
                val params = sslSocket.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                sslSocket.sslParameters = params
            }
            sslSocket.startHandshake()
            if (!hostnameVerifier.verify(targetHost, sslSocket.session)) {
                throw SSLPeerUnverifiedException("Не удалось проверить сертификат для $targetHost")
            }

            val pathAndQuery = parsedUrl.file.ifEmpty { "/" }
            val hostHeader = if (targetPort == 443) {
                if (':' in targetHost && !targetHost.startsWith('[')) "[$targetHost]" else targetHost
            } else {
                authority
            }
            val skipHeaders = setOf("host", "content-length", "connection", "proxy-authorization")
            val reqHead = buildString {
                append("POST ").append(pathAndQuery).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Connection: close\r\n")
                append("Accept-Encoding: identity\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                headers.forEach { (k, v) ->
                    val cleanKey = k.trim()
                    if (cleanKey.isNotEmpty() && cleanKey.lowercase(Locale.ROOT) !in skipHeaders) {
                        append(cleanKey).append(": ").append(v.trim()).append("\r\n")
                    }
                }
                append("\r\n")
            }

            val tlsOut = sslSocket.outputStream
            tlsOut.write(reqHead.toByteArray(Charsets.US_ASCII))
            if (bodyBytes.isNotEmpty()) {
                tlsOut.write(bodyBytes)
            }
            tlsOut.flush()

            val tlsIn = BufferedInputStream(sslSocket.inputStream)
            var statusLine: String
            var statusCode: Int
            while (true) {
                statusLine = readAsciiLine(tlsIn)
                    ?: throw IOException("Пустой ответ от сервера через прокси")
                statusCode = parseHttpStatusCode(statusLine)
                if (statusCode in 100..199) {
                    while (true) {
                        val interimHdr = readAsciiLine(tlsIn) ?: break
                        if (interimHdr.isEmpty()) break
                    }
                    continue
                }
                break
            }

            val respHeaders = linkedMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(tlsIn) ?: break
                if (line.isEmpty()) break
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                    val value = line.substring(colonIdx + 1).trim()
                    respHeaders[key] = respHeaders[key]?.let { "$it, $value" } ?: value
                }
            }

            val isChunked = respHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            val contentLength = respHeaders["content-length"]?.toLongOrNull()
            val rawStream: InputStream = when {
                statusCode == 204 || statusCode == 304 -> ByteArrayInputStream(ByteArray(0))
                isChunked -> ChunkedBodyInputStream(tlsIn)
                contentLength != null -> FixedLengthInputStream(tlsIn, contentLength)
                else -> tlsIn
            }
            val finalStream: InputStream =
                if (respHeaders["content-encoding"]?.equals("gzip", ignoreCase = true) == true &&
                    statusCode != 204 && statusCode != 304
                ) {
                    GZIPInputStream(rawStream)
                } else {
                    rawStream
                }

            return ProxyHttpStreamResponse(
                statusCode = statusCode,
                headers = respHeaders,
                bodyStream = finalStream,
                closeAction = ::closeSockets,
            )
        } catch (t: Throwable) {
            closeSockets()
            throw t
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
        val authScope = HttpProxyAuthentication.use(proxy, proxyCredentials)
        var conn: HttpURLConnection? = null
        try {
            val opened = (parsedUrl.openConnection(proxy) as HttpURLConnection).apply {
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
            conn = opened
            opened.outputStream.use { out ->
                out.write(bodyBytes)
                out.flush()
            }
            val code = opened.responseCode
            val rawStream: InputStream = (if (code in 200..299) opened.inputStream else opened.errorStream)
                ?: ByteArrayInputStream(ByteArray(0))
            val finalStream: InputStream =
                if (opened.contentEncoding?.equals("gzip", ignoreCase = true) == true &&
                    code != 204 && code != 304
                ) {
                    GZIPInputStream(rawStream)
                } else {
                    rawStream
                }
            val respHeaders = linkedMapOf<String, String>()
            opened.headerFields?.forEach { (k, vals) ->
                if (!k.isNullOrBlank() && !vals.isNullOrEmpty()) {
                    respHeaders[k.trim().lowercase(Locale.ROOT)] = vals.joinToString(", ")
                }
            }
            return ProxyHttpStreamResponse(
                statusCode = code,
                headers = respHeaders,
                bodyStream = finalStream,
                closeAction = {
                    runCatching { opened.disconnect() }
                    runCatching { authScope.close() }
                },
            )
        } catch (t: Throwable) {
            runCatching { conn?.disconnect() }
            runCatching { authScope.close() }
            throw t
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
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = source.read(b, off, toRead)
            if (n > 0) remaining -= n.toLong()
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
                ?: throw EOFException("Неожиданный конец chunked-ответа")
            val hex = sizeLine.substringBefore(';').trim()
            val chunkSize = hex.toIntOrNull(16)
                ?: throw IOException("Некорректный размер chunked-блока: $sizeLine")
            if (chunkSize == 0) {
                while (true) {
                    val trailer = readAsciiLine(source) ?: break
                    if (trailer.isEmpty()) break
                }
                eof = true
                return false
            }
            currentChunkRemaining = chunkSize
            return true
        }

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n <= 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (!ensureChunk()) return -1
            val toRead = minOf(len, currentChunkRemaining)
            val n = source.read(b, off, toRead)
            if (n < 0) throw EOFException("Неожиданный конец chunked-блока")
            currentChunkRemaining -= n
            if (currentChunkRemaining == 0) {
                readAsciiLine(source)
            }
            return n
        }
    }
}
