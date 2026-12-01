package app.mbrowser.engine

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream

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
        uri != null -> checkNotNull(context.contentResolver.openInputStream(uri)) { "Файл недоступен" }
        else -> error("Файл недоступен")
    }

    companion object {
        fun blank(name: String, initialText: String = ""): LocalDocumentSource = LocalDocumentSource(
            name = name,
            bytes = initialText.toByteArray(Charsets.UTF_8),
            startInEditMode = true,
        )
    }
}

data class DocumentSection(val title: String, val text: String = "", val rows: List<List<String>> = emptyList())

data class DocumentImage(
    val id: String,
    val bytes: ByteArray,
    val caption: String = "",
)

enum class DocumentFormat(val label: String) {
    PDF("PDF"),
    MARKDOWN("Markdown"),
    CODE("Код"),
    JSON("JSON"),
    HTML("HTML"),
    SPREADSHEET("Таблица"),
    WORD_DOC("Документ"),
    PRESENTATION("Презентация"),
    BOOK("Книга"),
    PLAIN_TEXT("Текст"),
}

data class LocalDocument(
    val sections: List<DocumentSection>,
    val sourceText: String? = null,
    val markdown: Boolean = false,
    val simplified: Boolean = false,
    val format: DocumentFormat = DocumentFormat.PLAIN_TEXT,
    val images: List<DocumentImage> = emptyList(),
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
    "kt", "js", "ts", "css", "rs", "py", "csv", "tsv", "tab", "html", "htm", "xhtml", "sql", "sh",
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

internal fun InputStream.readBounded(maxBytes: Int): ByteArray {
    val data = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val read = read(buffer, 0, minOf(buffer.size, maxBytes - data.size() + 1))
        if (read < 0) return data.toByteArray()
        check(read <= maxBytes - data.size()) { "Файл превышает лимит встроенного просмотра" }
        data.write(buffer, 0, read)
    }
}

private val invisibleHtml = Regex("""(?is)<(script|style|head|noscript|svg|iframe)\b[^>]*>.*?</\1\s*>""")

internal fun readableHtmlText(html: String): String =
    Html.fromHtml(html.replace(invisibleHtml, ""), Html.FROM_HTML_MODE_COMPACT)
        .toString().trim()

private val codeHighlightExtensions = setOf(
    "xml", "yaml", "yml", "toml", "ini", "kt", "js", "ts", "css", "rs", "py", "sql", "sh",
    "java", "c", "h", "cpp", "hpp", "go", "rb", "php", "swift", "properties", "cfg", "conf", "diff", "patch",
)

internal fun classifyDocumentFormat(ext: String): DocumentFormat = when (ext.lowercase(Locale.ROOT)) {
    "pdf" -> DocumentFormat.PDF
    "md", "mdown", "markdown", "mdx" -> DocumentFormat.MARKDOWN
    "json" -> DocumentFormat.JSON
    "html", "htm", "xhtml" -> DocumentFormat.HTML
    "csv", "tsv", "tab", "xlsx", "xlsm", "xltx", "xltm", "ods" -> DocumentFormat.SPREADSHEET
    "docx", "docm", "dotx", "dotm", "odt", "rtf" -> DocumentFormat.WORD_DOC
    "pptx", "pptm", "ppsx", "ppsm", "odp" -> DocumentFormat.PRESENTATION
    "epub", "fb2", "fbz", "zip", "mobi", "prc", "azw", "azw3" -> DocumentFormat.BOOK
    in codeHighlightExtensions -> DocumentFormat.CODE
    else -> DocumentFormat.PLAIN_TEXT
}

