package app.mbrowser.engine.translation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.openPdfViewer
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.toPdfDisplay
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

private const val PDF_RENDER_WIDTH_PX = 1700
private const val RASTER_JPEG_QUALITY = 0.94f
private const val MIN_VISIBLE_PDF_FONT_PT = 4f
private const val MAX_PDF_FONT_PT = 38f
private const val PDF_BASELINE_OFFSET_RATIO = 0.17f
private const val PDF_LINE_HEIGHT_FILL_RATIO = 0.88f
private const val PDF_MIN_TEXT_WIDTH_SCALE = 0.01f
private const val PDF_GLYPH_UNITS_PER_EM = 1000f
private const val MAX_SUPPORTED_TEXT_RENDERING_MODE = 2

data class PdfPageTranslation(
    val native: List<ImageTextRegion>,
    val raster: List<ImageTextRegion>,
    val texts: Map<String, String>,
) {
    val all: List<ImageTextRegion> get() = native + raster
}

fun PdfPageTextLayer.nativeTranslationRegions(documentId: String = "pdf"): List<ImageTextRegion> =
    lines.filter { it.text.isNotBlank() }.mapIndexed { index, line ->
        val id = "pdf-$index"
        val bounds = line.bounds.toPdfDisplay(rotation)
        val source = TranslationSourceRef(documentId, pageIndex.toString(), TranslationSourceKind.PDF, id)
        ImageTextRegion(TranslationBlock(id, line.text, source = source, region = bounds), bounds)
    }

suspend fun exportTranslatedPdf(
    context: Context,
    source: LocalDocumentSource,
    password: String?,
    destination: File,
    raster: Boolean,
    retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    lama: File? = null,
    translate: suspend (Bitmap?, PdfPageTextLayer) -> PdfPageTranslation,
) {
    val exporter = TranslatedPdfPageExporter(context, source, password, raster, retouch, lama, translate)
    PdfTextExtractor.openPdDocument(context, source, password).use { input ->
        check(input.currentAccessPermission.canModify()) {
            mlStr(R.string.ml_pdf_no_modify, "PDF permissions disallow modification")
        }
        val font = loadRobotoFont(input)
        try {
            for (index in 0 until input.numberOfPages) {
                currentCoroutineContext().ensureActive()
                exporter.exportPage(input, index, font)
            }
            input.save(destination)
        } finally {
            exporter.close()
        }
    }
}

private class TranslatedPdfPageExporter(
    private val context: Context,
    private val source: LocalDocumentSource,
    private val password: String?,
    private val raster: Boolean,
    private val retouch: TranslationRetouch,
    private val lama: File?,
    private val translate: suspend (Bitmap?, PdfPageTextLayer) -> PdfPageTranslation,
) {
    private var viewer: PdfViewerSession? = null

    suspend fun exportPage(input: PDDocument, index: Int, font: PDType0Font?) {
        val page = input.getPage(index)
        val extracted = PdfTextExtractor.extractPageFromDoc(input, index)
        val tokens = if (!raster && font != null) vectorTokens(page) else null
        val layer = if (tokens?.any { it is Operator && it.name == "BI" } == true) {
            extracted.copy(hasRaster = true)
        } else {
            extracted
        }
        var original: Bitmap? = null
        try {
            if (tokens == null || layer.hasRaster || layer.lines.isEmpty()) original = render(index)
            val translated = translate(original, layer)
            if (!raster && translated.texts.isEmpty()) return
            val viewport = PdfPageViewport(page)
            val nativeLines = nativePdfLines(translated, font, viewport)
            val useVector = tokens != null &&
                nativeLines.size == translated.native.size &&
                translated.native.isNotEmpty()
            if (useVector) {
                writeVectorPage(input, page, viewport, tokens, requireNotNull(font), nativeLines,
                    translated, original, retouch, lama)
            } else {
                val bitmap = original ?: render(index).also { original = it }
                writeRasterPage(input, page, viewport, bitmap, translated, font, retouch, lama)
            }
        } finally {
            original?.recycle()
        }
    }

    private suspend fun render(index: Int): Bitmap {
        val session = viewer ?: openPdfViewer(context, source, password).also { viewer = it }
        return session.renderPage(index, PDF_RENDER_WIDTH_PX, cache = false)
    }

    fun close() {
        viewer?.close()
    }
}

