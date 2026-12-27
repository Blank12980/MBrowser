package app.mbrowser.engine

import app.mbrowser.engine.documents.R
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

private data class SharedStringsResult(val strings: List<String>, val truncated: Boolean)

private class SharedStringsParser {
    val strings = mutableListOf<String>()
    private val entry = StringBuilder()
    private var inText = false
    private var phoneticDepth = 0
    private var totalChars = 0
    var truncated = false

    fun onEvent(tag: XmlPullParser, event: Int) {
        when (event) {
            XmlPullParser.START_TAG -> onStart(tag.name)
            XmlPullParser.TEXT -> if (inText && phoneticDepth == 0 && entry.appendClamped(tag.text, MAX_CELL_TEXT_CHARS)) {
                truncated = true
            }
            XmlPullParser.END_TAG -> onEnd(tag.name)
        }
    }

    private fun onStart(name: String) {
        when (name) {
            "si" -> {
                entry.clear()
                phoneticDepth = 0
            }
            "rPh" -> phoneticDepth++
            "t" -> if (phoneticDepth == 0) inText = true
        }
    }

    private fun onEnd(name: String) {
        when (name) {
            "rPh" -> if (phoneticDepth > 0) phoneticDepth--
            "t" -> inText = false
            "si" -> commitEntry()
        }
    }

    private fun commitEntry() {
        val fits = strings.size < MAX_EXCEL_SHARED_STRINGS && totalChars + entry.length <= MAX_SPREADSHEET_TOTAL_CHARS
        if (fits) {
            val str = entry.toString()
            strings.add(str)
            totalChars += str.length
        } else {
            truncated = true
        }
    }
}

private fun readExcelSharedStrings(entries: Map<String, ByteArray>): SharedStringsResult {
    val data = entries["xl/sharedStrings.xml"] ?: return SharedStringsResult(emptyList(), false)
    val parser = SharedStringsParser()
    elements(data) { tag, event -> parser.onEvent(tag, event) }
    return SharedStringsResult(parser.strings, parser.truncated)
}

internal fun excelSectionsWithMeta(entries: Map<String, ByteArray>): Triple<List<DocumentSection>, Boolean, Boolean> {
    val (strings, sharedTruncated) = readExcelSharedStrings(entries)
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
    var truncated = sharedTruncated
    var hasUnsupported = entries.keys.any {
        it.startsWith("xl/charts/") || it.startsWith("xl/drawings/") || it.startsWith("xl/media/") || it == "xl/styles.xml"
    }
    var remainingChars = MAX_SPREADSHEET_TOTAL_CHARS
    val sections = sheets.mapNotNull { (name, path) ->
        entries[path]?.let {
            val parsed = parseExcelWorksheet(name, it, strings, remainingChars)
            remainingChars = (remainingChars - parsed.charsUsed).coerceAtLeast(0)
            if (parsed.truncated) truncated = true
            if (parsed.hasFormulas) hasUnsupported = true
            parsed.section
        }
    }
    return Triple(sections, truncated, hasUnsupported)
}

private data class ParsedSheetResult(
    val section: DocumentSection,
    val charsUsed: Int,
    val truncated: Boolean,
    val hasFormulas: Boolean,
)