internal fun readLocalDocument(context: Context, source: LocalDocumentSource): LocalDocument {
    val ext = source.extension
    val format = classifyDocumentFormat(ext)
    return source.open(context).use { input ->
        when {
            ext in textExtensions -> {
                val text = decodeText(input.readBounded(MAX_TEXT))
                when (ext) {
                    "csv", "tsv", "tab" -> {
                        val rows = parseSeparatedRows(text, ext != "csv")
                        LocalDocument(listOf(DocumentSection("", text, rows)), sourceText = text, format = DocumentFormat.SPREADSHEET)
                    }
                    "html", "htm", "xhtml" -> {
                        val rendered = readableHtmlText(text).ifBlank { text }
                        LocalDocument(listOf(DocumentSection("", rendered)), sourceText = text, simplified = true, format = DocumentFormat.HTML)
                    }
                    else -> LocalDocument(
                        listOf(DocumentSection("", text)),
                        sourceText = text,
                        markdown = ext in setOf("md", "mdown", "markdown", "mdx"),
                        format = format,
                    )
                }
            }
            ext == "rtf" -> LocalDocument(
                listOf(DocumentSection("", readRtfText(input.readBounded(MAX_TEXT)))),
                simplified = true,
                format = DocumentFormat.WORD_DOC,
            )
            ext == "fb2" -> {
                val raw = input.readBounded(MAX_ENTRY)
                LocalDocument(fb2(raw), format = DocumentFormat.BOOK, images = extractFb2Images(raw))
            }
            ext in setOf("mobi", "prc", "azw", "azw3") -> {
                val text = readPalmBook(input.readBounded(MAX_ARCHIVE_PREVIEW))
                LocalDocument(
                    text.chunked(24_000).mapIndexed { i, part -> DocumentSection("Раздел ${i + 1}", part) },
                    simplified = true,
                    format = DocumentFormat.BOOK,
                )
            }
            ext in documentExtensions || source.name.endsWith(".fb2.zip", true) -> readPackaged(input, ext)
            else -> error("Формат файла не поддерживается")
        }.also { check(it.sections.isNotEmpty()) { "В файле нет доступного для просмотра содержимого" } }
    }
}

private fun decodeText(bytes: ByteArray): String = when {
    bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> bytes.toString(Charsets.UTF_16LE).removePrefix("\uFEFF")
    bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> bytes.toString(Charsets.UTF_16BE).removePrefix("\uFEFF")
    else -> runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }
        .getOrElse { bytes.toString(Charset.forName("windows-1251")) }
}

internal fun parseSeparatedRows(text: String, tabSeparated: Boolean): List<List<String>> {
    var commas = 0
    var semicolons = 0
    var insideQuotes = false
    if (!tabSeparated) {
        for (char in text) {
            if (char == '"') insideQuotes = !insideQuotes
            if (!insideQuotes) {
                if (char == '\n' || char == '\r') break
                if (char == ',') commas++
                if (char == ';') semicolons++
            }
        }
    }
    val separator = if (tabSeparated) '\t' else if (semicolons > commas) ';' else ','
    val result = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var position = 0
    var pendingRow = false
    fun finishCell() {
        if (row.size < MAX_COLUMNS) row.add(cell.toString())
        cell.clear()
    }
    while (position < text.length && result.size < MAX_ROWS) {
        val char = text[position++]
        pendingRow = true
        when {
            char == '"' && quoted && text.getOrNull(position) == '"' -> { cell.append('"'); position++ }
            char == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            char == separator && !quoted -> finishCell()
            (char == '\n' || char == '\r') && !quoted -> {
                if (char == '\r' && text.getOrNull(position) == '\n') position++
                finishCell()
                result.add(row)
                row = mutableListOf()
                pendingRow = false
            }
            else -> if (cell.length < 16_000) cell.append(char)
        }
    }
    if (result.size < MAX_ROWS && pendingRow) {
        finishCell()
        result.add(row)
    }
    return result
}

