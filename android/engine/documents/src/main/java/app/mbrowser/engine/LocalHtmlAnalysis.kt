package app.mbrowser.engine

import java.util.Locale
import kotlin.math.ceil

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

private val LANG_REGEX = Regex(
    """<html\b[^>]*?(?<![a-zA-Z0-9_-])lang\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'=<>`]+))""",
    RegexOption.IGNORE_CASE,
)
private val META_TAG_REGEX = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BASE_HREF_REGEX = Regex(
    """<base\b[^>]*?(?<![a-zA-Z0-9_-])href\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'=<>`]+))""",
    RegexOption.IGNORE_CASE,
)
internal val ATTR_ID_REGEX = Regex("""(?<![a-zA-Z0-9_-])id\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'=<>`]+))""", RegexOption.IGNORE_CASE)
private val ATTR_HREF_REGEX = Regex("""(?<![a-zA-Z0-9_-])href\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""", RegexOption.IGNORE_CASE)
private val ATTR_NAME_REGEX = Regex("""(?<![a-zA-Z0-9_-])name\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'=<>`]+))""", RegexOption.IGNORE_CASE)
private val ATTR_CONTENT_REGEX = Regex(
    """(?<![a-zA-Z0-9_-])content\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""",
    RegexOption.IGNORE_CASE,
)
internal val ATTR_CHARSET_REGEX = Regex("""(?<![a-zA-Z0-9_-])charset\s*=\s*["']?([a-zA-Z0-9._-]+)["']?""", RegexOption.IGNORE_CASE)
private val SCRIPT_TAG_REGEX = Regex("""<script\b""", RegexOption.IGNORE_CASE)
private val STYLE_TAG_REGEX = Regex("""<style\b|<link\b[^>]*rel\s*=\s*["']?stylesheet["']?""", RegexOption.IGNORE_CASE)
private val IMG_TAG_REGEX = Regex("""<img\b""", RegexOption.IGNORE_CASE)
private val TABLE_TAG_REGEX = Regex("""<table\b""", RegexOption.IGNORE_CASE)
internal val TAG_STRIP_REGEX = Regex("""<[^>]+>""")
internal val WHITESPACE_REGEX = Regex("""\s+""")
internal val HTML_OPEN_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
internal val H1_OPEN_REGEX = Regex("""<h1\b""", RegexOption.IGNORE_CASE)
internal val VIEWPORT_META_REGEX = Regex("""<meta\b[^>]*name\s*=\s*["']?viewport["']?[^>]*>""", RegexOption.IGNORE_CASE)
internal val CSP_META_REGEX = Regex("""<meta\b[^>]*http-equiv\s*=\s*["']?content-security-policy["']?[^>]*>""", RegexOption.IGNORE_CASE)
internal val BOUNDARY_REGEX = Regex("""boundary\s*=\s*(?:"([^"\r\n]+)"|([^;\s\r\n]+))""", RegexOption.IGNORE_CASE)
private val NUMERIC_ENTITY_REGEX = Regex("""&#(x[0-9a-fA-F]+|[0-9]+);?""")
private val NAMED_CTRL_ENTITY_REGEX = Regex("""&(colon|tab|newline);?""", RegexOption.IGNORE_CASE)
internal val RAW_SKIP_TAGS = setOf(
    "script", "style", "title", "textarea", "xmp", "iframe", "noembed", "noframes", "noscript", "plaintext",
)
internal val READER_DROP_CONTENT_TAGS = setOf(
    "script", "style", "object", "embed", "applet", "iframe", "frame", "frameset",
    "math", "svg", "form", "noscript", "noembed", "noframes", "template", "textarea", "xmp", "title", "head",
)
internal val READER_DROP_EMPTY_TAGS = setOf(
    "base", "meta", "link", "input", "button", "select", "option", "source", "track", "param",
)
internal val READER_ATTR_REGEX = Regex("""([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*(?:=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
internal val MHTML_HTML_TYPE_REGEX = Regex("""^text/html(?:\s|;|$)""", RegexOption.IGNORE_CASE)
internal val BASIC_ENTITY_REGEX = Regex("""&(nbsp|amp|lt|gt|quot|apos|#39);""")
internal val VOID_HTML_TAGS = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
)
internal val RAW_HTML_TAGS = setOf("pre", "code", "textarea", "script", "style")

private const val ATTR_GROUP_UNQUOTED = 3

private fun MatchResult.attrValue(): String =
    groupValues[1].ifEmpty { groupValues[2].ifEmpty { groupValues[ATTR_GROUP_UNQUOTED] } }

internal fun extractTagInnerLinear(html: String, tagName: String): String? {
    val open = findHtmlTagRange(html, tagName, closing = false) ?: return null
    val close = findTagCloseAfter(html, open.last + 1, tagName) ?: return null
    return html.substring(open.last + 1, close.first)
}

private const val CLOSE_TAG_PREFIX_LEN = 2

private fun findTagCloseAfter(html: String, start: Int, tagName: String): IntRange? {
    var pos = start
    var found: IntRange? = null
    while (pos < html.length && found == null) {
        val idx = html.indexOf("</", pos)
        if (idx < 0) {
            pos = html.length
        } else {
            val nameStart = idx + CLOSE_TAG_PREFIX_LEN
            val nameEnd = parseHtmlTagNameEnd(html, nameStart)
            if (html.substring(nameStart, nameEnd).equals(tagName, ignoreCase = true)) {
                val gt = findQuoteAwareTagClose(html, nameEnd)
                if (gt >= 0) found = idx..gt else pos = html.length
            } else {
                pos = nameStart
            }
        }
    }
    return found
}

fun analyzeHtmlDocument(rawHtml: String): HtmlDocumentAnalysis {
    val title = extractTagInnerLinear(rawHtml, "title")?.let(::cleanHtmlFragment).orEmpty()
    val language = LANG_REGEX.find(rawHtml)?.attrValue().orEmpty()
    val baseHref = BASE_HREF_REGEX.find(rawHtml)?.attrValue().orEmpty()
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
        val name = ATTR_NAME_REGEX.find(tag)?.attrValue().orEmpty()
        if (description.isEmpty() && name.equals("description", ignoreCase = true)) {
            description = decodeBasicEntities(ATTR_CONTENT_REGEX.find(tag)?.attrValue().orEmpty()).trim()
        }
    }
    return description to charset
}

