package app.mbrowser.engine

import app.mbrowser.engine.sts.AudioWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback-only (`127.0.0.1`) binary HTTP transport for Web Dubbing & live transcription.
 * Replaces Base64 JSON serialization across the GeckoView WebExtension port with raw ArrayBuffer
 * uploads (`/upload`), live captured PCM streams (`/live-pcm`), and synthesized cue reads (`/cue`).
 */

internal data class DubbingHttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val requestOrigin: String?,
    val hasValidToken: Boolean,
)

internal sealed interface AsciiLine {
    data object Eof : AsciiLine
    data object TooLong : AsciiLine
    data object Malformed : AsciiLine
    class Text(val value: String) : AsciiLine
}

internal sealed interface HeadersResult {
    class Ok(val headers: Map<String, String>) : HeadersResult
    data object TooLarge : HeadersResult
    data object Malformed : HeadersResult
}


internal class DubbingSessionCueStore {
    private val map = LinkedHashMap<String, ByteArray>(LocalDubbingHttpCodec.MAX_CUES_PER_SESSION, LocalDubbingHttpCodec.LOAD_FACTOR, true)
    private var totalBytes = 0

    @Synchronized
    fun put(id: String, bytes: ByteArray) {
        val prev = map.remove(id)
        if (prev != null) totalBytes -= prev.size
        map[id] = bytes
        totalBytes += bytes.size
        while (map.size > LocalDubbingHttpCodec.MAX_CUES_PER_SESSION || totalBytes > LocalDubbingHttpCodec.MAX_CUE_BYTES_PER_SESSION) {
            val eldest = map.entries.iterator().next()
            totalBytes -= eldest.value.size
            map.remove(eldest.key)
        }
    }

    @Synchronized
    fun get(id: String): ByteArray? = map[id]

    @Synchronized
    fun clear() {
        map.clear()
        totalBytes = 0
    }
}


internal object LocalDubbingHttpCodec {
    const val SERVER_BACKLOG = 16
    const val WORKER_CORE_THREADS = 4
    const val WORKER_MAX_THREADS = 8
    const val WORKER_KEEP_ALIVE_SEC = 30L
    const val WORKER_QUEUE_CAPACITY = 16
    const val SOCKET_TIMEOUT_MS = 10_000
    const val REQUEST_DEADLINE_MS = 10_000L
    const val MIN_REQUEST_LINE_PARTS = 2
    const val MAX_HEADER_LINE_CHARS = 8192
    const val HEADER_LINE_BUF_SIZE = 128
    const val MAX_HEADERS = 64
    const val MAX_TOTAL_HEADER_BYTES = 16 * 1024
    const val MAX_BODY_BYTES = 1024 * 1024
    const val TOKEN_BYTES = 16
    const val CRLF = "\r\n"
    const val LIVE_CHANNEL_CAPACITY = 8
    const val MIN_SAMPLE_RATE = 8_000
    const val MAX_SAMPLE_RATE = 96_000
    const val DEFAULT_SAMPLE_RATE = 16_000
    const val MAX_CUES_PER_SESSION = 64
    const val MAX_CUE_BYTES_PER_SESSION = 16 * 1024 * 1024
    const val LOAD_FACTOR = 0.75f
    const val HTTP_OK = 200
    const val HTTP_BAD_REQUEST = 400
    const val HTTP_FORBIDDEN = 403
    const val HTTP_NOT_FOUND = 404
    const val HTTP_HEADER_FIELDS_TOO_LARGE = 431
    const val HTTP_SERVICE_UNAVAILABLE = 503

    val HEADER_NAME_REGEX = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
    val CONTENT_LENGTH_DIGITS = Regex("^[0-9]+$")
    val random = SecureRandom()

    fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    fun readBody(
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        headers: Map<String, String>,
    ): ByteArray? {
        val len = parseValidContentLength(headers) ?: return null
        val out = ByteArray(len)
        var offset = 0
        var failed = false
        while (offset < len && !failed) {
            val read = if (applyRemainingTimeout(socket, deadlineNs)) {
                try {
                    input.read(out, offset, len - offset)
                } catch (_: IOException) {
                    -1
                }
            } else {
                -1
            }
            if (read <= 0) {
                failed = true
            } else {
                offset += read
            }
        }
        return if (failed) null else out
    }

    fun parseValidContentLength(headers: Map<String, String>): Int? {
        val rawLen = headers["content-length"] ?: return null
        if (!CONTENT_LENGTH_DIGITS.matches(rawLen)) return null
        return rawLen.toIntOrNull()?.takeIf { it in 0..MAX_BODY_BYTES }
    }

