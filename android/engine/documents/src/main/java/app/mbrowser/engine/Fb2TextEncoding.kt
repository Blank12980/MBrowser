package app.mbrowser.engine

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

private const val UTF8_BOM_BYTES = 3
private const val UTF8_BOM_B0 = 0xEF
private const val UTF8_BOM_B1 = 0xBB
private const val UTF8_BOM_B2 = 0xBF
private const val UTF16_BOM_HI = 0xFF
private const val UTF16_BOM_LO = 0xFE
private const val XML_HEADER_PROBE_BYTES = 512
private const val MAX_ENTITY_REF_SPAN = 16
private const val HEX_RADIX = 16
private const val DECIMAL_RADIX = 10
private const val MAX_UNICODE_CODEPOINT = 0x10FFFF
private const val SURROGATE_START = 0xD800
private const val SURROGATE_END = 0xDFFF
private const val INITIAL_STRIP_BUFFER_CAP = 512 * 1024
private const val OPEN_BINARY_TAG_LEN = 7
private const val CLOSE_BINARY_TAG_LEN = 8
private const val MIN_BASE64_CHARS = 16
private const val MIN_DECODED_IMAGE_BYTES = 32
private const val MIN_XML_PRINTABLE_CODE = 0x20
private const val TAB_CODE = 0x09
private const val LF_CODE = 0x0A
private const val CR_CODE = 0x0D

internal object Fb2TextEncoding {
    private const val MAX_IMAGES = 32
    private const val MAX_IMAGE_TOTAL_BYTES = 24 * 1024 * 1024
    private const val MAX_SINGLE_BINARY_CHARS = 6_000_000

    private val xmlEncodingRegex = Regex("""(?is)<\?xml\b[^>]*\bencoding\s*=\s*["']([^"']+)["']""")

