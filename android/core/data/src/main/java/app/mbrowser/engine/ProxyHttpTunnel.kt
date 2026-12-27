package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal data class TunnelSession(
    val statusCode: Int,
    val headers: Map<String, String>,
    val input: BufferedInputStream,
    val closeSockets: () -> Unit,
)

internal object ProxyHttpTunnel {
    const val DEFAULT_HTTPS_PORT = 443
    const val HTTP_OK_MIN = 200
    const val HTTP_OK_MAX = 299
    const val HTTP_NO_CONTENT = 204
    const val HTTP_NOT_MODIFIED = 304
    const val MAX_HTTP_RESPONSE_BYTES = PROXY_MAX_HTTP_RESPONSE_BYTES
    private const val BYTE_MASK = 0xFF
    private const val ASCII_SPACE_CODE = 0x20
    private const val ASCII_DEL_CODE = 0x7F
    private val HTTP_TCHAR_TOKEN_REGEX = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")
    val SKIP_REQUEST_HEADERS = setOf(
        "host",
        "content-length",
        "connection",
        "proxy-authorization",
        "transfer-encoding",
        "accept-encoding",
        "proxy-connection",
        "te",
        "trailer",
        "upgrade",
        "keep-alive",
    )

    fun openTunnelAndReadHead(
        method: String,
        parsedUrl: URL,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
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
            writeTunnelRequest(sslSocket, method, parsedUrl, targetHost, targetPort, authority, headers, bodyBytes)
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

    private fun writeTunnelRequest(
        sslSocket: SSLSocket,
        method: String,
        parsedUrl: URL,
        targetHost: String,
        targetPort: Int,
        authority: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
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
            append(method).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Connection: close\r\n")
            append("Accept-Encoding: identity\r\n")
            if (bodyBytes != null) {
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            }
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
        if (bodyBytes != null && bodyBytes.isNotEmpty()) tlsOut.write(bodyBytes)
        tlsOut.flush()
    }

    private fun containsControlOrCrLf(text: String): Boolean =
        text.any { ch -> ch == '\r' || ch == '\n' || ch.code < ASCII_SPACE_CODE || ch.code == ASCII_DEL_CODE }

    private fun isValidHeaderTokenHost(value: String): Boolean =
        value.isNotEmpty() && !containsControlOrCrLf(value) && value.none { it.isWhitespace() }

    fun validateHeaderPair(key: String, value: String) {
        val rawKeyHasCtl = key.any { ch -> ch.code < ASCII_SPACE_CODE || ch.code == ASCII_DEL_CODE }
        val cleanKey = key.trim()
        val keyInvalid = rawKeyHasCtl || !HTTP_TCHAR_TOKEN_REGEX.matches(cleanKey)
        val valInvalid = value.any { ch ->
            (ch.code < ASCII_SPACE_CODE && ch != '\t') || ch.code == ASCII_DEL_CODE || ch.code > BYTE_MASK
        }
        if (keyInvalid || valInvalid) {
            throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
        }
    }

    fun validateOutboundHeaders(headers: Map<String, String>) {
        headers.forEach { (k, v) -> validateHeaderPair(k, v) }
    }
}
