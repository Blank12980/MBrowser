package app.mbrowser.engine.translation

import android.content.Context
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.readBounded
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

private const val MAX_ENTRY = 32 * 1024 * 1024
private const val MAX_TOTAL = 256L * 1024 * 1024
private const val MAX_FILES = 8192
private const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
private val skippedXhtml = setOf("script", "style", "code", "pre", "math", "svg", "kbd", "samp", "rt", "rp")
private val xhtmlSuffixes = setOf("xhtml", "html", "htm")
private val imageSuffixes = setOf("jpg", "jpeg", "png", "webp")
private val wordEntryRegex = Regex("""(document|footnotes|endnotes|header\d+|footer\d+)\.xml""")

suspend fun translatePackagedDocument(
    context: Context,
    source: LocalDocumentSource,
    destination: File,
    translateImage: suspend (String, ByteArray) -> ByteArray? = { _, _ -> null },
    translate: suspend (List<TranslationBlock>) -> List<TranslatedBlockResultDto>,
) {
    val epub = source.extension == "epub"
    check(epub || source.extension == "docx") {
        mlStr(R.string.ml_doc_tr_unsupported, "Unsupported document format")
    }
    ZipOutputStream(destination.outputStream().buffered()).use { output ->
        if (epub) writeEpubMime(output)
        source.open(context).use { stream ->
            ZipInputStream(stream.buffered()).use { input ->
                copyAndTranslateEntries(input, output, source.name, epub, translateImage, translate)
            }
        }
    }
}

private suspend fun copyAndTranslateEntries(
    input: ZipInputStream,
    output: ZipOutputStream,
    sourceName: String,
    epub: Boolean,
    translateImage: suspend (String, ByteArray) -> ByteArray?,
    translate: suspend (List<TranslationBlock>) -> List<TranslatedBlockResultDto>,
) {
    val names = mutableSetOf<String>()
    var total = 0L
    var count = 0
    var entry = input.nextEntry
    while (entry != null) {
        currentCoroutineContext().ensureActive()
        val name = entry.name
        check(++count <= MAX_FILES && validZipName(name) && names.add(name)) {
            mlStr(R.string.ml_doc_tr_bad_zip, "Invalid archive structure")
        }
        if (!entry.isDirectory) {
            val data = input.readBounded(MAX_ENTRY)
            total += data.size
            check(total <= MAX_TOTAL) { mlStr(R.string.ml_doc_tr_too_large, "Document exceeds allowed size") }
            if (!(epub && name == "mimetype")) {
                writeTranslatedArchiveEntry(
                    output = output,
                    sourceName = sourceName,
                    name = name,
                    data = data,
                    epub = epub,
                    translateImage = translateImage,
                    translate = translate,
                )
            }
        }
        entry = input.nextEntry
    }
}

private suspend fun writeTranslatedArchiveEntry(
    output: ZipOutputStream,
    sourceName: String,
    name: String,
    data: ByteArray,
    epub: Boolean,
    translateImage: suspend (String, ByteArray) -> ByteArray?,
    translate: suspend (List<TranslationBlock>) -> List<TranslatedBlockResultDto>,
) {
    val xhtml = epub && name.substringAfterLast('.').lowercase(Locale.ROOT) in xhtmlSuffixes
    val word = !epub && name.startsWith("word/") && name.substringAfterLast('/').matches(wordEntryRegex)
    output.putNextEntry(ZipEntry(name))
    if (xhtml || word) {
        val xml = parseXml(data)
        val nodes = translatableNodes(xml, epub)
        val blocks = nodes.mapIndexed { index, node ->
            val id = "part-$index"
            val kind = if (epub) TranslationSourceKind.EPUB else TranslationSourceKind.DOCX
            TranslationBlock(
                id = id,
                text = node.nodeValue.trim(),
                sourceLanguage = languageOf(node),
                source = TranslationSourceRef(sourceName, name, kind, id),
            )
        }
        if (blocks.isEmpty()) {
            output.write(data)
        } else {
            val results = translate(blocks).associateBy { it.id }
            for ((index, node) in nodes.withIndex()) {
                val original = node.nodeValue
                val rendered = results["part-$index"]?.translatedText ?: original
                node.nodeValue = original.takeWhile(Char::isWhitespace) + rendered.trim() +
                    original.takeLastWhile(Char::isWhitespace)
            }
            TransformerFactory.newInstance().newTransformer().transform(DOMSource(xml), StreamResult(output))
        }
    } else {
        val suffix = name.substringAfterLast('.').lowercase(Locale.ROOT)
        val translated = if (suffix in imageSuffixes) translateImage(suffix, data) else null
        output.write(translated ?: data)
    }
    output.closeEntry()
}

