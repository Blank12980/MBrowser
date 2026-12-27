package app.mbrowser.engine

import java.util.Locale

internal const val WORDS_PER_MINUTE = 200.0
internal const val MAX_OUTLINE_HEADINGS = 200
internal const val MAX_INSPECTED_LINKS = 300
internal const val MAX_FORMAT_BYTES = 512 * 1024
internal const val MAX_FORMAT_INDENT = 24
internal const val MAX_FORMAT_OUTPUT_CHARS = 2 * 1024 * 1024
internal const val MAX_MHTML_PARTS = 256
internal const val MAX_MHTML_HEADER_LINES = 128
internal const val QP_HEX_LEN = 2
internal const val HTML_HEX_RADIX = 16
internal const val ASCII_CR = 13
internal const val ASCII_LF = 10
internal const val ASCII_MAX_BYTE = 255
internal const val BYTE_MASK = 0xFF
internal const val DEFAULT_ZOOM_PERCENT = 100
internal const val MIN_ZOOM_PERCENT = 50
internal const val MAX_ZOOM_PERCENT = 250
internal const val DEFAULT_FONT_SP = 16
internal const val MIN_READER_FONT_SP = 12
internal const val MAX_READER_FONT_SP = 32
internal const val HTML_COMMENT_PREFIX_LEN = 4
internal const val HTML_COMMENT_END_OFFSET = 2
internal const val CRLF_SEP_LEN = 4
internal const val LF_SEP_LEN = 2
internal const val FORMAT_EXTRA_CAPACITY = 256


fun prepareHtmlForViewer(rawHtml: String, options: HtmlRenderOptions): String {
    val withAnchors = injectHeadingAnchors(rawHtml)
    val baseDoc = when (options.viewMode) {
        HtmlViewMode.READER -> buildReaderModeHtml(withAnchors, options)
        HtmlViewMode.PREVIEW, HtmlViewMode.SOURCE -> normalizeHtmlShell(withAnchors)
    }
    val cleaned = CSP_META_REGEX.replace(VIEWPORT_META_REGEX.replace(baseDoc, ""), "")
    val withHead = insertIntoHead(cleaned, buildHeadInjection(options))
    val themeCss = buildViewerThemeCss(options)
    if (themeCss.isEmpty()) return withHead
    val styleBlock = """
        |<style id="mbrowser-viewer-theme">
        |$themeCss
        |</style>
        |""".trimMargin()
    val headClose = findHtmlTagRange(withHead, "head", closing = true)
    if (headClose != null) {
        return withHead.substring(0, headClose.first) + styleBlock + withHead.substring(headClose.first)
    }
    val bodyClose = findHtmlTagRange(withHead, "body", closing = true)
    return if (bodyClose != null) {
        withHead.substring(0, bodyClose.first) + styleBlock + withHead.substring(bodyClose.first)
    } else {
        withHead + styleBlock
    }
}

private fun insertIntoHead(cleaned: String, headInjection: String): String {
    val headRange = findHtmlTagRange(cleaned, "head", closing = false)
    if (headRange != null) {
        return cleaned.substring(0, headRange.last + 1) + "\n" + headInjection + cleaned.substring(headRange.last + 1)
    }
    val htmlRange = findHtmlTagRange(cleaned, "html", closing = false)
    if (htmlRange != null) {
        return cleaned.substring(0, htmlRange.last + 1) +
            "\n<head>\n$headInjection\n</head>" +
            cleaned.substring(htmlRange.last + 1)
    }
    return "<!DOCTYPE html><html><head>\n$headInjection\n</head><body>$cleaned</body></html>"
}

internal const val HTML_VIEW_COMMENT_OPEN_LEN = 4
internal const val HTML_VIEW_COMMENT_CLOSE_LEN = 3

internal fun findHtmlTagRange(html: String, targetTag: String, closing: Boolean): IntRange? {
    val len = html.length
    var i = 0
    while (i < len) {
        if (html[i] != '<') {
            i++
        } else if (html.startsWith("<!--", i)) {
            val end = html.indexOf("-->", i + HTML_VIEW_COMMENT_OPEN_LEN)
            i = if (end >= 0) end + HTML_VIEW_COMMENT_CLOSE_LEN else len
        } else if (html.startsWith("<!", i) || html.startsWith("<?", i)) {
            val end = findQuoteAwareTagClose(html, i + 2)
            i = if (end >= 0) end + 1 else len
        } else {
            val isClose = i + 1 < len && html[i + 1] == '/'
            val nameStart = if (isClose) i + 2 else i + 1
            val nameEnd = parseHtmlTagNameEnd(html, nameStart)
            val name = html.substring(nameStart, nameEnd).lowercase(Locale.ROOT)
            val tagEnd = findQuoteAwareTagClose(html, nameEnd)
            if (tagEnd < 0) return null
            if (name == targetTag && isClose == closing) return i..tagEnd
            i = if (!isClose && name in RAW_SKIP_TAGS) {
                findRawElementCloseEnd(html, tagEnd + 1, name)
            } else {
                tagEnd + 1
            }
        }
    }
    return null
}

