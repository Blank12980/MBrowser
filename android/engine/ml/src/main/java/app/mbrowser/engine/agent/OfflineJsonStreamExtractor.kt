package app.mbrowser.engine.agent

/**
 * Incrementally extracts human-readable prose from streaming JSON fragments (`{"action":"done","text":"..."}`
 * or `{"action":"ask_user","text":"..."}`) in O(n) total time with a strict buffer cap,
 * while buffering partial multi-byte UTF-8 sequences cleanly.
 */
class OfflineJsonStreamExtractor {
    private val proseActionPattern = Regex("""^\s*\{\s*"action"\s*:\s*"(?:done|ask_user)"\s*,\s*"text"\s*:\s*"""")
    private var totalBytes = 0
    private var pendingUtf8 = ByteArray(0)
    private val headerBuf = StringBuilder()
    private val extracted = StringBuilder()
    private var state = ParseState.HEADER
    private var inEscape = false
    private var unicodeNeeded = 0
    private val unicodeBuf = StringBuilder(UNICODE_HEX_COUNT)

    private enum class ParseState { HEADER, STRING, DONE, REJECTED }

    fun feed(piece: ByteArray): String? {
        if (piece.isEmpty() || state == ParseState.DONE || state == ParseState.REJECTED) {
            return currentStreamText()
        }
        val budget = MAX_BUFFER_BYTES - totalBytes
        if (budget <= 0) return currentStreamText()
        val takeLen = minOf(piece.size, budget)
        totalBytes += takeLen
        val combined = if (pendingUtf8.isEmpty()) {
            if (takeLen == piece.size) piece else piece.copyOf(takeLen)
        } else {
            ByteArray(pendingUtf8.size + takeLen).also { merged ->
                pendingUtf8.copyInto(merged, 0)
                piece.copyInto(merged, pendingUtf8.size, 0, takeLen)
            }
        }
        val completeEnd = findCompleteUtf8End(combined)
        pendingUtf8 = if (completeEnd < combined.size) combined.copyOfRange(completeEnd, combined.size) else ByteArray(0)
        if (completeEnd > 0) {
            consumeDecoded(combined.decodeToString(0, completeEnd))
        }
        return currentStreamText()
    }

    fun currentStreamText(): String? =
        if (state == ParseState.STRING || state == ParseState.DONE) extracted.toString() else null

    private fun consumeDecoded(chunk: String) {
        if (state == ParseState.HEADER) {
            headerBuf.append(chunk)
            val match = proseActionPattern.find(headerBuf)
            if (match != null) {
                state = ParseState.STRING
                val tail = headerBuf.substring(match.range.last + 1)
                headerBuf.setLength(0)
                consumeStringChars(tail)
            } else if (headerBuf.length > MAX_HEADER_PROBE_CHARS || !couldMatchProseHeader(headerBuf)) {
                state = ParseState.REJECTED
                headerBuf.setLength(0)
            }
        } else if (state == ParseState.STRING) {
            consumeStringChars(chunk)
        }
    }

    private fun couldMatchProseHeader(buf: CharSequence): Boolean {
        val text = buf.toString()
        val trimmed = text.trimStart()
        if (trimmed.isEmpty()) return true
        return trimmed.startsWith('{')
    }

    private fun consumeStringChars(text: String) {
        var i = 0
        while (i < text.length && state == ParseState.STRING) {
            val ch = text[i++]
            when {
                unicodeNeeded > 0 -> {
                    unicodeBuf.append(ch)
                    unicodeNeeded--
                    if (unicodeNeeded == 0) {
                        unicodeBuf.toString().toIntOrNull(HEX_RADIX)?.let { extracted.append(it.toChar()) }
                        unicodeBuf.setLength(0)
                    }
                }
                inEscape -> {
                    inEscape = false
                    handleEscapeChar(ch)
                }
                ch == '"' -> state = ParseState.DONE
                ch == '\\' -> inEscape = true
                else -> extracted.append(ch)
            }
        }
    }

    private fun handleEscapeChar(esc: Char) {
        when (esc) {
            'n' -> extracted.append('\n')
            'r' -> extracted.append('\r')
            't' -> extracted.append('\t')
            'b' -> extracted.append('\b')
            'f' -> extracted.append('\u000C')
            '"', '\\', '/' -> extracted.append(esc)
            'u' -> {
                unicodeNeeded = UNICODE_HEX_COUNT
                unicodeBuf.setLength(0)
            }
            else -> extracted.append(esc)
        }
    }

    private fun findCompleteUtf8End(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        var i = bytes.size - 1
        val limit = (bytes.size - MAX_UTF8_SEQ_LEN).coerceAtLeast(0)
        while (i >= limit) {
            val b = bytes[i].toInt() and BYTE_MASK
            if ((b and UTF8_CONT_MASK) != UTF8_CONT_PREFIX) {
                val expectedLen = when {
                    b < UTF8_ASCII_LIMIT -> 1
                    (b and UTF8_3B_MASK) == UTF8_2B_PREFIX -> UTF8_LEN_2
                    (b and UTF8_4B_MASK) == UTF8_3B_PREFIX -> UTF8_LEN_3
                    (b and UTF8_5B_MASK) == UTF8_4B_PREFIX -> UTF8_LEN_4
                    else -> 1
                }
                return if (i + expectedLen <= bytes.size) bytes.size else i
            }
            i--
        }
        return limit
    }

    private companion object {
        const val MAX_BUFFER_BYTES = 256 * 1024
        const val MAX_HEADER_PROBE_CHARS = 256
        const val UNICODE_HEX_COUNT = 4
        const val HEX_RADIX = 16
        const val BYTE_MASK = 0xFF
        const val MAX_UTF8_SEQ_LEN = 4
        const val UTF8_CONT_MASK = 0xC0
        const val UTF8_CONT_PREFIX = 0x80
        const val UTF8_ASCII_LIMIT = 0x80
        const val UTF8_3B_MASK = 0xE0
        const val UTF8_2B_PREFIX = 0xC0
        const val UTF8_4B_MASK = 0xF0
        const val UTF8_3B_PREFIX = 0xE0
        const val UTF8_5B_MASK = 0xF8
        const val UTF8_4B_PREFIX = 0xF0
        const val UTF8_LEN_2 = 2
        const val UTF8_LEN_3 = 3
        const val UTF8_LEN_4 = 4
    }
}
