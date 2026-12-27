package app.mbrowser.engine

import android.content.Context
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.OcrWord
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min

private const val MAX_PDF_BYTES = 150 * 1024 * 1024
private const val PDF_READ_BUF_BYTES = 32 * 1024
private const val MAX_OUTLINE_DEPTH = 32
private const val MAX_CACHED_TEXT_PAGES = 24
private const val PAGE_CACHE_LOAD_FACTOR = 0.75f

data class PdfOutlineEntry(
    val title: String,
    val pageIndex: Int,
    val level: Int,
)

data class PdfSearchHit(
    val pageIndex: Int,
    val matchRects: List<NormalizedRect>,
    val snippet: String,
    val startWordIndex: Int,
    val endWordIndex: Int,
)

data class PdfPageTextLayer(
    val pageIndex: Int,
    val lines: List<OcrLine>,
    val plainText: String,
    val hasRaster: Boolean = false,
    val rotation: Int = 0,
    val rasterAreas: List<NormalizedRect> = emptyList(),
) {
    val words: List<OcrWord> get() = lines.flatMap { it.words }
    val hasText: Boolean get() = words.isNotEmpty()
}

/**
 * Reusable PDFBox text/outline session keeping a single open [PDDocument] across page hops and searches.
 */
class PdfTextSession internal constructor(
    private val doc: PDDocument,
    private val tempFileToDelete: File? = null,
) : Closeable {
    private val docMutex = Mutex()
    private val lifecycleLock = Any()
    private val pageCache = object : LinkedHashMap<Int, PdfPageTextLayer>(MAX_CACHED_TEXT_PAGES, PAGE_CACHE_LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PdfPageTextLayer>?): Boolean =
            size > MAX_CACHED_TEXT_PAGES
    }
    private var outlineCache: List<PdfOutlineEntry>? = null
    private var inFlight = 0
    private var pendingClose = false

    @Volatile
    private var closed = false

    val pageCount: Int
        get() = synchronized(lifecycleLock) { if (closed) 0 else doc.numberOfPages }

    private suspend fun <T> withOpenDoc(fallback: T, block: () -> T): T = withContext(Dispatchers.IO) {
        val entered = synchronized(lifecycleLock) {
            if (closed || pendingClose) {
                false
            } else {
                inFlight++
                true
            }
        }
        if (!entered) return@withContext fallback
        try {
            docMutex.withLock {
                if (closed || pendingClose) fallback else block()
            }
        } finally {
            synchronized(lifecycleLock) {
                inFlight--
                if (pendingClose && inFlight == 0) closeLocked()
            }
        }
    }

    suspend fun extractPage(pageIndex: Int): PdfPageTextLayer =
        withOpenDoc(PdfPageTextLayer(pageIndex, emptyList(), "")) {
            pageCache.getOrPut(pageIndex) { PdfTextExtractor.extractPageFromDoc(doc, pageIndex) }
        }

    suspend fun extractAllPages(): Map<Int, PdfPageTextLayer> = withOpenDoc(emptyMap()) {
        val result = LinkedHashMap<Int, PdfPageTextLayer>(doc.numberOfPages)
        for (idx in 0 until doc.numberOfPages) {
            result[idx] = pageCache.getOrPut(idx) { PdfTextExtractor.extractPageFromDoc(doc, idx) }
        }
        result
    }

    suspend fun extractOutline(): List<PdfOutlineEntry> = withOpenDoc(emptyList()) {
        outlineCache ?: PdfTextExtractor.extractOutlineFromDoc(doc).also { outlineCache = it }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            if (closed) return
            if (inFlight > 0) {
                pendingClose = true
            } else {
                closeLocked()
            }
        }
    }

    private fun closeLocked() {
        if (closed) return
        closed = true
        pendingClose = false
        pageCache.clear()
        outlineCache = null
        runCatching { doc.close() }
        runCatching { tempFileToDelete?.delete() }
    }
}

/**
 * Extracts normalized word/line coordinates, outlines, full-text search hits,
 * and plain text from PDF documents using pdfbox-android.
 */
object PdfTextExtractor {
    @Volatile
    private var resourceLoaded = false

