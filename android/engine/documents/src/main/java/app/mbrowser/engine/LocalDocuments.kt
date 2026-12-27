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


internal const val PALM_CHUNK_CHARS = 24_000
internal const val DOC_SECTION_CHUNK_CHARS = 18_000
internal const val MAX_CELL_TEXT_CHARS = 16_000
internal const val MAX_SPREADSHEET_TOTAL_CHARS = 8 * 1024 * 1024
internal const val MAX_EXCEL_SHARED_STRINGS = 100_000
internal const val MAX_RTF_GROUP_DEPTH = 256
internal const val MAX_PACKAGED_ENTRIES = 8_000
internal const val MAX_ZIP_IMAGE_TOTAL_BYTES = 16 * 1024 * 1024
internal const val MAX_ZIP_IMAGES = 20
internal const val MIN_ZIP_IMAGE_BYTES = 64
internal const val MAX_ZIP_IMAGE_BYTES = 3 * 1024 * 1024
private const val UTF8_BOM_BYTES = 3
private const val UTF8_BOM_B0 = 0xEF
private const val UTF8_BOM_B1 = 0xBB
private const val UTF8_BOM_B2 = 0xBF
private const val UTF16_BOM_HI = 0xFF
private const val UTF16_BOM_LO = 0xFE
internal const val UTF32_BOM_BYTES = 4
internal const val UTF32_BYTE_3 = 3
internal const val HTML_META_CHARSET_PROBE_BYTES = 4096
internal const val EPUB_HEADING_MAX_CHARS = 100
internal const val MAX_EXCEL_COL_LETTERS = 4
internal const val EXCEL_ALPHABET = 26
internal const val LOCAL_DOC_HEX_RADIX = 16
internal const val RTF_HEX_TOKEN_STEP = 3
internal const val RTF_CP_CYRILLIC = 1251
internal const val RTF_CP_LATIN1 = 1252
internal const val RTF_CP_UTF8 = 65001
internal const val RTF_MAX_UC_SKIP = 8
internal const val RTF_SIGNED_U16_WRAP = 65536
internal const val RTF_MAX_CHAR_CODE = 65535
internal const val MOBI_HEADER_MIN_BYTES = 96
internal const val MOBI_RECORDS_COUNT_OFFSET = 76
internal const val MOBI_RECORDS_TABLE_OFFSET = 78
internal const val MOBI_RECORD_ENTRY_BYTES = 8
internal const val MOBI_HEADER_MIN_TRAIL = 16
internal const val MOBI_TARGET_LEN_OFFSET = 4
internal const val MOBI_DATA_RECORDS_OFFSET = 8
internal const val MOBI_RECORD_SIZE_OFFSET = 10
internal const val MOBI_DRM_OFFSET = 12
internal const val MOBI_MIN_RECORD_BUF = 4096
internal const val MOBI_ENCODING_CHECK_LEN = 32
internal const val MOBI_ENCODING_OFFSET = 28
internal const val MOBI_PLAIN_COMPRESSION = 1
internal const val MOBI_PALMDOC_COMPRESSION = 2
internal const val PALM_LITERAL_RANGE_END = 8
internal const val PALM_BACKREF_START = 0x80
internal const val PALM_BACKREF_END = 0xBF
internal const val PALM_BYTE_MASK = 255
internal const val PALM_DIST_MASK = 0x3FFF
internal const val PALM_DIST_SHIFT = 3
internal const val PALM_LEN_MASK = 7
internal const val PALM_MIN_COPY_LEN = 3
internal const val PALM_SPACE_PAIR_START = 0xC0
internal const val PALM_SPACE_PAIR_END = 0xFF
internal const val PALM_ASCII_SPACE = 32
internal const val SHIFT_8 = 8
internal const val SHIFT_16 = 16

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
    val isHtml = ext == "html" || ext == "htm" || ext == "xhtml" || ext == "mhtml" || ext == "mht"
    val text = if (isHtml) decodeHtmlBytes(bytes) else decodeText(bytes)
    return when (ext) {
        "csv", "tsv", "tab" -> {
            val (rows, truncated) = parseSeparatedRowsWithMeta(text, ext != "csv")
            LocalDocument(
                listOf(DocumentSection("", text, rows)),
                sourceText = text,
                format = DocumentFormat.SPREADSHEET,
                isTruncated = truncated,
            )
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

private val HTML_META_CHARSET_REGEX = Regex(
    """<meta\b[^>]*?(?:charset\s*=\s*["']?([a-zA-Z0-9._-]+)|content\s*=\s*["'][^"']*charset\s*=\s*([a-zA-Z0-9._-]+))""",
    RegexOption.IGNORE_CASE,
)

private fun decodeHtmlBytes(bytes: ByteArray): String {
    if (hasUnicodeBom(bytes)) return decodeText(bytes)
    val probe = String(bytes, 0, minOf(bytes.size, HTML_META_CHARSET_PROBE_BYTES), Charsets.ISO_8859_1)
    val declared = HTML_META_CHARSET_REGEX.find(probe)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.trim() }
    val charset = declared?.takeIf { it.isNotEmpty() }?.let { runCatching { Charset.forName(it) }.getOrNull() }
    return if (charset != null) String(bytes, charset).removePrefix("\uFEFF") else decodeText(bytes)
}

private fun hasUnicodeBom(bytes: ByteArray): Boolean = when {
    bytes.size >= UTF32_BOM_BYTES &&
        bytes[0] == UTF16_BOM_HI.toByte() && bytes[1] == UTF16_BOM_LO.toByte() &&
        bytes[2] == 0.toByte() && bytes[UTF32_BYTE_3] == 0.toByte() -> true
    bytes.size >= UTF32_BOM_BYTES &&
        bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
        bytes[2] == UTF16_BOM_LO.toByte() && bytes[UTF32_BYTE_3] == UTF16_BOM_HI.toByte() -> true
    bytes.size >= 2 && bytes[0] == UTF16_BOM_HI.toByte() && bytes[1] == UTF16_BOM_LO.toByte() -> true
    bytes.size >= 2 && bytes[0] == UTF16_BOM_LO.toByte() && bytes[1] == UTF16_BOM_HI.toByte() -> true
    bytes.size >= UTF8_BOM_BYTES &&
        bytes[0] == UTF8_BOM_B0.toByte() && bytes[1] == UTF8_BOM_B1.toByte() && bytes[2] == UTF8_BOM_B2.toByte() -> true
    else -> false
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
    bytes.size >= UTF32_BOM_BYTES &&
        bytes[0] == UTF16_BOM_HI.toByte() && bytes[1] == UTF16_BOM_LO.toByte() &&
        bytes[2] == 0.toByte() && bytes[UTF32_BYTE_3] == 0.toByte() ->
        String(bytes, UTF32_BOM_BYTES, bytes.size - UTF32_BOM_BYTES, Charset.forName("UTF-32LE"))
    bytes.size >= UTF32_BOM_BYTES &&
        bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
        bytes[2] == UTF16_BOM_LO.toByte() && bytes[UTF32_BYTE_3] == UTF16_BOM_HI.toByte() ->
        String(bytes, UTF32_BOM_BYTES, bytes.size - UTF32_BOM_BYTES, Charset.forName("UTF-32BE"))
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
    var truncated: Boolean = false,
) {
    fun finishCell() {
        if (row.size < MAX_COLUMNS) {
            row.add(cell.toString())
        } else {
            truncated = true
        }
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
                if (cell.length < MAX_CELL_TEXT_CHARS) cell.append('"') else truncated = true
                return position + 1
            }
            char == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            char == separator && !quoted -> finishCell()
            (char == '\n' || char == '\r') && !quoted -> {
                finishRow()
                if (char == '\r' && nextChar == '\n') return position + 1
            }
            else -> if (cell.length < MAX_CELL_TEXT_CHARS) cell.append(char) else truncated = true
        }
        return position
    }
}

