package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Locale

internal const val PROXY_MAX_HTTP_RESPONSE_BYTES = 32 * 1024 * 1024
private const val STATUS_PREVIEW_LEN = 120
private const val STATUS_PARTS_LIMIT = 3
private const val ASCII_LINE_BUF_SIZE = 64
private const val MAX_ASCII_LINE_CHARS = 8_192
private const val MAX_RESPONSE_HEADERS = 128
private const val STREAM_COPY_BUF_SIZE = 8_192
private const val HEX_RADIX = 16
private const val BYTE_MASK = 0xFF
private const val HTTP_INFO_MIN = 100
private const val HTTP_SWITCHING_PROTOCOLS = 101
private const val HTTP_INFO_MAX = 199
private const val MAX_INFO_RESPONSES = 8
private val CHUNK_HEX_REGEX = Regex("^[0-9a-fA-F]{1,8}$")
private val CONTENT_LENGTH_REGEX = Regex("^[0-9]+$")

internal data class ResponseFraming(val isChunked: Boolean, val contentLength: Long?)

internal fun parseResponseFraming(headers: Map<String, String>): ResponseFraming {
    val teRaw = headers["transfer-encoding"]?.trim().orEmpty()
    val clRaw = headers["content-length"]?.trim().orEmpty()
    if (teRaw.isNotEmpty() && clRaw.isNotEmpty()) {
        throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
    }
    val isChunked = parseChunkedCoding(teRaw)
    val contentLength = if (isChunked || clRaw.isEmpty()) null else parseContentLength(clRaw)
    return ResponseFraming(isChunked = isChunked, contentLength = contentLength)
}

private fun parseChunkedCoding(teRaw: String): Boolean {
    if (teRaw.isEmpty()) return false
    val codings = teRaw.split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
    val chunkedIdx = codings.indexOf("chunked")
    if (chunkedIdx >= 0 && chunkedIdx != codings.lastIndex) {
        throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
    }
    return chunkedIdx >= 0
}

private fun parseContentLength(clRaw: String): Long {
    val values = clRaw.split(',').map { it.trim() }
    if (values.isEmpty() || values.any { !CONTENT_LENGTH_REGEX.matches(it) }) {
        throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
    }
    val distinct = values.distinct()
    if (distinct.size != 1) {
        throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
    }
    return distinct.single().toLongOrNull()
        ?: throw IOException(dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header"))
}

internal fun parseChunkSizeHex(sizeLine: String): Int {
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

internal fun readFinalStatusCode(input: InputStream): Int {
    var statusLine = readAsciiLine(input)
        ?: throw IOException(dataStr(R.string.proxy_err_empty_resp, "Empty response from server via proxy"))
    var statusCode = parseHttpStatusCode(statusLine)
    var infoCount = 0
    while (statusCode in HTTP_INFO_MIN..HTTP_INFO_MAX) {
        if (statusCode == HTTP_SWITCHING_PROTOCOLS) {
            throw IOException(
                dataStr(R.string.proxy_err_status_code, "Invalid HTTP status code: %1\$s", statusCode.toString()),
            )
        }
        infoCount++
        if (infoCount > MAX_INFO_RESPONSES) {
            throw IOException(dataStr(R.string.proxy_err_too_many_headers, "Too many HTTP headers in response"))
        }
        drainHeadersUntilEmpty(input)
        statusLine = readAsciiLine(input)
            ?: throw IOException(dataStr(R.string.proxy_err_empty_resp, "Empty response from server via proxy"))
        statusCode = parseHttpStatusCode(statusLine)
    }
    return statusCode
}

internal fun drainHeadersUntilEmpty(input: InputStream) {
    var line = readAsciiLine(input)
        ?: throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
    var count = 0
    while (line.isNotEmpty()) {
        count++
        if (count > MAX_RESPONSE_HEADERS) {
            throw IOException(dataStr(R.string.proxy_err_too_many_headers, "Too many HTTP headers in response"))
        }
        line = readAsciiLine(input)
            ?: throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
    }
}

internal fun readResponseHeaders(input: InputStream): Map<String, String> {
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

internal fun readAsciiLine(input: InputStream): String? {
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

internal fun parseHttpStatusCode(statusLine: String): Int {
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

internal fun readExactBytes(
    input: InputStream,
    totalBytes: Long,
    maxBytes: Int = PROXY_MAX_HTTP_RESPONSE_BYTES,
): ByteArray {
    if (totalBytes <= 0L) return ByteArray(0)
    if (totalBytes > maxBytes) {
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

internal fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray {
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

internal fun readChunkedBody(input: InputStream, maxBytes: Int = PROXY_MAX_HTTP_RESPONSE_BYTES): ByteArray {
    val result = ByteArrayOutputStream()
    while (true) {
        val sizeLine = readAsciiLine(input)
            ?: throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
        val chunkSize = parseChunkSizeHex(sizeLine)
        if (chunkSize == 0) {
            drainHeadersUntilEmpty(input)
            break
        }
        if (chunkSize > maxBytes - result.size()) {
            throw IOException(dataStr(R.string.proxy_err_resp_limit, "Response exceeds size limit"))
        }
        result.write(readExactBytes(input, chunkSize.toLong(), maxBytes))
        val crlf = readAsciiLine(input)
        if (crlf == null || crlf.isNotEmpty()) {
            throw EOFException(dataStr(R.string.proxy_err_eof_chunked, "Unexpected end of chunked response"))
        }
    }
    return result.toByteArray()
}

internal class FixedLengthInputStream(
    private val source: InputStream,
    totalBytes: Long,
) : InputStream() {
    private var remaining = totalBytes.coerceAtLeast(0L)

    override fun read(): Int {
        if (remaining <= 0L) return -1
        val b = source.read()
        if (b < 0) {
            throw EOFException(dataStr(R.string.proxy_err_eof_count, "Unexpected end of stream (%1\$d remaining)", remaining))
        }
        remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        if (remaining <= 0L) return -1
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = source.read(b, off, toRead)
        if (n < 0) {
            throw EOFException(dataStr(R.string.proxy_err_eof_count, "Unexpected end of stream (%1\$d remaining)", remaining))
        }
        remaining -= n.toLong()
        return n
    }
}

internal class ChunkedBodyInputStream(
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
            val crlf = readAsciiLine(source)
            if (crlf == null || crlf.isNotEmpty()) {
                throw EOFException(dataStr(R.string.proxy_err_eof_chunk, "Unexpected end of chunk block"))
            }
        }
        return n
    }
}
