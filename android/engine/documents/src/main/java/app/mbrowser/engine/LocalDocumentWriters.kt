package app.mbrowser.engine

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import app.mbrowser.engine.documents.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin writers & exporters for CSV/TSV (RFC 4180), OOXML (.docx, .xlsx, .pptx),
 * and paged A4 PDF export via Android PdfDocument.
 */
object LocalDocumentWriters {
    private const val MAX_SHEET_NAME_CHARS = 31
    private const val MAX_SAFE_INT_DIGITS = 15
    private const val PPT_FIRST_SLIDE_ID = 256
    private const val PDF_LINE_TOP_OFFSET_PT = 16f
    private const val PDF_TITLE_MAX_CHARS = 80
    private const val PDF_TITLE_ADVANCE_PT = 24f
    private const val PDF_LINE_ADVANCE_PT = 15f
    private const val PDF_MAX_EXPORT_PAGES = 200
    private const val EXCEL_ALPHABET_SIZE = 26
    private const val XML_ESCAPE_EXTRA_CAPACITY = 12
    private const val MIN_XML_CONTROL_CODE = 0x20
    private const val SURROGATE_START = 0xD800
    private const val SURROGATE_END = 0xDFFF
    private val NUMERIC_CELL_REGEX = Regex("""-?\d+(\.\d+)?""")
    private val FORMULA_INJECTION_PREFIXES = setOf('=', '+', '-', '@', '\t', '\r')
    private val INVALID_SHEET_NAME_CHARS = Regex("""[\\/?*\[\]:]""")

    private fun neutralizeFormulaInjection(cell: String): String {
        val trimmed = cell.trimStart(' ')
        val isDangerous = cell.firstOrNull() in FORMULA_INJECTION_PREFIXES ||
            trimmed.firstOrNull() in FORMULA_INJECTION_PREFIXES
        return if (isDangerous) "'$cell" else cell
    }

    fun serializeSeparatedRows(rows: List<List<String>>, tsv: Boolean = false): String {
        val sep = if (tsv) '\t' else ','
        return rows.joinToString("\n") { row ->
            row.joinToString(sep.toString()) { rawCell ->
                val cell = neutralizeFormulaInjection(rawCell)
                if (!tsv) {
                    val needsQuote = cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
                    if (needsQuote) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
                } else {
                    cell.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
                }
            }
        }
    }

