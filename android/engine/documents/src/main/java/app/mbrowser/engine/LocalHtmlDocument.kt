package app.mbrowser.engine

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale
import kotlin.math.ceil

private const val WORDS_PER_MINUTE = 200.0
private const val MAX_OUTLINE_HEADINGS = 200
private const val MAX_INSPECTED_LINKS = 300
private const val MAX_FORMAT_BYTES = 512 * 1024
private const val QP_HEX_LEN = 2
private const val HEX_RADIX = 16
private const val ASCII_CR = 13
private const val ASCII_LF = 10
private const val ASCII_MAX_BYTE = 255
private const val BYTE_MASK = 0xFF
private const val DEFAULT_ZOOM_PERCENT = 100
private const val MIN_ZOOM_PERCENT = 50
private const val MAX_ZOOM_PERCENT = 250
private const val DEFAULT_FONT_SP = 16
private const val MIN_READER_FONT_SP = 12
private const val MAX_READER_FONT_SP = 32
private const val HTML_COMMENT_PREFIX_LEN = 4
private const val HTML_COMMENT_END_OFFSET = 2
private const val CRLF_SEP_LEN = 4
private const val LF_SEP_LEN = 2
private const val FORMAT_EXTRA_CAPACITY = 256

enum class HtmlViewMode {
    PREVIEW,
    READER,
    SOURCE,
}

enum class HtmlViewerTheme {
    ORIGINAL,
    LIGHT,
    SEPIA,
    DARK,
    AMOLED,
}

enum class HtmlViewportMode {
    MOBILE,
    DESKTOP,
}

enum class HtmlLinkKind {
    EXTERNAL,
    ANCHOR,
    MAIL_OR_TEL,
    RELATIVE,
    UNSAFE,
}

data class HtmlHeadingItem(
    val level: Int,
    val anchorId: String,
    val text: String,
    val occurrenceIndex: Int,
)

data class HtmlLinkItem(
    val href: String,
    val label: String,
    val kind: HtmlLinkKind,
)

data class HtmlDocumentAnalysis(
    val title: String,
    val description: String,
    val language: String,
    val charset: String,
    val baseHref: String,
    val headings: List<HtmlHeadingItem>,
    val links: List<HtmlLinkItem>,
    val scriptCount: Int,
    val styleCount: Int,
    val imageCount: Int,
    val tableCount: Int,
    val wordCount: Int,
    val readingMinutes: Int,
    val byteSize: Int,
)

data class HtmlRenderOptions(
    val viewMode: HtmlViewMode = HtmlViewMode.PREVIEW,
    val theme: HtmlViewerTheme = HtmlViewerTheme.ORIGINAL,
    val viewportMode: HtmlViewportMode = HtmlViewportMode.MOBILE,
    val allowJavaScript: Boolean = false,
    val fontSizeSp: Int = DEFAULT_FONT_SP,
    val zoomPercent: Int = DEFAULT_ZOOM_PERCENT,
)