private fun readPackaged(input: InputStream, ext: String): LocalDocument {
    val entries = linkedMapOf<String, ByteArray>()
    val images = mutableListOf<DocumentImage>()
    var remaining = MAX_ARCHIVE_PREVIEW
    var remainingImageBytes = 16 * 1024 * 1024
    val imageExts = setOf("png", "jpg", "jpeg", "webp")
    ZipInputStream(input).use { zip ->
        var count = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            check(++count <= 8_000) { "В документе слишком много вложений" }
            val key = entry.name.replace('\\', '/').trimStart('/')
            // Skipped entries must also be bounded because ZipInputStream decompresses them.
            val data = zip.readBounded(minOf(remaining, MAX_ENTRY))
            remaining -= data.size
            val entryExt = key.substringAfterLast('.', "").lowercase()
            if (!entry.isDirectory) {
                if (entryExt in setOf("xml", "rels", "opf", "xhtml", "html", "htm", "fb2")) {
                    entries[key] = data
                } else if (entryExt in imageExts && images.size < 20 && data.size in 64..(3 * 1024 * 1024) && remainingImageBytes >= data.size) {
                    remainingImageBytes -= data.size
                    images += DocumentImage(id = key.substringAfterLast('/'), bytes = data, caption = key.substringAfterLast('/'))
                }
            }
            zip.closeEntry()
        }
    }
    return when (ext) {
        "docx", "docm", "dotx", "dotm" -> {
            val main = entries["word/document.xml"] ?: error("Не найдено содержимое документа Word")
            val sections = paragraphText(main, setOf("p"), textual = setOf("t"), breaks = setOf("tab", "br"))
                .chunked(18_000).map { DocumentSection("", it) }
            LocalDocument(sections, simplified = true, format = DocumentFormat.WORD_DOC, images = images)
        }
        "xlsx", "xlsm", "xltx", "xltm" -> LocalDocument(excelSections(entries), simplified = true, format = DocumentFormat.SPREADSHEET)
        "pptx", "pptm", "ppsx", "ppsm" -> LocalDocument(slideSections(entries), simplified = true, format = DocumentFormat.PRESENTATION, images = images)
        "odt", "ods", "odp" -> LocalDocument(
            odfSections(entries["content.xml"] ?: error("Не найдено содержимое OpenDocument"), ext),
            simplified = true,
            format = classifyDocumentFormat(ext),
            images = images,
        )
        "epub" -> LocalDocument(epubSections(entries), format = DocumentFormat.BOOK, images = images)
        "fbz", "zip" -> {
            val rawFb2 = entries.entries.firstOrNull { it.key.endsWith(".fb2", true) }?.value
                ?: error("В архиве отсутствует книга FB2")
            LocalDocument(fb2(rawFb2), format = DocumentFormat.BOOK, images = (extractFb2Images(rawFb2) + images).take(20))
        }
        else -> error("Формат файла не поддерживается")
    }
}

private val fb2BinaryRegex = Regex("""(?is)<binary\b[^>]*\bid=["']([^"']+)["'][^>]*>([\s\S]*?)</binary>""")

private fun extractFb2Images(data: ByteArray): List<DocumentImage> {
    val xml = decodeText(data)
    val out = mutableListOf<DocumentImage>()
    var total = 0
    for (m in fb2BinaryRegex.findAll(xml)) {
        if (out.size >= 20 || total >= 16 * 1024 * 1024) break
        val id = m.groupValues[1]
        val b64 = m.groupValues[2].replace(Regex("\\s+"), "")
        if (b64.length > 4_000_000) continue
        val bytes = runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull() ?: continue
        if (bytes.size >= 64) {
            total += bytes.size
            out += DocumentImage(id = id, bytes = bytes, caption = id)
        }
    }
    return out
}

private inline fun elements(data: ByteArray, action: (XmlPullParser, Int) -> Unit) {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(ByteArrayInputStream(data), null)
    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
        action(parser, parser.eventType)
        parser.next()
    }
}

private fun XmlPullParser.attr(name: String, ns: String? = null): String? =
    (0 until attributeCount).firstOrNull { getAttributeName(it) == name && (ns == null || getAttributeNamespace(it) == ns) }
        ?.let(::getAttributeValue)

private fun paragraphText(data: ByteArray, paragraphs: Set<String>, textual: Set<String>? = null, breaks: Set<String> = emptySet()): String =
    buildString {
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

private fun packagePath(base: String, target: String): String? = runCatching {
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

private fun excelSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val strings = mutableListOf<String>()
    entries["xl/sharedStrings.xml"]?.let { data ->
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
    }
    val rels = relations(entries, "xl/workbook.xml")
    val workbook = entries["xl/workbook.xml"] ?: error("Не найдена книга Excel")
    val sheets = mutableListOf<Pair<String, String>>()
    elements(workbook) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "sheet") {
            val relId = tag.attr("id", "http://schemas.openxmlformats.org/officeDocument/2006/relationships")
                ?: tag.attr("id")
            relId?.let(rels::get)?.let { sheets.add((tag.attr("name") ?: "Лист") to it) }
        }
    }
    return sheets.mapNotNull { (name, path) ->
        val data = entries[path] ?: return@mapNotNull null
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
                        val ref = tag.attr("r").orEmpty().takeWhile { it in 'A'..'Z' }.take(4)
                        cellColumn = if (ref.isEmpty()) row.size else ref.fold(0) { col, ch -> col * 26 + (ch - 'A' + 1) } - 1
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
                        }.take(16_000)
                    }
                    "row" -> rows.add(row)
                }
            }
        }
        DocumentSection(name, rows = rows)
    }
}

