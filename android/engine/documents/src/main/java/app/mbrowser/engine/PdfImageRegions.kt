package app.mbrowser.engine

import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage

private const val FULL_ROTATION = 360
private const val ROTATE_90 = 90
private const val ROTATE_180 = 180
private const val ROTATE_270 = 270
private const val MAX_RASTER_AREAS_PER_PAGE = 96
private const val MIN_RASTER_IMAGE_PX = 12
private const val MIN_RASTER_FRACTION = 0.012f

fun NormalizedRect.toPdfDisplay(rotation: Int): NormalizedRect = when (((rotation % FULL_ROTATION) + FULL_ROTATION) % FULL_ROTATION) {
    ROTATE_90 -> NormalizedRect(1f - bottom, left, 1f - top, right)
    ROTATE_180 -> NormalizedRect(1f - right, 1f - bottom, 1f - left, 1f - top)
    ROTATE_270 -> NormalizedRect(top, 1f - right, bottom, 1f - left)
    else -> this
}.clamped()

fun rasterAreasOf(page: PDPage): List<NormalizedRect> {
    val collector = PdfImageRegions(page)
    collector.processPage(page)
    return collector.areas.toList()
}

private class PdfImageRegions(page: PDPage) : PDFGraphicsStreamEngine(page) {
    val areas = mutableListOf<NormalizedRect>()
    private var path = Path()
    private var start: PointF? = null
    private var current: PointF? = null
    private var pendingClip: Path.FillType? = null

    override fun drawImage(image: PDImage) {
        if (areas.size >= MAX_RASTER_AREAS_PER_PAGE ||
            image.width < MIN_RASTER_IMAGE_PX ||
            image.height < MIN_RASTER_IMAGE_PX
        ) return
        val matrix = graphicsState.currentTransformationMatrix
        val points = listOf(matrix.transformPoint(0f, 0f), matrix.transformPoint(1f, 0f),
            matrix.transformPoint(0f, 1f), matrix.transformPoint(1f, 1f))
        val clip = graphicsState.currentClippingPath.bounds
        val visible = RectF(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        if (!visible.intersect(clip.left.toFloat(), clip.top.toFloat(), clip.right.toFloat(), clip.bottom.toFloat())) return
        val crop = page.cropBox ?: page.mediaBox ?: return
        if (crop.width <= 0f || crop.height <= 0f) return
        val mapped = NormalizedRect(
            (visible.left - crop.lowerLeftX) / crop.width,
            (crop.upperRightY - visible.bottom) / crop.height,
            (visible.right - crop.lowerLeftX) / crop.width,
            (crop.upperRightY - visible.top) / crop.height,
        ).toPdfDisplay(page.rotation)
        if (mapped.width >= MIN_RASTER_FRACTION && mapped.height >= MIN_RASTER_FRACTION && mapped !in areas) areas += mapped
    }

    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
        moveTo(p0.x, p0.y)
        lineTo(p1.x, p1.y)
        lineTo(p2.x, p2.y)
        lineTo(p3.x, p3.y)
        closePath()
    }

    override fun moveTo(x: Float, y: Float) {
        path.moveTo(x, y)
        current = PointF(x, y).also { start = it }
    }

    override fun lineTo(x: Float, y: Float) {
        path.lineTo(x, y)
        current = PointF(x, y)
    }

    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        path.cubicTo(x1, y1, x2, y2, x3, y3)
        current = PointF(x3, y3)
    }

    override fun getCurrentPoint(): PointF? = current

    override fun clip(windingRule: Path.FillType) {
        pendingClip = windingRule
    }

    override fun closePath() {
        path.close()
        current = start
    }

    override fun endPath() {
        pendingClip?.let {
            path.fillType = it
            graphicsState.intersectClippingPath(path)
        }
        path = Path()
        current = null
        start = null
        pendingClip = null
    }

    override fun strokePath() = endPath()
    override fun fillPath(windingRule: Path.FillType) = endPath()
    override fun fillAndStrokePath(windingRule: Path.FillType) = endPath()
    override fun shadingFill(shadingName: COSName) = Unit
}
