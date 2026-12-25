package app.mbrowser.engine

import android.content.Context
import app.mbrowser.engine.documents.R
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser

private const val MAX_EPUB_FILE_BYTES = 256L * 1024 * 1024
private const val MAX_EPUB_XML_BYTES = 8 * 1024 * 1024
private const val MAX_EPUB_CHAPTER_BYTES = 8 * 1024 * 1024
private const val MAX_EPUB_TOTAL_TEXT_BYTES = 48 * 1024 * 1024
private const val MAX_EPUB_IMAGE_BYTES = 12 * 1024 * 1024
private const val MAX_EPUB_TOTAL_IMAGE_BYTES = 24 * 1024 * 1024
private const val MAX_EPUB_IMAGES = 120
private const val EPUB_COPY_BUF_BYTES = 32 * 1024
private const val EPUB_HEADING_MAX_CHARS = 120
private const val EPUB_MAX_TOC_LEVEL = 4
private const val NAV_GRP_ANCHOR = 3
private const val NAV_GRP_HREF = 4
private const val NAV_GRP_LABEL = 5

private val epubSupportedImageExts = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

/**
 * Streaming EPUB 2/3 parser backed by [ZipFile] so archives above 32 MiB open cleanly
 * without buffering all entries in RAM, while extracting OPF metadata, cover image,
 * hierarchical TOC (`nav.xhtml` / `toc.ncx`), and inline chapter images.
 */
object EpubZipReader {

    fun read(context: Context, source: LocalDocumentSource): LocalDocument {
        val directFile = source.path?.let(::File)?.takeIf { it.isFile }
        if (directFile != null) {
            check(directFile.length() <= MAX_EPUB_FILE_BYTES) {
                docStr(R.string.doc_epub_too_large, "EPUB file exceeds 256 MB limit")
            }
            return ZipFile(directFile).use(::readZip)
        }
        val tempFile = File.createTempFile("mbrowser_epub_", ".epub", context.cacheDir)
        return try {
            stageToTempFile(context, source, tempFile)
            ZipFile(tempFile).use(::readZip)
        } finally {
            tempFile.delete()
        }
    }

    internal fun readZip(zip: ZipFile): LocalDocument {
        val index = EpubZipIndex(zip)
        val packageFile = resolveContainerRootPath(index)
        val opf = parseOpfPackage(index, packageFile)
        val tocMap = parseTocTitles(index, opf)

        val imagesByPath = LinkedHashMap<String, DocumentImage>()
        val imageTracker = EpubImageBudgetTracker()
        val coverPath = opf.findCoverPath()
        val coverImage = coverPath?.let { path ->
            loadImageIntoMap(
                index,
                path,
                altCaption = docStr(R.string.doc_epub_cover, "Cover"),
                imagesByPath,
                imageTracker,
            )
        }

        val rawSections = opf.spineOrder.mapIndexedNotNull { spineIdx, itemId ->
            extractZipChapter(spineIdx, opf.itemsById[itemId], index, tocMap, imagesByPath, imageTracker)
        }
        val sections = withBookOffsets(rawSections)
        check(sections.isNotEmpty()) {
            docStr(R.string.doc_epub_no_chapters, "EPUB file has no text chapters to read")
        }
        val meta = BookMetadata(
            title = opf.title,
            authors = opf.authors,
            annotation = opf.annotation,
            coverImageId = coverImage?.id,
            language = opf.language,
            sequenceName = opf.sequenceName,
            sequenceNumber = opf.sequenceNumber,
            totalChars = sections.sumOf { it.charCount },
        )
        return LocalDocument(
            sections = sections,
            format = DocumentFormat.BOOK,
            images = imagesByPath.values.toList(),
            bookMeta = meta,
        )
    }

