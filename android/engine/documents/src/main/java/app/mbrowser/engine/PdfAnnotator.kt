package app.mbrowser.engine

import android.content.Context
import android.graphics.Color
import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface PdfAnnotation {
    val pageIndex: Int

    data class Highlight(
        override val pageIndex: Int,
        val rect: NormalizedRect,
        val argb: Int = 0x55FFEB3B,
    ) : PdfAnnotation

    data class InkStroke(
        override val pageIndex: Int,
        val points: List<Pair<Float, Float>>, // normalized 0..1
        val argb: Int = 0xFFE53935.toInt(),
        val strokeWidthNorm: Float = 0.0045f,
    ) : PdfAnnotation

    data class TextNote(
        override val pageIndex: Int,
        val nx: Float,
        val ny: Float,
        val text: String,
    ) : PdfAnnotation
}

/**
 * Burns highlights, ink strokes, and sticky text notes cleanly into a PDF copy using PDFBox.
 */
object PdfAnnotator {
    private const val MIN_INK_STROKE_WIDTH_PT = 1.2f
    private const val NOTE_MARKER_HALF_PT = 6f
    private const val NOTE_MARKER_SIZE_PT = 12f
    private const val COLOR_CHANNEL_MAX = 255f
    private const val HIGHLIGHT_ALPHA = 0.36f
    private const val NOTE_COLOR_ARGB = 0xFFFFC107.toInt()
    private const val FULL_ANGLE_HALF = 180
    private const val ROTATE_90 = 90
    private const val ROTATE_180 = 180
    private const val ROTATE_270 = 270

