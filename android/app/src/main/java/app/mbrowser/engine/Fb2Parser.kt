package app.mbrowser.engine

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

/**
 * Tolerant, pure-Kotlin FictionBook 2 (.fb2) parser.
 * Handles broken XML entities (e.g., bare `&` in mailto/URLs/text), undeclared namespace
 * prefixes (`l:href`, `xlink:href`), Windows-1251/UTF-8/UTF-16 encodings, nested chapter
 * hierarchy, `<body name="notes">` footnotes, `<title-info>` metadata, and `<binary>` images.
 */
object Fb2Parser {
    private const val MAX_IMAGES = 32
    private const val MAX_IMAGE_TOTAL_BYTES = 24 * 1024 * 1024
    private const val MAX_SINGLE_BINARY_CHARS = 6_000_000
    private const val MAX_TEXT_CHARS = 4 * 1024 * 1024

    private val voidTags = setOf("empty-line", "image", "br", "hr")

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

    private val xmlEncodingRegex = Regex("""(?is)<\?xml\b[^>]*\bencoding\s*=\s*["']([^"']+)["']""")

    fun parse(rawBytes: ByteArray, extraImages: List<DocumentImage> = emptyList()): LocalDocument {
        val rawXml = decodeFb2Bytes(rawBytes)
        val (xmlWithoutBinaries, binaryImages) = extractAndStripBinaries(rawXml)
        val allImages = (binaryImages + extraImages).distinctBy { it.id }.take(MAX_IMAGES)
        val cleanedXml = stripIllegalControlChars(xmlWithoutBinaries)

        val state = ParseState()
        tokenizeAndBuild(cleanedXml, state)

        val sections = buildFinalSections(state, cleanedXml)
        val totalChars = sections.sumOf { it.charCount }
        val meta = BookMetadata(
            title = state.bookTitle.trim(),
            authors = state.authors.filter { it.isNotBlank() }.distinct(),
            annotation = state.annotation.toString().trim(),
            coverImageId = state.coverImageId?.takeIf { it.isNotBlank() },
            language = state.language.trim(),
            sequenceName = state.sequenceName.trim(),
            sequenceNumber = state.sequenceNumber.trim(),
            footnotes = state.footnotes,
            totalChars = totalChars,
        )

        return LocalDocument(
            sections = sections,
            format = DocumentFormat.BOOK,
            images = allImages,
            bookMeta = meta,
        )
    }