private class WorksheetParser(
    private val strings: List<String>,
    private val charBudget: Int,
) {
    val rows = mutableListOf<List<String>>()
    private var row = mutableListOf<String>()
    private var cellType = ""
    private var cellColumn = 0
    private var reading = false
    private val value = StringBuilder()
    private val formula = StringBuilder()
    private var inFormula = false
    var charsUsed = 0
    var truncated = false
    var hasFormulas = false

    fun onEvent(tag: XmlPullParser, event: Int) {
        when (event) {
            XmlPullParser.START_TAG -> onStart(tag)
            XmlPullParser.TEXT -> onText(tag.text)
            XmlPullParser.END_TAG -> onEnd(tag.name)
        }
    }

    private fun onStart(tag: XmlPullParser) {
        when (tag.name) {
            "row" -> beginRow(tag)
            "c" -> beginCell(tag)
            "f" -> {
                inFormula = true
                hasFormulas = true
            }
            "v", "t" -> reading = true
        }
    }

    private fun beginRow(tag: XmlPullParser) {
        if (rows.size >= MAX_ROWS) {
            truncated = true
            return
        }
        row = mutableListOf()
        val offset = (tag.attr("r")?.toIntOrNull() ?: rows.size + 1) - 1
        if (offset >= MAX_ROWS) truncated = true
        repeat((offset - rows.size).coerceIn(0, MAX_ROWS - rows.size - 1)) { rows.add(emptyList()) }
    }

    private fun beginCell(tag: XmlPullParser) {
        cellType = tag.attr("t").orEmpty()
        val ref = tag.attr("r").orEmpty().takeWhile { it in 'A'..'Z' }.take(MAX_EXCEL_COL_LETTERS)
        cellColumn = if (ref.isEmpty()) row.size else ref.fold(0) { col, ch -> col * EXCEL_ALPHABET + (ch - 'A' + 1) } - 1
        value.clear()
        formula.clear()
    }

    private fun onText(chunk: String) {
        when {
            reading -> if (value.appendClamped(chunk, MAX_CELL_TEXT_CHARS)) truncated = true
            inFormula -> if (formula.appendClamped(chunk, MAX_CELL_TEXT_CHARS)) truncated = true
        }
    }

    private fun onEnd(name: String) {
        when (name) {
            "f" -> inFormula = false
            "v", "t" -> reading = false
            "c" -> finishCell()
            "row" -> if (rows.size < MAX_ROWS) rows.add(row)
        }
    }

    private fun finishCell() {
        if (rows.size >= MAX_ROWS) return
        if (cellColumn !in 0 until MAX_COLUMNS) {
            truncated = true
            return
        }
        while (row.size <= cellColumn) row.add("")
        val raw = value.toString()
        val resolved = when (cellType) {
            "s" -> raw.toIntOrNull()?.let(strings::getOrNull).orEmpty()
            "b" -> if (raw == "1") "TRUE" else "FALSE"
            else -> raw.ifEmpty { if (formula.isNotEmpty()) "=$formula" else "" }
        }.take(MAX_CELL_TEXT_CHARS)
        val room = charBudget - charsUsed
        if (room <= 0) {
            truncated = true
            row[cellColumn] = ""
        } else {
            val clamped = if (resolved.length > room) {
                truncated = true
                resolved.take(room)
            } else resolved
            row[cellColumn] = clamped
            charsUsed += clamped.length
        }
    }
}

private fun parseExcelWorksheet(
    name: String,
    data: ByteArray,
    strings: List<String>,
    charBudget: Int,
): ParsedSheetResult {
    val parser = WorksheetParser(strings, charBudget)
    elements(data) { tag, event -> parser.onEvent(tag, event) }
    return ParsedSheetResult(DocumentSection(name, rows = parser.rows), parser.charsUsed, parser.truncated, parser.hasFormulas)
}

internal fun slideSections(entries: Map<String, ByteArray>): List<DocumentSection> {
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

internal fun epubSections(entries: Map<String, ByteArray>): List<DocumentSection> {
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

internal val rtfIgnoredDestinations = setOf(
    "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "fldinst",
    "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf", "footnote",
    "listtable", "listoverridetable", "rsidtbl", "generator", "operator", "xmlnstbl",
    "themedata", "colorschememapping", "datastore", "latentstyles", "pgdsctbl", "revtbl",
    "mmathpr", "comment", "annotation", "atnid", "atnauthor", "bkmkstart", "bkmkend",
    "filetbl", "panose", "fontemb", "falt", "defchp", "defpap", "shp", "shppict", "nonshppict",
    "objdata", "objclass",
)