    private fun extractZipChapter(
        spineIdx: Int,
        item: EpubManifestItem?,
        index: EpubZipIndex,
        tocMap: Map<String, TocItem>,
        imagesByPath: LinkedHashMap<String, DocumentImage>,
        imageTracker: EpubImageBudgetTracker,
    ): DocumentSection? {
        val manifestItem = item ?: return null
        val remainingText = MAX_EPUB_TOTAL_TEXT_BYTES - imageTracker.totalTextBytes
        if (remainingText <= 0) return null
        val bytes = index.readBytes(manifestItem.href, minOf(MAX_EPUB_CHAPTER_BYTES, remainingText)) ?: return null
        imageTracker.totalTextBytes += bytes.size
        val html = decodeText(bytes)
        val paragraphs = extractChapterParagraphs(html, manifestItem.href, index, imagesByPath, imageTracker)
        if (paragraphs.isEmpty()) return null
        val tocEntry = tocMap[manifestItem.href]
        val title = tocEntry?.title?.takeIf { it.isNotBlank() }
            ?: extractFirstHeading(html).takeIf { it.isNotBlank() }
            ?: docStr(R.string.doc_chapter_num, "Chapter %1\$d", spineIdx + 1)
        val sectionText = paragraphs.filter { it.kind != BookParagraphKind.IMAGE && it.text.isNotBlank() }
            .joinToString("\n\n") { it.text }
        return DocumentSection(
            title = title.take(EPUB_HEADING_MAX_CHARS),
            text = sectionText,
            level = tocEntry?.level ?: 1,
            id = manifestItem.id,
            paragraphs = paragraphs,
        )
    }

    private fun stageToTempFile(context: Context, source: LocalDocumentSource, dest: File) {
        val rawBytes = source.bytes
        if (rawBytes != null) {
            check(rawBytes.size.toLong() <= MAX_EPUB_FILE_BYTES) {
                docStr(R.string.doc_epub_too_large, "EPUB file exceeds 256 MB limit")
            }
            dest.writeBytes(rawBytes)
            return
        }
        source.open(context).use { input ->
            copyBoundedToFile(input, dest, MAX_EPUB_FILE_BYTES)
        }
    }

    private fun copyBoundedToFile(input: InputStream, dest: File, limitBytes: Long) {
        val buf = ByteArray(EPUB_COPY_BUF_BYTES)
        var written = 0L
        dest.outputStream().use { out ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                written += read
                check(written <= limitBytes) {
                    docStr(R.string.doc_epub_too_large, "EPUB file exceeds 256 MB limit")
                }
                out.write(buf, 0, read)
            }
        }
    }
}

private data class EpubManifestItem(
    val id: String,
    val href: String,
    val mediaType: String,
    val isNav: Boolean,
    val isCoverProperty: Boolean,
)

private data class OpfPackage(
    val packagePath: String,
    val title: String,
    val authors: List<String>,
    val annotation: String,
    val language: String,
    val sequenceName: String,
    val sequenceNumber: String,
    val coverMetaId: String?,
    val spineTocId: String?,
    val itemsById: Map<String, EpubManifestItem>,
    val spineOrder: List<String>,
) {
    fun findCoverPath(): String? {
        val byProperty = itemsById.values.firstOrNull { it.isCoverProperty }?.href
        if (byProperty != null) return byProperty
        val byMetaId = coverMetaId?.let { itemsById[it]?.href }
        if (byMetaId != null) return byMetaId
        return itemsById.values.firstOrNull { item ->
            item.mediaType.startsWith("image/", ignoreCase = true) &&
                (item.id.contains("cover", ignoreCase = true) || item.href.contains("cover", ignoreCase = true))
        }?.href
    }

    fun findNavPath(): String? = itemsById.values.firstOrNull { it.isNav }?.href

    fun findNcxPath(): String? {
        spineTocId?.let { tocId -> itemsById[tocId]?.href }?.let { return it }
        return itemsById.values.firstOrNull {
            it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                it.href.endsWith(".ncx", ignoreCase = true)
        }?.href
    }
}