internal fun parseHtmlTagNameEnd(html: String, start: Int): Int {
    var pos = start
    while (pos < html.length && (html[pos].isLetterOrDigit() || html[pos] == '-')) pos++
    return pos
}

internal fun findRawElementCloseEnd(html: String, startAfterOpen: Int, tagName: String): Int {
    if (tagName == "plaintext") return html.length
    val closeTag = "</$tagName"
    var scan = startAfterOpen
    var result: Int? = null
    while (scan < html.length && result == null) {
        val idx = html.indexOf(closeTag, scan, ignoreCase = true)
        if (idx < 0) {
            result = html.length
        } else {
            val after = idx + closeTag.length
            val next = if (after < html.length) html[after] else '>'
            val isBoundary = next == '>' || next.isWhitespace() || next == '/'
            if (isBoundary) {
                val endGt = html.indexOf('>', after)
                result = if (endGt >= 0) endGt + 1 else html.length
            } else {
                scan = after
            }
        }
    }
    return result ?: html.length
}

internal fun findQuoteAwareTagClose(html: String, start: Int): Int {
    var i = start
    var quote: Char = '\u0000'
    while (i < html.length) {
        val ch = html[i]
        if (quote != '\u0000') {
            if (ch == quote) quote = '\u0000'
        } else {
            if (ch == '"' || ch == '\'') quote = ch else if (ch == '>') return i
        }
        i++
    }
    return -1
}

private fun injectHeadingAnchors(html: String): String {
    val out = StringBuilder(html.length)
    var cursor = 0
    var idx = 0
    scanHeadingElements(html) { level, openRange, attrs, _, inner ->
        val hasText = cleanHtmlFragment(inner).isNotEmpty()
        if (hasText) {
            val currentIdx = idx++
            if (!ATTR_ID_REGEX.containsMatchIn(attrs)) {
                out.append(html, cursor, openRange.first)
                out.append("<h$level id=\"mb-h-$currentIdx\"$attrs>")
                cursor = openRange.last + 1
            }
        }
    }
    if (cursor == 0) return html
    out.append(html, cursor, html.length)
    return out.toString()
}

private fun normalizeHtmlShell(html: String): String =
    if (HTML_OPEN_REGEX.containsMatchIn(html)) html
    else "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body>$html</body></html>"

private fun buildReaderModeHtml(html: String, options: HtmlRenderOptions): String {
    val title = extractTagInnerLinear(html, "title")?.let(::cleanHtmlFragment).orEmpty()
    val rawInnerBody = extractTagInnerLinear(html, "body") ?: html
    val innerBody = sanitizeReaderHtml(rawInnerBody)
    val escapedTitle = escapeHtmlText(title)
    val headerHtml = if (escapedTitle.isNotEmpty() && !H1_OPEN_REGEX.containsMatchIn(innerBody)) {
        "<header class=\"mb-reader-title\"><h1>$escapedTitle</h1></header>"
    } else {
        ""
    }
    val effectiveTheme = if (options.theme == HtmlViewerTheme.ORIGINAL) HtmlViewerTheme.LIGHT else options.theme
    val palette = viewerThemePalette(effectiveTheme)
    val fontPx = options.fontSizeSp.coerceIn(MIN_READER_FONT_SP, MAX_READER_FONT_SP)
    val readerCss = buildReaderModeCss(palette, fontPx)
    return """<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8">
<style>
$readerCss
</style>
</head>
<body>
$headerHtml
<main class="mb-reader-body">
$innerBody
</main>
</body>
</html>"""
}