    fun writeDocxBytes(sections: List<DocumentSection>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            zip.putTextEntry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""
            )
            zip.putTextEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
            )
            val paragraphs = buildString {
                for (section in sections) {
                    if (section.title.isNotBlank()) {
                        append(
                            """<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>""" +
                                """<w:r><w:rPr><w:b/><w:sz w:val="32"/></w:rPr><w:t xml:space="preserve">""",
                        )
                        append(xmlEscape(section.title))
                        append("</w:t></w:r></w:p>")
                    }
                    val lines = section.text.lineSequence().toList()
                    for (line in lines) {
                        append("<w:p><w:r><w:t xml:space=\"preserve\">")
                        append(xmlEscape(line))
                        append("</w:t></w:r></w:p>")
                    }
                }
            }
            zip.putTextEntry(
                "word/document.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
    $paragraphs
    <w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr>
  </w:body>
</w:document>"""
            )
        }
        return bos.toByteArray()
    }

    fun writeXlsxBytes(sheets: List<DocumentSection>): ByteArray {
        val defaultSheetTitle = docStr(R.string.doc_doc_sheet_num, "Sheet %1\$d", 1)
        val safeSheets = sheets.ifEmpty { listOf(DocumentSection(defaultSheetTitle, rows = listOf(listOf("")))) }
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            val sheetOverrides = safeSheets.indices.joinToString("\n") { idx ->
                """  <Override PartName="/xl/worksheets/sheet${idx + 1}.xml" """ +
                    """ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
            }
            writeXlsxManifestEntries(zip, safeSheets, sheetOverrides)
            writeXlsxWorksheets(zip, safeSheets)
        }
        return bos.toByteArray()
    }

    private fun writeXlsxManifestEntries(
        zip: ZipOutputStream,
        safeSheets: List<DocumentSection>,
        sheetOverrides: String,
    ) {
        zip.putTextEntry(
            "[Content_Types].xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
$sheetOverrides
</Types>""",
        )
        zip.putTextEntry(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>""",
        )
        val usedNames = mutableSetOf<String>()
        val wbSheets = safeSheets.mapIndexed { idx, s ->
            val fallbackSheet = docStr(R.string.doc_doc_sheet_num, "Sheet %1\$d", idx + 1)
            val base = s.title.ifBlank { fallbackSheet }.replace(INVALID_SHEET_NAME_CHARS, " ").trim().ifBlank { fallbackSheet }
            val unique = uniqueSheetName(base, usedNames)
            """    <sheet name="${xmlEscape(unique)}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>"""
        }.joinToString("\n")
        zip.putTextEntry(
            "xl/workbook.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
$wbSheets
  </sheets>
</workbook>""",
        )
        val wbRels = safeSheets.indices.joinToString("\n") { idx ->
            """  <Relationship Id="rId${idx + 1}" """ +
                """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${idx + 1}.xml"/>"""
        }
        zip.putTextEntry(
            "xl/_rels/workbook.xml.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$wbRels
</Relationships>""",
        )
    }

    private fun uniqueSheetName(base: String, usedLower: MutableSet<String>): String {
        var candidate = truncateWithoutSplittingSurrogate(base, MAX_SHEET_NAME_CHARS)
        if (usedLower.add(candidate.lowercase())) return candidate
        var suffixNum = 2
        while (true) {
            val suffix = " ($suffixNum)"
            val truncatedBase = truncateWithoutSplittingSurrogate(base, MAX_SHEET_NAME_CHARS - suffix.length)
            candidate = truncatedBase + suffix
            if (usedLower.add(candidate.lowercase())) return candidate
            suffixNum++
        }
    }

    private fun truncateWithoutSplittingSurrogate(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars.coerceAtLeast(0)
        if (end > 0 && end < text.length && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end)
    }

    private fun isSafeExcelNumber(raw: String): Boolean {
        if (!NUMERIC_CELL_REGEX.matches(raw)) return false
        val unsigned = raw.removePrefix("-")
        val intPart = unsigned.substringBefore('.')
        if (intPart.length > 1 && intPart.startsWith('0')) return false
        val sigDigits = unsigned.replace(".", "").trimStart('0').length
        return sigDigits <= MAX_SAFE_INT_DIGITS
    }

    private fun writeXlsxWorksheets(zip: ZipOutputStream, safeSheets: List<DocumentSection>) {
        safeSheets.forEachIndexed { idx, sheet ->
            val sheetRowsXml = buildString {
                sheet.rows.forEachIndexed { rIdx, row ->
                    val rowNum = rIdx + 1
                    append("""    <row r="$rowNum">""")
                    row.forEachIndexed { cIdx, cellVal ->
                        val ref = "${columnLetters(cIdx)}$rowNum"
                        val trimmed = cellVal.trim()
                        val num = trimmed.takeIf(::isSafeExcelNumber)
                        if (num != null) {
                            append("""<c r="$ref"><v>$num</v></c>""")
                        } else {
                            append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${xmlEscape(cellVal)}</t></is></c>""")
                        }
                    }
                    append("</row>\n")
                }
            }
            zip.putTextEntry(
                "xl/worksheets/sheet${idx + 1}.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetData>
$sheetRowsXml
  </sheetData>
</worksheet>""",
            )
        }
    }

    fun writePptxBytes(slides: List<DocumentSection>): ByteArray {
        val defaultSlideTitle = docStr(R.string.doc_doc_slide_num, "Slide %1\$d", 1)
        val safeSlides = slides.ifEmpty { listOf(DocumentSection(defaultSlideTitle, "")) }
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zip ->
            writePptxManifestEntries(zip, safeSlides)
            writePptxSlides(zip, safeSlides)
        }
        return bos.toByteArray()
    }

    private fun writePptxManifestEntries(zip: ZipOutputStream, safeSlides: List<DocumentSection>) {
        val overrides = safeSlides.indices.joinToString("\n") { idx ->
            """  <Override PartName="/ppt/slides/slide${idx + 1}.xml" """ +
                """ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>"""
        }
        zip.putTextEntry(
            "[Content_Types].xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
$overrides
</Types>""",
        )
        zip.putTextEntry(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>""",
        )
        val sldIds = safeSlides.indices.joinToString("\n") { idx ->
            """    <p:sldId id="${PPT_FIRST_SLIDE_ID + idx}" r:id="rId${idx + 1}"/>"""
        }
        zip.putTextEntry(
            "ppt/presentation.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <p:sldIdLst>
$sldIds
  </p:sldIdLst>
  <p:sldSz cx="12192000" cy="6858000" type="screen16x9"/>
  <p:notesSz cx="6858000" cy="9144000"/>
</p:presentation>""",
        )
        val presRels = safeSlides.indices.joinToString("\n") { idx ->
            """  <Relationship Id="rId${idx + 1}" """ +
                """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide${idx + 1}.xml"/>"""
        }
        zip.putTextEntry(
            "ppt/_rels/presentation.xml.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$presRels
</Relationships>""",
        )
    }

    private fun writePptxSlides(zip: ZipOutputStream, safeSlides: List<DocumentSection>) {
        safeSlides.forEachIndexed { idx, slide ->
            val titleText = slide.title.ifBlank { docStr(R.string.doc_doc_slide_num, "Slide %1\$d", idx + 1) }
            val runLang = if (AppLocaleManager.isRussian()) "ru-RU" else "en-US"
            val bodyParas = slide.text.lineSequence()
                .filter { it.isNotBlank() }
                .joinToString("") { line ->
                    """<a:p><a:r><a:rPr lang="$runLang" sz="2000"/><a:t>${xmlEscape(line)}</a:t></a:r></a:p>"""
                }
                .ifBlank { "<a:p><a:endParaRPr/></a:p>" }
            zip.putTextEntry(
                "ppt/slides/slide${idx + 1}.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
  <p:cSld>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr/>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="609600" y="381000"/><a:ext cx="10972800" cy="914400"/></a:xfrm></p:spPr>
        <p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="$runLang" sz="3200" b="1"/><a:t>${xmlEscape(titleText)}</a:t></a:r></a:p></p:txBody>
      </p:sp>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="3" name="Content"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="609600" y="1524000"/><a:ext cx="10972800" cy="4800000"/></a:xfrm></p:spPr>
        <p:txBody><a:bodyPr/><a:lstStyle/>$bodyParas</p:txBody>
      </p:sp>
                  </p:spTree>
                </p:cSld>
              </p:sld>"""
            )
        }
    }

    fun exportTextDocumentToPdf(outFile: File, title: String, contentText: String): File {
        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 42f
        val maxWidth = pageWidth - margin * 2

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.DKGRAY
            textSize = 10.5f
            typeface = Typeface.DEFAULT
        }

        val wrapped = wrapLinesForPaint(contentText, bodyPaint, maxWidth)
        try {
            var pageNum = 1
            var lineIdx = 0
            while ((lineIdx < wrapped.size || pageNum == 1) && pageNum <= PDF_MAX_EXPORT_PAGES) {
                val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
                val page = doc.startPage(info)
                val canvas = page.canvas
                canvas.drawColor(android.graphics.Color.WHITE)
                var y = margin + PDF_LINE_TOP_OFFSET_PT
                if (pageNum == 1 && title.isNotBlank()) {
                    canvas.drawText(title.take(PDF_TITLE_MAX_CHARS), margin, y, titlePaint)
                    y += PDF_TITLE_ADVANCE_PT
                }
                while (lineIdx < wrapped.size && y <= pageHeight - margin) {
                    canvas.drawText(wrapped[lineIdx], margin, y, bodyPaint)
                    y += PDF_LINE_ADVANCE_PT
                    lineIdx++
                }
                doc.finishPage(page)
                pageNum++
                if (lineIdx >= wrapped.size) break
            }
            writeFileAtomically(outFile) { doc.writeTo(it) }
        } finally {
            doc.close()
        }
        return outFile
    }

    private fun wrapLinesForPaint(text: String, paint: Paint, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in text.lineSequence()) {
            if (rawLine.isEmpty()) {
                out += ""
                continue
            }
            var start = 0
            while (start < rawLine.length) {
                val count = paint.breakText(rawLine, start, rawLine.length, true, maxWidth, null).coerceAtLeast(1)
                var end = start + count
                if (end < rawLine.length) {
                    val lastSpace = rawLine.lastIndexOf(' ', end - 1)
                    if (lastSpace > start + count / 2) end = lastSpace + 1
                }
                out += rawLine.substring(start, end).trimEnd()
                start = end
            }
        }
        return out
    }

    fun columnLetters(zeroBasedIndex: Int): String {
        var idx = zeroBasedIndex + 1
        val sb = StringBuilder()
        while (idx > 0) {
            val rem = (idx - 1) % EXCEL_ALPHABET_SIZE
            sb.insert(0, ('A'.code + rem).toChar())
            idx = (idx - 1) / EXCEL_ALPHABET_SIZE
        }
        return sb.toString()
    }

    private fun ZipOutputStream.putTextEntry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun xmlEscape(text: String): String = buildString(text.length + XML_ESCAPE_EXTRA_CAPACITY) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> if (isValidXmlChar(ch)) append(ch)
            }
        }
    }

    private fun isValidXmlChar(ch: Char): Boolean {
        val code = ch.code
        if (code in SURROGATE_START..SURROGATE_END) return false
        return code >= MIN_XML_CONTROL_CODE || ch == '\t' || ch == '\n' || ch == '\r'
    }
}