private data class TocItem(
    val title: String,
    val level: Int,
)

private class EpubImageBudgetTracker {
    var totalBytes: Int = 0
    var count: Int = 0
    var totalTextBytes: Int = 0
}

private class EpubZipIndex(private val zip: ZipFile) {
    private val exactEntries = LinkedHashMap<String, ZipEntry>()
    private val lowerEntries = HashMap<String, ZipEntry>()

    init {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val normalized = normalizeZipPath(entry.name)
            exactEntries[normalized] = entry
            lowerEntries.putIfAbsent(normalized.lowercase(Locale.ROOT), entry)
        }
    }

    fun findEntry(path: String): ZipEntry? {
        val normalized = normalizeZipPath(path)
        return exactEntries[normalized] ?: lowerEntries[normalized.lowercase(Locale.ROOT)]
    }

    fun readBytes(path: String, maxBytes: Int): ByteArray? {
        val entry = findEntry(path) ?: return null
        if (entry.size > maxBytes.toLong()) return null
        return runCatching {
            zip.getInputStream(entry).use { it.readBounded(maxBytes) }
        }.getOrNull()
    }
}

private fun normalizeZipPath(raw: String): String =
    raw.replace('\\', '/').trimStart('/')

private fun resolveContainerRootPath(index: EpubZipIndex): String {
    val containerBytes = index.readBytes("META-INF/container.xml", MAX_EPUB_XML_BYTES)
        ?: error(docStr(R.string.doc_epub_no_container, "EPUB container not found"))
    var root: String? = null
    elements(containerBytes) { tag, event ->
        if (event == XmlPullParser.START_TAG && tag.name == "rootfile" && root == null) {
            root = tag.attr("full-path")
        }
    }
    return root?.takeIf { it.isNotBlank() }
        ?: error(docStr(R.string.doc_epub_no_toc, "EPUB table of contents not found"))
}

private class OpfParserState(private val packageFile: String) {
    var title: String = ""
    val authors = mutableListOf<String>()
    var annotation: String = ""
    var language: String = ""
    var sequenceName: String = ""
    var sequenceNumber: String = ""
    var coverMetaId: String? = null
    var spineTocId: String? = null
    val itemsById = LinkedHashMap<String, EpubManifestItem>()
    val spineOrder = mutableListOf<String>()

    private var activeMetaTextTag: String? = null
    private var activeMetaProperty: String? = null
    private val textBuf = StringBuilder()

    fun onEvent(tag: XmlPullParser, event: Int) {
        when (event) {
            XmlPullParser.START_TAG -> onStartTag(tag)
            XmlPullParser.TEXT -> if (activeMetaTextTag != null || activeMetaProperty != null) {
                textBuf.append(tag.text)
            }
            XmlPullParser.END_TAG -> onEndTag(tag.name)
        }
    }

    private fun onStartTag(tag: XmlPullParser) {
        when (tag.name) {
            "title", "creator", "description", "language" -> {
                activeMetaTextTag = tag.name
                textBuf.clear()
            }
            "meta" -> handleMetaStart(tag)
            "item" -> handleManifestItem(tag)
            "spine" -> spineTocId = tag.attr("toc") ?: spineTocId
            "itemref" -> tag.attr("idref")?.takeIf { it.isNotBlank() }?.let(spineOrder::add)
        }
    }

    private fun handleMetaStart(tag: XmlPullParser) {
        val name = tag.attr("name").orEmpty()
        val content = tag.attr("content").orEmpty()
        when (name) {
            "cover" -> if (content.isNotBlank()) coverMetaId = content
            "calibre:series" -> if (sequenceName.isBlank() && content.isNotBlank()) sequenceName = content.trim()
            "calibre:series_index" -> if (sequenceNumber.isBlank() && content.isNotBlank()) sequenceNumber = content.trim()
        }
        val property = tag.attr("property").orEmpty()
        if (property == "belongs-to-collection" || property == "group-position") {
            activeMetaProperty = property
            textBuf.clear()
        }
    }