internal fun scanHeadingElements(rawHtml: String, onHeading: (Int, IntRange, String, IntRange, String) -> Unit) {
    val len = rawHtml.length
    var i = 0
    while (i < len) {
        if (rawHtml[i] != '<') {
            i++
        } else if (rawHtml.startsWith("<!--", i)) {
            val end = rawHtml.indexOf("-->", i + HTML_VIEW_COMMENT_OPEN_LEN)
            i = if (end >= 0) end + HTML_VIEW_COMMENT_CLOSE_LEN else len
        } else {
            val isClose = i + 1 < len && rawHtml[i + 1] == '/'
            val nameStart = if (isClose) i + 2 else i + 1
            val nameEnd = parseHtmlTagNameEnd(rawHtml, nameStart)
            val name = rawHtml.substring(nameStart, nameEnd).lowercase(Locale.ROOT)
            val tagEnd = findQuoteAwareTagClose(rawHtml, nameEnd)
            if (tagEnd < 0) return
            if (isHeadingTag(isClose, name)) {
                val close = findTagCloseAfter(rawHtml, tagEnd + 1, name)
                if (close != null) {
                    val attrs = rawHtml.substring(nameEnd, tagEnd)
                    val inner = rawHtml.substring(tagEnd + 1, close.first)
                    onHeading(name[1] - '0', i..tagEnd, attrs, close, inner)
                    i = close.last + 1
                } else {
                    i = tagEnd + 1
                }
            } else {
                i = if (!isClose && name in RAW_SKIP_TAGS) {
                    findRawElementCloseEnd(rawHtml, tagEnd + 1, name)
                } else {
                    tagEnd + 1
                }
            }
        }
    }
}

private fun extractHtmlHeadings(rawHtml: String): List<HtmlHeadingItem> {
    val result = ArrayList<HtmlHeadingItem>()
    var idx = 0
    scanHeadingElements(rawHtml) { level, _, attrs, _, inner ->
        if (result.size >= MAX_OUTLINE_HEADINGS) return@scanHeadingElements
        val text = cleanHtmlFragment(inner)
        if (text.isNotEmpty()) {
            val existingId = ATTR_ID_REGEX.find(attrs)?.attrValue()?.takeIf { it.isNotBlank() }
            val anchorId = existingId ?: "mb-h-$idx"
            result += HtmlHeadingItem(level = level, anchorId = anchorId, text = text, occurrenceIndex = idx)
            idx++
        }
    }
    return result
}

private fun isHeadingTag(isClose: Boolean, name: String): Boolean =
    !isClose && name.length == 2 && name[0] == 'h' && name[1] in '1'..'6'

