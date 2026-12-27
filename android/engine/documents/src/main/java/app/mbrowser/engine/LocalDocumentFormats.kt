package app.mbrowser.engine

import android.content.Context
import android.net.Uri
import android.text.Html
import androidx.annotation.StringRes
import app.mbrowser.engine.documents.R
import java.io.File
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale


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
    val isTruncated: Boolean = false,
    val hasUnsupportedFeatures: Boolean = false,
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

internal const val MAX_TEXT = 4 * 1024 * 1024
internal const val MAX_ENTRY = 12 * 1024 * 1024
internal const val MAX_ARCHIVE_PREVIEW = 32 * 1024 * 1024
internal const val MAX_ROWS = 2_000
internal const val MAX_COLUMNS = 96
internal val textExtensions = setOf(
    "txt", "md", "mdown", "markdown", "mdx", "rst", "log", "json", "xml", "yaml", "yml", "toml", "ini",
    "kt", "js", "ts", "css", "rs", "py", "csv", "tsv", "tab", "html", "htm", "xhtml", "mhtml", "mht", "sql", "sh",
    "java", "c", "h", "cpp", "hpp", "go", "rb", "php", "swift", "properties", "cfg", "conf", "env",
    "diff", "patch",
)
internal val documentExtensions = textExtensions + setOf(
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
    val trackNesting = tag.equals("svg", ignoreCase = true) || tag.equals("math", ignoreCase = true)
    var depth = 1
    var searchPos = start
    var result: Int? = null
    while (searchPos < len && result == null) {
        val lt = html.indexOf('<', startIndex = searchPos)
        if (lt < 0) {
            result = len
        } else {
            val (nextPos, nextDepth, matchedEnd) = stepCloseTagMatch(html, lt, tag, trackNesting, depth)
            depth = nextDepth
            searchPos = nextPos
            result = matchedEnd
        }
    }
    return result ?: len
}

private fun stepCloseTagMatch(
    html: String,
    lt: Int,
    tag: String,
    trackNesting: Boolean,
    depth: Int,
): Triple<Int, Int, Int?> {
    val len = html.length
    val isClose = lt + 1 < len && html[lt + 1] == '/'
    val nameStart = if (isClose) lt + 2 else lt + 1
    val afterName = nameStart + tag.length
    val matches = html.regionMatches(nameStart, tag, 0, tag.length, ignoreCase = true)
    val chAfter = if (afterName < len) html[afterName] else '>'
    val boundaryOk = chAfter.isWhitespace() || chAfter == '>' || chAfter == '/'
    if (!matches || !boundaryOk) return Triple(lt + 1, depth, null)
    val endIdx = findQuoteAwareTagEnd(html, afterName)
    if (endIdx < 0) return Triple(len, depth, len)
    val nextDepth = when {
        isClose -> depth - 1
        trackNesting && !(endIdx > afterName && html[endIdx - 1] == '/') -> depth + 1
        else -> depth
    }
    return Triple(endIdx + 1, nextDepth, if (isClose && nextDepth == 0) endIdx + 1 else null)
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