private fun buildReaderModeCss(palette: ThemePalette, fontPx: Int): String = """
  * { box-sizing: border-box; max-width: 100%; }
  body {
    margin: 0 auto;
    padding: 20px 18px 48px 18px;
    max-width: 720px;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    font-size: ${fontPx}px;
    line-height: 1.68;
    background: ${palette.bg};
    color: ${palette.fg};
    word-wrap: break-word;
  }
  .mb-reader-title h1 { margin-top: 0; font-size: 1.65em; line-height: 1.25; }
  h1, h2, h3, h4, h5, h6 { line-height: 1.3; margin-top: 1.35em; margin-bottom: 0.5em; }
  p { margin: 0 0 1em 0; }
  a { color: ${palette.link}; text-decoration: underline; }
  img, video, svg { height: auto; border-radius: 8px; }
  pre, code {
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    background: ${palette.surface};
    border-radius: 6px;
  }
  code { padding: 2px 5px; font-size: 0.9em; }
  pre { padding: 12px; overflow-x: auto; }
  blockquote {
    margin: 1em 0;
    padding: 8px 14px;
    border-left: 3px solid ${palette.link};
    background: ${palette.surface};
    border-radius: 0 6px 6px 0;
  }
  table { border-collapse: collapse; width: 100%; display: block; overflow-x: auto; margin: 1em 0; }
  th, td { border: 1px solid ${palette.border}; padding: 8px 10px; text-align: left; }
  th { background: ${palette.surface}; }
  hr { border: 0; border-top: 1px solid ${palette.border}; margin: 1.5em 0; }
""".trimIndent()

private fun sanitizeReaderHtml(html: String): String {
    val out = StringBuilder(html.length)
    var i = 0
    while (i < html.length) {
        if (html[i] != '<') {
            out.append(html[i++])
        } else if (html.startsWith("<!--", i)) {
            val end = html.indexOf("-->", i + HTML_VIEW_COMMENT_OPEN_LEN)
            i = if (end >= 0) end + HTML_VIEW_COMMENT_CLOSE_LEN else html.length
        } else if (html.startsWith("<!", i) || html.startsWith("<?", i)) {
            val end = findQuoteAwareTagClose(html, i + 2)
            i = if (end >= 0) end + 1 else html.length
        } else {
            i = stepSanitizeReaderTag(html, i, out)
        }
    }
    return out.toString()
}

private fun stepSanitizeReaderTag(html: String, lt: Int, out: StringBuilder): Int {
    val isClose = lt + 1 < html.length && html[lt + 1] == '/'
    val nameStart = if (isClose) lt + 2 else lt + 1
    val nameEnd = parseHtmlTagNameEnd(html, nameStart)
    val tagName = html.substring(nameStart, nameEnd).lowercase(Locale.ROOT)
    val tagEnd = findQuoteAwareTagClose(html, nameEnd)
    if (tagEnd < 0) return html.length
    if (tagName.isEmpty() || tagName in READER_DROP_EMPTY_TAGS) return tagEnd + 1
    if (tagName in READER_DROP_CONTENT_TAGS) {
        if (isClose) return tagEnd + 1
        val selfClosing = html.substring(nameEnd, tagEnd).trimEnd().endsWith('/')
        return if (selfClosing) tagEnd + 1 else skipNestedOrRawElement(html, tagEnd + 1, tagName)
    }
    if (isClose) {
        out.append("</").append(tagName).append('>')
    } else {
        val sanitizedAttrs = sanitizeReaderTagAttrs(html.substring(nameEnd, tagEnd))
        out.append('<').append(tagName).append(sanitizedAttrs).append('>')
    }
    return tagEnd + 1
}

private fun skipNestedOrRawElement(html: String, start: Int, tagName: String): Int {
    if (tagName in RAW_SKIP_TAGS) return findRawElementCloseEnd(html, start, tagName)
    var depth = 1
    var pos = start
    while (pos < html.length && depth > 0) {
        val lt = html.indexOf('<', pos)
        if (lt < 0) return html.length
        val isClose = lt + 1 < html.length && html[lt + 1] == '/'
        val nameStart = if (isClose) lt + 2 else lt + 1
        val nameEnd = parseHtmlTagNameEnd(html, nameStart)
        val gt = findQuoteAwareTagClose(html, nameEnd)
        if (gt < 0) return html.length
        if (html.substring(nameStart, nameEnd).equals(tagName, ignoreCase = true)) {
            val selfClose = !isClose && html.substring(nameEnd, gt).trimEnd().endsWith('/')
            if (isClose) depth-- else if (!selfClose) depth++
        }
        pos = gt + 1
    }
    return pos
}