    internal fun decodeFb2Bytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE).removePrefix("\uFEFF")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE).removePrefix("\uFEFF")
        }

        val headerProbe = String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1)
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

    internal fun decodeXmlAndHtmlEntities(input: String): String {
        if ('&' !in input) return input
        val sb = StringBuilder(input.length)
        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            if (ch != '&') {
                sb.append(ch)
                i++
                continue
            }
            val semi = input.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 16) {
                sb.append('&')
                i++
                continue
            }
            val ref = input.substring(i + 1, semi)
            if (ref.isEmpty() || ref.any { it.isWhitespace() || it == '<' || it == '&' }) {
                sb.append('&')
                i++
                continue
            }
            val decoded = resolveEntity(ref)
            if (decoded != null) {
                sb.append(decoded)
                i = semi + 1
            } else {
                sb.append('&')
                i++
            }
        }
        return sb.toString()
    }

    private fun resolveEntity(ref: String): String? {
        if (ref.startsWith("#")) {
            val code = if (ref.length > 1 && (ref[1] == 'x' || ref[1] == 'X')) {
                ref.substring(2).toIntOrNull(16)
            } else {
                ref.substring(1).toIntOrNull(10)
            } ?: return null
            if (code !in 1..0x10FFFF || code in 0xD800..0xDFFF) return null
            return String(Character.toChars(code))
        }
        return namedEntities[ref] ?: namedEntities[ref.lowercase(Locale.ROOT)]
    }

    private fun extractAndStripBinaries(xml: String): Pair<String, List<DocumentImage>> {
        val images = mutableListOf<DocumentImage>()
        var totalImageBytes = 0
        val out = StringBuilder(minOf(xml.length, 512 * 1024))
        var cursor = 0
        val len = xml.length

        while (cursor < len) {
            val start = indexOfIgnoreCase(xml, "<binary", cursor)
            if (start < 0) {
                out.append(xml, cursor, len)
                break
            }
            // Ensure `<binary` is an actual tag start (`<binary>` or `<binary ...`)
            val afterTagName = start + 7
            if (afterTagName < len && xml[afterTagName] != '>' && !xml[afterTagName].isWhitespace()) {
                out.append(xml, cursor, afterTagName)
                cursor = afterTagName
                continue
            }
            out.append(xml, cursor, start)
            val openEnd = xml.indexOf('>', afterTagName)
            if (openEnd < 0) {
                out.append(xml, start, len)
                break
            }
            val openTag = xml.substring(start, openEnd + 1)
            val closeStart = indexOfIgnoreCase(xml, "</binary", openEnd + 1)
            if (closeStart < 0) {
                // Unterminated <binary>, drop the rest
                break
            }
            val closeEnd = xml.indexOf('>', closeStart + 8)
            val nextPos = if (closeEnd >= 0) closeEnd + 1 else len

            if (images.size < MAX_IMAGES && totalImageBytes < MAX_IMAGE_TOTAL_BYTES) {
                val attrs = parseAttributes(openTag.substring(7, openTag.length - 1))
                val id = attrs["id"].orEmpty().trim()
                val rawB64Len = closeStart - (openEnd + 1)
                if (id.isNotBlank() && rawB64Len in 16..MAX_SINGLE_BINARY_CHARS) {
                    val payload = buildString(rawB64Len) {
                        for (idx in (openEnd + 1) until closeStart) {
                            val c = xml[idx]
                            if (!c.isWhitespace()) append(c)
                        }
                    }
                    val bytes = runCatching { Base64.getDecoder().decode(payload) }.getOrNull()
                    if (bytes != null && bytes.size >= 32 && totalImageBytes + bytes.size <= MAX_IMAGE_TOTAL_BYTES) {
                        totalImageBytes += bytes.size
                        images += DocumentImage(id = id, bytes = bytes, caption = id)
                    }
                }
            }
            cursor = nextPos
        }

        return out.toString() to images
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

    private fun stripIllegalControlChars(text: String): String {
        var needsStrip = false
        for (ch in text) {
            val code = ch.code
            if (code < 0x20 && code != 0x09 && code != 0x0A && code != 0x0D) {
                needsStrip = true
                break
            }
        }
        if (!needsStrip) return text
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val code = ch.code
            if (code >= 0x20 || code == 0x09 || code == 0x0A || code == 0x0D) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private class SectionFrame(
        val level: Int,
        val id: String = "",
        val title: StringBuilder = StringBuilder(),
        val paragraphs: MutableList<BookParagraph> = mutableListOf(),
        var hasChildSections: Boolean = false,
    )

    private class ParseState {
        var inDescription = false
        var inTitleInfo = false
        var inAuthor = false
        var inCoverpage = false
        var inAnnotation = false

        var bookTitle = ""
        val authors = mutableListOf<String>()
        var authorFirst = ""
        var authorMiddle = ""
        var authorLast = ""
        var authorNick = ""
        val annotation = StringBuilder()
        var coverImageId: String? = null
        var language = ""
        var sequenceName = ""
        var sequenceNumber = ""

        var currentSimpleTag: String? = null
        val simpleBuffer = StringBuilder()

        var bodyMode = BodyMode.NONE
        val stack = mutableListOf<SectionFrame>()
        val emittedSections = mutableListOf<DocumentSection>()

        var titleDepth = 0
        var epigraphDepth = 0
        var poemDepth = 0
        var citeDepth = 0

        var inParagraph = false
        var currentParaKind = BookParagraphKind.NORMAL
        val currentParaText = StringBuilder()
        val currentParaFootnotes = mutableListOf<String>()

        // Notes body
        var currentNoteId = ""
        val currentNoteBody = StringBuilder()
        val footnotes = linkedMapOf<String, String>()

        var totalTextCollected = 0
    }

    private enum class BodyMode { NONE, MAIN, NOTES }

    private fun tokenizeAndBuild(xml: String, state: ParseState) {
        val len = xml.length
        var i = 0
        while (i < len && state.totalTextCollected < MAX_TEXT_CHARS) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) {
                emitText(xml.substring(i), state)
                break
            }
            if (lt > i) {
                emitText(xml.substring(i, lt), state)
            }
            if (lt + 1 >= len) {
                emitText("<", state)
                break
            }
            val next = xml[lt + 1]
            when {
                next == '?' -> {
                    val end = xml.indexOf("?>", lt + 2)
                    i = if (end >= 0) end + 2 else len
                }
                xml.startsWith("<!--", lt) -> {
                    val end = xml.indexOf("-->", lt + 4)
                    i = if (end >= 0) end + 3 else len
                }
                xml.startsWith("<![CDATA[", lt) -> {
                    val end = xml.indexOf("]]>", lt + 9)
                    if (end >= 0) {
                        emitText(xml.substring(lt + 9, end), state, decodeEntities = false)
                        i = end + 3
                    } else {
                        emitText(xml.substring(lt + 9), state, decodeEntities = false)
                        i = len
                    }
                }
                next == '!' -> {
                    val end = xml.indexOf('>', lt + 2)
                    i = if (end >= 0) end + 1 else len
                }
                next == '/' -> {
                    val end = findTagEnd(xml, lt + 2)
                    if (end < 0) {
                        emitText(xml.substring(lt), state)
                        break
                    }
                    val rawName = xml.substring(lt + 2, end).trim()
                    val name = localTagName(rawName)
                    if (name.isNotEmpty()) {
                        onEndTag(name, state)
                    }
                    i = end + 1
                }
                next.isLetter() -> {
                    val end = findTagEnd(xml, lt + 1)
                    if (end < 0) {
                        emitText(xml.substring(lt), state)
                        break
                    }
                    val rawInside = xml.substring(lt + 1, end)
                    val selfClosingExplicit = rawInside.trimEnd().endsWith('/')
                    val tagContent = if (selfClosingExplicit) rawInside.trimEnd().dropLast(1) else rawInside
                    val splitIdx = tagContent.indexOfFirst { it.isWhitespace() }
                    val rawTagName = if (splitIdx < 0) tagContent else tagContent.substring(0, splitIdx)
                    val tagName = localTagName(rawTagName)
                    val attrStr = if (splitIdx < 0) "" else tagContent.substring(splitIdx + 1)
                    val attrs = if (attrStr.isBlank()) emptyMap() else parseAttributes(attrStr)
                    val isSelfClosing = selfClosingExplicit || tagName in voidTags
                    if (tagName.isNotEmpty()) {
                        onStartTag(tagName, attrs, state)
                        if (isSelfClosing) {
                            onEndTag(tagName, state)
                        }
                    }
                    i = end + 1
                }
                else -> {
                    // Stray `<` inside prose (e.g., `x < y`)
                    emitText("<", state)
                    i = lt + 1
                }
            }
        }

        // Flush any unclosed tags gracefully
        if (state.inParagraph) {
            flushParagraph(state)
        }
        if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
            flushNote(state)
        }
        while (state.stack.isNotEmpty()) {
            flushSectionFrame(state.stack.removeAt(state.stack.lastIndex), state)
        }
    }

    private fun findTagEnd(xml: String, from: Int): Int {
        var i = from
        var quote: Char? = null
        while (i < xml.length) {
            val ch = xml[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else {
                if (ch == '"' || ch == '\'') quote = ch
                else if (ch == '>') return i
            }
            i++
        }
        return -1
    }

    private fun localTagName(raw: String): String {
        val trimmed = raw.trim().takeWhile { !it.isWhitespace() && it != '>' && it != '/' }
        val colon = trimmed.indexOf(':')
        return (if (colon >= 0) trimmed.substring(colon + 1) else trimmed).lowercase(Locale.ROOT)
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && raw[i].isWhitespace()) i++
            if (i >= n) break
            val nameStart = i
            while (i < n && !raw[i].isWhitespace() && raw[i] != '=' && raw[i] != '/') i++
            if (i == nameStart) {
                i++
                continue
            }
            val rawName = raw.substring(nameStart, i)
            val attrName = localTagName(rawName)
            while (i < n && raw[i].isWhitespace()) i++
            if (i < n && raw[i] == '=') {
                i++
                while (i < n && raw[i].isWhitespace()) i++
                val value = if (i < n && (raw[i] == '"' || raw[i] == '\'')) {
                    val q = raw[i++]
                    val vStart = i
                    while (i < n && raw[i] != q) i++
                    val rawVal = raw.substring(vStart, i)
                    if (i < n && raw[i] == q) i++
                    decodeXmlAndHtmlEntities(rawVal)
                } else {
                    val vStart = i
                    while (i < n && !raw[i].isWhitespace() && raw[i] != '>') i++
                    decodeXmlAndHtmlEntities(raw.substring(vStart, i))
                }
                if (attrName.isNotEmpty()) {
                    map[attrName] = value
                }
            }
        }
        return map
    }

    private fun onStartTag(name: String, attrs: Map<String, String>, state: ParseState) {
        when (name) {
            "description" -> state.inDescription = true
            "title-info" -> if (state.inDescription) state.inTitleInfo = true
            "author" -> if (state.inTitleInfo) {
                state.inAuthor = true
                state.authorFirst = ""
                state.authorMiddle = ""
                state.authorLast = ""
                state.authorNick = ""
            }
            "coverpage" -> if (state.inTitleInfo) state.inCoverpage = true
            "annotation" -> if (state.inTitleInfo) state.inAnnotation = true
            "sequence" -> if (state.inTitleInfo) {
                if (state.sequenceName.isBlank()) state.sequenceName = attrs["name"].orEmpty().trim()
                if (state.sequenceNumber.isBlank()) state.sequenceNumber = attrs["number"].orEmpty().trim()
            }
            "book-title", "lang", "first-name", "middle-name", "last-name", "nickname" -> {
                if (state.inTitleInfo) {
                    state.currentSimpleTag = name
                    state.simpleBuffer.clear()
                }
            }
            "body" -> {
                val bodyName = attrs["name"].orEmpty().trim().lowercase(Locale.ROOT)
                state.bodyMode = if (bodyName in setOf("notes", "comments", "footnotes")) {
                    BodyMode.NOTES
                } else {
                    BodyMode.MAIN
                }
                state.stack.clear()
                state.titleDepth = 0
                state.epigraphDepth = 0
                state.poemDepth = 0
                state.citeDepth = 0
                state.inParagraph = false
                if (state.bodyMode == BodyMode.MAIN) {
                    state.stack.add(SectionFrame(level = 0))
                }
            }
            "section" -> when (state.bodyMode) {
                BodyMode.NOTES -> {
                    if (state.currentNoteId.isNotBlank()) flushNote(state)
                    state.currentNoteId = attrs["id"].orEmpty().trim()
                    state.currentNoteBody.clear()
                }
                BodyMode.MAIN -> {
                    if (state.inParagraph) flushParagraph(state)
                    val parent = state.stack.lastOrNull()
                    if (parent != null) {
                        parent.hasChildSections = true
                        flushSectionFrame(parent, state, keepPartHeader = true)
                    }
                    val level = (state.stack.size - 1).coerceAtLeast(0)
                    state.stack.add(SectionFrame(level = level, id = attrs["id"].orEmpty().trim()))
                }
                BodyMode.NONE -> Unit
            }
            "title" -> if (state.bodyMode != BodyMode.NONE) {
                if (state.bodyMode == BodyMode.MAIN && state.inParagraph) flushParagraph(state)
                state.titleDepth++
            }
            "epigraph" -> if (state.bodyMode == BodyMode.MAIN) state.epigraphDepth++
            "poem" -> if (state.bodyMode == BodyMode.MAIN) state.poemDepth++
            "cite" -> if (state.bodyMode == BodyMode.MAIN) state.citeDepth++
            "subtitle" -> if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                startParagraph(state, BookParagraphKind.SUBTITLE)
            }
            "text-author" -> if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                val kind = if (state.epigraphDepth > 0) BookParagraphKind.EPIGRAPH
                else if (state.poemDepth > 0) BookParagraphKind.POEM
                else BookParagraphKind.CITE
                startParagraph(state, kind)
            }
            "p", "v" -> {
                if (state.inAnnotation) {
                    if (state.annotation.isNotEmpty() && !state.annotation.endsWith("\n")) {
                        state.annotation.append('\n')
                    }
                } else if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                    val kind = when {
                        state.epigraphDepth > 0 -> BookParagraphKind.EPIGRAPH
                        state.poemDepth > 0 || name == "v" -> BookParagraphKind.POEM
                        state.citeDepth > 0 -> BookParagraphKind.CITE
                        else -> BookParagraphKind.NORMAL
                    }
                    startParagraph(state, kind)
                }
            }
            "empty-line" -> if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                if (state.inParagraph) flushParagraph(state)
                val frame = state.stack.lastOrNull()
                if (frame != null && frame.paragraphs.lastOrNull()?.kind != BookParagraphKind.EMPTY_LINE) {
                    frame.paragraphs.add(BookParagraph("", BookParagraphKind.EMPTY_LINE))
                }
            }
            "br" -> {
                if (state.bodyMode == BodyMode.MAIN && state.inParagraph) {
                    state.currentParaText.append('\n')
                } else if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
                    state.currentNoteBody.append('\n')
                }
            }
            "image" -> {
                val rawHref = attrs["href"] ?: attrs["src"] ?: ""
                val imgId = rawHref.trim().removePrefix("#")
                if (imgId.isNotBlank()) {
                    if (state.inCoverpage && state.coverImageId == null) {
                        state.coverImageId = imgId
                    } else if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                        if (state.inParagraph) flushParagraph(state)
                        state.stack.lastOrNull()?.paragraphs?.add(
                            BookParagraph(text = "", kind = BookParagraphKind.IMAGE, imageId = imgId)
                        )
                    }
                }
            }
            "a" -> {
                if (state.bodyMode == BodyMode.MAIN && state.inParagraph) {
                    val href = attrs["href"].orEmpty().trim()
                    val type = attrs["type"].orEmpty().trim().lowercase(Locale.ROOT)
                    if (href.startsWith("#") && (type == "note" || type.isEmpty() || href.length > 1)) {
                        val refId = href.removePrefix("#")
                        if (refId.isNotBlank() && refId !in state.currentParaFootnotes) {
                            state.currentParaFootnotes.add(refId)
                        }
                    }
                }
            }
        }
    }

    private fun onEndTag(name: String, state: ParseState) {
        when (name) {
            "description" -> {
                state.inDescription = false
                state.inTitleInfo = false
                state.inAuthor = false
                state.inCoverpage = false
                state.inAnnotation = false
            }
            "title-info" -> state.inTitleInfo = false
            "coverpage" -> state.inCoverpage = false
            "annotation" -> state.inAnnotation = false
            "author" -> if (state.inAuthor) {
                val full = listOf(state.authorFirst, state.authorMiddle, state.authorLast)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                    .ifBlank { state.authorNick.trim() }
                if (full.isNotBlank()) state.authors.add(full)
                state.inAuthor = false
            }
            "book-title", "lang", "first-name", "middle-name", "last-name", "nickname" -> {
                if (state.currentSimpleTag == name) {
                    val text = state.simpleBuffer.toString().trim()
                    when (name) {
                        "book-title" -> if (state.bookTitle.isBlank()) state.bookTitle = text
                        "lang" -> if (state.language.isBlank()) state.language = text
                        "first-name" -> state.authorFirst = text
                        "middle-name" -> state.authorMiddle = text
                        "last-name" -> state.authorLast = text
                        "nickname" -> state.authorNick = text
                    }
                    state.currentSimpleTag = null
                    state.simpleBuffer.clear()
                }
            }
            "body" -> {
                if (state.inParagraph) flushParagraph(state)
                if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
                    flushNote(state)
                }
                while (state.stack.isNotEmpty()) {
                    flushSectionFrame(state.stack.removeAt(state.stack.lastIndex), state)
                }
                state.bodyMode = BodyMode.NONE
            }
            "section" -> when (state.bodyMode) {
                BodyMode.NOTES -> {
                    if (state.currentNoteId.isNotBlank()) flushNote(state)
                }
                BodyMode.MAIN -> {
                    if (state.inParagraph) flushParagraph(state)
                    if (state.stack.size > 1) {
                        val closed = state.stack.removeAt(state.stack.lastIndex)
                        flushSectionFrame(closed, state, keepPartHeader = false)
                    }
                }
                BodyMode.NONE -> Unit
            }
            "title" -> if (state.bodyMode != BodyMode.NONE && state.titleDepth > 0) {
                state.titleDepth--
            }
            "epigraph" -> if (state.epigraphDepth > 0) state.epigraphDepth--
            "poem" -> if (state.poemDepth > 0) state.poemDepth--
            "cite" -> if (state.citeDepth > 0) state.citeDepth--
            "p", "v", "subtitle", "text-author" -> {
                if (state.bodyMode == BodyMode.MAIN && state.titleDepth > 0) {
                    val titleBuf = state.stack.lastOrNull()?.title
                    if (titleBuf != null && titleBuf.isNotEmpty() && titleBuf.last() != ' ') {
                        titleBuf.append(' ')
                    }
                } else if (state.bodyMode == BodyMode.MAIN && state.inParagraph) {
                    flushParagraph(state)
                } else if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
                    if (state.currentNoteBody.isNotEmpty() && !state.currentNoteBody.endsWith("\n")) {
                        state.currentNoteBody.append('\n')
                    }
                }
            }
        }
    }

    private fun startParagraph(state: ParseState, kind: BookParagraphKind) {
        if (state.inParagraph) flushParagraph(state)
        state.inParagraph = true
        state.currentParaKind = kind
        state.currentParaText.clear()
        state.currentParaFootnotes.clear()
    }

    private fun flushParagraph(state: ParseState) {
        state.inParagraph = false
        val text = state.currentParaText.toString().replace(Regex("[ \\t\\r]+"), " ").trim()
        val fns = state.currentParaFootnotes.toList()
        state.currentParaText.clear()
        state.currentParaFootnotes.clear()
        if (text.isEmpty() && fns.isEmpty()) return
        state.stack.lastOrNull()?.paragraphs?.add(
            BookParagraph(
                text = text,
                kind = state.currentParaKind,
                footnoteIds = fns,
            )
        )
    }

    private fun flushNote(state: ParseState) {
        val id = state.currentNoteId.trim()
        val body = state.currentNoteBody.toString().trim()
        if (id.isNotEmpty() && body.isNotEmpty()) {
            state.footnotes[id] = body
        }
        state.currentNoteId = ""
        state.currentNoteBody.clear()
    }

    private fun flushSectionFrame(
        frame: SectionFrame,
        state: ParseState,
        keepPartHeader: Boolean = false,
    ) {
        // Trim leading/trailing EMPTY_LINE paragraphs
        while (frame.paragraphs.firstOrNull()?.kind == BookParagraphKind.EMPTY_LINE) {
            frame.paragraphs.removeAt(0)
        }
        while (frame.paragraphs.lastOrNull()?.kind == BookParagraphKind.EMPTY_LINE) {
            frame.paragraphs.removeAt(frame.paragraphs.lastIndex)
        }

        val hasBodyContent = frame.paragraphs.any {
            it.text.isNotBlank() || it.kind == BookParagraphKind.IMAGE
        }
        val titleStr = frame.title.toString().replace(Regex("\\s+"), " ").trim().take(120)

        if (hasBodyContent) {
            val heading = titleStr.ifBlank { "Глава ${state.emittedSections.size + 1}" }
            val text = frame.paragraphs
                .mapNotNull { p -> p.text.takeIf { it.isNotBlank() } }
                .joinToString("\n\n")
            val paras = frame.paragraphs.toList()
            state.emittedSections.add(
                DocumentSection(
                    title = heading,
                    text = text,
                    level = frame.level,
                    id = frame.id,
                    paragraphs = paras,
                )
            )
            frame.paragraphs.clear()
            if (keepPartHeader) {
                // Prevent emitting duplicate heading when parent closes after children
                frame.title.clear()
            }
        } else if (keepPartHeader && titleStr.isNotBlank()) {
            // Emit a clean part/chapter divider section so hierarchical TOC indexes parent parts
            state.emittedSections.add(
                DocumentSection(
                    title = titleStr,
                    text = "",
                    level = frame.level,
                    id = frame.id,
                    paragraphs = emptyList(),
                )
            )
            frame.title.clear()
        }
    }

    private fun emitText(rawText: String, state: ParseState, decodeEntities: Boolean = true) {
        val text = if (decodeEntities) decodeXmlAndHtmlEntities(rawText) else rawText
        if (text.isEmpty()) return

        if (state.currentSimpleTag != null && state.inTitleInfo) {
            if (state.simpleBuffer.length < 512) {
                state.simpleBuffer.append(text)
            }
            return
        }
        if (state.inAnnotation) {
            if (state.annotation.length < 8_000) {
                state.annotation.append(text)
            }
            return
        }
        if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
            if (state.titleDepth == 0 && state.currentNoteBody.length < 16_000) {
                state.currentNoteBody.append(text)
            }
            return
        }
        if (state.bodyMode == BodyMode.MAIN) {
            val frame = state.stack.lastOrNull() ?: return
            if (state.titleDepth > 0) {
                if (frame.title.length < 240) {
                    frame.title.append(text)
                }
            } else if (state.inParagraph) {
                if (state.currentParaText.length < 250_000) {
                    state.currentParaText.append(text)
                    state.totalTextCollected += text.length
                }
            } else if (text.any { !it.isWhitespace() }) {
                // Loose text directly inside <section> or <body> without <p>
                startParagraph(state, BookParagraphKind.NORMAL)
                state.currentParaText.append(text)
                state.totalTextCollected += text.length
            }
        }
    }

    private fun buildFinalSections(state: ParseState, cleanedXml: String): List<DocumentSection> {
        val rawSections = if (state.emittedSections.isNotEmpty()) {
            state.emittedSections
        } else {
            // Fallback for severely mangled files: strip tags and chunk readable prose
            val stripped = decodeXmlAndHtmlEntities(
                cleanedXml
                    .replace(Regex("(?is)<description\\b[^>]*>.*?</description>"), " ")
                    .replace(Regex("(?is)</?(p|v|title|section|br|empty-line)\\b[^>]*>"), "\n")
                    .replace(Regex("<[^>]+>"), " ")
            )
            val paragraphs = stripped
                .split(Regex("\\n+"))
                .map { it.replace(Regex("[ \\t\\r]+"), " ").trim() }
                .filter { it.isNotEmpty() }
                .map { BookParagraph(it) }
            if (paragraphs.isEmpty()) {
                emptyList()
            } else {
                paragraphs.chunked(60).mapIndexed { idx, chunk ->
                    DocumentSection(
                        title = state.bookTitle.ifBlank { "Раздел ${idx + 1}" },
                        text = chunk.joinToString("\n\n") { it.text },
                        level = 0,
                        paragraphs = chunk,
                    )
                }
            }
        }

        var offset = 0
        return rawSections.map { sec ->
            val len = maxOf(sec.text.length, sec.title.length)
            val finalized = sec.copy(charOffsetStart = offset, charCount = len)
            offset += len
            finalized
        }
    }
}