private fun slideSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val rels = relations(entries, "ppt/presentation.xml")
    val slides = mutableListOf<String>()
    elements(entries["ppt/presentation.xml"] ?: error("Не найдена презентация")) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "sldId") {
            tag.attr("id", "http://schemas.openxmlformats.org/officeDocument/2006/relationships")
                ?.let(rels::get)?.let(slides::add)
        }
    }
    return slides.mapIndexedNotNull { index, path -> entries[path]?.let {
        DocumentSection("Слайд ${index + 1}", paragraphText(it, setOf("p"), setOf("t"), setOf("br")))
    } }
}

private fun epubSections(entries: Map<String, ByteArray>): List<DocumentSection> {
    val container = entries["META-INF/container.xml"] ?: error("Не найден контейнер EPUB")
    var root: String? = null
    elements(container) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "rootfile" && root == null) root = tag.attr("full-path")
    }
    val packageFile = root ?: error("Не найдено оглавление EPUB")
    val items = mutableMapOf<String, String>()
    val order = mutableListOf<String>()
    elements(entries[packageFile] ?: error("Не найдено описание книги EPUB")) { tag, event ->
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
        val title = heading.find(html)?.groupValues?.get(1)?.let(::readableHtmlText).orEmpty().take(100)
        text.takeIf(String::isNotBlank)?.let { DocumentSection(title.ifBlank { "Глава ${index + 1}" }, it) }
    }
}

private fun fb2(data: ByteArray): List<DocumentSection> {
    class SectionFrame(val title: StringBuilder = StringBuilder(), val body: StringBuilder = StringBuilder())
    val sections = mutableListOf<DocumentSection>()
    val stack = mutableListOf<SectionFrame>()
    var inBody = false
    var titleDepth = 0
    fun flushFrame(frame: SectionFrame) {
        val content = frame.body.toString().trim()
        if (content.isNotEmpty()) {
            val heading = frame.title.toString().replace('\n', ' ').trim().take(100)
                .ifBlank { "Глава ${sections.size + 1}" }
            sections.add(DocumentSection(heading, content))
            frame.body.clear()
        }
    }
    elements(data) { tag, event ->
        when {
            event == XmlPullParser.START_TAG && tag.name == "body" -> {
                inBody = true
                stack.clear()
                stack.add(SectionFrame())
            }
            event == XmlPullParser.END_TAG && tag.name == "body" -> {
                while (stack.isNotEmpty()) flushFrame(stack.removeAt(stack.lastIndex))
                inBody = false
            }
            inBody && event == XmlPullParser.START_TAG && tag.name == "section" -> {
                stack.lastOrNull()?.let(::flushFrame)
                stack.add(SectionFrame())
            }
            inBody && event == XmlPullParser.END_TAG && tag.name == "section" -> {
                if (stack.size > 1) flushFrame(stack.removeAt(stack.lastIndex))
            }
            inBody && event == XmlPullParser.START_TAG && tag.name == "title" -> titleDepth++
            inBody && event == XmlPullParser.END_TAG && tag.name == "title" -> if (titleDepth > 0) titleDepth--
            inBody && event == XmlPullParser.TEXT -> {
                val current = stack.lastOrNull() ?: return@elements
                if (titleDepth > 0) {
                    if (current.title.length < 100) current.title.append(tag.text)
                } else if (current.body.length < MAX_TEXT) {
                    current.body.append(tag.text)
                }
            }
            inBody && event == XmlPullParser.END_TAG && tag.name in setOf("p", "v", "empty-line") -> {
                val current = stack.lastOrNull() ?: return@elements
                if (titleDepth > 0) {
                    if (current.title.isNotEmpty() && current.title.last() != ' ') current.title.append(' ')
                } else {
                    current.body.append('\n')
                }
            }
        }
    }
    return sections
}

