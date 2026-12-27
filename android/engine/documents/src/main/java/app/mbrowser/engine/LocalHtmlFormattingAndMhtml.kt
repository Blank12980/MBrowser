package app.mbrowser.engine

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

fun clampHtmlZoomPercent(zoom: Int): Int = zoom.coerceIn(MIN_ZOOM_PERCENT, MAX_ZOOM_PERCENT)

private class HtmlFormatState(
    val source: String,
    val out: StringBuilder,
    var indent: Int = 0,
    var pos: Int = 0,
    var rawTagEnd: String? = null,
)

fun formatHtmlSource(rawHtml: String): String {
    if (rawHtml.length > MAX_FORMAT_BYTES || rawHtml.isBlank()) return rawHtml
    val normalized = rawHtml.replace("\r\n", "\n").replace("\r", "\n")
    val state = HtmlFormatState(normalized, StringBuilder(normalized.length + FORMAT_EXTRA_CAPACITY))
    while (state.pos < normalized.length && state.out.length < MAX_FORMAT_OUTPUT_CHARS) {
        if (state.rawTagEnd != null) {
            consumeRawHtmlTag(state)
        } else {
            consumeNextHtmlToken(state)
        }
    }
    if (state.pos < normalized.length) {
        state.out.append(normalized.substring(state.pos).take(MAX_FORMAT_OUTPUT_CHARS))
    }
    return state.out.toString().trimEnd()
}

private fun consumeRawHtmlTag(state: HtmlFormatState) {
    val closing = state.rawTagEnd ?: return
    val closeIdx = state.source.indexOf(closing, startIndex = state.pos, ignoreCase = true)
    if (closeIdx < 0) {
        state.out.append(state.source.substring(state.pos))
        state.pos = state.source.length
        state.rawTagEnd = null
        return
    }
    val endTagGt = state.source.indexOf('>', startIndex = closeIdx)
    val stop = if (endTagGt >= 0) endTagGt + 1 else state.source.length
    state.out.append(state.source.substring(state.pos, stop)).append('\n')
    state.rawTagEnd = null
    state.pos = stop
}

private fun consumeNextHtmlToken(state: HtmlFormatState) {
    val lt = state.source.indexOf('<', startIndex = state.pos)
    if (lt < 0) {
        val tail = state.source.substring(state.pos).trim()
        if (tail.isNotEmpty()) appendIndentedLine(state.out, state.indent, tail)
        state.pos = state.source.length
        return
    }
    if (lt > state.pos) {
        val textChunk = state.source.substring(state.pos, lt).trim()
        if (textChunk.isNotEmpty()) appendIndentedLine(state.out, state.indent, textChunk)
    }
    val gt = findTagClose(state.source, lt)
    val token = state.source.substring(lt, gt + 1).trim()
    val lower = token.lowercase(Locale.ROOT)
    val isClosing = lower.startsWith("</")
    val isSpecial = lower.startsWith("<!") || lower.startsWith("<?")
    val tagName = extractTagName(lower)
    val isSelfClosing = token.endsWith("/>") || tagName in VOID_HTML_TAGS

    val isOpeningTag = !isClosing && !isSpecial && !isSelfClosing
    if (isClosing) state.indent = (state.indent - 1).coerceAtLeast(0)
    if (isOpeningTag && tagName in RAW_HTML_TAGS) {
        repeat(state.indent) { state.out.append("  ") }
        state.out.append(token)
        state.rawTagEnd = "</$tagName"
    } else {
        appendIndentedLine(state.out, state.indent, token)
        if (isOpeningTag && tagName.isNotEmpty() && state.indent < MAX_FORMAT_INDENT) state.indent++
    }
    state.pos = gt + 1
}

private fun appendIndentedLine(out: StringBuilder, indent: Int, line: String) {
    repeat(indent) { out.append("  ") }
    out.append(line).append('\n')
}

private fun findTagClose(html: String, start: Int): Int {
    if (html.startsWith("<!--", startIndex = start)) {
        val endComment = html.indexOf("-->", startIndex = start + HTML_COMMENT_PREFIX_LEN)
        return if (endComment >= 0) endComment + HTML_COMMENT_END_OFFSET else html.lastIndex
    }
    var quote: Char? = null
    for (idx in start + 1 until html.length) {
        val ch = html[idx]
        if (quote != null) {
            if (ch == quote) quote = null
        } else if (ch == '"' || ch == '\'') {
            quote = ch
        } else if (ch == '>') {
            return idx
        }
    }
    return html.lastIndex
}

private fun extractTagName(lowerToken: String): String {
    val start = if (lowerToken.startsWith("</")) 2 else 1
    var end = start
    while (end < lowerToken.length && (lowerToken[end].isLetterOrDigit() || lowerToken[end] == '-')) {
        end++
    }
    return lowerToken.substring(start, end)
}

private fun findEarliestHeaderSeparator(text: String): Pair<Int, Int>? {
    val crlf = text.indexOf("\r\n\r\n")
    val lf = text.indexOf("\n\n")
    return when {
        crlf >= 0 && lf >= 0 -> if (crlf <= lf) crlf to CRLF_SEP_LEN else lf to LF_SEP_LEN
        crlf >= 0 -> crlf to CRLF_SEP_LEN
        lf >= 0 -> lf to LF_SEP_LEN
        else -> null
    }
}

