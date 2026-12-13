package app.mbrowser.engine.agent

import java.io.ByteArrayOutputStream

/**
 * Incrementally extracts human-readable prose from streaming JSON fragments (`{"action":"done","text":"..."}`
 * or `{"action":"ask_user","text":"..."}`) while buffering partial multi-byte UTF-8 sequences cleanly.
 */
class OfflineJsonStreamExtractor {
    private val rawBytes = ByteArrayOutputStream()
    private val proseActionPattern = Regex("""^\s*\{\s*"action"\s*:\s*"(?:done|ask_user)"\s*,\s*"text"\s*:\s*"""")
    private var lastValidPrefixLen = 0
    private var lastDecoded = ""

    fun feed(piece: ByteArray): String? {
        if (piece.isEmpty()) return currentStreamText()
        rawBytes.write(piece)
        val all = rawBytes.toByteArray()
        val completeEnd = findCompleteUtf8End(all)
        if (completeEnd > lastValidPrefixLen) {
            lastValidPrefixLen = completeEnd
            lastDecoded = all.decodeToString(0, completeEnd)
        }
        return currentStreamText()
    }

    fun currentStreamText(): String? {
        val match = proseActionPattern.find(lastDecoded) ?: return null
        val start = match.range.last + 1
        return unescapePartialJsonString(lastDecoded, start)
    }

    private fun unescapePartialJsonString(src: String, startIndex: Int): String {
        val out = StringBuilder(src.length - startIndex)
        var i = startIndex
        var done = false
        while (i < src.length && !done) {
            val ch = src[i++]
            if (ch == '"') {
                done = true
            } else if (ch != '\\') {
                out.append(ch)
            } else if (i < src.length) {
                i = appendEscapedChar(src, i, out)
            }
        }
        return out.toString()
    }

    private fun appendEscapedChar(src: String, idx: Int, out: StringBuilder): Int {
        var nextIdx = idx + 1
        when (val esc = src[idx]) {
            'n' -> out.append('\n')
            'r' -> out.append('\r')
            't' -> out.append('\t')
            '"', '\\', '/' -> out.append(esc)
            'b' -> out.append('\b')
            'u' -> if (idx + UNICODE_HEX_COUNT < src.length) {
                val hex = src.substring(idx + 1, idx + 1 + UNICODE_HEX_COUNT)
                hex.toIntOrNull(HEX_RADIX)?.let { out.append(it.toChar()) }
                nextIdx = idx + 1 + UNICODE_HEX_COUNT
            } else {
                nextIdx = src.length
            }
            else -> out.append(esc)
        }
        return nextIdx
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
        return bytes.size
    }

    private companion object {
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