fun parseSeparatedRows(text: String, tabSeparated: Boolean): List<List<String>> =
    parseSeparatedRowsWithMeta(text, tabSeparated).first

private fun parseSeparatedRowsWithMeta(text: String, tabSeparated: Boolean): Pair<List<List<String>>, Boolean> {
    val separator = if (tabSeparated) '\t' else detectCsvDelimiter(text)
    val st = SeparatedParserState()
    var position = 0
    while (position < text.length && st.result.size < MAX_ROWS) {
        val ch = text[position++]
        position = st.stepChar(ch, text.getOrNull(position), separator, position)
    }
    if (st.result.size < MAX_ROWS && st.pendingRow) st.finishRow()
    else if (position < text.length || st.pendingRow) st.truncated = true
    return st.result to st.truncated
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
    "xlsx", "xlsm", "xltx", "xltm" -> {
        val (sections, truncated, hasUnsupported) = excelSectionsWithMeta(entries)
        LocalDocument(
            sections,
            simplified = true,
            format = DocumentFormat.SPREADSHEET,
            isTruncated = truncated,
            hasUnsupportedFeatures = hasUnsupported,
        )
    }
    "pptx", "pptm", "ppsx", "ppsm" ->
        LocalDocument(slideSections(entries), simplified = true, format = DocumentFormat.PRESENTATION, images = images)
    "odt", "ods", "odp" -> {
        val (sections, truncated, hasUnsupported) = odfSectionsWithMeta(
            entries["content.xml"] ?: error(docStr(R.string.doc_doc_no_odf, "OpenDocument content not found")),
            ext,
            entries,
        )
        LocalDocument(
            sections,
            simplified = true,
            format = classifyDocumentFormat(ext),
            images = images,
            isTruncated = truncated,
            hasUnsupportedFeatures = hasUnsupported,
        )
    }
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

internal fun StringBuilder.appendClamped(chunk: String, maxChars: Int): Boolean {
    val room = maxChars - length
    if (room <= 0) return true
    append(chunk, 0, minOf(chunk.length, room))
    return chunk.length > room
}

internal fun paragraphText(
    data: ByteArray,
    paragraphs: Set<String>,
    textual: Set<String>? = null,
    breaks: Set<String> = emptySet(),
    skipSubtrees: Set<String> = emptySet(),
): String = buildString {
        var inText = 0
        var skippedDepth = 0
        elements(data) { tag, event ->
            if (length < MAX_TEXT) when (event) {
                XmlPullParser.START_TAG -> {
                    if (skippedDepth > 0 || tag.name in skipSubtrees) {
                        skippedDepth++
                    } else {
                        if (textual?.contains(tag.name) == true) inText++
                        if (tag.name in breaks) append(if (tag.name == "tab") '\t' else '\n')
                    }
                }
                XmlPullParser.TEXT -> if (skippedDepth == 0 && (textual == null || inText > 0)) {
                    appendClamped(tag.text, MAX_TEXT)
                }
                XmlPullParser.END_TAG -> {
                    if (skippedDepth > 0) {
                        skippedDepth--
                    } else {
                        if (textual?.contains(tag.name) == true) inText--
                        if (tag.name in paragraphs) append('\n')
                    }
                }
            }
        }
    }.trim()

private const val PERCENT_ENCODED_TAIL_LEN = 2

private fun encodeRelativePackageTarget(target: String): String = buildString(target.length) {
    var i = 0
    while (i < target.length) {
        val ch = target[i]
        when {
            ch == ' ' -> append("%20")
            ch == '[' -> append("%5B")
            ch == ']' -> append("%5D")
            ch == '%' -> {
                val isEncoded = i + PERCENT_ENCODED_TAIL_LEN < target.length &&
                    target[i + 1].isHexDigit() &&
                    target[i + PERCENT_ENCODED_TAIL_LEN].isHexDigit()
                append(if (isEncoded) "%" else "%25")
            }
            else -> append(ch)
        }
        i++
    }
}

internal fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

internal fun packagePath(base: String, target: String): String? = runCatching {
    URI(null, null, "/$base", null).resolve(encodeRelativePackageTarget(target)).normalize()
        .takeIf { !it.isAbsolute && it.authority == null }
        ?.path?.removePrefix("/")?.takeUnless { it.startsWith("../") }
}.getOrNull()

internal fun relations(entries: Map<String, ByteArray>, packageFile: String): Map<String, String> = buildMap {
    val parent = packageFile.substringBeforeLast('/')
    val name = packageFile.substringAfterLast('/')
    val data = entries["$parent/_rels/$name.rels"] ?: return@buildMap
    elements(data) { tag, event ->
        if (event == XmlPullParser.START_TAG &&
            tag.name == "Relationship" &&
            !tag.attr("TargetMode").equals("External", ignoreCase = true)
        ) {
            val id = tag.attr("Id")
            val path = tag.attr("Target")?.let { packagePath(packageFile, it) }
            if (id != null && path != null) put(id, path)
        }
    }
}

