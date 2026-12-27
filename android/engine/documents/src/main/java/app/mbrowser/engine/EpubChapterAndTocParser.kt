package app.mbrowser.engine

import java.util.Locale
import org.xmlpull.v1.XmlPullParser

internal fun parseTocTitles(index: EpubZipIndex, opf: OpfPackage): Map<String, TocItem> {
    val result = LinkedHashMap<String, TocItem>()
    opf.findNavPath()?.let { navPath ->
        index.readBytes(navPath, MAX_EPUB_XML_BYTES)?.let { bytes ->
            parseNavXhtml(navPath, bytes, result)
        }
    }
    if (result.isEmpty()) {
        opf.findNcxPath()?.let { ncxPath ->
            index.readBytes(ncxPath, MAX_EPUB_XML_BYTES)?.let { bytes ->
                parseNcxToc(ncxPath, bytes, result)
            }
        }
    }
    return result
}

private fun parseNavXhtml(
    navPath: String,
    bytes: ByteArray,
    out: MutableMap<String, TocItem>,
) {
    val html = decodeText(bytes)
    val navBlock = extractTocNavInnerHtml(html) ?: html
    var depth = 0
    var pos = 0
    while (pos < navBlock.length) {
        val step = stepNavToken(navBlock, pos, navPath, depth, out)
        depth = step.second
        pos = step.first
    }
}

private fun stepNavToken(
    navBlock: String,
    pos: Int,
    navPath: String,
    depth: Int,
    out: MutableMap<String, TocItem>,
): Pair<Int, Int> {
    val lt = navBlock.indexOf('<', pos)
    val gt = if (lt >= 0) findEpubTagClose(navBlock, lt + 1) else -1
    if (lt < 0 || gt < 0) return navBlock.length to depth
    val raw = navBlock.substring(lt + 1, gt).trim()
    val isClose = raw.startsWith('/')
    val tagName = readEpubTagName(raw, if (isClose) 1 else 0)
    return when {
        tagName == "ol" -> (gt + 1) to if (isClose) (depth - 1).coerceAtLeast(0) else depth + 1
        tagName == "a" && !isClose -> consumeNavAnchor(navBlock, gt, raw, navPath, depth, out) to depth
        else -> (gt + 1) to depth
    }
}

private fun consumeNavAnchor(
    navBlock: String,
    gt: Int,
    raw: String,
    navPath: String,
    depth: Int,
    out: MutableMap<String, TocItem>,
): Int {
    val closeStart = findEpubCloseTagStart(navBlock, gt + 1, "a")
    val inner = if (closeStart >= 0) navBlock.substring(gt + 1, closeStart) else ""
    val closeEnd = if (closeStart >= 0) findEpubTagClose(navBlock, closeStart + 2) else -1
    val rawHref = epubHrefAttrRegex.find(raw)?.groupValues?.get(1)?.substringBefore('#')?.trim()
    val label = readableHtmlText(inner).trim()
    val resolved = rawHref?.let { packagePath(navPath, it) }
    if (resolved != null && label.isNotBlank() && resolved !in out) {
        out[resolved] = TocItem(
            title = label.take(EPUB_ZIP_HEADING_MAX_CHARS),
            level = depth.coerceIn(1, EPUB_MAX_TOC_LEVEL),
        )
    }
    return if (closeEnd >= 0) closeEnd + 1 else gt + 1
}

private fun extractTocNavInnerHtml(html: String): String? {
    var pos = 0
    var found: String? = null
    while (pos < html.length && found == null) {
        val lt = html.indexOf('<', pos)
        val gt = if (lt >= 0) findEpubTagClose(html, lt + 1) else -1
        if (lt < 0 || gt < 0) {
            pos = html.length
        } else {
            val raw = html.substring(lt + 1, gt).trim()
            if (readEpubTagName(raw, 0) == "nav" && isTocNavAttrs(raw)) {
                val closeStart = findEpubCloseTagStart(html, gt + 1, "nav")
                found = if (closeStart >= 0) html.substring(gt + 1, closeStart) else html.substring(gt + 1)
            }
            pos = gt + 1
        }
    }
    return found
}

private fun isTocNavAttrs(rawTag: String): Boolean {
    val lower = rawTag.lowercase(Locale.ROOT)
    return ("epub:type" in lower && "toc" in lower) || "doc-toc" in lower
}