private val TITLE_REGEX = Regex("""<title\b[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val LANG_REGEX = Regex("""<html\b[^>]*\blang\s*=\s*["']?([a-zA-Z0-9_-]+)["']?""", RegexOption.IGNORE_CASE)
private val META_TAG_REGEX = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BASE_HREF_REGEX = Regex("""<base\b[^>]*\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val HEADING_REGEX = Regex("""<h([1-6])\b([^>]*)>(.*?)</h\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val LINK_REGEX = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val ATTR_ID_REGEX = Regex("""\bid\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val ATTR_HREF_REGEX = Regex("""\bhref\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
private val ATTR_NAME_REGEX = Regex("""\bname\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val ATTR_CONTENT_REGEX = Regex("""\bcontent\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
private val ATTR_CHARSET_REGEX = Regex("""\bcharset\s*=\s*["']?([a-zA-Z0-9._-]+)["']?""", RegexOption.IGNORE_CASE)
private val SCRIPT_TAG_REGEX = Regex("""<script\b""", RegexOption.IGNORE_CASE)
private val STYLE_TAG_REGEX = Regex("""<style\b|<link\b[^>]*rel\s*=\s*["']?stylesheet["']?""", RegexOption.IGNORE_CASE)
private val IMG_TAG_REGEX = Regex("""<img\b""", RegexOption.IGNORE_CASE)
private val TABLE_TAG_REGEX = Regex("""<table\b""", RegexOption.IGNORE_CASE)
private val TAG_STRIP_REGEX = Regex("""<[^>]+>""")
private val WHITESPACE_REGEX = Regex("""\s+""")
private val HEAD_OPEN_REGEX = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
private val HTML_OPEN_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BODY_CLOSE_REGEX = Regex("""</body>""", RegexOption.IGNORE_CASE)
private val HEAD_CLOSE_REGEX = Regex("""</head>""", RegexOption.IGNORE_CASE)
private val BODY_CONTENT_REGEX = Regex("""<body\b[^>]*>(.*)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val H1_OPEN_REGEX = Regex("""<h1\b""", RegexOption.IGNORE_CASE)
private val VIEWPORT_META_REGEX = Regex("""<meta\b[^>]*name\s*=\s*["']?viewport["']?[^>]*>""", RegexOption.IGNORE_CASE)
private val CSP_META_REGEX = Regex("""<meta\b[^>]*http-equiv\s*=\s*["']?content-security-policy["']?[^>]*>""", RegexOption.IGNORE_CASE)
private val BOUNDARY_REGEX = Regex("""boundary\s*=\s*(?:"([^"\r\n]+)"|([^;\s\r\n]+))""", RegexOption.IGNORE_CASE)
private val NUMERIC_ENTITY_REGEX = Regex("""&#(x[0-9a-fA-F]+|[0-9]+);?""")
private val RAW_SKIP_TAGS = setOf("script", "style")
private val MHTML_HTML_PART_REGEX = Regex("""content-type\s*:\s*text/html""", RegexOption.IGNORE_CASE)
private val MHTML_ENCODING_REGEX = Regex("""content-transfer-encoding\s*:\s*([a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE)
private val BASIC_ENTITY_REGEX = Regex("""&(nbsp|amp|lt|gt|quot|apos|#39);""")
private val VOID_HTML_TAGS = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
)
private val RAW_HTML_TAGS = setOf("pre", "code", "textarea", "script", "style")

fun analyzeHtmlDocument(rawHtml: String): HtmlDocumentAnalysis {
    val title = TITLE_REGEX.find(rawHtml)?.groupValues?.get(1)?.let(::cleanHtmlFragment).orEmpty()
    val language = LANG_REGEX.find(rawHtml)?.groupValues?.get(1).orEmpty()
    val baseHref = BASE_HREF_REGEX.find(rawHtml)?.groupValues?.get(1).orEmpty()
    val (description, charset) = extractMetaFields(rawHtml)
    val headings = extractHtmlHeadings(rawHtml)
    val links = extractHtmlLinks(rawHtml)
    val visibleText = cleanHtmlFragment(stripNoiseHtmlBlocks(rawHtml))
    val wordCount = if (visibleText.isBlank()) 0 else visibleText.split(WHITESPACE_REGEX).count { it.isNotBlank() }
    val readingMinutes = if (wordCount == 0) 0 else ceil(wordCount / WORDS_PER_MINUTE).toInt().coerceAtLeast(1)

    return HtmlDocumentAnalysis(
        title = title,
        description = description,
        language = language,
        charset = charset.ifBlank { "UTF-8" },
        baseHref = baseHref,
        headings = headings,
        links = links,
        scriptCount = SCRIPT_TAG_REGEX.findAll(rawHtml).count(),
        styleCount = STYLE_TAG_REGEX.findAll(rawHtml).count(),
        imageCount = IMG_TAG_REGEX.findAll(rawHtml).count(),
        tableCount = TABLE_TAG_REGEX.findAll(rawHtml).count(),
        wordCount = wordCount,
        readingMinutes = readingMinutes,
        byteSize = rawHtml.toByteArray(Charsets.UTF_8).size,
    )
}

private fun extractMetaFields(rawHtml: String): Pair<String, String> {
    var description = ""
    var charset = ""
    for (meta in META_TAG_REGEX.findAll(rawHtml)) {
        val tag = meta.value
        if (charset.isEmpty()) {
            charset = ATTR_CHARSET_REGEX.find(tag)?.groupValues?.get(1).orEmpty()
        }
        val name = ATTR_NAME_REGEX.find(tag)?.groupValues?.get(1).orEmpty()
        if (description.isEmpty() && name.equals("description", ignoreCase = true)) {
            description = decodeBasicEntities(ATTR_CONTENT_REGEX.find(tag)?.groupValues?.get(1).orEmpty()).trim()
        }
    }
    return description to charset
}

private fun extractHtmlHeadings(rawHtml: String): List<HtmlHeadingItem> {
    val result = ArrayList<HtmlHeadingItem>()
    var idx = 0
    for (match in HEADING_REGEX.findAll(rawHtml)) {
        if (result.size >= MAX_OUTLINE_HEADINGS) break
        val level = match.groupValues[1].toIntOrNull() ?: 1
        val attrs = match.groupValues[2]
        val text = cleanHtmlFragment(match.groupValues[3])
        if (text.isNotEmpty()) {
            val existingId = ATTR_ID_REGEX.find(attrs)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            val anchorId = existingId ?: "mb-h-$idx"
            result += HtmlHeadingItem(level = level, anchorId = anchorId, text = text, occurrenceIndex = idx)
            idx++
        }
    }
    return result
}

private fun extractHtmlLinks(rawHtml: String): List<HtmlLinkItem> {
    val result = ArrayList<HtmlLinkItem>()
    val seen = LinkedHashSet<String>()
    for (match in LINK_REGEX.findAll(rawHtml)) {
        if (result.size >= MAX_INSPECTED_LINKS) break
        val attrs = match.groupValues[1]
        val href = decodeBasicEntities(ATTR_HREF_REGEX.find(attrs)?.groupValues?.get(1).orEmpty()).trim()
        if (href.isNotEmpty() && seen.add(href)) {
            val label = cleanHtmlFragment(match.groupValues[2]).ifBlank { href }
            result += HtmlLinkItem(href = href, label = label, kind = classifyHtmlLink(href))
        }
    }
    return result
}

fun classifyHtmlLink(href: String): HtmlLinkKind {
    val decoded = decodeNumericEntities(decodeBasicEntities(href))
    val normalized = buildString(decoded.length) {
        for (ch in decoded) {
            if (ch.code > 0x20 && ch.code != 0x7F) append(ch.lowercaseChar())
        }
    }
    val lower = href.trim().lowercase(Locale.ROOT)
    return when {
        lower.startsWith("#") -> HtmlLinkKind.ANCHOR
        lower.startsWith("http://") || lower.startsWith("https://") -> HtmlLinkKind.EXTERNAL
        lower.startsWith("mailto:") || lower.startsWith("tel:") -> HtmlLinkKind.MAIL_OR_TEL
        normalized.startsWith("javascript:") ||
            normalized.startsWith("vbscript:") ||
            normalized.startsWith("file:") ||
            normalized.startsWith("data:") ||
            normalized.startsWith("blob:") ||
            normalized.startsWith("intent:") ||
            normalized.startsWith("content:") -> HtmlLinkKind.UNSAFE
        else -> HtmlLinkKind.RELATIVE
    }
}

private fun decodeNumericEntities(input: String): String =
    NUMERIC_ENTITY_REGEX.replace(input) { match ->
        val raw = match.groupValues[1]
        val codePoint = if (raw.startsWith("x", ignoreCase = true)) {
            raw.substring(1).toIntOrNull(HEX_RADIX)
        } else {
            raw.toIntOrNull()
        }
        if (codePoint != null && codePoint in 0..0x10FFFF) {
            String(Character.toChars(codePoint))
        } else {
            match.value
        }
    }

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

private const val HTML_COMMENT_OPEN_LEN = 4
private const val HTML_COMMENT_CLOSE_LEN = 3

private fun findHtmlTagRange(html: String, targetTag: String, closing: Boolean): IntRange? {
    val len = html.length
    var i = 0
    while (i < len) {
        if (html[i] != '<') {
            i++
        } else if (html.startsWith("<!--", i)) {
            val end = html.indexOf("-->", i + HTML_COMMENT_OPEN_LEN)
            i = if (end >= 0) end + HTML_COMMENT_CLOSE_LEN else len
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

private fun parseHtmlTagNameEnd(html: String, start: Int): Int {
    var pos = start
    while (pos < html.length && (html[pos].isLetterOrDigit() || html[pos] == '-')) pos++
    return pos
}

private fun findRawElementCloseEnd(html: String, startAfterOpen: Int, tagName: String): Int {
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

private fun findQuoteAwareTagClose(html: String, start: Int): Int {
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
    var idx = 0
    return HEADING_REGEX.replace(html) { match ->
        val level = match.groupValues[1]
        val attrs = match.groupValues[2]
        val inner = match.groupValues[3]
        if (cleanHtmlFragment(inner).isEmpty()) {
            match.value
        } else {
            val currentIdx = idx++
            if (ATTR_ID_REGEX.containsMatchIn(attrs)) match.value else "<h$level id=\"mb-h-$currentIdx\"$attrs>$inner</h$level>"
        }
    }
}

private fun normalizeHtmlShell(html: String): String =
    if (HTML_OPEN_REGEX.containsMatchIn(html)) html
    else "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body>$html</body></html>"

private fun buildReaderModeHtml(html: String, options: HtmlRenderOptions): String {
    val title = TITLE_REGEX.find(html)?.groupValues?.get(1)?.let(::cleanHtmlFragment).orEmpty()
    val bodyStripped = stripNoiseHtmlBlocks(html)
    val innerBody = BODY_CONTENT_REGEX.find(bodyStripped)?.groupValues?.get(1) ?: bodyStripped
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

private fun buildHeadInjection(options: HtmlRenderOptions): String {
    val scriptPolicy = if (options.allowJavaScript) "'unsafe-inline'" else "'none'"
    val csp = "default-src 'none'; " +
        "img-src data: blob:; " +
        "style-src 'unsafe-inline' data:; " +
        "font-src data:; " +
        "media-src data: blob:; " +
        "script-src $scriptPolicy; " +
        "object-src 'none'; " +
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
    while (state.pos < normalized.length) {
        if (state.rawTagEnd != null) {
            consumeRawHtmlTag(state)
        } else {
            consumeNextHtmlToken(state)
        }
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
        if (isOpeningTag && tagName.isNotEmpty()) state.indent++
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
    val outerHeaders = if (headerSep != null) raw.substring(0, headerSep.first) else raw
    val boundaryMatch = BOUNDARY_REGEX.find(outerHeaders)
    val boundary = boundaryMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.trim() }
        ?.takeIf { it.isNotEmpty() }
        ?: return decodeText(rawBytes)
    val parts = raw.split("--$boundary").drop(1).takeWhile { !it.startsWith("--") }
    val matchedHtml = parts.firstNotNullOfOrNull(::decodeMhtmlPartIfHtml)
    return matchedHtml ?: decodeText(rawBytes)
}

private fun decodeMhtmlPartIfHtml(part: String): String? {
    val (sepIdx, sepLen) = findEarliestHeaderSeparator(part) ?: return null
    val headerBlock = part.substring(0, sepIdx)
    if (!MHTML_HTML_PART_REGEX.containsMatchIn(headerBlock)) return null
    val bodyRaw = part.substring(sepIdx + sepLen).trimEnd('\r', '\n')
    val charsetName = ATTR_CHARSET_REGEX.find(headerBlock)?.groupValues?.get(1).orEmpty()
    val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
    val encoding = MHTML_ENCODING_REGEX.find(headerBlock)?.groupValues?.get(1)?.lowercase(Locale.ROOT).orEmpty()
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
            val byteVal = (c1.digitToInt(HEX_RADIX) shl 4) or c2.digitToInt(HEX_RADIX)
            out.write(byteVal)
            return 1 + QP_HEX_LEN
        }
    }
    out.write('='.code)
    return 1
}

private fun isAsciiHexDigit(ch: Char): Boolean =
    ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

private fun cleanHtmlFragment(fragment: String): String =
    decodeBasicEntities(TAG_STRIP_REGEX.replace(fragment, " "))
        .replace(WHITESPACE_REGEX, " ")
        .trim()

private fun escapeHtmlText(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

private fun decodeBasicEntities(text: String): String =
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
