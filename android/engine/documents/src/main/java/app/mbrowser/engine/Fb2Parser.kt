package app.mbrowser.engine

import app.mbrowser.engine.documents.R
import java.util.Locale

/**
 * Tolerant, pure-Kotlin FictionBook 2 (.fb2) parser.
 * Handles broken XML entities (e.g., bare `&` in mailto/URLs/text), undeclared namespace
 * prefixes (`l:href`, `xlink:href`), Windows-1251/UTF-8/UTF-16 encodings, nested chapter
 * hierarchy, `<body name="notes">` footnotes, `<title-info>` metadata, and `<binary>` images.
 */
object Fb2Parser {
    private const val MAX_IMAGES = 32
    private const val MAX_TEXT_CHARS = 4 * 1024 * 1024
    private const val COMMENT_START_LEN = 4
    private const val COMMENT_END_LEN = 3
    private const val CDATA_START_LEN = 9
    private const val CDATA_END_LEN = 3
    private const val MAX_SECTION_TITLE_CHARS = 120
    private const val MAX_SIMPLE_TAG_CHARS = 512
    private const val MAX_ANNOTATION_CHARS = 8_000
    private const val MAX_NOTE_BODY_CHARS = 16_000
    private const val MAX_FRAME_TITLE_CHARS = 240
    private const val MAX_PARAGRAPH_CHARS = 250_000

    private val voidTags = setOf("empty-line", "image", "br", "hr")
    private val noteBodyNames = setOf("notes", "comments", "footnotes")

    fun parse(rawBytes: ByteArray, extraImages: List<DocumentImage> = emptyList()): LocalDocument {
        val rawXml = decodeFb2Bytes(rawBytes)
        val (xmlWithoutBinaries, binaryImages) = Fb2TextEncoding.extractAndStripBinaries(rawXml)
        val allImages = (binaryImages + extraImages).distinctBy { it.id }.take(MAX_IMAGES)
        val cleanedXml = Fb2TextEncoding.stripIllegalControlChars(xmlWithoutBinaries)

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

    fun decodeFb2Bytes(bytes: ByteArray): String = Fb2TextEncoding.decodeFb2Bytes(bytes)

    fun decodeXmlAndHtmlEntities(input: String): String = Fb2TextEncoding.decodeXmlAndHtmlEntities(input)

    fun parseAttributes(raw: String): Map<String, String> = Fb2TextEncoding.parseAttributes(raw)

    private class SectionFrame(
        val level: Int,
        val id: String = "",
        val title: StringBuilder = StringBuilder(),
        val paragraphs: MutableList<BookParagraph> = mutableListOf(),
        var hasChildSections: Boolean = false,
    )

    private enum class BodyMode { NONE, MAIN, NOTES }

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

        var currentNoteId = ""
        val currentNoteBody = StringBuilder()
        val footnotes = linkedMapOf<String, String>()

        var totalTextCollected = 0
    }

