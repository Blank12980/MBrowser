package app.mbrowser.engine

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Xml
import androidx.annotation.StringRes
import app.mbrowser.engine.documents.R
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream

private const val PALM_CHUNK_CHARS = 24_000
private const val DOC_SECTION_CHUNK_CHARS = 18_000
private const val MAX_CELL_TEXT_CHARS = 16_000
private const val MAX_PACKAGED_ENTRIES = 8_000
private const val MAX_ZIP_IMAGE_TOTAL_BYTES = 16 * 1024 * 1024
private const val MAX_ZIP_IMAGES = 20
private const val MIN_ZIP_IMAGE_BYTES = 64
private const val MAX_ZIP_IMAGE_BYTES = 3 * 1024 * 1024
private const val UTF16_BOM_HI = 0xFF
private const val UTF16_BOM_LO = 0xFE
private const val EPUB_HEADING_MAX_CHARS = 100
private const val MAX_EXCEL_COL_LETTERS = 4
private const val EXCEL_ALPHABET = 26
private const val HEX_RADIX = 16
private const val RTF_HEX_TOKEN_STEP = 3
private const val RTF_CP_CYRILLIC = 1251
private const val RTF_CP_LATIN1 = 1252
private const val RTF_CP_UTF8 = 65001
private const val RTF_MAX_UC_SKIP = 8
private const val RTF_SIGNED_U16_WRAP = 65536
private const val RTF_MAX_CHAR_CODE = 65535
private const val MOBI_HEADER_MIN_BYTES = 96
private const val MOBI_RECORDS_COUNT_OFFSET = 76
private const val MOBI_RECORDS_TABLE_OFFSET = 78
private const val MOBI_RECORD_ENTRY_BYTES = 8
private const val MOBI_HEADER_MIN_TRAIL = 16
private const val MOBI_TARGET_LEN_OFFSET = 4
private const val MOBI_DATA_RECORDS_OFFSET = 8
private const val MOBI_RECORD_SIZE_OFFSET = 10
private const val MOBI_DRM_OFFSET = 12
private const val MOBI_MIN_RECORD_BUF = 4096
private const val MOBI_ENCODING_CHECK_LEN = 32
private const val MOBI_ENCODING_OFFSET = 28
private const val MOBI_PLAIN_COMPRESSION = 1
private const val MOBI_PALMDOC_COMPRESSION = 2
private const val PALM_LITERAL_RANGE_END = 8
private const val PALM_BACKREF_START = 0x80
private const val PALM_BACKREF_END = 0xBF
private const val PALM_BYTE_MASK = 255
private const val PALM_DIST_MASK = 0x3FFF
private const val PALM_DIST_SHIFT = 3
private const val PALM_LEN_MASK = 7
private const val PALM_MIN_COPY_LEN = 3
private const val PALM_SPACE_PAIR_START = 0xC0
private const val PALM_SPACE_PAIR_END = 0xFF
private const val PALM_ASCII_SPACE = 32
private const val SHIFT_8 = 8
private const val SHIFT_16 = 16

data class LocalDocumentSource(
    val name: String,
    val path: String? = null,
    val uri: Uri? = null,
    val bytes: ByteArray? = null,
    val startInEditMode: Boolean = false,
) {
    val extension: String get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun open(context: Context): InputStream = when {
        bytes != null -> ByteArrayInputStream(bytes)
        path != null -> File(path).inputStream()
        uri != null -> checkNotNull(context.contentResolver.openInputStream(uri)) {
            docStr(R.string.doc_file_unavailable, "File unavailable")
        }
        else -> error(docStr(R.string.doc_file_unavailable, "File unavailable"))
    }

    companion object {
        fun blank(name: String, initialText: String = ""): LocalDocumentSource = LocalDocumentSource(
            name = name,
            bytes = initialText.toByteArray(Charsets.UTF_8),
            startInEditMode = true,
        )
    }
}

enum class BookParagraphKind { NORMAL, SUBTITLE, EPIGRAPH, POEM, CITE, IMAGE, EMPTY_LINE }

data class BookParagraph(
    val text: String,
    val kind: BookParagraphKind = BookParagraphKind.NORMAL,
    val imageId: String? = null,
    val footnoteIds: List<String> = emptyList(),
)

data class BookMetadata(
    val title: String = "",
    val authors: List<String> = emptyList(),
    val annotation: String = "",
    val coverImageId: String? = null,
    val language: String = "",
    val sequenceName: String = "",
    val sequenceNumber: String = "",
    val footnotes: Map<String, String> = emptyMap(),
    val totalChars: Int = 0,
)

data class DocumentSection(
    val title: String,
    val text: String = "",
    val rows: List<List<String>> = emptyList(),
    val level: Int = 0,
    val id: String = "",
    val paragraphs: List<BookParagraph> = emptyList(),
    val charOffsetStart: Int = 0,
    val charCount: Int = text.length,
)

data class DocumentImage(
    val id: String,
    val bytes: ByteArray,
    val caption: String = "",
)

enum class DocumentFormat(
    @param:StringRes val labelRes: Int?,
    private val fallbackLabel: String,
) {
    PDF(null, "PDF"),
    MARKDOWN(null, "Markdown"),
    CODE(R.string.doc_fmt_code, "Code"),
    JSON(null, "JSON"),
    HTML(null, "HTML"),
    SPREADSHEET(R.string.doc_fmt_spreadsheet, "Spreadsheet"),
    WORD_DOC(R.string.doc_fmt_document, "Document"),
    PRESENTATION(R.string.doc_fmt_presentation, "Presentation"),
    BOOK(R.string.doc_fmt_book, "Book"),
    PLAIN_TEXT(R.string.doc_fmt_text, "Text");

    val label: String
        get() = labelRes?.let { docStr(it, fallbackLabel) } ?: fallbackLabel
}