fun extractMhtmlPrimaryHtml(rawBytes: ByteArray): String {
    val raw = rawBytes.toString(Charsets.ISO_8859_1)
    val headerSep = findEarliestHeaderSeparator(raw)
    val outerHeaders = if (headerSep != null) parseMimeHeaders(raw.substring(0, headerSep.first)) else emptyMap()
    val contentTypeHeader = outerHeaders["content-type"].orEmpty()
    val boundary = BOUNDARY_REGEX.find(contentTypeHeader)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.trim() }
        ?.takeIf { it.isNotEmpty() }
    if (boundary == null) {
        val hasMimeHeader = contentTypeHeader.isNotEmpty() || outerHeaders.containsKey("mime-version")
        return if (headerSep != null && hasMimeHeader) {
            decodeMimeBody(raw.substring(headerSep.first + headerSep.second), outerHeaders)
        } else {
            decodeText(rawBytes)
        }
    }
    val marker = "--$boundary"
    val bodyStart = if (headerSep != null) headerSep.first + headerSep.second else 0
    return scanMhtmlParts(raw, bodyStart, marker) ?: decodeText(rawBytes)
}

private fun parseMimeHeaders(headerBlock: String): Map<String, String> {
    val headers = LinkedHashMap<String, String>()
    var lastKey: String? = null
    var lineCount = 0
    for (rawLine in headerBlock.lineSequence()) {
        if (++lineCount > MAX_MHTML_HEADER_LINES) break
        val line = rawLine.trimEnd('\r')
        if ((line.startsWith(' ') || line.startsWith('\t')) && lastKey != null) {
            headers[lastKey] = headers[lastKey].orEmpty() + " " + line.trim()
        } else {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                headers[key] = line.substring(colon + 1).trim()
                lastKey = key
            }
        }
    }
    return headers
}

private fun scanMhtmlParts(raw: String, startOffset: Int, marker: String): String? {
    var pos = startOffset
    var partStart = -1
    var partCount = 0
    while (pos <= raw.length && partCount <= MAX_MHTML_PARTS) {
        val lfIdx = raw.indexOf('\n', pos)
        val lineEnd = if (lfIdx >= 0) lfIdx else raw.length
        val line = raw.substring(pos, lineEnd).trimEnd('\r')
        val isBoundary = line == marker || (line.startsWith(marker) && line.substring(marker.length).trim() == "--")
        if (isBoundary) {
            if (partStart >= 0) {
                val partContent = raw.substring(partStart, pos).trimEnd('\r', '\n')
                decodeMhtmlPartIfHtml(partContent)?.let { return it }
            }
            if (line.trimEnd().endsWith("--") && line.length >= marker.length + 2) return null
            partCount++
            partStart = if (lfIdx >= 0) lfIdx + 1 else raw.length
        }
        if (lfIdx < 0) break
        pos = lfIdx + 1
    }
    return null
}

private fun decodeMhtmlPartIfHtml(part: String): String? {
    val (sepIdx, sepLen) = findEarliestHeaderSeparator(part) ?: return null
    val headers = parseMimeHeaders(part.substring(0, sepIdx))
    val contentType = headers["content-type"].orEmpty()
    if (!MHTML_HTML_TYPE_REGEX.containsMatchIn(contentType.trim())) return null
    return decodeMimeBody(part.substring(sepIdx + sepLen).trimEnd('\r', '\n'), headers)
}

private fun decodeMimeBody(bodyRaw: String, headers: Map<String, String>): String {
    val contentType = headers["content-type"].orEmpty()
    val charsetName = ATTR_CHARSET_REGEX.find(contentType)?.groupValues?.get(1).orEmpty()
    val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
    val encoding = headers["content-transfer-encoding"].orEmpty().trim().lowercase(Locale.ROOT)
    return when (encoding) {
        "quoted-printable" -> decodeQuotedPrintable(bodyRaw, charset)
        "base64" -> runCatching { Base64.getMimeDecoder().decode(bodyRaw).toString(charset) }.getOrElse { bodyRaw }
        else -> bodyRaw.toByteArray(Charsets.ISO_8859_1).toString(charset)
    }
}

internal fun decodeQuotedPrintable(input: String, charset: Charset = Charsets.UTF_8): String {
    val out = ByteArrayOutputStream(input.length)
    var i = 0
    val len = input.length
    while (i < len) {
        val ch = input[i]
        if (ch == '=') {
            i += decodeQpEscape(input, i, out)
        } else {
            val code = ch.code
            if (code == ASCII_CR || code == ASCII_LF || code in 0..ASCII_MAX_BYTE) {
                out.write(code and BYTE_MASK)
            }
            i++
        }
    }
    return out.toByteArray().toString(charset)
}

private fun decodeQpEscape(input: String, pos: Int, out: ByteArrayOutputStream): Int {
    val len = input.length
    if (pos + 1 < len && input[pos + 1] == '\n') return 2
    if (pos + 2 < len && input[pos + 1] == '\r' && input[pos + 2] == '\n') return 3
    if (pos + QP_HEX_LEN < len) {
        val c1 = input[pos + 1]
        val c2 = input[pos + 2]
        if (isAsciiHexDigit(c1) && isAsciiHexDigit(c2)) {
            val byteVal = (c1.digitToInt(HTML_HEX_RADIX) shl 4) or c2.digitToInt(HTML_HEX_RADIX)
            out.write(byteVal)
            return 1 + QP_HEX_LEN
        }
    }
    out.write('='.code)
    return 1
}

private fun isAsciiHexDigit(ch: Char): Boolean =
    ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

internal fun cleanHtmlFragment(fragment: String): String =
    decodeBasicEntities(TAG_STRIP_REGEX.replace(fragment, " "))
        .replace(WHITESPACE_REGEX, " ")
        .trim()

internal fun escapeHtmlText(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

internal fun decodeBasicEntities(text: String): String =
    BASIC_ENTITY_REGEX.replace(text) { match ->
        when (match.groupValues[1]) {
            "nbsp" -> " "
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos", "#39" -> "'"
            else -> match.value
        }
    }