internal fun readRtfText(bytes: ByteArray): String {
    val src = bytes.toString(Charsets.ISO_8859_1)
    val out = StringBuilder()
    val hexBytes = java.io.ByteArrayOutputStream()
    var charset: Charset = Charset.forName("windows-1251")
    val ucStack = ArrayDeque<Int>()
    ucStack.addLast(1)
    var skipGroups = 0
    var groupDepth = 0
    var skipBytesAfterUnicode = 0
    val ignoredDestinations = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "fldinst",
        "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf", "footnote",
    )
    fun flushHex() {
        if (hexBytes.size() > 0) {
            if (skipGroups == 0) out.append(hexBytes.toByteArray().toString(charset))
            hexBytes.reset()
        }
    }
    var i = 0
    while (i < src.length && out.length < MAX_TEXT) {
        val ch = src[i]
        when (ch) {
            '{' -> {
                flushHex()
                skipBytesAfterUnicode = 0
                groupDepth++
                ucStack.addLast(ucStack.lastOrNull() ?: 1)
                if (skipGroups > 0) skipGroups++
                i++
            }
            '}' -> {
                flushHex()
                skipBytesAfterUnicode = 0
                if (ucStack.size > 1) ucStack.removeLast()
                if (skipGroups > 0) skipGroups--
                if (groupDepth > 0) groupDepth--
                i++
            }
            '\\' -> {
                i++
                if (i >= src.length) break
                val next = src[i]
                when (next) {
                    '\\', '{', '}' -> {
                        flushHex()
                        if (skipBytesAfterUnicode > 0) skipBytesAfterUnicode--
                        else if (skipGroups == 0) out.append(next)
                        i++
                    }
                    '\'' -> {
                        if (i + 2 < src.length) {
                            val hex = src.substring(i + 1, i + 3).toIntOrNull(16)
                            if (hex != null) {
                                if (skipBytesAfterUnicode > 0) {
                                    skipBytesAfterUnicode--
                                } else if (skipGroups == 0) {
                                    hexBytes.write(hex)
                                }
                            }
                            i += 3
                        } else {
                            i++
                        }
                    }
                    '*' -> {
                        flushHex()
                        if (skipGroups == 0) skipGroups = 1
                        i++
                    }
                    '~' -> {
                        flushHex()
                        if (skipGroups == 0) out.append(' ')
                        i++
                    }
                    '_' -> {
                        flushHex()
                        if (skipGroups == 0) out.append('-')
                        i++
                    }
                    '-' -> {
                        flushHex()
                        i++
                    }
                    '\r', '\n' -> {
                        flushHex()
                        if (skipGroups == 0) out.append('\n')
                        i++
                    }
                    else -> if (next.isLetter()) {
                        flushHex()
                        val wordStart = i
                        while (i < src.length && src[i].isLetter()) i++
                        val word = src.substring(wordStart, i)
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
                        when (word) {
                            "ansicpg" -> if (hasParam) {
                                charset = when (param) {
                                    1251 -> Charset.forName("windows-1251")
                                    1252 -> Charset.forName("windows-1252")
                                    65001 -> Charsets.UTF_8
                                    else -> runCatching { Charset.forName("windows-$param") }.getOrDefault(charset)
                                }
                            }
                            "uc" -> if (hasParam && ucStack.isNotEmpty()) {
                                ucStack[ucStack.lastIndex] = param.coerceIn(0, 8)
                            }
                            "u" -> if (hasParam) {
                                val code = if (param < 0) param + 65536 else param
                                if (skipGroups == 0 && code in 1..65535) out.append(code.toChar())
                                skipBytesAfterUnicode = ucStack.lastOrNull() ?: 1
                            }
                            else -> if (word in ignoredDestinations) {
                                if (skipGroups == 0) skipGroups = 1
                            } else if (skipGroups == 0) {
                                when (word) {
                                    "par", "line" -> out.append('\n')
                                    "tab" -> out.append('\t')
                                    "emdash" -> out.append('—')
                                    "endash" -> out.append('–')
                                    "bullet" -> out.append('•')
                                    "lquote" -> out.append('‘')
                                    "rquote" -> out.append('’')
                                    "ldblquote" -> out.append('«')
                                    "rdblquote" -> out.append('»')
                                }
                            }
                        }
                    } else {
                        flushHex()
                        i++
                    }
                }
            }
            '\r', '\n' -> i++
            else -> {
                flushHex()
                if (skipBytesAfterUnicode > 0) skipBytesAfterUnicode--
                else if (skipGroups == 0) out.append(ch)
                i++
            }
        }
    }
    flushHex()
    return out.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
}