private fun loadRobotoFont(input: PDDocument): PDType0Font? =
    listOf("/system/fonts/RobotoStatic-Regular.ttf", "/system/fonts/Roboto-Regular.ttf")
        .map(::File)
        .firstOrNull(File::isFile)
        ?.let { PDType0Font.load(input, it) }

private fun nativePdfLines(
    translated: PdfPageTranslation,
    font: PDType0Font?,
    viewport: PdfPageViewport,
): List<PdfTextLine> =
    if (font == null) {
        emptyList()
    } else {
        translated.native.mapNotNull { region ->
            pdfTextLine(region, translated.texts[region.block.id], font, viewport, visible = true)
        }
    }

private suspend fun writeVectorPage(
    document: PDDocument, page: PDPage, viewport: PdfPageViewport, tokens: List<Any>, font: PDType0Font,
    native: List<PdfTextLine>, translated: PdfPageTranslation, original: Bitmap?,
    retouch: TranslationRetouch, lama: File?,
) {
    val content = PDStream(document)
    content.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(tokens) }
    page.setContents(content)
    PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { canvas ->
        canvas.transform(viewport.toPage)
        if (original != null && translated.raster.isNotEmpty()) {
            drawDirtyRasterPatches(document, canvas, viewport, original, translated, retouch, lama)
        }
        native.forEach { drawPdfText(canvas, font, it, RenderingMode.FILL) }
        drawSearchLayer(canvas, viewport, font, translated.raster, translated.texts)
    }
}

private suspend fun drawDirtyRasterPatches(
    document: PDDocument,
    canvas: PDPageContentStream,
    viewport: PdfPageViewport,
    original: Bitmap,
    translated: PdfPageTranslation,
    retouch: TranslationRetouch,
    lama: File?,
) {
    val painted = mutableListOf<Rect>()
    val composite = composeTranslationImage(
        original,
        translated.raster,
        translated.texts,
        retouch,
        lama,
        onPainted = { if (!it.isEmpty) painted += it },
    )
    try {
        for (dirty in painted) {
            currentCoroutineContext().ensureActive()
            val patch = Bitmap.createBitmap(composite, dirty.left, dirty.top, dirty.width(), dirty.height())
            try {
                canvas.drawImage(
                    LosslessFactory.createFromImage(document, patch),
                    dirty.left * viewport.width / original.width,
                    viewport.height - dirty.bottom * viewport.height / original.height,
                    dirty.width() * viewport.width / original.width,
                    dirty.height() * viewport.height / original.height,
                )
            } finally {
                if (patch !== composite) patch.recycle()
            }
        }
    } finally {
        composite.recycle()
    }
}

private suspend fun writeRasterPage(
    document: PDDocument, page: PDPage, viewport: PdfPageViewport, original: Bitmap,
    translated: PdfPageTranslation, font: PDType0Font?, retouch: TranslationRetouch, lama: File?,
) {
    val composite = composeTranslationImage(original, translated.all, translated.texts, retouch, lama)
    try {
        PDPageContentStream(document, page, PDPageContentStream.AppendMode.OVERWRITE, true, false).use { canvas ->
            canvas.transform(viewport.toPage)
            canvas.drawImage(
                JPEGFactory.createFromImage(document, composite, RASTER_JPEG_QUALITY),
                0f,
                0f,
                viewport.width,
                viewport.height,
            )
            if (font != null) drawSearchLayer(canvas, viewport, font, translated.all, translated.texts)
        }
    } finally {
        composite.recycle()
    }
}