    private fun tokenizeAndBuild(xml: String, state: ParseState) {
        val len = xml.length
        var i = 0
        while (i < len && state.totalTextCollected < MAX_TEXT_CHARS) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) {
                emitText(xml.substring(i), state)
                i = len
            } else {
                if (lt > i) emitText(xml.substring(i, lt), state)
                i = stepTagAt(xml, lt, len, state)
            }
        }
        flushOpenStructures(state)
    }

    private fun stepTagAt(xml: String, lt: Int, len: Int, state: ParseState): Int {
        if (lt + 1 >= len) {
            emitText("<", state)
            return len
        }
        val next = xml[lt + 1]
        return when {
            next == '?' -> xml.indexOf("?>", lt + 2).let { if (it >= 0) it + 2 else len }
            xml.startsWith("<!--", lt) ->
                xml.indexOf("-->", lt + COMMENT_START_LEN).let { if (it >= 0) it + COMMENT_END_LEN else len }
            xml.startsWith("<![CDATA[", lt) -> stepCdataTag(xml, lt, len, state)
            next == '!' -> xml.indexOf('>', lt + 2).let { if (it >= 0) it + 1 else len }
            next == '/' -> stepCloseTag(xml, lt, len, state)
            next.isLetter() -> stepOpenTag(xml, lt, len, state)
            else -> {
                emitText("<", state)
                lt + 1
            }
        }
    }

    private fun stepCdataTag(xml: String, lt: Int, len: Int, state: ParseState): Int {
        val end = xml.indexOf("]]>", lt + CDATA_START_LEN)
        return if (end >= 0) {
            emitText(xml.substring(lt + CDATA_START_LEN, end), state, decodeEntities = false)
            end + CDATA_END_LEN
        } else {
            emitText(xml.substring(lt + CDATA_START_LEN), state, decodeEntities = false)
            len
        }
    }

    private fun stepCloseTag(xml: String, lt: Int, len: Int, state: ParseState): Int {
        val end = Fb2TextEncoding.findTagEnd(xml, lt + 2)
        if (end < 0) {
            emitText(xml.substring(lt), state)
            return len
        }
        val name = Fb2TextEncoding.localTagName(xml.substring(lt + 2, end).trim())
        if (name.isNotEmpty()) onEndTag(name, state)
        return end + 1
    }

    private fun stepOpenTag(xml: String, lt: Int, len: Int, state: ParseState): Int {
        val end = Fb2TextEncoding.findTagEnd(xml, lt + 1)
        if (end < 0) {
            emitText(xml.substring(lt), state)
            return len
        }
        val rawInside = xml.substring(lt + 1, end)
        val selfClosingExplicit = rawInside.trimEnd().endsWith('/')
        val tagContent = if (selfClosingExplicit) rawInside.trimEnd().dropLast(1) else rawInside
        val splitIdx = tagContent.indexOfFirst { it.isWhitespace() }
        val rawTagName = if (splitIdx < 0) tagContent else tagContent.substring(0, splitIdx)
        val tagName = Fb2TextEncoding.localTagName(rawTagName)
        val attrStr = if (splitIdx < 0) "" else tagContent.substring(splitIdx + 1)
        val attrs = if (attrStr.isBlank()) emptyMap() else parseAttributes(attrStr)
        if (tagName.isNotEmpty()) {
            onStartTag(tagName, attrs, state)
            if (selfClosingExplicit || tagName in voidTags) onEndTag(tagName, state)
        }
        return end + 1
    }

    private fun onStartTag(name: String, attrs: Map<String, String>, state: ParseState) {
        when (name) {
            "description", "title-info", "author", "coverpage", "annotation", "sequence",
            "book-title", "lang", "first-name", "middle-name", "last-name", "nickname" ->
                onDescriptionStartTag(name, attrs, state)
            "body", "section" -> onStructureStartTag(name, attrs, state)
            "title" -> if (state.bodyMode != BodyMode.NONE) {
                if (state.bodyMode == BodyMode.MAIN && state.inParagraph) flushParagraph(state)
                state.titleDepth++
            }
            "epigraph" -> if (state.bodyMode == BodyMode.MAIN) state.epigraphDepth++
            "poem" -> if (state.bodyMode == BodyMode.MAIN) state.poemDepth++
            "cite" -> if (state.bodyMode == BodyMode.MAIN) state.citeDepth++
            else -> onInlineOrParagraphStartTag(name, attrs, state)
        }
    }

    private fun onDescriptionStartTag(name: String, attrs: Map<String, String>, state: ParseState) {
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
        }
    }

    private fun onStructureStartTag(name: String, attrs: Map<String, String>, state: ParseState) {
        when (name) {
            "body" -> {
                state.inDescription = false
                state.inTitleInfo = false
                state.inAuthor = false
                state.inCoverpage = false
                state.inAnnotation = false
                state.currentSimpleTag = null
                state.simpleBuffer.clear()
                val bodyName = attrs["name"].orEmpty().trim().lowercase(Locale.ROOT)
                state.bodyMode = if (bodyName in noteBodyNames) BodyMode.NOTES else BodyMode.MAIN
                state.stack.clear()
                state.titleDepth = 0
                state.epigraphDepth = 0
                state.poemDepth = 0
                state.citeDepth = 0
                state.inParagraph = false
                if (state.bodyMode == BodyMode.MAIN) state.stack.add(SectionFrame(level = 0))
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
        }
    }

    private fun onInlineOrParagraphStartTag(name: String, attrs: Map<String, String>, state: ParseState) {
        when (name) {
            "subtitle" -> if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                startParagraph(state, BookParagraphKind.SUBTITLE)
            }
            "text-author" -> if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
                val kind = when {
                    state.epigraphDepth > 0 -> BookParagraphKind.EPIGRAPH
                    state.poemDepth > 0 -> BookParagraphKind.POEM
                    else -> BookParagraphKind.CITE
                }
                startParagraph(state, kind)
            }
            "p", "v" -> {
                if (state.inAnnotation) {
                    if (state.annotation.isNotEmpty() && !state.annotation.endsWith("\n")) state.annotation.append('\n')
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
            "br" -> if (state.bodyMode == BodyMode.MAIN && state.inParagraph) {
                state.currentParaText.append('\n')
            } else if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
                state.currentNoteBody.append('\n')
            }
            "image" -> handleImageTag(attrs, state)
            "a" -> handleLinkTag(attrs, state)
        }
    }

    private fun handleImageTag(attrs: Map<String, String>, state: ParseState) {
        val imgId = (attrs["href"] ?: attrs["src"] ?: "").trim().removePrefix("#")
        if (imgId.isBlank()) return
        if (state.inCoverpage && state.coverImageId == null) {
            state.coverImageId = imgId
        } else if (state.bodyMode == BodyMode.MAIN && state.titleDepth == 0) {
            if (state.inParagraph) flushParagraph(state)
            state.stack.lastOrNull()?.paragraphs?.add(
                BookParagraph(text = "", kind = BookParagraphKind.IMAGE, imageId = imgId),
            )
        }
    }

    private fun handleLinkTag(attrs: Map<String, String>, state: ParseState) {
        if (state.bodyMode != BodyMode.MAIN || !state.inParagraph) return
        val href = attrs["href"].orEmpty().trim()
        val type = attrs["type"].orEmpty().trim().lowercase(Locale.ROOT)
        val validNoteRef = href.startsWith("#") && (type == "note" || type.isEmpty() || href.length > 1)
        if (validNoteRef) {
            val refId = href.removePrefix("#")
            if (refId.isNotBlank() && refId !in state.currentParaFootnotes) {
                state.currentParaFootnotes.add(refId)
            }
        }
    }

    private fun onEndTag(name: String, state: ParseState) {
        when (name) {
            "description", "title-info", "coverpage", "annotation", "author",
            "book-title", "lang", "first-name", "middle-name", "last-name", "nickname" ->
                onDescriptionEndTag(name, state)
            "body" -> {
                flushOpenStructures(state)
                state.bodyMode = BodyMode.NONE
            }
            "section" -> when (state.bodyMode) {
                BodyMode.NOTES -> if (state.currentNoteId.isNotBlank()) flushNote(state)
                BodyMode.MAIN -> {
                    if (state.inParagraph) flushParagraph(state)
                    if (state.stack.size > 1) {
                        val closed = state.stack.removeAt(state.stack.lastIndex)
                        flushSectionFrame(closed, state, keepPartHeader = false)
                    }
                }
                BodyMode.NONE -> Unit
            }
            "title" -> if (state.bodyMode != BodyMode.NONE && state.titleDepth > 0) state.titleDepth--
            "epigraph" -> if (state.epigraphDepth > 0) state.epigraphDepth--
            "poem" -> if (state.poemDepth > 0) state.poemDepth--
            "cite" -> if (state.citeDepth > 0) state.citeDepth--
            "p", "v", "subtitle", "text-author" -> onParagraphEndTag(state)
        }
    }

    private fun onDescriptionEndTag(name: String, state: ParseState) {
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
            else -> if (state.currentSimpleTag == name) {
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
    }

    private fun onParagraphEndTag(state: ParseState) {
        if (state.bodyMode == BodyMode.MAIN && state.titleDepth > 0) {
            val titleBuf = state.stack.lastOrNull()?.title
            if (titleBuf != null && titleBuf.isNotEmpty() && titleBuf.last() != ' ') titleBuf.append(' ')
        } else if (state.bodyMode == BodyMode.MAIN && state.inParagraph) {
            flushParagraph(state)
        } else if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) {
            if (state.currentNoteBody.isNotEmpty() && !state.currentNoteBody.endsWith("\n")) state.currentNoteBody.append('\n')
        }
    }

    private fun flushOpenStructures(state: ParseState) {
        if (state.inParagraph) flushParagraph(state)
        if (state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank()) flushNote(state)
        while (state.stack.isNotEmpty()) flushSectionFrame(state.stack.removeAt(state.stack.lastIndex), state)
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
            BookParagraph(text = text, kind = state.currentParaKind, footnoteIds = fns),
        )
    }

    private fun flushNote(state: ParseState) {
        val id = state.currentNoteId.trim()
        val body = state.currentNoteBody.toString().trim()
        if (id.isNotEmpty() && body.isNotEmpty()) state.footnotes[id] = body
        state.currentNoteId = ""
        state.currentNoteBody.clear()
    }

    private fun flushSectionFrame(frame: SectionFrame, state: ParseState, keepPartHeader: Boolean = false) {
        while (frame.paragraphs.firstOrNull()?.kind == BookParagraphKind.EMPTY_LINE) frame.paragraphs.removeAt(0)
        while (frame.paragraphs.lastOrNull()?.kind == BookParagraphKind.EMPTY_LINE) frame.paragraphs.removeAt(frame.paragraphs.lastIndex)
        val hasBodyContent = frame.paragraphs.any { it.text.isNotBlank() || it.kind == BookParagraphKind.IMAGE }
        val titleStr = frame.title.toString().replace(Regex("\\s+"), " ").trim().take(MAX_SECTION_TITLE_CHARS)

        if (hasBodyContent) {
            val heading = titleStr.ifBlank { docStr(R.string.doc_chapter_num, "Chapter %1\$d", state.emittedSections.size + 1) }
            val text = frame.paragraphs.mapNotNull { p -> p.text.takeIf { it.isNotBlank() } }.joinToString("\n\n")
            state.emittedSections.add(
                DocumentSection(heading, text, level = frame.level, id = frame.id, paragraphs = frame.paragraphs.toList()),
            )
            frame.paragraphs.clear()
            if (keepPartHeader) frame.title.clear()
        } else if (keepPartHeader && titleStr.isNotBlank()) {
            state.emittedSections.add(DocumentSection(titleStr, "", level = frame.level, id = frame.id, paragraphs = emptyList()))
            frame.title.clear()
        }
    }

    private fun emitText(rawText: String, state: ParseState, decodeEntities: Boolean = true) {
        val text = if (decodeEntities) decodeXmlAndHtmlEntities(rawText) else rawText
        if (text.isEmpty()) return
        when {
            state.currentSimpleTag != null && state.inTitleInfo ->
                if (state.simpleBuffer.length < MAX_SIMPLE_TAG_CHARS) state.simpleBuffer.append(text)
            state.inAnnotation ->
                if (state.annotation.length < MAX_ANNOTATION_CHARS) state.annotation.append(text)
            state.bodyMode == BodyMode.NOTES && state.currentNoteId.isNotBlank() ->
                if (state.titleDepth == 0 && state.currentNoteBody.length < MAX_NOTE_BODY_CHARS) state.currentNoteBody.append(text)
            state.bodyMode == BodyMode.MAIN -> emitMainBodyText(text, state)
        }
    }

    private fun emitMainBodyText(text: String, state: ParseState) {
        val frame = state.stack.lastOrNull() ?: return
        when {
            state.titleDepth > 0 ->
                if (frame.title.length < MAX_FRAME_TITLE_CHARS) frame.title.append(text)
            state.inParagraph -> if (state.currentParaText.length < MAX_PARAGRAPH_CHARS) {
                state.currentParaText.append(text)
                state.totalTextCollected += text.length
            }
            text.any { !it.isWhitespace() } -> {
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
            fallbackSectionsFromRawXml(cleanedXml, state.bookTitle)
        }
        var offset = 0
        return rawSections.map { sec ->
            val len = maxOf(sec.text.length, sec.title.length)
            val finalized = sec.copy(charOffsetStart = offset, charCount = len)
            offset += len
            finalized
        }
    }

    private fun stripDescriptionBlocks(xml: String): String {
        val out = StringBuilder(xml.length)
        var pos = 0
        while (pos < xml.length) {
            val open = xml.indexOf("<description", pos, ignoreCase = true)
            if (open < 0) {
                out.append(xml, pos, xml.length)
                pos = xml.length
            } else {
                val after = open + "<description".length
                val next = if (after < xml.length) xml[after] else '>'
                if (next != '>' && !next.isWhitespace() && next != '/') {
                    out.append(xml, pos, after)
                    pos = after
                } else {
                    out.append(xml, pos, open).append(' ')
                    val close = xml.indexOf("</description", after, ignoreCase = true)
                    val closeEnd = if (close >= 0) xml.indexOf('>', close + "</description".length) else -1
                    pos = if (closeEnd >= 0) closeEnd + 1 else xml.length
                }
            }
        }
        return out.toString()
    }

    private fun fallbackSectionsFromRawXml(cleanedXml: String, bookTitle: String): List<DocumentSection> {
        val stripped = decodeXmlAndHtmlEntities(
            stripDescriptionBlocks(cleanedXml)
                .replace(Regex("""(?is)</?(p|v|title|section|br|empty-line)\b[^>]*>"""), "\n")
                .replace(Regex("<[^>]+>"), " "),
        )
        val paragraphs = stripped
            .split(Regex("""\n+"""))
            .map { it.replace(Regex("""[ \t\r]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
            .map { BookParagraph(it) }
        return if (paragraphs.isEmpty()) emptyList() else {
            paragraphs.chunked(FALLBACK_PARAS_PER_SECTION).mapIndexed { idx, chunk ->
                DocumentSection(
                    title = bookTitle.ifBlank { docStr(R.string.doc_section_num, "Section %1\$d", idx + 1) },
                    text = chunk.joinToString("\n\n") { it.text },
                    level = 0,
                    paragraphs = chunk,
                )
            }
        }
    }

    private const val FALLBACK_PARAS_PER_SECTION = 60
}