data class LocalDocument(
    val sections: List<DocumentSection>,
    val sourceText: String? = null,
    val markdown: Boolean = false,
    val simplified: Boolean = false,
    val format: DocumentFormat = DocumentFormat.PLAIN_TEXT,
    val images: List<DocumentImage> = emptyList(),
    val bookMeta: BookMetadata? = null,
) {
    fun plainText(limit: Int): String = buildString {
        for (section in sections) {
            append(section.title).append('\n')
            append(section.text.take((limit - length).coerceAtLeast(0))).append('\n')
            for (row in section.rows) {
                if (length >= limit) break
                append(row.joinToString("\t").take(limit - length)).append('\n')
            }
            if (length >= limit) break
        }
    }.take(limit).trim()
}

private const val MAX_TEXT = 4 * 1024 * 1024
private const val MAX_ENTRY = 12 * 1024 * 1024
private const val MAX_ARCHIVE_PREVIEW = 32 * 1024 * 1024
private const val MAX_ROWS = 2_000
private const val MAX_COLUMNS = 96
private val textExtensions = setOf(
    "txt", "md", "mdown", "markdown", "mdx", "rst", "log", "json", "xml", "yaml", "yml", "toml", "ini",
    "kt", "js", "ts", "css", "rs", "py", "csv", "tsv", "tab", "html", "htm", "xhtml", "mhtml", "mht", "sql", "sh",
    "java", "c", "h", "cpp", "hpp", "go", "rb", "php", "swift", "properties", "cfg", "conf", "env",
    "diff", "patch",
)
private val documentExtensions = textExtensions + setOf(
    "pdf", "rtf", "docx", "docm", "dotx", "dotm", "xlsx", "xlsm", "xltx", "xltm", "pptx", "pptm", "ppsx", "ppsm",
    "odt", "ods", "odp", "epub", "fb2", "fbz", "mobi", "prc", "azw", "azw3", "cbz", "cbr",
)

fun supportsLocalDocument(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in documentExtensions ||
        name.endsWith(".fb2.zip", ignoreCase = true)

fun InputStream.readBounded(maxBytes: Int): ByteArray {
    val data = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val read = read(buffer, 0, minOf(buffer.size, maxBytes - data.size() + 1))
        if (read < 0) return data.toByteArray()
        check(read <= maxBytes - data.size()) {
            docStr(R.string.doc_doc_too_large, "File exceeds built-in viewer limit")
        }
        data.write(buffer, 0, read)
    }
}

private const val HTML_COMMENT_OPEN_LEN = 4
private const val HTML_COMMENT_CLOSE_LEN = 3
private val NOISE_HTML_TAGS = listOf("script", "style", "head", "noscript", "svg", "iframe")

internal fun stripNoiseHtmlBlocks(html: String): String {
    if ('<' !in html) return html
    val out = StringBuilder(html.length)
    val len = html.length
    var i = 0
    while (i < len) {
        val ch = html[i]
        if (ch != '<') {
            out.append(ch)
            i++
        } else if (html.startsWith("<!--", startIndex = i)) {
            val endComment = html.indexOf("-->", startIndex = i + HTML_COMMENT_OPEN_LEN)
            i = if (endComment >= 0) endComment + HTML_COMMENT_CLOSE_LEN else len
        } else {
            val matchedTag = matchNoiseTagName(html, i + 1)
            if (matchedTag != null) {
                i = skipUntilClosingTag(html, i + 1 + matchedTag.length, matchedTag)
            } else {
                out.append(ch)
                i++
            }
        }
    }
    return out.toString()
}

private fun matchNoiseTagName(html: String, start: Int): String? {
    for (tag in NOISE_HTML_TAGS) {
        if (html.regionMatches(start, tag, 0, tag.length, ignoreCase = true)) {
            val afterIdx = start + tag.length
            val next = if (afterIdx < html.length) html[afterIdx] else '>'
            if (next.isWhitespace() || next == '>' || next == '/') return tag
        }
    }
    return null
}

private val NON_SELF_CLOSING_NOISE_TAGS = setOf("script", "style", "iframe", "noscript", "head")

private fun skipUntilClosingTag(html: String, afterTagStart: Int, tag: String): Int {
    val openEnd = findQuoteAwareTagEnd(html, afterTagStart)
    if (openEnd < 0) return html.length
    val allowsSelfClose = tag.lowercase(Locale.ROOT) !in NON_SELF_CLOSING_NOISE_TAGS
    val selfClosed = allowsSelfClose && openEnd > afterTagStart && html[openEnd - 1] == '/'
    return if (selfClosed) openEnd + 1 else findMatchingCloseTagEnd(html, openEnd + 1, tag)
}