    private fun handleManifestItem(tag: XmlPullParser) {
        val id = tag.attr("id")?.takeIf { it.isNotBlank() } ?: return
        val rawHref = tag.attr("href")?.substringBefore('#')?.takeIf { it.isNotBlank() } ?: return
        val resolvedHref = packagePath(packageFile, rawHref) ?: return
        val mediaType = tag.attr("media-type").orEmpty()
        val props = tag.attr("properties").orEmpty().split(Regex("\\s+")).toSet()
        itemsById[id] = EpubManifestItem(
            id = id,
            href = resolvedHref,
            mediaType = mediaType,
            isNav = "nav" in props,
            isCoverProperty = "cover-image" in props,
        )
    }

    private fun onEndTag(tagName: String) {
        if (tagName == activeMetaTextTag) {
            applyDublinCoreTag(tagName, readableHtmlText(textBuf.toString()).trim())
            activeMetaTextTag = null
        } else if (tagName == "meta" && activeMetaProperty != null) {
            applyCollectionMetaTag(activeMetaProperty, textBuf.toString().trim())
            activeMetaProperty = null
        }
    }

    private fun applyDublinCoreTag(tagName: String, value: String) {
        when (tagName) {
            "title" -> if (title.isBlank() && value.isNotBlank()) title = value
            "creator" -> if (value.isNotBlank() && value !in authors) authors += value
            "description" -> if (annotation.isBlank() && value.isNotBlank()) annotation = value
            "language" -> if (language.isBlank() && value.isNotBlank()) language = value
        }
    }

    private fun applyCollectionMetaTag(property: String?, value: String) {
        if (value.isBlank()) return
        if (property == "belongs-to-collection" && sequenceName.isBlank()) {
            sequenceName = value
        } else if (property == "group-position" && sequenceNumber.isBlank()) {
            sequenceNumber = value
        }
    }

    fun toPackage(): OpfPackage = OpfPackage(
        packagePath = packageFile,
        title = title,
        authors = authors,
        annotation = annotation,
        language = language,
        sequenceName = sequenceName,
        sequenceNumber = sequenceNumber,
        coverMetaId = coverMetaId,
        spineTocId = spineTocId,
        itemsById = itemsById,
        spineOrder = spineOrder,
    )
}

private fun parseOpfPackage(index: EpubZipIndex, packageFile: String): OpfPackage {
    val bytes = index.readBytes(packageFile, MAX_EPUB_XML_BYTES)
        ?: error(docStr(R.string.doc_epub_no_opf, "EPUB book package description not found"))
    val state = OpfParserState(packageFile)
    elements(bytes) { tag, event -> state.onEvent(tag, event) }
    return state.toPackage()
}