private fun sanitizeReaderTagAttrs(rawAttrs: String): String {
    val sb = StringBuilder()
    for (match in READER_ATTR_REGEX.findAll(rawAttrs)) {
        val name = match.groupValues[1].lowercase(Locale.ROOT)
        val rawVal = match.groupValues[2].ifEmpty { match.groupValues[3].ifEmpty { match.groupValues[4] } }
        val dropAttr = name.startsWith("on") || name == "srcdoc" || name == "formaction" || name == "action" || name == "style"
        if (!dropAttr) {
            val isUrlAttr = name == "href" || name == "src" || name == "poster" || name == "xlink:href" || name == "data"
            if (isUrlAttr) {
                val safe = isSafeReaderUrl(rawVal, allowDataImage = name == "src")
                if (safe) sb.append(' ').append(name).append("=\"").append(escapeHtmlText(rawVal)).append('"')
            } else {
                sb.append(' ').append(name).append("=\"").append(escapeHtmlText(rawVal)).append('"')
            }
        }
    }
    return sb.toString()
}

private fun isSafeReaderUrl(rawUrl: String, allowDataImage: Boolean): Boolean {
    val decoded = decodeLinkEntities(rawUrl).trim()
    val compact = buildString(decoded.length) {
        for (ch in decoded) {
            if (ch.code > 0x20 && ch.code != 0x7F) append(ch.lowercaseChar())
        }
    }
    if (allowDataImage && compact.startsWith("data:image/") && !compact.startsWith("data:image/svg")) return true
    return classifyHtmlLink(decoded) != HtmlLinkKind.UNSAFE
}

private fun buildHeadInjection(options: HtmlRenderOptions): String {
    val scriptPolicy = if (options.allowJavaScript) "'unsafe-inline'" else "'none'"
    val csp = "default-src 'none'; " +
        "img-src data: blob:; " +
        "style-src 'unsafe-inline' data:; " +
        "font-src data:; " +
        "media-src data: blob:; " +
        "script-src $scriptPolicy; " +
        "object-src 'none'; " +
        "form-action 'none'; " +
        "base-uri 'none';"
    val viewport = when (options.viewportMode) {
        HtmlViewportMode.MOBILE -> "width=device-width, initial-scale=1.0, maximum-scale=5.0"
        HtmlViewportMode.DESKTOP -> "width=1024, initial-scale=0.5, maximum-scale=5.0"
    }
    return """<meta charset="UTF-8">
<meta http-equiv="Content-Security-Policy" content="$csp">
<meta name="viewport" content="$viewport">"""
}

private data class ThemePalette(
    val colorScheme: String,
    val bg: String,
    val fg: String,
    val surface: String,
    val border: String,
    val link: String,
    val dimImages: Boolean,
)

private fun viewerThemePalette(theme: HtmlViewerTheme): ThemePalette = when (theme) {
    HtmlViewerTheme.ORIGINAL, HtmlViewerTheme.LIGHT -> ThemePalette(
        colorScheme = "light",
        bg = "#FFFFFF",
        fg = "#1A1D21",
        surface = "#F3F4F6",
        border = "#D1D5DB",
        link = "#1D4ED8",
        dimImages = false,
    )
    HtmlViewerTheme.SEPIA -> ThemePalette(
        colorScheme = "light",
        bg = "#F5ECD7",
        fg = "#3B2F23",
        surface = "#EBE0C6",
        border = "#D4C4A1",
        link = "#8B4513",
        dimImages = false,
    )
    HtmlViewerTheme.DARK -> ThemePalette(
        colorScheme = "dark",
        bg = "#14171C",
        fg = "#E6EAF0",
        surface = "#1E232B",
        border = "#323A46",
        link = "#6EA8FE",
        dimImages = true,
    )
    HtmlViewerTheme.AMOLED -> ThemePalette(
        colorScheme = "dark",
        bg = "#000000",
        fg = "#ECEFF4",
        surface = "#111318",
        border = "#282D37",
        link = "#7CC4FA",
        dimImages = true,
    )
}

private fun buildViewerThemeCss(options: HtmlRenderOptions): String {
    if (options.viewMode == HtmlViewMode.READER || options.theme == HtmlViewerTheme.ORIGINAL) {
        return ""
    }
    val p = viewerThemePalette(options.theme)
    val imgRule = if (p.dimImages) "img, video { filter: brightness(0.92) contrast(1.04); }" else ""
    return """
:root { color-scheme: ${p.colorScheme} !important; }
html, body {
  background-color: ${p.bg} !important;
  color: ${p.fg} !important;
}
body, p, div, span, li, td, th, section, article, main, header, footer, aside, nav {
  background-color: transparent !important;
  color: ${p.fg} !important;
  border-color: ${p.border} !important;
}
pre, code, blockquote, table, thead, th {
  background-color: ${p.surface} !important;
  color: ${p.fg} !important;
  border-color: ${p.border} !important;
}
a, a * { color: ${p.link} !important; }
$imgRule
""".trimIndent()
}