    fun readHeaders(input: InputStream, socket: Socket, deadlineNs: Long): HeadersResult {
        val map = LinkedHashMap<String, String>()
        var totalBytes = 0
        var count = 0
        var result: HeadersResult? = null
        while (result == null) {
            val line = readAsciiLine(input, socket, deadlineNs)
            result = when (line) {
                AsciiLine.TooLong -> HeadersResult.TooLarge
                AsciiLine.Malformed, AsciiLine.Eof -> HeadersResult.Malformed
                is AsciiLine.Text -> {
                    count++
                    totalBytes += line.value.length + 2
                    when {
                        line.value.isEmpty() -> HeadersResult.Ok(map)
                        count > MAX_HEADERS || totalBytes > MAX_TOTAL_HEADER_BYTES || line.value.length >= MAX_HEADER_LINE_CHARS ->
                            HeadersResult.TooLarge
                        !parseHeaderLine(line.value, map) -> HeadersResult.Malformed
                        else -> null
                    }
                }
            }
        }
        return result
    }

    fun parseHeaderLine(raw: String, map: MutableMap<String, String>): Boolean {
        val colon = raw.indexOf(':')
        if (colon <= 0) return false
        val name = raw.substring(0, colon)
        if (!HEADER_NAME_REGEX.matches(name)) return false
        val key = name.lowercase(Locale.ROOT)
        if (key == "transfer-encoding") return false
        val value = raw.substring(colon + 1).trim()
        if (key == "content-length" && map.containsKey(key)) return false
        map[key] = value
        return true
    }

    fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    fun sendOptionsResponse(
        output: OutputStream,
        requestOrigin: String?,
        hasValidToken: Boolean,
        sessionId: String,
        sessionOrigins: Map<String, String>,
    ) {
        val matchesSessionOrigin = sessionId.isNotBlank() &&
            requestOrigin != null &&
            sessionOrigins[sessionId] == requestOrigin
        val allowOrigin = if (hasValidToken || isExtensionOrigin(requestOrigin) || matchesSessionOrigin) {
            requestOrigin
        } else {
            null
        }
        val head = buildString {
            append("HTTP/1.1 204 No Content").append(CRLF)
            appendCorsHeaders(allowOrigin)
            append("Content-Length: 0").append(CRLF)
            append("Connection: close").append(CRLF).append(CRLF)
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    fun sendText(output: OutputStream, status: Int, reason: String, allowOrigin: String? = null) {
        val body = reason.toByteArray(Charsets.US_ASCII)
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            appendCorsHeaders(allowOrigin)
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.write(body)
            output.flush()
        }
    }

    fun StringBuilder.appendCorsHeaders(allowOrigin: String?) {
        if (!allowOrigin.isNullOrBlank()) {
            append("Access-Control-Allow-Origin: ").append(allowOrigin).append("\r\n")
            append("Vary: Origin\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: X-MBrowser-Token, Content-Type\r\n")
        }
    }

    private fun isExtensionOrigin(origin: String?): Boolean =
        origin != null && origin.startsWith("moz-extension://", ignoreCase = true)

    private fun isDisallowedOriginChar(ch: Char): Boolean =
        ch == '\r' || ch == '\n' || ch.isWhitespace()

    fun sanitizeCorsOrigin(origin: String?): String? {
        val trimmed = origin?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.any(::isDisallowedOriginChar)) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return trimmed.takeIf {
            lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("moz-extension://")
        }
    }

    fun constantTimeEquals(provided: String?, expected: String): Boolean {
        if (provided == null) return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
    }

    fun applyRemainingTimeout(socket: Socket, deadlineNs: Long): Boolean {
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
        if (remainingMs <= 0L) return false
        return runCatching {
            socket.soTimeout = remainingMs.coerceIn(1L, SOCKET_TIMEOUT_MS.toLong()).toInt()
        }.isSuccess
    }

    fun readAsciiLine(input: InputStream, socket: Socket, deadlineNs: Long): AsciiLine {
        val buf = StringBuilder(HEADER_LINE_BUF_SIZE)
        if (!applyRemainingTimeout(socket, deadlineNs)) return AsciiLine.Eof
        var b = input.read()
        if (b == -1) return AsciiLine.Eof
        var seen = 0
        var seenCr = false
        var result: AsciiLine? = null
        while (result == null && b != -1) {
            if (++seen > MAX_HEADER_LINE_CHARS + 2) {
                result = AsciiLine.TooLong
            } else {
                when {
                    b == '\n'.code -> result = if (seenCr) AsciiLine.Text(buf.toString()) else AsciiLine.Malformed
                    seenCr -> result = AsciiLine.Malformed
                    b == '\r'.code -> seenCr = true
                    buf.length < MAX_HEADER_LINE_CHARS -> buf.append(b.toChar())
                }
                if (result == null) {
                    if (!applyRemainingTimeout(socket, deadlineNs)) {
                        result = AsciiLine.Malformed
                    } else {
                        b = input.read()
                    }
                }
            }
        }
        return result ?: AsciiLine.Malformed
    }
}
