package app.mbrowser.engine

import android.content.Context
import android.graphics.Color
import app.mbrowser.engine.ocr.NormalizedRect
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
                    if (pageIdx !in 0 until doc.numberOfPages) continue
                    val page = doc.getPage(pageIdx)
                    val box = page.cropBox ?: page.mediaBox
                    val pw = box.width
                    val ph = box.height
                    val ox = box.lowerLeftX
                    val oy = box.lowerLeftY

                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true,
                    ).use { cs ->
                        for (ann in list) {
                            when (ann) {
                                is PdfAnnotation.Highlight -> {
                                    val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.36f }
                                    cs.setGraphicsStateParameters(gs)
                                    val r = Color.red(ann.argb) / 255f
                                    val g = Color.green(ann.argb) / 255f
                                    val b = Color.blue(ann.argb) / 255f
                                    cs.setNonStrokingColor(r, g, b)
                                    val rx = ox + ann.rect.left * pw
                                    val ry = oy + (1f - ann.rect.bottom) * ph
                                    val rw = ann.rect.width * pw
                                    val rh = ann.rect.height * ph
                                    cs.addRect(rx, ry, rw, rh)
                                    cs.fill()
                                    val fullAlpha = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 1.0f }
                                    cs.setGraphicsStateParameters(fullAlpha)
                                }
                                is PdfAnnotation.InkStroke -> {
                                    if (ann.points.size < 2) continue
                                    val r = Color.red(ann.argb) / 255f
                                    val g = Color.green(ann.argb) / 255f
                                    val b = Color.blue(ann.argb) / 255f
                                    cs.setStrokingColor(r, g, b)
                                    cs.setLineWidth((ann.strokeWidthNorm * pw).coerceAtLeast(1.2f))
                                    val p0 = ann.points.first()
                                    cs.moveTo(ox + p0.first * pw, oy + (1f - p0.second) * ph)
                                    for (i in 1 until ann.points.size) {
                                        val pt = ann.points[i]
                                        cs.lineTo(ox + pt.first * pw, oy + (1f - pt.second) * ph)
                                    }
                                    cs.stroke()
                                }
                                is PdfAnnotation.TextNote -> {
                                    val r = Color.red(0xFFFFC107.toInt()) / 255f
                                    val g = Color.green(0xFFFFC107.toInt()) / 255f
                                    val b = Color.blue(0xFFFFC107.toInt()) / 255f
                                    cs.setNonStrokingColor(r, g, b)
                                    val nx = ox + ann.nx * pw
                                    val ny = oy + (1f - ann.ny) * ph
                                    cs.addRect(nx - 6f, ny - 6f, 12f, 12f)
                                    cs.fill()
                                }
                            }
                        }
                    }
                }
                outFile.parentFile?.mkdirs()
                doc.save(outFile)
            }
            outFile
        }
    }
}