private fun vectorTokens(page: PDPage): List<Any>? {
    if (page.rotation != 0) return null
    val resources = page.resources
    if (resources != null && resources.xObjectNames.any { resources.getXObject(it) is PDFormXObject }) return null
    val parser = PDFStreamParser(page)
    parser.parse()
    val pending = mutableListOf<Any>()
    val output = mutableListOf<Any>()
    var inText = false
    for (token in parser.tokens) {
        if (token !is Operator) {
            pending += token
            continue
        }
        val state = stepVectorToken(token, pending, output, inText) ?: return null
        inText = state
    }
    return output.takeUnless { inText || pending.isNotEmpty() }
}

private fun stepVectorToken(
    token: Operator,
    pending: MutableList<Any>,
    output: MutableList<Any>,
    inText: Boolean,
): Boolean? {
    val unsupportedTr = token.name == "Tr" &&
        ((pending.lastOrNull() as? COSNumber)?.intValue() ?: -1) !in 0..MAX_SUPPORTED_TEXT_RENDERING_MODE
    if (unsupportedTr || token.name in UNSUPPORTED_TEXT_OPS) return null
    if (token.name !in STRIPPED_TEXT_OPS || !inText) {
        output.addAll(pending)
        output.add(token)
    }
    pending.clear()
    return when (token.name) {
        "BT" -> true
        "ET" -> false
        else -> inText
    }
}

private val UNSUPPORTED_TEXT_OPS = setOf("'", "\"")
private val STRIPPED_TEXT_OPS = setOf("Tj", "TJ", "'", "\"")

private class PdfPageViewport(page: PDPage) {
    private val crop = page.cropBox
    val width = if (page.rotation % 180 == 0) crop.width else crop.height
    val height = if (page.rotation % 180 == 0) crop.height else crop.width
    val toPage = when (page.rotation) {
        90 -> Matrix(0f, 1f, -1f, 0f, crop.upperRightX, crop.lowerLeftY)
        180 -> Matrix(-1f, 0f, 0f, -1f, crop.upperRightX, crop.upperRightY)
        270 -> Matrix(0f, -1f, 1f, 0f, crop.lowerLeftX, crop.upperRightY)
        else -> Matrix(1f, 0f, 0f, 1f, crop.lowerLeftX, crop.lowerLeftY)
    }
}

private data class PdfTextLine(val text: String, val x: Float, val y: Float, val size: Float)

private fun pdfTextLine(
    region: ImageTextRegion, translation: String?, font: PDType0Font, viewport: PdfPageViewport, visible: Boolean,
): PdfTextLine? {
    val text = translation?.replace(Regex("\\s+"), " ")?.trim()?.takeUnless(String::isEmpty) ?: return null
    val b = region.bounds
    if (b.width <= 0f || b.height <= 0f) return null
    val textWidth = try {
        font.getStringWidth(text) / PDF_GLYPH_UNITS_PER_EM
    } catch (_: IllegalArgumentException) {
        return null
    }
    val size = minOf(
        b.height * viewport.height * PDF_LINE_HEIGHT_FILL_RATIO,
        b.width * viewport.width / textWidth.coerceAtLeast(PDF_MIN_TEXT_WIDTH_SCALE),
        MAX_PDF_FONT_PT,
    )
    if (visible && size < MIN_VISIBLE_PDF_FONT_PT) return null
    return PdfTextLine(
        text,
        b.left * viewport.width,
        (1f - b.bottom) * viewport.height + size * PDF_BASELINE_OFFSET_RATIO,
        size,
    )
}

private fun drawSearchLayer(
    canvas: PDPageContentStream, viewport: PdfPageViewport, font: PDType0Font,
    regions: List<ImageTextRegion>, texts: Map<String, String>,
) {
    for (region in regions) {
        val line = pdfTextLine(region, texts[region.block.id], font, viewport, visible = false) ?: continue
        drawPdfText(canvas, font, line, RenderingMode.NEITHER)
    }
}

private fun drawPdfText(canvas: PDPageContentStream, font: PDType0Font, line: PdfTextLine, mode: RenderingMode) {
    canvas.beginText()
    canvas.setRenderingMode(mode)
    canvas.setNonStrokingColor(0)
    canvas.setFont(font, line.size)
    canvas.newLineAtOffset(line.x, line.y)
    canvas.showText(line.text)
    canvas.endText()
}