    suspend fun saveAnnotatedPdf(
        context: Context,
        source: LocalDocumentSource,
        annotations: List<PdfAnnotation>,
        outFile: File,
        password: String? = null,
        onEncryptionRemoved: (() -> Unit)? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            var removedEncryption = false
            PdfTextExtractor.openPdDocument(context, source, password).use { doc ->
                if (doc.isEncrypted) {
                    doc.setAllSecurityToBeRemoved(true)
                    removedEncryption = true
                }
                val byPage = annotations.groupBy { it.pageIndex }
                for ((pageIdx, list) in byPage) {
                    if (pageIdx in 0 until doc.numberOfPages) {
                        writePageAnnotations(doc, doc.getPage(pageIdx), list)
                    }
                }
                outFile.parentFile?.mkdirs()
                doc.save(outFile)
            }
            if (removedEncryption) {
                onEncryptionRemoved?.invoke()
            }
            outFile
        }
    }

    private fun writePageAnnotations(
        doc: PDDocument,
        page: com.tom_roush.pdfbox.pdmodel.PDPage,
        annotations: List<PdfAnnotation>,
    ) {
        val box = page.cropBox ?: page.mediaBox
        val vpWidth = if (page.rotation % FULL_ANGLE_HALF == 0) box.width else box.height
        val vpHeight = if (page.rotation % FULL_ANGLE_HALF == 0) box.height else box.width
        val toPage = viewportToPageMatrix(box, page.rotation)
        PDPageContentStream(
            doc,
            page,
            PDPageContentStream.AppendMode.APPEND,
            true,
            true,
        ).use { cs ->
            cs.transform(toPage)
            for (ann in annotations) {
                drawAnnotation(cs, vpWidth, vpHeight, ann)
            }
        }
        val pageAnnotations = page.annotations
        for (ann in annotations) {
            when (ann) {
                is PdfAnnotation.TextNote -> pageAnnotations.add(createTextNoteAnnotation(vpWidth, vpHeight, toPage, ann))
                is PdfAnnotation.Highlight -> pageAnnotations.add(createHighlightMarkupAnnotation(vpWidth, vpHeight, toPage, ann))
                is PdfAnnotation.InkStroke -> Unit
            }
        }
    }

    private fun createHighlightMarkupAnnotation(
        pw: Float,
        ph: Float,
        toPage: Matrix,
        ann: PdfAnnotation.Highlight,
    ): PDAnnotationTextMarkup {
        val leftX = ann.rect.left * pw
        val rightX = ann.rect.right * pw
        val bottomY = (1f - ann.rect.bottom) * ph
        val topY = (1f - ann.rect.top) * ph
        val tl = toPage.transformPoint(leftX, topY)
        val tr = toPage.transformPoint(rightX, topY)
        val bl = toPage.transformPoint(leftX, bottomY)
        val br = toPage.transformPoint(rightX, bottomY)
        val minX = minOf(tl.x, tr.x, bl.x, br.x)
        val minY = minOf(tl.y, tr.y, bl.y, br.y)
        val maxX = maxOf(tl.x, tr.x, bl.x, br.x)
        val maxY = maxOf(tl.y, tr.y, bl.y, br.y)
        return PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).apply {
            rectangle = PDRectangle(minX, minY, (maxX - minX).coerceAtLeast(1f), (maxY - minY).coerceAtLeast(1f))
            quadPoints = floatArrayOf(tl.x, tl.y, tr.x, tr.y, bl.x, bl.y, br.x, br.y)
            color = PDColor(
                floatArrayOf(
                    Color.red(ann.argb) / COLOR_CHANNEL_MAX,
                    Color.green(ann.argb) / COLOR_CHANNEL_MAX,
                    Color.blue(ann.argb) / COLOR_CHANNEL_MAX,
                ),
                PDDeviceRGB.INSTANCE,
            )
            constantOpacity = HIGHLIGHT_ALPHA
        }
    }

    private fun viewportToPageMatrix(box: PDRectangle, rotation: Int): Matrix = when (rotation) {
        ROTATE_90 -> Matrix(0f, 1f, -1f, 0f, box.upperRightX, box.lowerLeftY)
        ROTATE_180 -> Matrix(-1f, 0f, 0f, -1f, box.upperRightX, box.upperRightY)
        ROTATE_270 -> Matrix(0f, -1f, 1f, 0f, box.lowerLeftX, box.upperRightY)
        else -> Matrix(1f, 0f, 0f, 1f, box.lowerLeftX, box.lowerLeftY)
    }

    private fun createTextNoteAnnotation(
        pw: Float,
        ph: Float,
        toPage: Matrix,
        ann: PdfAnnotation.TextNote,
    ): PDAnnotationText {
        val vx = ann.nx * pw
        val vy = (1f - ann.ny) * ph
        val p1 = toPage.transformPoint(vx - NOTE_MARKER_HALF_PT, vy - NOTE_MARKER_HALF_PT)
        val p2 = toPage.transformPoint(vx + NOTE_MARKER_HALF_PT, vy + NOTE_MARKER_HALF_PT)
        val minX = minOf(p1.x, p2.x)
        val minY = minOf(p1.y, p2.y)
        val maxX = maxOf(p1.x, p2.x)
        val maxY = maxOf(p1.y, p2.y)
        return PDAnnotationText().apply {
            name = PDAnnotationText.NAME_NOTE
            contents = ann.text
            rectangle = PDRectangle(minX, minY, (maxX - minX).coerceAtLeast(1f), (maxY - minY).coerceAtLeast(1f))
            color = PDColor(
                floatArrayOf(
                    Color.red(NOTE_COLOR_ARGB) / COLOR_CHANNEL_MAX,
                    Color.green(NOTE_COLOR_ARGB) / COLOR_CHANNEL_MAX,
                    Color.blue(NOTE_COLOR_ARGB) / COLOR_CHANNEL_MAX,
                ),
                PDDeviceRGB.INSTANCE,
            )
        }
    }

    private fun drawAnnotation(
        cs: PDPageContentStream,
        pw: Float,
        ph: Float,
        ann: PdfAnnotation,
    ) {
        when (ann) {
            is PdfAnnotation.Highlight -> {
                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = HIGHLIGHT_ALPHA })
                setNonStrokingRgb(cs, ann.argb)
                cs.addRect(ann.rect.left * pw, (1f - ann.rect.bottom) * ph, ann.rect.width * pw, ann.rect.height * ph)
                cs.fill()
                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 1.0f })
            }
            is PdfAnnotation.InkStroke -> if (ann.points.size >= 2) {
                cs.setStrokingColor(
                    Color.red(ann.argb) / COLOR_CHANNEL_MAX,
                    Color.green(ann.argb) / COLOR_CHANNEL_MAX,
                    Color.blue(ann.argb) / COLOR_CHANNEL_MAX,
                )
                cs.setLineWidth((ann.strokeWidthNorm * pw).coerceAtLeast(MIN_INK_STROKE_WIDTH_PT))
                val p0 = ann.points.first()
                cs.moveTo(p0.first * pw, (1f - p0.second) * ph)
                for (i in 1 until ann.points.size) {
                    val pt = ann.points[i]
                    cs.lineTo(pt.first * pw, (1f - pt.second) * ph)
                }
                cs.stroke()
            }
            is PdfAnnotation.TextNote -> {
                setNonStrokingRgb(cs, NOTE_COLOR_ARGB)
                val nx = ann.nx * pw
                val ny = (1f - ann.ny) * ph
                cs.addRect(nx - NOTE_MARKER_HALF_PT, ny - NOTE_MARKER_HALF_PT, NOTE_MARKER_SIZE_PT, NOTE_MARKER_SIZE_PT)
                cs.fill()
            }
        }
    }

    private fun setNonStrokingRgb(cs: PDPageContentStream, argb: Int) {
        cs.setNonStrokingColor(
            Color.red(argb) / COLOR_CHANNEL_MAX,
            Color.green(argb) / COLOR_CHANNEL_MAX,
            Color.blue(argb) / COLOR_CHANNEL_MAX,
        )
    }
}