private fun parseNcxToc(
    ncxPath: String,
    bytes: ByteArray,
    out: MutableMap<String, TocItem>,
) {
    var depth = 0
    var inLabelText = false
    val labelBuf = StringBuilder()
    var pendingLabel = ""
    elements(bytes) { tag, event ->
        when (event) {
            XmlPullParser.START_TAG -> when (tag.name) {
                "navPoint" -> {
                    depth++
                    pendingLabel = ""
                }
                "text" -> {
                    inLabelText = true
                    labelBuf.clear()
                }
                "content" -> {
                    val src = tag.attr("src")?.substringBefore('#')?.trim().orEmpty()
                    val resolved = packagePath(ncxPath, src)
                    if (resolved != null && pendingLabel.isNotBlank() && resolved !in out) {
                        out[resolved] = TocItem(
                            title = pendingLabel.take(EPUB_ZIP_HEADING_MAX_CHARS),
                            level = depth.coerceIn(1, EPUB_MAX_TOC_LEVEL),
                        )
                    }
                }
            }
            XmlPullParser.TEXT -> if (inLabelText) labelBuf.append(tag.text)
            XmlPullParser.END_TAG -> when (tag.name) {
                "text" -> {
                    inLabelText = false
                    if (pendingLabel.isBlank()) pendingLabel = labelBuf.toString().trim()
                }
                "navPoint" -> if (depth > 0) depth--
            }
        }
    }
}

