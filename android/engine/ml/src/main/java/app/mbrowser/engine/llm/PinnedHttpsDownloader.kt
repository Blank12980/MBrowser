package app.mbrowser.engine.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.util.AtomicFile
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.LocalLlmSource
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.NetworkAddressPolicy
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory


internal object PinnedHttpsDownloader {
    private const val MAX_GGUF_BYTES = 16L * 1024L * 1024L * 1024L
    private const val COPY_BUF_SIZE = 65_536
    private const val NANOS_PER_MS = 1_000_000L
    private const val PROGRESS_THROTTLE_MS = 100L
    private const val HTTPS_PORT = 443
    private const val MAX_HTTPS_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 90_000
    private const val HTTP_OK_MIN = 200
    private const val HTTP_OK_MAX = 299
    private const val HEX_RADIX = 16
    private const val MAX_HEADER_LINE_CHARS = 8_192
    private const val MAX_HEADER_LINES = 128
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    private data class PinnedTarget(
        val uri: URI,
        val host: String,
        val port: Int,
        val address: InetAddress,
    )

    fun validatePublicHttpsUrl(rawUrl: String, proxy: Proxy = Proxy.NO_PROXY): URI {
        val parsed = runCatching { URI(rawUrl.trim()).parseServerAuthority() }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_bad_url, "Invalid download URL"))
        val host = NetworkAddressPolicy.normalizeHost(parsed.host.orEmpty())
        requirePublicHttpsShape(parsed, host)
        val literalAddr = NetworkAddressPolicy.parseIpLiteralOrNull(host)
        if (literalAddr != null) {
            require(!NetworkAddressPolicy.isNonPublicAddress(literalAddr)) {
                mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
            }
            return parsed
        }
        if (proxy != Proxy.NO_PROXY) return parsed
        val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_dns_err, "Failed to resolve host %1\$s", host))
        require(addrs.isNotEmpty() && addrs.none(NetworkAddressPolicy::isNonPublicAddress)) {
            mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
        }
        return parsed
    }

    private fun resolveTarget(rawUrl: String): PinnedTarget {
        val parsed = runCatching { URI(rawUrl.trim()).parseServerAuthority() }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_bad_url, "Invalid download URL"))
        val host = NetworkAddressPolicy.normalizeHost(parsed.host.orEmpty())
        requirePublicHttpsShape(parsed, host)
        val port = if (parsed.port > 0) parsed.port else HTTPS_PORT
        val literalAddr = NetworkAddressPolicy.parseIpLiteralOrNull(host)
        if (literalAddr != null) {
            require(!NetworkAddressPolicy.isNonPublicAddress(literalAddr)) {
                mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
            }
            return PinnedTarget(parsed, host, port, literalAddr)
        }
        val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_dns_err, "Failed to resolve host %1\$s", host))
        require(addrs.isNotEmpty() && addrs.none(NetworkAddressPolicy::isNonPublicAddress)) {
            mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
        }
        return PinnedTarget(parsed, host, port, addrs.first())
    }

    private fun requirePublicHttpsShape(parsed: URI, host: String) {
        val isHttps = parsed.scheme.equals("https", ignoreCase = true)
        val hasUserInfo = parsed.rawUserInfo != null
        val isDisallowed = NetworkAddressPolicy.isDisallowedHostName(host)
        require(isHttps && !hasUserInfo && !isDisallowed) {
            mlStr(R.string.ml_llm_https_only, "Only public HTTPS links are allowed")
        }
    }

    suspend fun download(
        startUrl: String,
        destination: File,
        userAgent: String,
        checkDestination: ((String) -> Unit)?,
        onProgress: (Long, Long) -> Unit,
    ) {
        var currentUrl = startUrl
        repeat(MAX_HTTPS_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            checkDestination?.invoke(currentUrl)
            val target = resolveTarget(currentUrl)
            val redirect = executeHop(target, destination, userAgent, onProgress)
            if (redirect == null) return
            currentUrl = target.uri.resolve(redirect).toASCIIString()
        }
        throw IOException("Too many redirects")
    }

    private suspend fun executeHop(
        target: PinnedTarget,
        destination: File,
        userAgent: String,
        onProgress: (Long, Long) -> Unit,
    ): String? {
        val rawSocket = Socket()
        var activeSocket: Socket = rawSocket
        try {
            rawSocket.connect(InetSocketAddress(target.address, target.port), CONNECT_TIMEOUT_MS)
            rawSocket.soTimeout = READ_TIMEOUT_MS
            val sslSocket = openTlsSocket(rawSocket, target.host, target.port)
            activeSocket = sslSocket
            writeGetRequest(sslSocket, target, userAgent)
            val input = BufferedInputStream(sslSocket.inputStream)
            val statusLine = readAsciiHeaderLine(input) ?: throw EOFException("Unexpected EOF from server")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Malformed HTTP status")
            val headers = readResponseHeaderMap(input)
            if (code in REDIRECT_CODES) {
                return headers["location"]?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Redirect without Location header")
            }
            check(code in HTTP_OK_MIN..HTTP_OK_MAX) { "Server returned HTTP $code" }
            streamBody(input, headers, destination, onProgress)
            return null
        } finally {
            runCatching { activeSocket.close() }
            if (activeSocket !== rawSocket) runCatching { rawSocket.close() }
        }
    }

    private fun openTlsSocket(rawSocket: Socket, host: String, port: Int): SSLSocket {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val sslSocket = factory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.soTimeout = READ_TIMEOUT_MS
        runCatching {
            val params = sslSocket.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            if (NetworkAddressPolicy.parseIpLiteralOrNull(host) == null) {
                params.serverNames = listOf(SNIHostName(host))
            }
            sslSocket.sslParameters = params
        }
        sslSocket.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sslSocket.session)) {
            runCatching { sslSocket.close() }
            throw SSLPeerUnverifiedException("Failed to verify certificate for $host")
        }
        return sslSocket
    }

    private fun writeGetRequest(sslSocket: SSLSocket, target: PinnedTarget, userAgent: String) {
        val path = target.uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val query = target.uri.rawQuery?.let { "?$it" }.orEmpty()
        val hostHeader = when {
            ':' in target.host && target.port != HTTPS_PORT -> "[${target.host}]:${target.port}"
            ':' in target.host -> "[${target.host}]"
            target.port != HTTPS_PORT -> "${target.host}:${target.port}"
            else -> target.host
        }
        val cleanUa = userAgent.replace("\r", "").replace("\n", "")
        val req = buildString {
            append("GET ").append(path).append(query).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("User-Agent: ").append(cleanUa).append("\r\n")
            append("Accept-Encoding: identity\r\n")
            append("Connection: close\r\n\r\n")
        }
        sslSocket.outputStream.apply {
            write(req.toByteArray(Charsets.US_ASCII))
            flush()
        }
    }

    private suspend fun streamBody(
        input: InputStream,
        headers: Map<String, String>,
        destination: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull()
        if (contentLength != null) {
            check(contentLength in 0L..MAX_GGUF_BYTES) {
                mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
            }
            val avail = destination.parentFile?.usableSpace ?: Long.MAX_VALUE
            check(avail >= contentLength) {
                mlStr(R.string.ml_llm_no_space, "Not enough free space for GGUF model")
            }
        }
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val declaredTotal = contentLength ?: -1L
        var written = 0L
        var lastEmitMs = 0L
        destination.outputStream().use { out ->
            val onBytes: suspend (ByteArray, Int) -> Unit = { buf, len ->
                currentCoroutineContext().ensureActive()
                written += len
                check(written <= MAX_GGUF_BYTES) {
                    mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
                }
                out.write(buf, 0, len)
                val now = System.nanoTime() / NANOS_PER_MS
                if (lastEmitMs == 0L || now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                    lastEmitMs = now
                    onProgress(written, declaredTotal)
                }
            }
            if (isChunked) copyChunkedBody(input, onBytes) else copyFixedOrEofBody(input, contentLength, onBytes)
        }
        onProgress(written, if (declaredTotal >= 0L) declaredTotal else written)
    }

    private suspend fun copyFixedOrEofBody(
        input: InputStream,
        expectedBytes: Long?,
        onBytes: suspend (ByteArray, Int) -> Unit,
    ) {
        val buf = ByteArray(COPY_BUF_SIZE)
        var remaining = expectedBytes ?: Long.MAX_VALUE
        while (remaining > 0L) {
            val ask = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, ask)
            if (n < 0) break
            if (n > 0) {
                onBytes(buf, n)
                if (expectedBytes != null) remaining -= n
            }
        }
        if (expectedBytes != null && remaining != 0L) throw EOFException("Truncated GGUF download")
    }

    private suspend fun copyChunkedBody(input: InputStream, onBytes: suspend (ByteArray, Int) -> Unit) {
        val buf = ByteArray(COPY_BUF_SIZE)
        while (true) {
            val sizeLine = readAsciiHeaderLine(input)?.substringBefore(';')?.trim()
                ?: throw EOFException("Truncated chunked body")
            val chunkLen = sizeLine.toLongOrNull(HEX_RADIX) ?: throw IOException("Invalid chunk size")
            if (chunkLen == 0L) break
            var left = chunkLen
            while (left > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw EOFException("Truncated chunk data")
                if (n > 0) {
                    onBytes(buf, n)
                    left -= n
                }
            }
            val crlf = readAsciiHeaderLine(input)
            if (crlf == null || crlf.isNotEmpty()) throw IOException("Malformed chunk terminator")
        }
    }

    private fun readAsciiHeaderLine(input: InputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b < 0) return null
        while (b >= 0 && b != '\n'.code) {
            if (b != '\r'.code) {
                if (sb.length >= MAX_HEADER_LINE_CHARS) throw IOException("HTTP header line too long")
                sb.append(b.toChar())
            }
            b = input.read()
        }
        return sb.toString()
    }

    private fun readResponseHeaderMap(input: InputStream): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var count = 0
        var line = readAsciiHeaderLine(input)
        while (count++ < MAX_HEADER_LINES && !line.isNullOrEmpty()) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                map[key] = line.substring(colon + 1).trim()
            }
            line = readAsciiHeaderLine(input)
        }
        return map
    }
}