private fun odfSections(data: ByteArray, ext: String): List<DocumentSection> {
    if (ext == "odt") return paragraphText(data, setOf("h", "p", "list-item"))
        .chunked(18_000).map { DocumentSection("", it) }
    val sections = mutableListOf<DocumentSection>()
    var title: String? = null
    var rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val text = StringBuilder()
    val cell = StringBuilder()
    var rowRepeat = 1
    var colRepeat = 1
    var inCell = false
    val sectionTag = if (ext == "ods") "table" else "page"
    elements(data) { tag, event ->
        when (event) {
            XmlPullParser.START_TAG -> when (tag.name) {
                sectionTag -> {
                    title = tag.attr("name") ?: if (ext == "ods") "Лист ${sections.size + 1}" else "Слайд ${sections.size + 1}"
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
            XmlPullParser.TEXT -> if (title != null) {
                if (inCell && cell.length < 16_000) cell.append(tag.text)
                if (ext == "odp" && text.length < MAX_TEXT) text.append(tag.text)
            }
            XmlPullParser.END_TAG -> when (tag.name) {
                sectionTag -> {
                    title?.let { sections.add(DocumentSection(it, text.toString().trim(), rows)) }
                    title = null
                }
                "p", "h" -> if (ext == "odp" && title != null) text.append('\n')
                "table-cell", "covered-table-cell" -> {
                    inCell = false
                    repeat(minOf(colRepeat, MAX_COLUMNS - row.size)) { row.add(cell.toString().trim()) }
                }
                "table-row" -> repeat(minOf(rowRepeat, MAX_ROWS - rows.size)) { rows.add(row) }
            }
        }
    }
    return sections
}

private fun readPalmBook(bytes: ByteArray): String {
    fun u16(i: Int) = ((bytes[i].toInt() and 255) shl 8) or (bytes[i + 1].toInt() and 255)
    fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
    check(bytes.size >= 96) { "Повреждён заголовок MOBI" }
    val records = u16(76)
    check(records >= 2 && 78 + 8 * records <= bytes.size) { "Повреждена таблица записей MOBI" }
    val header = u32(78)
    check(header in 78 + 8 * records .. bytes.size - 16) { "Повреждён заголовок MOBI" }
    val compression = u16(header)
    val targetLength = u32(header + 4)
    val dataRecords = u16(header + 8)
    check(u16(header + 12) == 0) { "Книга защищена DRM" }
    check(compression == 1 || compression == 2) { "Этот вид сжатия MOBI пока не поддерживается" }
    check(dataRecords in 1 until records && targetLength in 1..MAX_ENTRY) { "Повреждена или слишком велика книга MOBI" }
    val output = java.io.ByteArrayOutputStream(targetLength)
    for (index in 1..dataRecords) {
        val start = u32(78 + 8 * index)
        val end = if (index + 1 < records) u32(78 + 8 * (index + 1)) else bytes.size
        check(start in header until end && end <= bytes.size)
        val room = targetLength - output.size()
        if (room <= 0) break
        val record = if (compression == 1) bytes.copyOfRange(start, minOf(end, start + room))
            else inflatePalmDoc(bytes, start, end, minOf(room, u16(header + 10).coerceAtLeast(4096)))
        output.write(record)
    }
    val data = output.toByteArray()
    val encoding = if (header + 32 <= bytes.size && u32(header + 28) == 1252) Charset.forName("windows-1252") else Charsets.UTF_8
    return readableHtmlText(data.toString(encoding))
}

private fun inflatePalmDoc(input: ByteArray, start: Int, end: Int, max: Int): ByteArray {
    val result = ByteArray(max)
    var read = start
    var written = 0
    fun push(byte: Int) { if (written < max) result[written++] = byte.toByte() }
    while (read < end && written < max) {
        val code = input[read++].toInt() and 255
        when (code) {
            in 1..8 -> {
                check(read + code <= end)
                repeat(code) { push(input[read++].toInt()) }
            }
            in 0x80..0xbf -> {
                check(read < end)
                val pair = (code shl 8) or (input[read++].toInt() and 255)
                val distance = (pair and 0x3fff) shr 3
                check(distance in 1..written)
                repeat((pair and 7) + 3) { push(result[written - distance].toInt()) }
            }
            in 0xc0..0xff -> { push(32); push(code xor 0x80) }
            else -> push(code)
        }
    }
    return result.copyOf(written)
}