    private fun ensureInit(context: Context) {
        if (!resourceLoaded) {
            synchronized(this) {
                if (!resourceLoaded) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    resourceLoaded = true
                }
            }
        }
    }

    fun openPdDocument(context: Context, source: LocalDocumentSource, password: String?): PDDocument {
        val (doc, _) = openPdDocumentTracked(context, source, password)
        return doc
    }

    private fun openPdDocumentTracked(
        context: Context,
        source: LocalDocumentSource,
        password: String?,
    ): Pair<PDDocument, File?> {
        ensureInit(context)
        val file = source.path?.let(::File)?.takeIf { it.isFile }
        if (file != null) {
            return openPdDocumentFromFile(context, file, password) to null
        }
        val memSetting = MemoryUsageSetting.setupTempFileOnly()
        val rawBytes = source.bytes
        if (rawBytes != null) {
            check(rawBytes.size <= MAX_PDF_BYTES) {
                docStr(R.string.doc_pdf_too_large, "PDF exceeds 150 MB limit")
            }
            val doc = ByteArrayInputStream(rawBytes).use { stream ->
                if (password != null) PDDocument.load(stream, password, memSetting) else PDDocument.load(stream, memSetting)
            }
            return doc to null
        }
        val uri = source.uri ?: error(docStr(R.string.doc_pdf_open_failed, "Failed to open PDF"))
        val tmpFile = copyBoundedPdfUriToTempFile(context, uri)
        var loaded: PDDocument? = null
        return try {
            loaded = if (password != null) PDDocument.load(tmpFile, password, memSetting) else PDDocument.load(tmpFile, memSetting)
            loaded to tmpFile
        } finally {
            if (loaded == null) tmpFile.delete()
        }
    }

    private fun copyBoundedPdfUriToTempFile(context: Context, uri: android.net.Uri): File {
        val stream = context.contentResolver.openInputStream(uri)
            ?: error(docStr(R.string.doc_pdf_open_failed, "Failed to open PDF"))
        val tmpFile = File.createTempFile("mb_pdf_text_", ".pdf", context.cacheDir)
        var ok = false
        try {
            stream.use { input -> FileOutputStream(tmpFile).use { out -> copyPdfStreamBounded(input, out) } }
            ok = true
            return tmpFile
        } finally {
            if (!ok) tmpFile.delete()
        }
    }

    private fun copyPdfStreamBounded(input: InputStream, out: FileOutputStream) {
        var totalBytes = 0L
        val buf = ByteArray(PDF_READ_BUF_BYTES)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            totalBytes += read
            check(totalBytes <= MAX_PDF_BYTES.toLong()) {
                docStr(R.string.doc_pdf_too_large, "PDF exceeds 150 MB limit")
            }
            out.write(buf, 0, read)
        }
    }

    fun openPdDocumentFromFile(context: Context, file: File, password: String?): PDDocument {
        ensureInit(context)
        check(file.length() <= MAX_PDF_BYTES.toLong()) {
            docStr(R.string.doc_pdf_too_large, "PDF exceeds 150 MB limit")
        }
        val memSetting = MemoryUsageSetting.setupTempFileOnly()
        return if (password != null) PDDocument.load(file, password, memSetting) else PDDocument.load(file, memSetting)
    }

    suspend fun openSession(
        context: Context,
        source: LocalDocumentSource,
        password: String? = null,
    ): PdfTextSession = withContext(Dispatchers.IO) {
        val (doc, tempFile) = openPdDocumentTracked(context, source, password)
        PdfTextSession(doc, tempFile)
    }

    suspend fun openSessionFromFile(
        context: Context,
        file: File,
        password: String? = null,
    ): PdfTextSession = withContext(Dispatchers.IO) {
        PdfTextSession(openPdDocumentFromFile(context, file, password))
    }

    private inline fun <T> withTrackedDocument(
        context: Context,
        source: LocalDocumentSource,
        password: String?,
        block: (PDDocument) -> T,
    ): T {
        val (doc, tempFile) = openPdDocumentTracked(context, source, password)
        return try {
            doc.use(block)
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    suspend fun extractPageTextLayer(
        context: Context,
        source: LocalDocumentSource,
        pageIndex: Int,
        password: String? = null,
    ): PdfPageTextLayer = withContext(Dispatchers.IO) {
        withTrackedDocument(context, source, password) { doc ->
            extractPageFromDoc(doc, pageIndex)
        }
    }

    suspend fun extractAllPagesText(
        context: Context,
        source: LocalDocumentSource,
        password: String? = null,
    ): Map<Int, PdfPageTextLayer> = withContext(Dispatchers.IO) {
        withTrackedDocument(context, source, password) { doc ->
            val result = LinkedHashMap<Int, PdfPageTextLayer>(doc.numberOfPages)
            for (idx in 0 until doc.numberOfPages) {
                result[idx] = extractPageFromDoc(doc, idx)
            }
            result
        }
    }

    suspend fun extractOutline(
        context: Context,
        source: LocalDocumentSource,
        password: String? = null,
    ): List<PdfOutlineEntry> = withContext(Dispatchers.IO) {
        withTrackedDocument(context, source, password, ::extractOutlineFromDoc)
    }

    internal fun extractOutlineFromDoc(doc: PDDocument): List<PdfOutlineEntry> {
        val root = doc.documentCatalog?.documentOutline ?: return emptyList()
        val items = mutableListOf<PdfOutlineEntry>()
        val pageToIdx = HashMap<Any, Int>(doc.numberOfPages)
        for (i in 0 until doc.numberOfPages) {
            pageToIdx[doc.getPage(i)] = i
        }

        val visited = Collections.newSetFromMap(IdentityHashMap<PDOutlineItem, Boolean>())
        fun walk(node: PDOutlineItem?, level: Int) {
            if (level > MAX_OUTLINE_DEPTH) return
            var cur = node
            while (cur != null && visited.add(cur)) {
                val destPage = runCatching { cur.findDestinationPage(doc) }.getOrNull()
                val pageIdx = destPage?.let { pageToIdx[it] } ?: 0
                val title = cur.title?.trim().orEmpty()
                if (title.isNotBlank()) {
                    items += PdfOutlineEntry(title = title, pageIndex = pageIdx, level = level)
                }
                walk(cur.firstChild, level + 1)
                cur = cur.nextSibling
            }
        }
        walk(root.firstChild, 0)
        return items
    }

    suspend fun extractPlainText(
        context: Context,
        source: LocalDocumentSource,
        maxChars: Int = 24_000,
        password: String? = null,
    ): String = withContext(Dispatchers.IO) {
        runCatching {
            withTrackedDocument(context, source, password) { doc ->
                val stripper = PDFTextStripper().apply {
                    sortByPosition = true
                    val maxPages = min(doc.numberOfPages, 40)
                    startPage = 1
                    endPage = maxPages.coerceAtLeast(1)
                }
                stripper.getText(doc).trim().take(maxChars)
            }
        }.getOrDefault("")
    }

    fun searchAcrossLayers(
        layers: Map<Int, PdfPageTextLayer>,
        query: String,
    ): List<PdfSearchHit> {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return emptyList()
        val hits = mutableListOf<PdfSearchHit>()

        for ((pageIdx, layer) in layers.toSortedMap()) {
            val words = layer.words
            if (words.isEmpty()) continue
            val joined = StringBuilder()
            val wordSpanRanges = ArrayList<IntRange>(words.size)
            words.forEachIndexed { wIdx, w ->
                val start = joined.length
                joined.append(w.text)
                val end = joined.length
                wordSpanRanges += start until end
                if (wIdx < words.lastIndex) joined.append(' ')
            }
            val haystack = joined.toString()
            var searchFrom = 0
            while (searchFrom < haystack.length) {
                val found = haystack.indexOf(cleanQuery, startIndex = searchFrom, ignoreCase = true)
                if (found < 0) break
                val foundEnd = found + cleanQuery.length
                var firstWord = -1
                var lastWord = -1
                val rects = mutableListOf<NormalizedRect>()
                wordSpanRanges.forEachIndexed { idx, span ->
                    if (span.last >= found && span.first < foundEnd) {
                        if (firstWord < 0) firstWord = idx
                        lastWord = idx
                        rects += words[idx].bounds
                    }
                }
                if (firstWord >= 0) {
                    val snippetStart = (found - 24).coerceAtLeast(0)
                    val snippetEnd = (foundEnd + 24).coerceAtMost(haystack.length)
                    val snippet = haystack.substring(snippetStart, snippetEnd).trim()
                    hits += PdfSearchHit(
                        pageIndex = pageIdx,
                        matchRects = rects,
                        snippet = snippet,
                        startWordIndex = firstWord,
                        endWordIndex = lastWord,
                    )
                }
                searchFrom = found + cleanQuery.length.coerceAtLeast(1)
            }
        }
        return hits
    }

    fun extractPageFromDoc(doc: PDDocument, pageIndex: Int): PdfPageTextLayer {
        if (pageIndex !in 0 until doc.numberOfPages) {
            return PdfPageTextLayer(pageIndex, emptyList(), "")
        }
        val collectedLines = mutableListOf<OcrLine>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                val words = splitPositionsIntoWords(textPositions)
                if (words.isNotEmpty()) {
                    val bounds = NormalizedRect(
                        left = words.minOf { it.bounds.left },
                        top = words.minOf { it.bounds.top },
                        right = words.maxOf { it.bounds.right },
                        bottom = words.maxOf { it.bounds.bottom },
                    ).clamped()
                    collectedLines += OcrLine(
                        text = words.joinToString(" ") { it.text },
                        bounds = bounds,
                        words = words,
                        confidence = 1f,
                    )
                }
                super.writeString(text, textPositions)
            }
        }.apply {
            sortByPosition = true
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }
        val rawText = runCatching { stripper.getText(doc).trim() }.getOrDefault("")
        val mergedLines = mergeCollinearFragments(collectedLines)
        val page = doc.getPage(pageIndex)
        val hasRaster = page.resources?.let { containsPdfImages(it, mutableSetOf()) } == true
        return PdfPageTextLayer(
            pageIndex = pageIndex,
            lines = mergedLines,
            plainText = mergedLines.joinToString("\n") { it.text }.ifBlank { rawText },
            hasRaster = hasRaster,
            rotation = page.rotation,
            rasterAreas = if (hasRaster) runCatching { rasterAreasOf(page) }.getOrDefault(emptyList()) else emptyList(),
        )
    }

    private const val MAX_VISITED_RESOURCE_OBJS = 64
    private const val GLYPH_ASCENT_FACTOR = 1.05f
    private const val GLYPH_DESCENT_FACTOR = 0.25f
    private const val LINE_MERGE_Y_RATIO = 0.55f

    private fun containsPdfImages(
        resources: com.tom_roush.pdfbox.pdmodel.PDResources,
        visited: MutableSet<com.tom_roush.pdfbox.cos.COSDictionary>,
    ): Boolean {
        if (!visited.add(resources.cosObject) || visited.size > MAX_VISITED_RESOURCE_OBJS) return false
        return resources.xObjectNames.any { name ->
            when (val obj = runCatching { resources.getXObject(name) }.getOrNull()) {
                is com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject -> true
                is com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject ->
                    obj.resources?.let { containsPdfImages(it, visited) } == true
                else -> false
            }
        }
    }

    fun splitPositionsIntoWords(positions: List<TextPosition>): List<OcrWord> {
        if (positions.isEmpty()) return emptyList()
        val words = mutableListOf<OcrWord>()
        val currentText = StringBuilder()
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        var prevEndX = Float.NaN

        fun flush() {
            val s = currentText.toString().trim()
            if (s.isNotEmpty() && left.isFinite() && right > left) {
                words += OcrWord(
                    text = s,
                    bounds = NormalizedRect(left, top, right, bottom).clamped(),
                    confidence = 1f,
                )
            }
            currentText.clear()
            left = Float.POSITIVE_INFINITY
            top = Float.POSITIVE_INFINITY
            right = Float.NEGATIVE_INFINITY
            bottom = Float.NEGATIVE_INFINITY
        }

        for (pos in positions) {
            val ch = pos.unicode.orEmpty()
            val dir = ((pos.dir % 360f) + 360f) % 360f
            val isRotated90Or270 = dir in 45f..135f || dir in 225f..315f
            val rawPw = pos.pageWidth.coerceAtLeast(1f)
            val rawPh = pos.pageHeight.coerceAtLeast(1f)
            val pw = if (isRotated90Or270) rawPh else rawPw
            val ph = if (isRotated90Or270) rawPw else rawPh
            val x = pos.xDirAdj
            val y = pos.yDirAdj
            val gw = pos.widthDirAdj.coerceAtLeast(0.5f)
            val gh = pos.heightDir.coerceAtLeast(1f)

            if (ch.isBlank()) {
                flush()
                prevEndX = Float.NaN
                continue
            }
            val spaceGap = max(pos.widthOfSpace * 0.42f, gh * 0.25f)
            if (!prevEndX.isNaN() && x - prevEndX > spaceGap) {
                flush()
            }
            currentText.append(ch)
            left = min(left, x / pw)
            top = min(top, (y - gh * GLYPH_ASCENT_FACTOR) / ph)
            right = max(right, (x + gw) / pw)
            bottom = max(bottom, (y + gh * GLYPH_DESCENT_FACTOR) / ph)
            prevEndX = x + gw
        }
        flush()
        return words
    }

    private fun mergeCollinearFragments(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines
        val sorted = lines.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        val out = mutableListOf<OcrLine>()
        var current = sorted.first()
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val avgH = ((current.bounds.height + next.bounds.height) * 0.5f).coerceAtLeast(0.004f)
            if (kotlin.math.abs(current.bounds.centerY - next.bounds.centerY) <= avgH * LINE_MERGE_Y_RATIO) {
                val mergedWords = (current.words + next.words).sortedBy { it.bounds.left }
                val mergedBounds = NormalizedRect(
                    left = min(current.bounds.left, next.bounds.left),
                    top = min(current.bounds.top, next.bounds.top),
                    right = max(current.bounds.right, next.bounds.right),
                    bottom = max(current.bounds.bottom, next.bounds.bottom),
                ).clamped()
                current = OcrLine(
                    text = mergedWords.joinToString(" ") { it.text },
                    bounds = mergedBounds,
                    words = mergedWords,
                    confidence = 1f,
                )
            } else {
                out += current
                current = next
            }
        }
        out += current
        return out
    }
}