    private val namedEntities: Map<String, String> = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to "\u00A0",
        "mdash" to "—",
        "ndash" to "–",
        "laquo" to "«",
        "raquo" to "»",
        "hellip" to "…",
        "copy" to "©",
        "shy" to "",
        "ldquo" to "“",
        "rdquo" to "”",
        "lsquo" to "‘",
        "rsquo" to "’",
        "bdquo" to "„",
        "sbquo" to "‚",
        "deg" to "°",
        "times" to "×",
        "plusmn" to "±",
        "sect" to "§",
        "para" to "¶",
        "bull" to "•",
        "trade" to "™",
        "reg" to "®",
        "euro" to "€",
        "pound" to "£",
        "yen" to "¥",
        "cent" to "¢",
        "frac12" to "½",
        "frac14" to "¼",
        "frac34" to "¾",
        "minus" to "−",
        "ne" to "≠",
        "le" to "≤",
        "ge" to "≥",
        "larr" to "←",
        "rarr" to "→",
        "uarr" to "↑",
        "darr" to "↓",
        "middot" to "·",
        "thinsp" to "\u2009",
        "ensp" to "\u2002",
        "emsp" to "\u2003",
        "numero" to "№",
        "permil" to "‰",
        "prime" to "′",
        "Prime" to "″",
    )

    fun decodeFb2Bytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val bomDecoded = decodeByBomOrNull(bytes)
        if (bomDecoded != null) return bomDecoded

        val headerProbe = String(bytes, 0, minOf(bytes.size, XML_HEADER_PROBE_BYTES), Charsets.ISO_8859_1)
        val declared = xmlEncodingRegex.find(headerProbe)?.groupValues?.getOrNull(1)?.trim()
        if (!declared.isNullOrBlank()) {
            val charset = resolveCharsetAlias(declared)
            if (charset != null) {
                return runCatching { String(bytes, charset).removePrefix("\uFEFF") }
                    .getOrElse { fallbackDecode(bytes) }
            }
        }
        return fallbackDecode(bytes)
    }

    private fun decodeByBomOrNull(bytes: ByteArray): String? {
        val isUtf8Bom = bytes.size >= UTF8_BOM_BYTES &&
            bytes[0] == UTF8_BOM_B0.toByte() &&
            bytes[1] == UTF8_BOM_B1.toByte() &&
            bytes[2] == UTF8_BOM_B2.toByte()
        if (isUtf8Bom) {
            return String(bytes, UTF8_BOM_BYTES, bytes.size - UTF8_BOM_BYTES, Charsets.UTF_8)
        }
        if (bytes.size >= 2) {
            val b0 = bytes[0]
            val b1 = bytes[1]
            if (b0 == UTF16_BOM_HI.toByte() && b1 == UTF16_BOM_LO.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).removePrefix("\uFEFF")
            }
            if (b0 == UTF16_BOM_LO.toByte() && b1 == UTF16_BOM_HI.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).removePrefix("\uFEFF")
            }
        }
        return null
    }

    private fun resolveCharsetAlias(raw: String): Charset? {
        val norm = raw.trim().lowercase(Locale.ROOT)
        val mapped = when (norm) {
            "cp1251", "win1251", "win-1251", "windows1251", "windows-1251" -> "windows-1251"
            "cp1252", "win1252", "win-1252", "windows1252", "windows-1252" -> "windows-1252"
            "utf8", "utf-8" -> "UTF-8"
            "utf16", "utf-16" -> "UTF-16"
            "koi8r", "koi8-r" -> "KOI8-R"
            "koi8u", "koi8-u" -> "KOI8-U"
            "iso8859-1", "iso-8859-1", "latin1" -> "ISO-8859-1"
            "iso8859-5", "iso-8859-5" -> "ISO-8859-5"
            else -> raw.trim()
        }
        return runCatching { Charset.forName(mapped) }.getOrNull()
    }

    private fun fallbackDecode(bytes: ByteArray): String =
        runCatching {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        }.getOrElse {
            String(bytes, Charset.forName("windows-1251"))
        }

    fun decodeXmlAndHtmlEntities(input: String): String {
        if ('&' !in input) return input
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '&') {
                val (decoded, nextIndex) = tryDecodeEntityAt(input, i)
                sb.append(decoded ?: '&')
                i = nextIndex
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun tryDecodeEntityAt(input: String, ampIndex: Int): Pair<String?, Int> {
        val semi = input.indexOf(';', ampIndex + 1)
        if (semi < 0 || semi - ampIndex > MAX_ENTITY_REF_SPAN) return null to (ampIndex + 1)
        val ref = input.substring(ampIndex + 1, semi)
        val invalidRef = ref.isEmpty() || ref.any { it.isWhitespace() || it == '<' || it == '&' }
        val decoded = if (invalidRef) null else resolveEntity(ref)
        return if (decoded != null) decoded to (semi + 1) else null to (ampIndex + 1)
    }

    private fun resolveEntity(ref: String): String? {
        if (ref.startsWith("#")) {
            val code = if (ref.length > 1 && (ref[1] == 'x' || ref[1] == 'X')) {
                ref.substring(2).toIntOrNull(HEX_RADIX)
            } else {
                ref.substring(1).toIntOrNull(DECIMAL_RADIX)
            } ?: return null
            if (code !in 1..MAX_UNICODE_CODEPOINT || code in SURROGATE_START..SURROGATE_END) return null
            return String(Character.toChars(code))
        }
        return namedEntities[ref] ?: namedEntities[ref.lowercase(Locale.ROOT)]
    }

    fun extractAndStripBinaries(xml: String): Pair<String, List<DocumentImage>> {
        val images = mutableListOf<DocumentImage>()
        var totalImageBytes = 0
        val out = StringBuilder(minOf(xml.length, INITIAL_STRIP_BUFFER_CAP))
        var cursor = 0
        val len = xml.length

        while (cursor < len) {
            val start = indexOfIgnoreCase(xml, "<binary", cursor)
            if (start < 0) {
                out.append(xml, cursor, len)
                cursor = len
            } else {
                cursor = stepBinaryTag(xml, len, cursor, start, out, images, totalImageBytes) { added ->
                    totalImageBytes += added
                }
            }
        }
        return out.toString() to images
    }

    private fun stepBinaryTag(
        xml: String,
        len: Int,
        cursor: Int,
        start: Int,
        out: StringBuilder,
        images: MutableList<DocumentImage>,
        totalImageBytes: Int,
        onImageAdded: (Int) -> Unit,
    ): Int {
        // Ensure `<binary` is an actual tag start (`<binary>` or `<binary ...`)
        val afterTagName = start + OPEN_BINARY_TAG_LEN
        if (afterTagName < len && xml[afterTagName] != '>' && !xml[afterTagName].isWhitespace()) {
            out.append(xml, cursor, afterTagName)
            return afterTagName
        }
        out.append(xml, cursor, start)
        val openEnd = xml.indexOf('>', afterTagName)
        if (openEnd < 0) {
            out.append(xml, start, len)
            return len
        }
        val closeStart = indexOfIgnoreCase(xml, "</binary", openEnd + 1)
        if (closeStart < 0) return len
        val openTag = xml.substring(start, openEnd + 1)
        val closeEnd = xml.indexOf('>', closeStart + CLOSE_BINARY_TAG_LEN)
        val nextPos = if (closeEnd >= 0) closeEnd + 1 else len

        if (images.size < MAX_IMAGES && totalImageBytes < MAX_IMAGE_TOTAL_BYTES) {
            decodeBinaryImage(xml, openTag, openEnd + 1, closeStart, totalImageBytes)?.let { image ->
                onImageAdded(image.bytes.size)
                images += image
            }
        }
        return nextPos
    }

    private fun decodeBinaryImage(
        xml: String,
        openTag: String,
        payloadStart: Int,
        payloadEnd: Int,
        totalImageBytes: Int,
    ): DocumentImage? {
        val attrs = parseAttributes(openTag.substring(OPEN_BINARY_TAG_LEN, openTag.length - 1))
        val id = attrs["id"].orEmpty().trim()
        val rawB64Len = payloadEnd - payloadStart
        if (id.isBlank() || rawB64Len !in MIN_BASE64_CHARS..MAX_SINGLE_BINARY_CHARS) return null
        val payload = buildString(rawB64Len) {
            for (idx in payloadStart until payloadEnd) {
                val c = xml[idx]
                if (!c.isWhitespace()) append(c)
            }
        }
        val bytes = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
        if (bytes.size < MIN_DECODED_IMAGE_BYTES || totalImageBytes + bytes.size > MAX_IMAGE_TOTAL_BYTES) return null
        return DocumentImage(id = id, bytes = bytes, caption = id)
    }

    private fun indexOfIgnoreCase(haystack: String, needle: String, startIndex: Int): Int {
        val max = haystack.length - needle.length
        for (i in startIndex.coerceAtLeast(0)..max) {
            if (haystack.regionMatches(i, needle, 0, needle.length, ignoreCase = true)) {
                return i
            }
        }
        return -1
    }

    fun stripIllegalControlChars(text: String): String {
        if (text.all(::isAllowedXmlChar)) return text
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (isAllowedXmlChar(ch)) sb.append(ch)
        }
        return sb.toString()
    }

    private fun isAllowedXmlChar(ch: Char): Boolean {
        val code = ch.code
        return code >= MIN_XML_PRINTABLE_CODE || code == TAB_CODE || code == LF_CODE || code == CR_CODE
    }

    fun findTagEnd(xml: String, from: Int): Int {
        var i = from
        var quote: Char? = null
        while (i < xml.length) {
            val ch = xml[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else {
                if (ch == '"' || ch == '\'') quote = ch else if (ch == '>') return i
            }
            i++
        }
        return -1
    }

    fun localTagName(raw: String): String {
        val trimmed = raw.trim().takeWhile { !it.isWhitespace() && it != '>' && it != '/' }
        val colon = trimmed.indexOf(':')
        return (if (colon >= 0) trimmed.substring(colon + 1) else trimmed).lowercase(Locale.ROOT)
    }

    fun parseAttributes(raw: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && raw[i].isWhitespace()) i++
            if (i < n) {
                i = parseNextAttribute(raw, i, n, map)
            }
        }
        return map
    }

    private fun parseNextAttribute(raw: String, start: Int, n: Int, map: MutableMap<String, String>): Int {
        var i = start
        while (i < n && isAttributeNameChar(raw[i])) i++
        if (i == start) return i + 1
        val attrName = localTagName(raw.substring(start, i))
        i = skipWhitespace(raw, i, n)
        if (i < n && raw[i] == '=') {
            val valStart = skipWhitespace(raw, i + 1, n)
            val (decodedValue, nextPos) = readAttributeValue(raw, valStart, n)
            i = nextPos
            if (attrName.isNotEmpty()) map[attrName] = decodedValue
        }
        return i
    }

    private fun skipWhitespace(raw: String, start: Int, n: Int): Int {
        var i = start
        while (i < n && raw[i].isWhitespace()) i++
        return i
    }

    private fun readAttributeValue(raw: String, start: Int, n: Int): Pair<String, Int> {
        var i = start
        val quote = raw.getOrNull(i)?.takeIf { it == '"' || it == '\'' }
        val rawVal = if (quote != null) {
            i++
            val vStart = i
            while (i < n && raw[i] != quote) i++
            raw.substring(vStart, i).also { if (i < n && raw[i] == quote) i++ }
        } else {
            val vStart = i
            while (i < n && !raw[i].isWhitespace() && raw[i] != '>') i++
            raw.substring(vStart, i)
        }
        return decodeXmlAndHtmlEntities(rawVal) to i
    }

    private fun isAttributeNameChar(ch: Char): Boolean =
        !ch.isWhitespace() && ch != '=' && ch != '/'
}