private fun extractHtmlLinks(rawHtml: String): List<HtmlLinkItem> {
    val result = ArrayList<HtmlLinkItem>()
    val seen = LinkedHashSet<String>()
    var pos = 0
    while (pos < rawHtml.length && result.size < MAX_INSPECTED_LINKS) {
        pos = stepLinkScan(rawHtml, pos, seen, result)
    }
    return result
}

private fun stepLinkScan(
    rawHtml: String,
    pos: Int,
    seen: MutableSet<String>,
    result: MutableList<HtmlLinkItem>,
): Int {
    val lt = rawHtml.indexOf('<', pos)
    return when {
        lt < 0 -> rawHtml.length
        rawHtml.startsWith("<!--", lt) ->
            rawHtml.indexOf("-->", lt + HTML_VIEW_COMMENT_OPEN_LEN)
                .let { if (it >= 0) it + HTML_VIEW_COMMENT_CLOSE_LEN else rawHtml.length }
        else -> parsePotentialLinkTag(rawHtml, lt, seen, result)
    }
}

private fun parsePotentialLinkTag(
    rawHtml: String,
    lt: Int,
    seen: MutableSet<String>,
    result: MutableList<HtmlLinkItem>,
): Int {
    val nameEnd = parseHtmlTagNameEnd(rawHtml, lt + 1)
    val tagName = rawHtml.substring(lt + 1, nameEnd).lowercase(Locale.ROOT)
    val gt = findQuoteAwareTagClose(rawHtml, nameEnd)
    return when {
        gt < 0 -> rawHtml.length
        tagName in RAW_SKIP_TAGS -> findRawElementCloseEnd(rawHtml, gt + 1, tagName)
        tagName == "a" -> consumeAnchorLink(rawHtml, nameEnd, gt, seen, result)
        else -> gt + 1
    }
}

private fun consumeAnchorLink(
    rawHtml: String,
    nameEnd: Int,
    gt: Int,
    seen: MutableSet<String>,
    result: MutableList<HtmlLinkItem>,
): Int {
    val close = findTagCloseAfter(rawHtml, gt + 1, "a")
    val attrs = rawHtml.substring(nameEnd, gt)
    val inner = if (close != null) rawHtml.substring(gt + 1, close.first) else ""
    val href = decodeLinkEntities(ATTR_HREF_REGEX.find(attrs)?.attrValue().orEmpty()).trim()
    if (href.isNotEmpty() && seen.add(href)) {
        val label = cleanHtmlFragment(inner).ifBlank { href }
        result += HtmlLinkItem(href = href, label = label, kind = classifyHtmlLink(href))
    }
    return if (close != null) close.last + 1 else gt + 1
}

internal fun decodeLinkEntities(input: String): String {
    val basic = decodeNumericEntities(decodeBasicEntities(input))
    return NAMED_CTRL_ENTITY_REGEX.replace(basic) { match ->
        when (match.groupValues[1].lowercase(Locale.ROOT)) {
            "colon" -> ":"
            "tab" -> "\t"
            "newline" -> "\n"
            else -> match.value
        }
    }
}

fun classifyHtmlLink(href: String): HtmlLinkKind {
    val decoded = decodeLinkEntities(href)
    val normalized = buildString(decoded.length) {
        for (ch in decoded) {
            if (ch.code > 0x20 && ch.code != 0x7F) append(ch.lowercaseChar())
        }
    }
    val lower = decoded.trim().lowercase(Locale.ROOT)
    return when {
        normalized.startsWith("javascript:") ||
            normalized.startsWith("vbscript:") ||
            normalized.startsWith("file:") ||
            normalized.startsWith("data:") ||
            normalized.startsWith("blob:") ||
            normalized.startsWith("intent:") ||
            normalized.startsWith("content:") -> HtmlLinkKind.UNSAFE
        lower.startsWith("#") -> HtmlLinkKind.ANCHOR
        lower.startsWith("http://") || lower.startsWith("https://") -> HtmlLinkKind.EXTERNAL
        lower.startsWith("mailto:") || lower.startsWith("tel:") -> HtmlLinkKind.MAIL_OR_TEL
        else -> HtmlLinkKind.RELATIVE
    }
}

private fun decodeNumericEntities(input: String): String =
    NUMERIC_ENTITY_REGEX.replace(input) { match ->
        val raw = match.groupValues[1]
        val codePoint = if (raw.startsWith("x", ignoreCase = true)) {
            raw.substring(1).toIntOrNull(HTML_HEX_RADIX)
        } else {
            raw.toIntOrNull()
        }
        if (codePoint != null && codePoint in 0..0x10FFFF) {
            String(Character.toChars(codePoint))
        } else {
            match.value
        }
    }