private fun findQuoteAwareTagEnd(html: String, start: Int): Int {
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

private fun findMatchingCloseTagEnd(html: String, start: Int, tag: String): Int {
    val len = html.length
    var searchPos = start
    while (searchPos < len) {
        val closeIdx = html.indexOf("</", startIndex = searchPos)
        if (closeIdx < 0) return len
        val nameStart = closeIdx + 2
        val afterName = nameStart + tag.length
        val nameMatches = html.regionMatches(nameStart, tag, 0, tag.length, ignoreCase = true)
        val chAfter = if (afterName < len) html[afterName] else '>'
        val boundaryOk = chAfter.isWhitespace() || chAfter == '>' || chAfter == '/'
        if (nameMatches && boundaryOk) {
            val gtIdx = html.indexOf('>', startIndex = afterName)
            return if (gtIdx >= 0) gtIdx + 1 else len
        }
        searchPos = nameStart
    }
    return len
}

fun readableHtmlText(html: String): String =
    Html.fromHtml(stripNoiseHtmlBlocks(html), Html.FROM_HTML_MODE_COMPACT)
        .toString().trim()

private val codeHighlightExtensions = setOf(
    "xml", "yaml", "yml", "toml", "ini", "kt", "js", "ts", "css", "rs", "py", "sql", "sh",
    "java", "c", "h", "cpp", "hpp", "go", "rb", "php", "swift", "properties", "cfg", "conf", "diff", "patch",
)

fun classifyDocumentFormat(ext: String): DocumentFormat = when (ext.lowercase(Locale.ROOT)) {
    "pdf" -> DocumentFormat.PDF
    "md", "mdown", "markdown", "mdx" -> DocumentFormat.MARKDOWN
    "json" -> DocumentFormat.JSON
    "html", "htm", "xhtml", "mhtml", "mht" -> DocumentFormat.HTML
    "csv", "tsv", "tab", "xlsx", "xlsm", "xltx", "xltm", "ods" -> DocumentFormat.SPREADSHEET
    "docx", "docm", "dotx", "dotm", "odt", "rtf" -> DocumentFormat.WORD_DOC
    "pptx", "pptm", "ppsx", "ppsm", "odp" -> DocumentFormat.PRESENTATION
    "epub", "fb2", "fbz", "zip", "mobi", "prc", "azw", "azw3" -> DocumentFormat.BOOK
    in codeHighlightExtensions -> DocumentFormat.CODE
    else -> DocumentFormat.PLAIN_TEXT
}

fun readLocalDocument(context: Context, source: LocalDocumentSource): LocalDocument {
    val ext = source.extension
    if (ext == "epub") return EpubZipReader.read(context, source)
    val format = classifyDocumentFormat(ext)
    return source.open(context).use { input ->
        when {
            ext in textExtensions -> buildTextLocalDocument(input.readBounded(MAX_TEXT), ext, format)
            ext == "rtf" -> LocalDocument(
                listOf(DocumentSection("", readRtfText(input.readBounded(MAX_TEXT)))),
                simplified = true,
                format = DocumentFormat.WORD_DOC,
            )
            ext == "fb2" -> Fb2Parser.parse(input.readBounded(MAX_ARCHIVE_PREVIEW))
            ext in setOf("mobi", "prc", "azw", "azw3") -> readPalmBookDocument(input.readBounded(MAX_ARCHIVE_PREVIEW))
            ext in documentExtensions || source.name.endsWith(".fb2.zip", true) -> readPackaged(input, ext)
            else -> error(docStr(R.string.doc_doc_unsupported, "Unsupported file format"))
        }.also { check(it.sections.isNotEmpty()) { docStr(R.string.doc_doc_empty, "File has no viewable content") } }
    }
}

private fun buildTextLocalDocument(bytes: ByteArray, ext: String, format: DocumentFormat): LocalDocument {
    val text = decodeText(bytes)
    return when (ext) {
        "csv", "tsv", "tab" -> {
            val rows = parseSeparatedRows(text, ext != "csv")
            LocalDocument(listOf(DocumentSection("", text, rows)), sourceText = text, format = DocumentFormat.SPREADSHEET)
        }
        "html", "htm", "xhtml", "mhtml", "mht" -> {
            val htmlSource = if (ext == "mhtml" || ext == "mht") extractMhtmlPrimaryHtml(bytes) else text
            val analysis = analyzeHtmlDocument(htmlSource)
            val rendered = readableHtmlText(htmlSource).ifBlank { htmlSource }
            LocalDocument(
                listOf(DocumentSection(analysis.title, rendered)),
                sourceText = htmlSource,
                simplified = false,
                format = DocumentFormat.HTML,
            )
        }
        else -> LocalDocument(
            listOf(DocumentSection("", text)),
            sourceText = text,
            markdown = ext in setOf("md", "mdown", "markdown", "mdx"),
            format = format,
        )
    }
}

private fun readPalmBookDocument(bytes: ByteArray): LocalDocument {
    val text = readPalmBook(bytes)
    val sections = withBookOffsets(
        text.chunked(PALM_CHUNK_CHARS).mapIndexed { i, part ->
            val paragraphs = part.split(Regex("""\n\s*\n"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { BookParagraph(it) }
            DocumentSection(
                title = docStr(R.string.doc_section_num, "Section %1\$d", i + 1),
                text = part,
                paragraphs = paragraphs,
            )
        }
    )
    return LocalDocument(
        sections,
        simplified = true,
        format = DocumentFormat.BOOK,
        bookMeta = BookMetadata(totalChars = sections.sumOf { it.charCount }),
    )
}

internal fun decodeText(bytes: ByteArray): String = when {
    bytes.size >= 2 && bytes[0] == UTF16_BOM_HI.toByte() && bytes[1] == UTF16_BOM_LO.toByte() ->
        bytes.toString(Charsets.UTF_16LE).removePrefix("\uFEFF")
    bytes.size >= 2 && bytes[0] == UTF16_BOM_LO.toByte() && bytes[1] == UTF16_BOM_HI.toByte() ->
        bytes.toString(Charsets.UTF_16BE).removePrefix("\uFEFF")
    else -> runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }
        .getOrElse { bytes.toString(Charset.forName("windows-1251")) }
}

private fun detectCsvDelimiter(text: String): Char {
    var commas = 0
    var semicolons = 0
    var insideQuotes = false
    for (char in text) {
        if (char == '"') insideQuotes = !insideQuotes
        if (!insideQuotes) {
            if (char == '\n' || char == '\r') break
            if (char == ',') commas++
            if (char == ';') semicolons++
        }
    }
    return if (semicolons > commas) ';' else ','
}

private class SeparatedParserState(
    val result: MutableList<List<String>> = mutableListOf(),
    var row: MutableList<String> = mutableListOf(),
    val cell: StringBuilder = StringBuilder(),
    var quoted: Boolean = false,
    var pendingRow: Boolean = false,
) {
    fun finishCell() {
        if (row.size < MAX_COLUMNS) row.add(cell.toString())
        cell.clear()
    }

    fun finishRow() {
        finishCell()
        result.add(row)
        row = mutableListOf()
        pendingRow = false
    }
    fun stepChar(char: Char, nextChar: Char?, separator: Char, position: Int): Int {
        pendingRow = true
        when {
            char == '"' && quoted && nextChar == '"' -> {
                cell.append('"')
                return position + 1
            }
            char == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            char == separator && !quoted -> finishCell()
            (char == '\n' || char == '\r') && !quoted -> {
                finishRow()
                if (char == '\r' && nextChar == '\n') return position + 1
            }
            else -> if (cell.length < MAX_CELL_TEXT_CHARS) cell.append(char)
        }
        return position
    }
}

fun parseSeparatedRows(text: String, tabSeparated: Boolean): List<List<String>> {
    val separator = if (tabSeparated) '\t' else detectCsvDelimiter(text)
    val st = SeparatedParserState()
    var position = 0
    while (position < text.length && st.result.size < MAX_ROWS) {
        val ch = text[position++]
        position = st.stepChar(ch, text.getOrNull(position), separator, position)
    }
    if (st.result.size < MAX_ROWS && st.pendingRow) st.finishRow()
    return st.result
}

private val packagedXmlExts = setOf("xml", "rels", "opf", "xhtml", "html", "htm", "fb2")
private val packagedImageExts = setOf("png", "jpg", "jpeg", "webp")

private fun readPackaged(input: InputStream, ext: String): LocalDocument {
    val entries = linkedMapOf<String, ByteArray>()
    val images = mutableListOf<DocumentImage>()
    var remaining = MAX_ARCHIVE_PREVIEW
    var remainingImageBytes = MAX_ZIP_IMAGE_TOTAL_BYTES
    ZipInputStream(input).use { zip ->
        var count = 0
        var entry = zip.nextEntry
        while (entry != null) {
            check(++count <= MAX_PACKAGED_ENTRIES) {
                docStr(R.string.doc_doc_too_many_entries, "Document has too many embedded entries")
            }
            val key = entry.name.replace('\\', '/').trimStart('/')
            // Skipped entries must also be bounded because ZipInputStream decompresses them.
            val data = zip.readBounded(minOf(remaining, MAX_ENTRY))
            remaining -= data.size
            if (!entry.isDirectory) {
                remainingImageBytes = collectPackagedEntry(key, data, remainingImageBytes, entries, images)
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    return decodePackagedEntries(ext, entries, images)
}

private fun collectPackagedEntry(
    key: String,
    data: ByteArray,
    remainingImageBytes: Int,
    entries: MutableMap<String, ByteArray>,
    images: MutableList<DocumentImage>,
): Int {
    val entryExt = key.substringAfterLast('.', "").lowercase()
    if (entryExt in packagedXmlExts) {
        entries[key] = data
        return remainingImageBytes
    }
    val fitsImageBudget = entryExt in packagedImageExts &&
        images.size < MAX_ZIP_IMAGES &&
        data.size in MIN_ZIP_IMAGE_BYTES..MAX_ZIP_IMAGE_BYTES
    if (!fitsImageBudget || remainingImageBytes < data.size) return remainingImageBytes
    val label = key.substringAfterLast('/')
    images += DocumentImage(id = label, bytes = data, caption = label)
    return remainingImageBytes - data.size
}

private fun decodePackagedEntries(
    ext: String,
    entries: Map<String, ByteArray>,
    images: List<DocumentImage>,
): LocalDocument = when (ext) {
    "docx", "docm", "dotx", "dotm" -> {
        val main = entries["word/document.xml"]
            ?: error(docStr(R.string.doc_doc_no_word, "Word document content not found"))
        val sections = paragraphText(main, setOf("p"), textual = setOf("t"), breaks = setOf("tab", "br"))
            .chunked(DOC_SECTION_CHUNK_CHARS).map { DocumentSection("", it) }
        LocalDocument(sections, simplified = true, format = DocumentFormat.WORD_DOC, images = images)
    }
    "xlsx", "xlsm", "xltx", "xltm" ->
        LocalDocument(excelSections(entries), simplified = true, format = DocumentFormat.SPREADSHEET)
    "pptx", "pptm", "ppsx", "ppsm" ->
        LocalDocument(slideSections(entries), simplified = true, format = DocumentFormat.PRESENTATION, images = images)
    "odt", "ods", "odp" -> LocalDocument(
        odfSections(
            entries["content.xml"] ?: error(docStr(R.string.doc_doc_no_odf, "OpenDocument content not found")),
            ext,
        ),
        simplified = true,
        format = classifyDocumentFormat(ext),
        images = images,
    )
    "epub" -> {
        val sections = withBookOffsets(epubSections(entries))
        LocalDocument(
            sections = sections,
            format = DocumentFormat.BOOK,
            images = images,
            bookMeta = BookMetadata(totalChars = sections.sumOf { it.charCount }),
        )
    }
    "fbz", "zip" -> {
        val rawFb2 = entries.entries.firstOrNull { it.key.endsWith(".fb2", true) }?.value
            ?: error(docStr(R.string.doc_doc_no_fb2, "No FB2 book found in archive"))
        Fb2Parser.parse(rawFb2, extraImages = images)
    }
    else -> error(docStr(R.string.doc_doc_unsupported, "Unsupported file format"))
}

internal fun withBookOffsets(raw: List<DocumentSection>): List<DocumentSection> {
    var offset = 0
    return raw.map { sec ->
        val len = maxOf(sec.text.length, sec.title.length)
        sec.copy(charOffsetStart = offset, charCount = len).also { offset += len }
    }
}

internal inline fun elements(data: ByteArray, action: (XmlPullParser, Int) -> Unit) {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(ByteArrayInputStream(data), null)
    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
        action(parser, parser.eventType)
        parser.next()
    }
}

internal fun XmlPullParser.attr(name: String, ns: String? = null): String? =
    (0 until attributeCount).firstOrNull { getAttributeName(it) == name && (ns == null || getAttributeNamespace(it) == ns) }
        ?.let(::getAttributeValue)

private fun paragraphText(
    data: ByteArray,
    paragraphs: Set<String>,
    textual: Set<String>? = null,
    breaks: Set<String> = emptySet(),
): String = buildString {
        var inText = 0
        elements(data) { tag, event ->
            if (length < MAX_TEXT) when (event) {
                XmlPullParser.START_TAG -> {
                    if (textual?.contains(tag.name) == true) inText++
                    if (tag.name in breaks) append(if (tag.name == "tab") '\t' else '\n')
                }
                XmlPullParser.TEXT -> if (textual == null || inText > 0) append(tag.text)
                XmlPullParser.END_TAG -> {
                    if (textual?.contains(tag.name) == true) inText--
                    if (tag.name in paragraphs) append('\n')
                }
            }
        }
    }.trim()

internal fun packagePath(base: String, target: String): String? = runCatching {
    URI(null, null, "/$base", null).resolve(target.replace(" ", "%20")).normalize()
        .takeIf { !it.isAbsolute && it.authority == null }
        ?.path?.removePrefix("/")?.takeUnless { it.startsWith("../") }
}.getOrNull()

private fun relations(entries: Map<String, ByteArray>, packageFile: String): Map<String, String> = buildMap {
    val parent = packageFile.substringBeforeLast('/')
    val name = packageFile.substringAfterLast('/')
    val data = entries["$parent/_rels/$name.rels"] ?: return@buildMap
    elements(data) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "Relationship" && tag.attr("TargetMode") != "External") {
            val id = tag.attr("Id")
            val path = tag.attr("Target")?.let { packagePath(packageFile, it) }
            if (id != null && path != null) put(id, path)
        }
    }
}

private fun readExcelSharedStrings(entries: Map<String, ByteArray>): List<String> {
    val strings = mutableListOf<String>()
    val data = entries["xl/sharedStrings.xml"] ?: return strings
    val entry = StringBuilder()
    var inText = false
    var phoneticDepth = 0
    elements(data) { tag, event ->
        when {
            event == XmlPullParser.START_TAG && tag.name == "si" -> {
                entry.clear()
                phoneticDepth = 0
            }
            event == XmlPullParser.START_TAG && tag.name == "rPh" -> phoneticDepth++
            event == XmlPullParser.END_TAG && tag.name == "rPh" -> if (phoneticDepth > 0) phoneticDepth--
            event == XmlPullParser.START_TAG && tag.name == "t" && phoneticDepth == 0 -> inText = true
            event == XmlPullParser.TEXT && inText && phoneticDepth == 0 -> entry.append(tag.text)
            event == XmlPullParser.END_TAG && tag.name == "t" -> inText = false
            event == XmlPullParser.END_TAG && tag.name == "si" -> strings.add(entry.toString())
        }
    }
    return strings
}

private fun excelSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val strings = readExcelSharedStrings(entries)
    val rels = relations(entries, "xl/workbook.xml")
    val workbook = entries["xl/workbook.xml"] ?: error(docStr(R.string.doc_doc_no_excel, "Excel workbook not found"))
    val sheets = mutableListOf<Pair<String, String>>()
    elements(workbook) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "sheet") {
            val relId = tag.attr("id", "http://schemas.openxmlformats.org/officeDocument/2006/relationships")
                ?: tag.attr("id")
            val fallbackSheet = docStr(R.string.doc_doc_sheet, "Sheet")
            relId?.let(rels::get)?.let { sheets.add((tag.attr("name") ?: fallbackSheet) to it) }
        }
    }
    return sheets.mapNotNull { (name, path) ->
        entries[path]?.let { parseExcelWorksheet(name, it, strings) }
    }
}

private fun parseExcelWorksheet(
    name: String,
    data: ByteArray,
    strings: List<String>,
): DocumentSection {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    var cellType = ""
    var cellColumn = 0
    var reading = false
    val value = StringBuilder()
    val formula = StringBuilder()
    var inFormula = false
    elements(data) { tag, event ->
        if (rows.size < MAX_ROWS) when (event) {
            XmlPullParser.START_TAG -> when (tag.name) {
                "row" -> {
                    row = mutableListOf()
                    val offset = (tag.attr("r")?.toIntOrNull() ?: rows.size + 1) - 1
                    repeat((offset - rows.size).coerceIn(0, MAX_ROWS - rows.size - 1)) { rows.add(emptyList()) }
                }
                "c" -> {
                    cellType = tag.attr("t").orEmpty()
                    val ref = tag.attr("r").orEmpty().takeWhile { it in 'A'..'Z' }.take(MAX_EXCEL_COL_LETTERS)
                    cellColumn = if (ref.isEmpty()) row.size else ref.fold(0) { col, ch -> col * EXCEL_ALPHABET + (ch - 'A' + 1) } - 1
                    value.clear()
                    formula.clear()
                }
                "f" -> inFormula = true
                "v", "t" -> reading = true
            }
            XmlPullParser.TEXT -> when {
                reading -> value.append(tag.text)
                inFormula -> formula.append(tag.text)
            }
            XmlPullParser.END_TAG -> when (tag.name) {
                "f" -> inFormula = false
                "v", "t" -> reading = false
                "c" -> if (cellColumn in 0 until MAX_COLUMNS) {
                    while (row.size <= cellColumn) row.add("")
                    val raw = value.toString()
                    row[cellColumn] = when (cellType) {
                        "s" -> raw.toIntOrNull()?.let(strings::getOrNull).orEmpty()
                        "b" -> if (raw == "1") "TRUE" else "FALSE"
                        else -> raw.ifEmpty { if (formula.isNotEmpty()) "=$formula" else "" }
                    }.take(MAX_CELL_TEXT_CHARS)
                }
                "row" -> rows.add(row)
            }
        }
    }
    return DocumentSection(name, rows = rows)
}

private fun slideSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val rels = relations(entries, "ppt/presentation.xml")
    val slides = mutableListOf<String>()
    elements(entries["ppt/presentation.xml"] ?: error(docStr(R.string.doc_doc_no_pptx, "Presentation not found"))) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "sldId") {
            tag.attr("id", "http://schemas.openxmlformats.org/officeDocument/2006/relationships")
                ?.let(rels::get)?.let(slides::add)
        }
    }
    return slides.mapIndexedNotNull { index, path -> entries[path]?.let {
        DocumentSection(
            docStr(R.string.doc_doc_slide_num, "Slide %1\$d", index + 1),
            paragraphText(it, setOf("p"), setOf("t"), setOf("br")),
        )
    } }
}

private fun epubSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val container = entries["META-INF/container.xml"]
        ?: error(docStr(R.string.doc_epub_no_container, "EPUB container not found"))
    var root: String? = null
    elements(container) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "rootfile" && root == null) root = tag.attr("full-path")
    }
    val packageFile = root ?: error(docStr(R.string.doc_epub_no_toc, "EPUB table of contents not found"))
    val items = mutableMapOf<String, String>()
    val order = mutableListOf<String>()
    elements(entries[packageFile] ?: error(docStr(R.string.doc_epub_no_opf, "EPUB book package description not found"))) { tag, event ->
        if (event == XmlPullParser.START_TAG) when (tag.name) {
            "item" -> {
                val id = tag.attr("id")
                val href = tag.attr("href")?.let { packagePath(packageFile, it) }
                if (id != null && href != null) items[id] = href
            }
            "itemref" -> tag.attr("idref")?.let(order::add)
        }
    }
    val heading = Regex("""(?is)<h[1-6]\b[^>]*>(.*?)</h[1-6]>""")
    return order.mapIndexedNotNull { index, id ->
        val data = entries[items[id]] ?: return@mapIndexedNotNull null
        val html = decodeText(data)
        val text = readableHtmlText(html)
        val title = heading.find(html)?.groupValues?.get(1)?.let(::readableHtmlText).orEmpty().take(EPUB_HEADING_MAX_CHARS)
        text.takeIf(String::isNotBlank)?.let {
            val paras = it.split(Regex("""\n\s*\n""")).map { p -> p.trim() }.filter { p -> p.isNotEmpty() }.map { p -> BookParagraph(p) }
            DocumentSection(title.ifBlank { docStr(R.string.doc_chapter_num, "Chapter %1\$d", index + 1) }, it, paragraphs = paras)
        }
    }
}

private val rtfIgnoredDestinations = setOf(
    "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "fldinst",
    "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf", "footnote",
)

private class RtfDecoderState {
    val out = StringBuilder()
    val hexBytes = java.io.ByteArrayOutputStream()
    var charset: Charset = Charset.forName("windows-1251")
    val ucStack = ArrayDeque<Int>().apply { addLast(1) }
    var skipGroups = 0
    var groupDepth = 0
    var skipBytesAfterUnicode = 0

    fun flushHex() {
        if (hexBytes.size() > 0) {
            if (skipGroups == 0) out.append(hexBytes.toByteArray().toString(charset))
            hexBytes.reset()
        }
    }
}

fun readRtfText(bytes: ByteArray): String {
    val src = bytes.toString(Charsets.ISO_8859_1)
    val st = RtfDecoderState()
    var i = 0
    while (i < src.length && st.out.length < MAX_TEXT) {
        i = when (val ch = src[i]) {
            '{' -> stepRtfOpenGroup(st, i)
            '}' -> stepRtfCloseGroup(st, i)
            '\\' -> stepRtfBackslash(src, i + 1, st)
            '\r', '\n' -> i + 1
            else -> stepRtfPlainChar(ch, st, i)
        }
    }
    st.flushHex()
    return st.out.toString().replace(Regex("""\n{3,}"""), "\n\n").trim()
}

private fun stepRtfOpenGroup(st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    st.skipBytesAfterUnicode = 0
    st.groupDepth++
    st.ucStack.addLast(st.ucStack.lastOrNull() ?: 1)
    if (st.skipGroups > 0) st.skipGroups++
    return index + 1
}

private fun stepRtfCloseGroup(st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    st.skipBytesAfterUnicode = 0
    if (st.ucStack.size > 1) st.ucStack.removeLast()
    if (st.skipGroups > 0) st.skipGroups--
    if (st.groupDepth > 0) st.groupDepth--
    return index + 1
}

private fun stepRtfPlainChar(ch: Char, st: RtfDecoderState, index: Int): Int {
    st.flushHex()
    if (st.skipBytesAfterUnicode > 0) {
        st.skipBytesAfterUnicode--
    } else if (st.skipGroups == 0) {
        st.out.append(ch)
    }
    return index + 1
}

private fun stepRtfBackslash(src: String, start: Int, st: RtfDecoderState): Int {
    if (start >= src.length) return start
    val next = src[start]
    return when {
        next == '\\' || next == '{' || next == '}' -> {
            st.flushHex()
            if (st.skipBytesAfterUnicode > 0) st.skipBytesAfterUnicode-- else if (st.skipGroups == 0) st.out.append(next)
            start + 1
        }
        next == '\'' -> stepRtfHexEscape(src, start, st)
        next == '*' || next == '~' || next == '_' || next == '-' || next == '\r' || next == '\n' ->
            stepRtfSpecialEscape(next, start, st)
        next.isLetter() -> stepRtfControlWord(src, start, st)
        else -> {
            st.flushHex()
            start + 1
        }
    }
}

private fun stepRtfHexEscape(src: String, start: Int, st: RtfDecoderState): Int {
    if (start + 2 >= src.length) return start + 1
    val hex = src.substring(start + 1, start + RTF_HEX_TOKEN_STEP).toIntOrNull(HEX_RADIX)
    if (hex != null) {
        if (st.skipBytesAfterUnicode > 0) {
            st.skipBytesAfterUnicode--
        } else if (st.skipGroups == 0) {
            st.hexBytes.write(hex)
        }
    }
    return start + RTF_HEX_TOKEN_STEP
}

private fun stepRtfSpecialEscape(next: Char, start: Int, st: RtfDecoderState): Int {
    st.flushHex()
    when (next) {
        '*' -> if (st.skipGroups == 0) st.skipGroups = 1
        '~' -> if (st.skipGroups == 0) st.out.append(' ')
        '_' -> if (st.skipGroups == 0) st.out.append('-')
        '\r', '\n' -> if (st.skipGroups == 0) st.out.append('\n')
    }
    return start + 1
}

private fun stepRtfControlWord(src: String, start: Int, st: RtfDecoderState): Int {
    st.flushHex()
    var i = start
    while (i < src.length && src[i].isLetter()) i++
    val word = src.substring(start, i)
    var sign = 1
    var hasParam = false
    var param = 0
    if (i < src.length && (src[i] == '-' || src[i].isDigit())) {
        hasParam = true
        if (src[i] == '-') {
            sign = -1
            i++
        }
        val numStart = i
        while (i < src.length && src[i].isDigit()) i++
        param = (src.substring(numStart, i).toIntOrNull() ?: 0) * sign
    }
    if (i < src.length && src[i] == ' ') i++
    applyRtfControlWord(word, hasParam, param, st)
    return i
}

private fun applyRtfControlWord(word: String, hasParam: Boolean, param: Int, st: RtfDecoderState) {
    when (word) {
        "ansicpg" -> if (hasParam) {
            st.charset = when (param) {
                RTF_CP_CYRILLIC -> Charset.forName("windows-1251")
                RTF_CP_LATIN1 -> Charset.forName("windows-1252")
                RTF_CP_UTF8 -> Charsets.UTF_8
                else -> runCatching { Charset.forName("windows-$param") }.getOrDefault(st.charset)
            }
        }
        "uc" -> if (hasParam && st.ucStack.isNotEmpty()) {
            st.ucStack[st.ucStack.lastIndex] = param.coerceIn(0, RTF_MAX_UC_SKIP)
        }
        "u" -> if (hasParam) {
            val code = if (param < 0) param + RTF_SIGNED_U16_WRAP else param
            if (st.skipGroups == 0 && code in 1..RTF_MAX_CHAR_CODE) st.out.append(code.toChar())
            st.skipBytesAfterUnicode = st.ucStack.lastOrNull() ?: 1
        }
        else -> applyRtfSymbolWord(word, st)
    }
}

private fun applyRtfSymbolWord(word: String, st: RtfDecoderState) {
    if (word in rtfIgnoredDestinations) {
        if (st.skipGroups == 0) st.skipGroups = 1
        return
    }
    if (st.skipGroups != 0) return
    val mapped = when (word) {
        "par", "line" -> '\n'
        "tab" -> '\t'
        "emdash" -> '—'
        "endash" -> '–'
        "bullet" -> '•'
        "lquote" -> '‘'
        "rquote" -> '’'
        "ldblquote" -> '«'
        "rdblquote" -> '»'
        else -> null
    }
    if (mapped != null) st.out.append(mapped)
}

private fun odfSections(data: ByteArray, ext: String): List<DocumentSection> {
    if (ext == "odt") {
        return paragraphText(data, setOf("h", "p", "list-item"))
            .chunked(DOC_SECTION_CHUNK_CHARS).map { DocumentSection("", it) }
    }
    val state = OdfParseState(ext = ext, sectionTag = if (ext == "ods") "table" else "page")
    elements(data) { tag, event ->
        when (event) {
            XmlPullParser.START_TAG -> state.handleStartTag(tag)
            XmlPullParser.TEXT -> state.handleText(tag.text)
            XmlPullParser.END_TAG -> state.handleEndTag(tag.name)
        }
    }
    return state.sections
}

private class OdfParseState(
    val ext: String,
    val sectionTag: String,
    var title: String? = null,
    val text: StringBuilder = StringBuilder(),
    val cell: StringBuilder = StringBuilder(),
    var row: MutableList<String> = mutableListOf(),
    var rows: MutableList<List<String>> = mutableListOf(),
    var rowRepeat: Int = 1,
    var colRepeat: Int = 1,
    var inCell: Boolean = false,
    val sections: MutableList<DocumentSection> = mutableListOf(),
) {
    fun handleStartTag(tag: XmlPullParser) {
        when (tag.name) {
            sectionTag -> {
                val fallbackOdfTitle = if (ext == "ods") {
                    docStr(R.string.doc_doc_sheet_num, "Sheet %1\$d", sections.size + 1)
                } else {
                    docStr(R.string.doc_doc_slide_num, "Slide %1\$d", sections.size + 1)
                }
                title = tag.attr("name") ?: fallbackOdfTitle
                rows = mutableListOf()
                text.clear()
            }
            "table-row" -> {
                row = mutableListOf()
                rowRepeat = tag.attr("number-rows-repeated")?.toIntOrNull()?.coerceIn(1, MAX_ROWS) ?: 1
            }
            "table-cell", "covered-table-cell" -> {
                inCell = true
                cell.clear()
                colRepeat = tag.attr("number-columns-repeated")?.toIntOrNull()?.coerceIn(1, MAX_COLUMNS) ?: 1
            }
        }
    }

    fun handleText(chunk: String) {
        if (title == null) return
        if (inCell && cell.length < MAX_CELL_TEXT_CHARS) cell.append(chunk)
        if (ext == "odp" && text.length < MAX_TEXT) text.append(chunk)
    }

    fun handleEndTag(tagName: String) {
        when (tagName) {
            sectionTag -> {
                title?.let { sections.add(DocumentSection(it, text.toString().trim(), rows)) }
                title = null
            }
            "table-cell", "covered-table-cell" -> {
                inCell = false
                repeat(minOf(colRepeat, MAX_COLUMNS - row.size)) { row.add(cell.toString().trim()) }
            }
            "p", "h" -> if (ext == "odp" && title != null) text.append('\n')
            "table-row" -> repeat(minOf(rowRepeat, MAX_ROWS - rows.size)) { rows.add(row) }
        }
    }
}

private fun readPalmBook(bytes: ByteArray): String {
    fun u16(i: Int) = ((bytes[i].toInt() and PALM_BYTE_MASK) shl SHIFT_8) or (bytes[i + 1].toInt() and PALM_BYTE_MASK)
    fun u32(i: Int) = (u16(i) shl SHIFT_16) or u16(i + 2)
    check(bytes.size >= MOBI_HEADER_MIN_BYTES) { docStr(R.string.doc_mobi_bad_hdr, "Corrupted MOBI header") }
    val records = u16(MOBI_RECORDS_COUNT_OFFSET)
    val tableEnd = MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * records
    check(records >= 2 && tableEnd <= bytes.size) { docStr(R.string.doc_mobi_bad_table, "Corrupted MOBI record table") }
    val header = u32(MOBI_RECORDS_TABLE_OFFSET)
    check(header in tableEnd..(bytes.size - MOBI_HEADER_MIN_TRAIL)) {
        docStr(R.string.doc_mobi_bad_hdr, "Corrupted MOBI header")
    }
    val compression = u16(header)
    val targetLength = u32(header + MOBI_TARGET_LEN_OFFSET)
    val dataRecords = u16(header + MOBI_DATA_RECORDS_OFFSET)
    check(u16(header + MOBI_DRM_OFFSET) == 0) { docStr(R.string.doc_mobi_drm, "Book is DRM-protected") }
    check(compression == MOBI_PLAIN_COMPRESSION || compression == MOBI_PALMDOC_COMPRESSION) {
        docStr(R.string.doc_mobi_compression, "This MOBI compression type is not yet supported")
    }
    check(dataRecords in 1 until records && targetLength in 1..MAX_ENTRY) {
        docStr(R.string.doc_mobi_corrupt, "MOBI book is corrupted or too large")
    }
    val extraDataFlags = readMobiExtraDataFlags(bytes, header, ::u16, ::u32)
    val data = decodePalmRecords(bytes, header, records, dataRecords, targetLength, compression, extraDataFlags, ::u16, ::u32)
    val isCp1252 = header + MOBI_ENCODING_CHECK_LEN <= bytes.size && u32(header + MOBI_ENCODING_OFFSET) == RTF_CP_LATIN1
    val encoding = if (isCp1252) Charset.forName("windows-1252") else Charsets.UTF_8
    return readableHtmlText(data.toString(encoding))
}

private fun decodePalmRecords(
    bytes: ByteArray,
    header: Int,
    records: Int,
    dataRecords: Int,
    targetLength: Int,
    compression: Int,
    extraDataFlags: Int,
    u16: (Int) -> Int,
    u32: (Int) -> Int,
): ByteArray {
    val output = java.io.ByteArrayOutputStream(targetLength)
    var index = 1
    while (index <= dataRecords && output.size() < targetLength) {
        val start = u32(MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * index)
        val rawEnd = if (index + 1 < records) {
            u32(MOBI_RECORDS_TABLE_OFFSET + MOBI_RECORD_ENTRY_BYTES * (index + 1))
        } else {
            bytes.size
        }
        check(start in header until rawEnd && rawEnd <= bytes.size)
        val end = stripMobiExtraDataEnd(bytes, start, rawEnd, extraDataFlags)
        if (end > start) {
            val room = targetLength - output.size()
            val record = if (compression == MOBI_PLAIN_COMPRESSION) {
                bytes.copyOfRange(start, minOf(end, start + room))
            } else {
                inflatePalmDoc(bytes, start, end, minOf(room, u16(header + MOBI_RECORD_SIZE_OFFSET).coerceAtLeast(MOBI_MIN_RECORD_BUF)))
            }
            output.write(record)
        }
        index++
    }
    return output.toByteArray()
}

private const val MOBI_MAGIC_OFFSET = 16
private const val MOBI_HEADER_LEN_OFFSET = 20
private const val MOBI_EXTRA_FLAGS_OFFSET = 242
private const val MOBI_EXTRA_FLAGS_END_OFFSET = 244
private const val MOBI_EXTRA_FLAGS_MIN_LEN = 228
private const val MOBI_TRAIL_CONTINUATION_MASK = 0x80
private const val MOBI_TRAIL_VALUE_MASK = 0x7F
private const val MOBI_TRAIL_SHIFT = 7
private const val MOBI_TRAIL_MAX_BYTES = 4

private fun readMobiExtraDataFlags(
    bytes: ByteArray,
    header: Int,
    u16: (Int) -> Int,
    u32: (Int) -> Int,
): Int {
    val hasMagic = header + MOBI_EXTRA_FLAGS_END_OFFSET <= bytes.size &&
        bytes[header + MOBI_MAGIC_OFFSET] == 'M'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 1] == 'O'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 2] == 'B'.code.toByte() &&
        bytes[header + MOBI_MAGIC_OFFSET + 3] == 'I'.code.toByte()
    return if (hasMagic && u32(header + MOBI_HEADER_LEN_OFFSET) >= MOBI_EXTRA_FLAGS_MIN_LEN) {
        u16(header + MOBI_EXTRA_FLAGS_OFFSET)
    } else 0
}

private fun stripMobiExtraDataEnd(bytes: ByteArray, start: Int, rawEnd: Int, flags: Int): Int {
    if (flags == 0) return rawEnd
    var end = rawEnd
    var bit = flags ushr 1
    while (bit != 0 && end > start) {
        if ((bit and 1) != 0) end = trimTrailingVarIntEntry(bytes, start, end)
        bit = bit ushr 1
    }
    if ((flags and 1) != 0 && end > start) {
        val overlap = (bytes[end - 1].toInt() and 0x03) + 1
        end = (end - overlap).coerceAtLeast(start)
    }
    return end
}

private fun trimTrailingVarIntEntry(bytes: ByteArray, start: Int, rawEnd: Int): Int {
    var size = 0
    var shift = 0
    var pos = rawEnd
    var count = 0
    while (pos > start && count < MOBI_TRAIL_MAX_BYTES) {
        val b = bytes[--pos].toInt() and PALM_BYTE_MASK
        size = size or ((b and MOBI_TRAIL_VALUE_MASK) shl shift)
        shift += MOBI_TRAIL_SHIFT
        count++
        if ((b and MOBI_TRAIL_CONTINUATION_MASK) != 0) break
    }
    return if (size in 1..(rawEnd - start)) rawEnd - size else rawEnd
}

private fun inflatePalmDoc(input: ByteArray, start: Int, end: Int, max: Int): ByteArray {
    val result = ByteArray(max)
    var read = start
    var written = 0
    fun push(byte: Int) { if (written < max) result[written++] = byte.toByte() }
    while (read < end && written < max) {
        when (val code = input[read++].toInt() and PALM_BYTE_MASK) {
            in 1..PALM_LITERAL_RANGE_END -> {
                check(read + code <= end)
                repeat(code) { push(input[read++].toInt()) }
            }
            in PALM_BACKREF_START..PALM_BACKREF_END -> {
                check(read < end)
                val pair = (code shl SHIFT_8) or (input[read++].toInt() and PALM_BYTE_MASK)
                val distance = (pair and PALM_DIST_MASK) shr PALM_DIST_SHIFT
                check(distance in 1..written)
                repeat((pair and PALM_LEN_MASK) + PALM_MIN_COPY_LEN) { push(result[written - distance].toInt()) }
            }
            in PALM_SPACE_PAIR_START..PALM_SPACE_PAIR_END -> {
                push(PALM_ASCII_SPACE)
                push(code xor PALM_BACKREF_START)
            }
            else -> push(code)
        }
    }
    return result.copyOf(written)
}