private val epubSrcAttrRegex = Regex("""(?is)\b(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']""")
private val epubHrefAttrRegex = Regex("""(?is)\bhref\s*=\s*["']([^"']+)["']""")
private val epubAltAttrRegex = Regex("""(?is)\balt\s*=\s*["']([^"']*)["']""")
private val epubBlockTagNames = setOf("h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "p", "li", "pre")
private val epubHeadingTagNames = setOf("h1", "h2", "h3")
private val epubStructuralBlockNames = epubBlockTagNames + setOf("div", "section", "article", "header", "footer", "ul", "ol", "table")

private fun findEpubTagClose(html: String, start: Int): Int {
    var quote = '\u0000'
    for (i in start until html.length) {
        val ch = html[i]
        if (quote != '\u0000') {
            if (ch == quote) quote = '\u0000'
        } else if (ch == '"' || ch == '\'') {
            quote = ch
        } else if (ch == '>') {
            return i
        }
    }
    return -1
}

private fun isEpubTagNameChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == ':' || ch == '-'

private fun isEpubTagBoundary(ch: Char): Boolean = ch == '>' || ch.isWhitespace() || ch == '/'

private fun readEpubTagName(raw: String, start: Int): String {
    var end = start
    while (end < raw.length && isEpubTagNameChar(raw[end])) end++
    return raw.substring(start, end).lowercase(Locale.ROOT)
}

private fun findEpubCloseTagStart(html: String, start: Int, tagName: String): Int {
    var pos = start
    while (pos < html.length) {
        val closeIdx = html.indexOf("</", pos)
        if (closeIdx < 0) return -1
        val afterName = closeIdx + 2 + tagName.length
        val matches = html.regionMatches(closeIdx + 2, tagName, 0, tagName.length, ignoreCase = true)
        val boundary = if (afterName < html.length) html[afterName] else '>'
        if (matches && isEpubTagBoundary(boundary)) return closeIdx
        pos = closeIdx + 2
    }
    return -1
}

private fun extractTagInnerHtml(html: String, tagName: String): String? {
    var pos = 0
    var found: String? = null
    while (pos < html.length && found == null) {
        val lt = html.indexOf('<', pos)
        val gt = if (lt >= 0) findEpubTagClose(html, lt + 1) else -1
        if (lt < 0 || gt < 0) {
            pos = html.length
        } else {
            val raw = html.substring(lt + 1, gt).trim()
            if (readEpubTagName(raw, 0) == tagName) {
                val closeStart = findEpubCloseTagStart(html, gt + 1, tagName)
                found = if (closeStart >= 0) html.substring(gt + 1, closeStart) else html.substring(gt + 1)
            }
            pos = gt + 1
        }
    }
    return found
}

internal fun extractFirstHeading(html: String): String {
    var pos = 0
    var found = ""
    while (pos < html.length && found.isEmpty()) {
        val lt = html.indexOf('<', pos)
        val gt = if (lt >= 0) findEpubTagClose(html, lt + 1) else -1
        if (lt < 0 || gt < 0) {
            pos = html.length
        } else {
            val tagName = readEpubTagName(html.substring(lt + 1, gt).trim(), 0)
            if (tagName in epubHeadingTagNames) {
                val closeStart = findEpubCloseTagStart(html, gt + 1, tagName)
                val inner = if (closeStart >= 0) html.substring(gt + 1, closeStart) else ""
                found = readableHtmlText(inner).trim()
                val closeEnd = if (closeStart >= 0) findEpubTagClose(html, closeStart + 2) else -1
                pos = if (closeEnd >= 0) closeEnd + 1 else gt + 1
            } else {
                pos = gt + 1
            }
        }
    }
    return found
}

internal fun extractChapterParagraphs(
    html: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
): List<BookParagraph> {
    val body = extractTagInnerHtml(html, "body") ?: html
    val result = mutableListOf<BookParagraph>()
    scanChapterHtmlInline(body, chapterPath, index, imagesByPath, tracker, result)
    if (result.isEmpty()) {
        val fallback = readableHtmlText(stripNoiseHtmlBlocks(body)).trim()
        if (fallback.isNotEmpty()) {
            fallback.split(Regex("""\n\s*\n"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { result += BookParagraph(text = it, kind = BookParagraphKind.NORMAL) }
        }
    }
    return result
}

private fun scanChapterHtmlInline(
    body: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
) {
    var pos = 0
    while (pos < body.length) {
        val lt = body.indexOf('<', pos)
        if (lt < 0) {
            pos = body.length
        } else if (body.startsWith("<!--", lt)) {
            val end = body.indexOf("-->", lt + EPUB_COMMENT_OPEN_LEN)
            pos = if (end >= 0) end + EPUB_COMMENT_CLOSE_LEN else body.length
        } else {
            val gt = findEpubTagClose(body, lt + 1)
            pos = if (gt < 0) {
                body.length
            } else {
                val raw = body.substring(lt + 1, gt).trim()
                val isClose = raw.startsWith('/')
                val tagName = readEpubTagName(raw, if (isClose) 1 else 0)
                stepChapterTag(body, gt, raw, tagName, isClose, chapterPath, index, imagesByPath, tracker, out)
            }
        }
    }
}

private fun stepChapterTag(
    body: String,
    gt: Int,
    raw: String,
    tagName: String,
    isClose: Boolean,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
): Int {
    if (isClose) return gt + 1
    return when {
        tagName == "script" || tagName == "style" || tagName == "head" || tagName == "noscript" -> {
            val closeStart = findEpubCloseTagStart(body, gt + 1, tagName)
            val closeEnd = if (closeStart >= 0) findEpubTagClose(body, closeStart + 2) else -1
            if (closeEnd >= 0) closeEnd + 1 else body.length
        }
        tagName == "svg" -> {
            val closeStart = findEpubCloseTagStart(body, gt + 1, "svg")
            val inner = if (closeStart >= 0) body.substring(gt + 1, closeStart) else ""
            collectInlineImagesFromChunk(inner, chapterPath, index, imagesByPath, tracker, out)
            val closeEnd = if (closeStart >= 0) findEpubTagClose(body, closeStart + 2) else -1
            if (closeEnd >= 0) closeEnd + 1 else gt + 1
        }
        tagName == "img" || tagName == "image" -> {
            maybeAppendImageParagraph(raw, chapterPath, index, imagesByPath, tracker, out)
            gt + 1
        }
        tagName in epubBlockTagNames -> appendBlockElement(body, gt, tagName, chapterPath, index, imagesByPath, tracker, out)
        tagName == "div" -> appendDivTextIfLeaf(body, gt, chapterPath, index, imagesByPath, tracker, out)
        else -> gt + 1
    }
}

private fun appendBlockElement(
    body: String,
    gt: Int,
    tagName: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
): Int {
    val closeStart = findEpubCloseTagStart(body, gt + 1, tagName)
    if (closeStart < 0) return gt + 1
    val inner = body.substring(gt + 1, closeStart)
    collectInlineImagesFromChunk(inner, chapterPath, index, imagesByPath, tracker, out)
    val text = readableHtmlText(inner).trim()
    if (text.isNotEmpty()) {
        val kind = when {
            tagName.startsWith("h") -> BookParagraphKind.SUBTITLE
            tagName == "blockquote" -> BookParagraphKind.CITE
            else -> BookParagraphKind.NORMAL
        }
        out += BookParagraph(text = text, kind = kind)
    }
    val closeEnd = findEpubTagClose(body, closeStart + 2)
    return if (closeEnd >= 0) closeEnd + 1 else closeStart + 2
}

private fun appendDivTextIfLeaf(
    body: String,
    gt: Int,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
): Int {
    val closeStart = findEpubCloseTagStart(body, gt + 1, "div")
    if (closeStart < 0) return gt + 1
    val inner = body.substring(gt + 1, closeStart)
    if (containsNestedBlockTag(inner)) return gt + 1
    collectInlineImagesFromChunk(inner, chapterPath, index, imagesByPath, tracker, out)
    val text = readableHtmlText(inner).trim()
    if (text.isNotEmpty()) out += BookParagraph(text = text, kind = BookParagraphKind.NORMAL)
    val closeEnd = findEpubTagClose(body, closeStart + 2)
    return if (closeEnd >= 0) closeEnd + 1 else closeStart + 2
}

private fun containsNestedBlockTag(html: String): Boolean {
    var pos = 0
    var found = false
    while (pos < html.length && !found) {
        val lt = html.indexOf('<', pos)
        val gt = if (lt >= 0) findEpubTagClose(html, lt + 1) else -1
        if (lt < 0 || gt < 0) {
            pos = html.length
        } else {
            val raw = html.substring(lt + 1, gt).trim()
            if (!raw.startsWith('/') && readEpubTagName(raw, 0) in epubStructuralBlockNames) found = true
            pos = gt + 1
        }
    }
    return found
}

private fun collectInlineImagesFromChunk(
    chunk: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
) {
    var pos = 0
    while (pos < chunk.length) {
        val lt = chunk.indexOf('<', pos)
        val gt = if (lt >= 0) findEpubTagClose(chunk, lt + 1) else -1
        if (lt < 0 || gt < 0) {
            pos = chunk.length
        } else {
            val raw = chunk.substring(lt + 1, gt).trim()
            val tagName = readEpubTagName(raw, 0)
            if (tagName == "img" || tagName == "image") {
                maybeAppendImageParagraph(raw, chapterPath, index, imagesByPath, tracker, out)
            }
            pos = gt + 1
        }
    }
}

private fun maybeAppendImageParagraph(
    attrs: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
) {
    val rawSrc = epubSrcAttrRegex.find(attrs)?.groupValues?.get(1)?.substringBefore('#')?.trim() ?: return
    val resolvedPath = packagePath(chapterPath, rawSrc) ?: return
    val alt = epubAltAttrRegex.find(attrs)?.groupValues?.get(1)?.let(::readableHtmlText)?.trim().orEmpty()
    val img = loadImageIntoMap(index, resolvedPath, altCaption = alt, imagesByPath, tracker) ?: return
    out += BookParagraph(
        text = alt,
        kind = BookParagraphKind.IMAGE,
        imageId = img.id,
    )
}

internal fun loadImageIntoMap(
    index: EpubZipIndex,
    normalizedPath: String,
    altCaption: String,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
): DocumentImage? {
    val cached = imagesByPath[normalizedPath]
    val ext = normalizedPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val remaining = MAX_EPUB_TOTAL_IMAGE_BYTES - tracker.totalBytes
    val withinBudget = cached == null && ext in epubSupportedImageExts &&
        tracker.count < MAX_EPUB_IMAGES && remaining > 0
    val bytes = if (withinBudget) {
        index.readBytes(normalizedPath, minOf(MAX_EPUB_IMAGE_BYTES, remaining))?.takeIf { it.isNotEmpty() }
    } else null
    if (bytes != null) {
        tracker.count += 1
        tracker.totalBytes += bytes.size
        val docImage = DocumentImage(
            id = normalizedPath,
            bytes = bytes,
            caption = altCaption.ifBlank { normalizedPath.substringAfterLast('/') },
        )
        imagesByPath[normalizedPath] = docImage
        return docImage
    }
    return cached
}