private fun parseTocTitles(index: EpubZipIndex, opf: OpfPackage): Map<String, TocItem> {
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
    val navBlock = Regex("""(?is)<nav\b[^>]*(?:epub:type\s*=\s*["'][^"']*toc[^"']*["']|role\s*=\s*["']doc-toc["'])[^>]*>(.*?)</nav>""")
        .find(html)?.groupValues?.get(1)
        ?: html
    val tokenRegex = Regex("""(?is)(<ol\b[^>]*>)|(</ol\s*>)|(<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a\s*>)""")
    var depth = 0
    for (match in tokenRegex.findAll(navBlock)) {
        when {
            match.groupValues[1].isNotEmpty() -> depth++
            match.groupValues[2].isNotEmpty() -> if (depth > 0) depth--
            match.groupValues[NAV_GRP_ANCHOR].isNotEmpty() -> {
                val rawHref = match.groupValues[NAV_GRP_HREF].substringBefore('#').trim()
                val label = readableHtmlText(match.groupValues[NAV_GRP_LABEL]).trim()
                val resolved = packagePath(navPath, rawHref)
                if (resolved != null && label.isNotBlank() && resolved !in out) {
                    out[resolved] = TocItem(
                        title = label.take(EPUB_HEADING_MAX_CHARS),
                        level = depth.coerceIn(1, EPUB_MAX_TOC_LEVEL),
                    )
                }
            }
        }
    }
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
                            title = pendingLabel.take(EPUB_HEADING_MAX_CHARS),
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

private val epubBodyRegex = Regex("""(?is)<body\b[^>]*>(.*?)</body\s*>""")
private val epubHeadingRegex = Regex("""(?is)<h[1-3]\b[^>]*>(.*?)</h[1-3]\s*>""")
private val epubBlockRegex = Regex(
    """(?is)<(h[1-6]|blockquote|p|li|pre)\b[^>]*>(.*?)</\1\s*>|""" +
        """<img\b([^>]*)/?\s*>|""" +
        """<image\b([^>]*)/?\s*>""",
)
private val epubSrcAttrRegex = Regex("""(?is)\b(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']""")
private val epubAltAttrRegex = Regex("""(?is)\balt\s*=\s*["']([^"']*)["']""")

private fun extractFirstHeading(html: String): String =
    epubHeadingRegex.find(html)?.groupValues?.get(1)?.let(::readableHtmlText)?.trim().orEmpty()

private val epubSvgBlockRegex = Regex("""(?is)<svg\b[^>]*>(.*?)</svg\s*>""")
private val epubSvgImageRegex = Regex("""(?is)<image\b([^>]*)/?\s*>""")

private fun extractChapterParagraphs(
    html: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
): List<BookParagraph> {
    val body = epubBodyRegex.find(html)?.groupValues?.get(1) ?: html
    val result = mutableListOf<BookParagraph>()
    for (svgMatch in epubSvgBlockRegex.findAll(body)) {
        for (imgMatch in epubSvgImageRegex.findAll(svgMatch.groupValues[1])) {
            maybeAppendImageParagraph(imgMatch.groupValues[1], chapterPath, index, imagesByPath, tracker, result)
        }
    }
    val cleaned = stripNoiseHtmlBlocks(body)
    for (match in epubBlockRegex.findAll(cleaned)) {
        val tagName = match.groupValues[1].lowercase(Locale.ROOT)
        if (tagName.isNotEmpty()) {
            val inner = match.groupValues[2]
            collectInlineImagesFromChunk(inner, chapterPath, index, imagesByPath, tracker, result)
            val text = readableHtmlText(inner).trim()
            if (text.isNotEmpty()) {
                val kind = when {
                    tagName.startsWith("h") -> BookParagraphKind.SUBTITLE
                    tagName == "blockquote" -> BookParagraphKind.CITE
                    else -> BookParagraphKind.NORMAL
                }
                result += BookParagraph(text = text, kind = kind)
            }
        } else {
            val attrs = match.groupValues[3].ifEmpty { match.groupValues[4] }
            maybeAppendImageParagraph(attrs, chapterPath, index, imagesByPath, tracker, result)
        }
    }
    if (result.isEmpty()) {
        val fallback = readableHtmlText(cleaned).trim()
        if (fallback.isNotEmpty()) {
            fallback.split(Regex("""\n\s*\n"""))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { result += BookParagraph(text = it, kind = BookParagraphKind.NORMAL) }
        }
    }
    return result
}

private fun collectInlineImagesFromChunk(
    chunk: String,
    chapterPath: String,
    index: EpubZipIndex,
    imagesByPath: MutableMap<String, DocumentImage>,
    tracker: EpubImageBudgetTracker,
    out: MutableList<BookParagraph>,
) {
    val imgRegex = Regex("""(?is)<(?:img|image)\b([^>]*)/?\s*>""")
    for (m in imgRegex.findAll(chunk)) {
        maybeAppendImageParagraph(m.groupValues[1], chapterPath, index, imagesByPath, tracker, out)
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

private fun loadImageIntoMap(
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
