package app.mbrowser.engine

import android.content.Context
import android.graphics.Color
import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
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
 * Burns highlights and ink strokes cleanly into a PDF copy using PDFBox PDPageContentStream.
 */
object PdfAnnotator {
    private const val MIN_INK_STROKE_WIDTH_PT = 1.2f
    private const val NOTE_MARKER_HALF_PT = 6f
    private const val NOTE_MARKER_SIZE_PT = 12f
    private const val COLOR_CHANNEL_MAX = 255f
    private const val HIGHLIGHT_ALPHA = 0.36f
    private const val NOTE_COLOR_ARGB = 0xFFFFC107.toInt()

    suspend fun saveAnnotatedPdf(
        context: Context,
        source: LocalDocumentSource,
        annotations: List<PdfAnnotation>,
        outFile: File,
        password: String? = null,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            PdfTextExtractor.openPdDocument(context, source, password).use { doc ->
                if (doc.isEncrypted) {
                    doc.setAllSecurityToBeRemoved(true)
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
            outFile
        }
    }

    private fun writePageAnnotations(
        doc: PDDocument,
        page: com.tom_roush.pdfbox.pdmodel.PDPage,
        annotations: List<PdfAnnotation>,
    ) {
        val box = page.cropBox ?: page.mediaBox
        PDPageContentStream(
            doc,
            page,
            PDPageContentStream.AppendMode.APPEND,
            true,
            true,
        ).use { cs ->
            for (ann in annotations) {
                drawAnnotation(cs, box, ann)
            }
        }
    }

    private fun drawAnnotation(
        cs: PDPageContentStream,
        box: com.tom_roush.pdfbox.pdmodel.common.PDRectangle,
        ann: PdfAnnotation,
    ) {
        val pw = box.width
        val ph = box.height
        val ox = box.lowerLeftX
        val oy = box.lowerLeftY
        when (ann) {
            is PdfAnnotation.Highlight -> {
                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = HIGHLIGHT_ALPHA })
                setNonStrokingRgb(cs, ann.argb)
                cs.addRect(ox + ann.rect.left * pw, oy + (1f - ann.rect.bottom) * ph, ann.rect.width * pw, ann.rect.height * ph)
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
                cs.moveTo(ox + p0.first * pw, oy + (1f - p0.second) * ph)
                for (i in 1 until ann.points.size) {
                    val pt = ann.points[i]
                    cs.lineTo(ox + pt.first * pw, oy + (1f - pt.second) * ph)
                }
                cs.stroke()
            }
            is PdfAnnotation.TextNote -> {
                setNonStrokingRgb(cs, NOTE_COLOR_ARGB)
                val nx = ox + ann.nx * pw
                val ny = oy + (1f - ann.ny) * ph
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