private fun validZipName(name: String): Boolean =
    name.isNotBlank() && !name.startsWith('/') && '\\' !in name && ':' !in name &&
        name.split('/').none { it == ".." || it == "." }

private fun writeEpubMime(output: ZipOutputStream) {
    val bytes = "application/epub+zip".encodeToByteArray()
    val entry = ZipEntry("mimetype").apply {
        method = ZipEntry.STORED
        size = bytes.size.toLong()
        compressedSize = size
        crc = CRC32().apply { update(bytes) }.value
    }
    output.putNextEntry(entry)
    output.write(bytes)
    output.closeEntry()
}

private const val UTF16_BOM_LEN = 2
private const val UTF16_PROBE_LEN = 4
private const val UTF16_PROBE_IDX_3 = 3
private const val BOM_BYTE_FF: Byte = 0xFF.toByte()
private const val BOM_BYTE_FE: Byte = 0xFE.toByte()

private fun decodeXmlForSafetyScan(data: ByteArray): String = when {
    data.size >= UTF16_BOM_LEN && data[0] == BOM_BYTE_FF && data[1] == BOM_BYTE_FE ->
        String(data, UTF16_BOM_LEN, data.size - UTF16_BOM_LEN, Charsets.UTF_16LE)
    data.size >= UTF16_BOM_LEN && data[0] == BOM_BYTE_FE && data[1] == BOM_BYTE_FF ->
        String(data, UTF16_BOM_LEN, data.size - UTF16_BOM_LEN, Charsets.UTF_16BE)
    data.size >= UTF16_PROBE_LEN && data[1] == 0.toByte() && data[UTF16_PROBE_IDX_3] == 0.toByte() ->
        String(data, Charsets.UTF_16LE)
    data.size >= UTF16_PROBE_LEN && data[0] == 0.toByte() && data[UTF16_BOM_LEN] == 0.toByte() ->
        String(data, Charsets.UTF_16BE)
    else -> data.decodeToString()
}

private fun parseXml(data: ByteArray): Document {
    val xml = decodeXmlForSafetyScan(data)
    val declarations = Regex("<!DOCTYPE[^>]*>", RegexOption.IGNORE_CASE).findAll(xml).toList()
    check(!xml.contains("<!ENTITY", ignoreCase = true) &&
        declarations.all { it.value.matches(Regex("<!DOCTYPE\\s+html\\s*>", RegexOption.IGNORE_CASE)) }) {
        mlStr(R.string.ml_doc_tr_xml_dtd, "Document contains external XML declarations")
    }
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ ->
        throw SAXException(mlStr(R.string.ml_doc_tr_xml_ext, "External XML entities are disabled"))
    }
    return builder.parse(ByteArrayInputStream(data))
}

private fun translatableNodes(document: Document, epub: Boolean): List<Node> {
    val result = mutableListOf<Node>()
    val pending = ArrayDeque<Node>()
    pending.add(document.documentElement)
    while (pending.isNotEmpty()) {
        val node = pending.removeLast()
        if (!isSkippedXhtmlNode(node, epub)) {
            if (isTranslatableTextNode(node, epub)) result += node
            val children = node.childNodes
            for (index in children.length - 1 downTo 0) pending.add(children.item(index))
        }
    }
    return result
}

private fun isSkippedXhtmlNode(node: Node, epub: Boolean): Boolean =
    epub && (node.localName?.lowercase(Locale.ROOT) in skippedXhtml ||
        (node is Element && node.getAttribute("translate") == "no"))

private fun isTranslatableTextNode(node: Node, epub: Boolean): Boolean {
    val validValue = node.nodeType == Node.TEXT_NODE && node.nodeValue.any(Char::isLetter)
    val inWordRun = node.parentNode.localName == "t" && node.parentNode.namespaceURI == WORD_NS
    return validValue && (epub || inWordRun)
}

private fun languageOf(node: Node): String {
    var parent = node.parentNode
    while (parent is Element) {
        val language = parent.getAttributeNS("http://www.w3.org/XML/1998/namespace", "lang")
            .ifBlank { parent.getAttribute("lang") }
        if (language.isNotBlank()) return language
        parent = parent.parentNode
    }
    return "und"
}
