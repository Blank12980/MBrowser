package app.mbrowser.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import androidx.annotation.StringRes
import androidx.exifinterface.media.ExifInterface
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.ocr.NormalizedRect
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class LocalMediaSource(
    val title: String,
    val path: String? = null,
    val uri: Uri? = null,
    val bytes: ByteArray? = null,
    val mimeType: String = "image/jpeg",
    val openInEditMode: Boolean = false,
    val onApplyEditedFile: ((File) -> Unit)? = null,
)

private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif")

fun isSupportedImageFilename(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions

fun isSupportedImageMime(mime: String?): Boolean =
    mime?.startsWith("image/", ignoreCase = true) == true

enum class CropAspectPreset(
    @param:StringRes val labelRes: Int?,
    private val fallbackLabel: String,
    val ratio: Float?,
) {
    FREE(R.string.doc_crop_free, "Free", null),
    SQUARE(null, "1:1", 1f),
    RATIO_4_3(null, "4:3", 4f / 3f),
    RATIO_16_9(null, "16:9", 16f / 9f),
    RATIO_3_4(null, "3:4", 3f / 4f);

    val label: String
        get() = labelRes?.let { docStr(it, fallbackLabel) } ?: fallbackLabel
}

enum class PhotoFilterPreset(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    ORIGINAL(R.string.doc_filter_original, "Original"),
    AUTO(R.string.doc_filter_auto, "Auto"),
    VIVID(R.string.doc_filter_vivid, "Vivid"),
    WARM(R.string.doc_filter_warm, "Warm"),
    COOL(R.string.doc_filter_cool, "Cool"),
    BW(R.string.doc_filter_bw, "B&W"),
    DOCUMENT(R.string.doc_filter_doc, "Document");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

enum class PhotoMarkupTool(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    BRUSH(R.string.doc_tool_brush, "Brush"),
    HIGHLIGHTER(R.string.doc_tool_highlighter, "Highlighter"),
    ARROW(R.string.doc_tool_arrow, "Arrow"),
    RECT(R.string.doc_tool_rect, "Rectangle"),
    OVAL(R.string.doc_tool_oval, "Oval"),
    BLUR(R.string.doc_tool_blur, "Blur"),
    TEXT(R.string.doc_tool_text, "Text");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

enum class PhotoExportFormat(val label: String, val ext: String, val mime: String) {
    JPEG("JPEG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
    WEBP("WebP", "webp", "image/webp"),
}

data class PhotoAdjustments(
    val brightness: Float = 0f,     // -100..100
    val contrast: Float = 0f,       // -100..100
    val saturation: Float = 0f,     // -100..100
    val warmth: Float = 0f,         // -100..100
    val sharpness: Float = 0f,      // 0..100 (local highlight crispness approximation)
    val vignette: Float = 0f,       // 0..100
)

sealed interface PhotoMarkupItem {
    data class Stroke(
        val points: List<Pair<Float, Float>>,
        val argb: Int,
        val strokeNorm: Float,
        val highlighter: Boolean = false,
    ) : PhotoMarkupItem

    data class Shape(
        val tool: PhotoMarkupTool, // ARROW, RECT, OVAL
        val start: Pair<Float, Float>,
        val end: Pair<Float, Float>,
        val argb: Int,
        val strokeNorm: Float,
    ) : PhotoMarkupItem

    data class PrivacyBlur(
        val rect: NormalizedRect,
        val pixelBlocks: Int = 18,
    ) : PhotoMarkupItem

    data class TextSticker(
        val text: String,
        val nx: Float,
        val ny: Float,
        val argb: Int,
    ) : PhotoMarkupItem
}

data class PhotoEditState(
    val rotationQuarterTurns: Int = 0, // 0..3 (x90 deg)
    val straightenDegrees: Float = 0f, // -45..45
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val cropRect: NormalizedRect = NormalizedRect(0f, 0f, 1f, 1f),
    val aspectPreset: CropAspectPreset = CropAspectPreset.FREE,
    val filter: PhotoFilterPreset = PhotoFilterPreset.ORIGINAL,
    val adjustments: PhotoAdjustments = PhotoAdjustments(),
    val markups: List<PhotoMarkupItem> = emptyList(),
) {
    val isModified: Boolean
        get() = rotationQuarterTurns % 4 != 0 ||
            straightenDegrees != 0f ||
            flipHorizontal ||
            flipVertical ||
            cropRect != NormalizedRect(0f, 0f, 1f, 1f) ||
            filter != PhotoFilterPreset.ORIGINAL ||
            adjustments != PhotoAdjustments() ||
            markups.isNotEmpty()
}

class PhotoEditHistory(initial: PhotoEditState = PhotoEditState()) {
    private val undoStack = ArrayDeque<PhotoEditState>()
    private val redoStack = ArrayDeque<PhotoEditState>()
    var current: PhotoEditState = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private companion object {
        const val MAX_UNDO_HISTORY = 40
    }

    fun commit(next: PhotoEditState) {
        if (next == current) return
        if (undoStack.size >= MAX_UNDO_HISTORY) undoStack.removeFirst()
        undoStack.addLast(current)
        redoStack.clear()
        current = next
    }

    fun undo(): PhotoEditState {
        if (undoStack.isEmpty()) return current
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): PhotoEditState {
        if (redoStack.isEmpty()) return current
        undoStack.addLast(current)
        current = redoStack.removeLast()
        return current
    }

    fun reset(): PhotoEditState {
        val fresh = PhotoEditState()
        if (current != fresh) commit(fresh)
        return current
    }
}

object PhotoEditorEngine {
    fun clampCropRect(rect: NormalizedRect, minSize: Float = 0.08f): NormalizedRect {
        val l = rect.left.coerceIn(0f, 1f - minSize)
        val t = rect.top.coerceIn(0f, 1f - minSize)
        val r = rect.right.coerceIn(l + minSize, 1f)
        val b = rect.bottom.coerceIn(t + minSize, 1f)
        return NormalizedRect(l, t, r, b)
    }

    fun decodeSourceBitmap(context: Context, source: LocalMediaSource, maxEdgePx: Int = 3072): Bitmap {
        fun openStream(): InputStream = when {
            source.bytes != null -> ByteArrayInputStream(source.bytes)
            source.path != null -> File(source.path).inputStream()
            source.uri != null -> checkNotNull(context.contentResolver.openInputStream(source.uri)) {
                docStr(R.string.doc_img_unavailable, "Image unavailable")
            }
            else -> error(docStr(R.string.doc_img_no_source, "Image source not specified"))
        }

        val orientation = runCatching {
            openStream().use { s ->
                ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) {
            docStr(R.string.doc_img_decode_err, "Failed to decode image")
        }

        var sample = 1
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        while (maxDim / sample > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = openStream().use { BitmapFactory.decodeStream(it, null, opts) }
            ?: error(docStr(R.string.doc_img_open_err, "Failed to open image"))

        val oriented = orientDecodedBitmap(raw, orientation)
        val curMax = max(oriented.width, oriented.height)
        if (curMax <= maxEdgePx) return oriented
        val s = maxEdgePx.toFloat() / curMax.toFloat()
        val finalBmp = Bitmap.createScaledBitmap(
            oriented,
            (oriented.width * s).roundToInt().coerceAtLeast(1),
            (oriented.height * s).roundToInt().coerceAtLeast(1),
            true,
        )
        if (finalBmp !== oriented) oriented.recycle()
        return finalBmp
    }

    private const val QUARTER_ROTATION_COUNT = 4
    private const val QUARTER_TURN_DEGREES = 90f
    private const val HALF_TURN_DEGREES = 180f
    private const val THREE_QUARTER_TURN_DEGREES = 270f
    private const val MIN_STRAIGHTEN_DEGREES = 0.2f
    private const val MAX_VIGNETTE_ALPHA = 180
    private const val VIGNETTE_ALPHA_SCALE = 165f
    private const val VIGNETTE_RADIUS_FACTOR = 0.72f
    private const val BLUR_MIN_DIMENSION_PX = 2
    private const val BLUR_MIN_DOWNSCALE_PX = 4
    private const val BLUR_MIN_DIVISOR = 6
    private const val HIGHLIGHTER_ALPHA = 115
    private const val OPAQUE_ALPHA = 255
    private const val HIGHLIGHTER_MIN_STROKE_PX = 14f
    private const val PEN_MIN_STROKE_PX = 4f
    private const val ARROW_MIN_HEAD_PX = 18f
    private const val ARROW_HEAD_RATIO = 0.032f
    private const val ARROW_HALF_ANGLE_RAD = Math.PI / 6.0
    private const val STICKER_MIN_TEXT_PX = 24f
    private const val STICKER_TEXT_RATIO = 0.045f
    private const val STICKER_SHADOW_RADIUS = 4f
    private const val STICKER_SHADOW_DY = 2f
    private const val STICKER_SHADOW_COLOR = 0xAA000000.toInt()
    private const val AUTO_FILTER_SATURATION = 1.12f
    private const val VIVID_FILTER_SATURATION = 1.42f
    private const val MIN_ENCODE_QUALITY = 30
    private const val MAX_ENCODE_QUALITY = 100

    private val autoFilterMatrix = floatArrayOf(
        1.12f, 0f, 0f, 0f, -10f,
        0f, 1.12f, 0f, 0f, -10f,
        0f, 0f, 1.12f, 0f, -10f,
        0f, 0f, 0f, 1f, 0f,
    )
    private val warmFilterMatrix = floatArrayOf(
        1.08f, 0f, 0f, 0f, 14f,
        0f, 1.02f, 0f, 0f, 4f,
        0f, 0f, 0.90f, 0f, -12f,
        0f, 0f, 0f, 1f, 0f,
    )
    private val coolFilterMatrix = floatArrayOf(
        0.90f, 0f, 0f, 0f, -10f,
        0f, 1.00f, 0f, 0f, 4f,
        0f, 0f, 1.12f, 0f, 14f,
        0f, 0f, 0f, 1f, 0f,
    )
    private val documentFilterMatrix = floatArrayOf(
        1.75f, 0f, 0f, 0f, -72f,
        0f, 1.75f, 0f, 0f, -72f,
        0f, 0f, 1.75f, 0f, -72f,
        0f, 0f, 0f, 1f, 0f,
    )

    fun orientDecodedBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(QUARTER_TURN_DEGREES)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(HALF_TURN_DEGREES)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(THREE_QUARTER_TURN_DEGREES)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(QUARTER_TURN_DEGREES)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(THREE_QUARTER_TURN_DEGREES)
                matrix.postScale(-1f, 1f)
            }
        }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    fun renderEditedBitmap(source: Bitmap, state: PhotoEditState, maxOutputEdge: Int = 3600): Bitmap {
        val cropped = transformAndCropSource(source, state, maxOutputEdge)
        val result = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val cm = buildColorMatrix(state.adjustments, state.filter)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            if (cm != null) colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(cropped, 0f, 0f, paint)
        cropped.recycle()
        drawVignetteIfNeeded(canvas, result.width, result.height, state.adjustments.vignette)
        for (item in state.markups) {
            drawMarkupItem(canvas, result, item)
        }
        return result
    }

    private fun transformAndCropSource(source: Bitmap, state: PhotoEditState, maxOutputEdge: Int): Bitmap {
        val geoMatrix = Matrix()
        val turns = ((state.rotationQuarterTurns % QUARTER_ROTATION_COUNT) + QUARTER_ROTATION_COUNT) % QUARTER_ROTATION_COUNT
        if (turns != 0) geoMatrix.postRotate(turns * QUARTER_TURN_DEGREES)
        if (state.flipHorizontal || state.flipVertical) {
            geoMatrix.postScale(if (state.flipHorizontal) -1f else 1f, if (state.flipVertical) -1f else 1f)
        }
        val oriented = if (geoMatrix.isIdentity) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, geoMatrix, true)
        }

        val straightened = if (kotlin.math.abs(state.straightenDegrees) >= MIN_STRAIGHTEN_DEGREES) {
            val rad = Math.toRadians(state.straightenDegrees.toDouble())
            val zoomFactor = (kotlin.math.abs(cos(rad)) + kotlin.math.abs(sin(rad))).toFloat()
            val out = Bitmap.createBitmap(oriented.width, oriented.height, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            val m = Matrix().apply {
                postTranslate(-oriented.width * 0.5f, -oriented.height * 0.5f)
                postRotate(state.straightenDegrees)
                postScale(zoomFactor, zoomFactor)
                postTranslate(oriented.width * 0.5f, oriented.height * 0.5f)
            }
            cv.drawBitmap(oriented, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            oriented.recycle()
            out
        } else {
            oriented
        }

        val crop = clampCropRect(state.cropRect)
        val cx = (crop.left * straightened.width).roundToInt().coerceIn(0, straightened.width - 1)
        val cy = (crop.top * straightened.height).roundToInt().coerceIn(0, straightened.height - 1)
        val cw = (crop.width * straightened.width).roundToInt().coerceIn(1, straightened.width - cx)
        val ch = (crop.height * straightened.height).roundToInt().coerceIn(1, straightened.height - cy)
        var cropped = Bitmap.createBitmap(straightened, cx, cy, cw, ch)
        if (cropped !== straightened) straightened.recycle()

        val longest = max(cropped.width, cropped.height)
        if (longest > maxOutputEdge) {
            val s = maxOutputEdge.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(
                cropped,
                (cropped.width * s).roundToInt().coerceAtLeast(1),
                (cropped.height * s).roundToInt().coerceAtLeast(1),
                true,
            )
            if (scaled !== cropped) cropped.recycle()
            cropped = scaled
        }
        return cropped
    }

    private fun drawVignetteIfNeeded(canvas: Canvas, width: Int, height: Int, vignette: Float) {
        if (vignette <= 1f) return
        val alpha = ((vignette / 100f) * VIGNETTE_ALPHA_SCALE).roundToInt().coerceIn(0, MAX_VIGNETTE_ALPHA)
        val rad = max(width, height) * VIGNETTE_RADIUS_FACTOR
        val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                width * 0.5f,
                height * 0.5f,
                rad,
                intArrayOf(0x00000000, android.graphics.Color.argb(alpha, 0, 0, 0)),
                floatArrayOf(0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)
    }

    private fun drawMarkupItem(canvas: Canvas, result: Bitmap, item: PhotoMarkupItem) {
        val w = result.width.toFloat()
        val h = result.height.toFloat()
        when (item) {
            is PhotoMarkupItem.PrivacyBlur -> drawPrivacyBlur(canvas, result, item, w, h)
            is PhotoMarkupItem.Stroke -> drawMarkupStroke(canvas, item, w, h)
            is PhotoMarkupItem.Shape -> drawMarkupShape(canvas, item, w, h)
            is PhotoMarkupItem.TextSticker -> {
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = item.argb
                    textSize = max(STICKER_MIN_TEXT_PX, w * STICKER_TEXT_RATIO)
                    isFakeBoldText = true
                    setShadowLayer(STICKER_SHADOW_RADIUS, 0f, STICKER_SHADOW_DY, STICKER_SHADOW_COLOR)
                }
                canvas.drawText(item.text, item.nx * w, item.ny * h, tp)
            }
        }
    }

    private fun drawPrivacyBlur(
        canvas: Canvas,
        result: Bitmap,
        item: PhotoMarkupItem.PrivacyBlur,
        w: Float,
        h: Float,
    ) {
        if (result.width < 1 || result.height < 1) return
        val rx = (item.rect.left * w).roundToInt().coerceIn(0, result.width - 1)
        val ry = (item.rect.top * h).roundToInt().coerceIn(0, result.height - 1)
        val maxW = (result.width - rx).coerceAtLeast(1)
        val maxH = (result.height - ry).coerceAtLeast(1)
        val rw = (item.rect.width * w).roundToInt().coerceIn(min(BLUR_MIN_DIMENSION_PX, maxW), maxW)
        val rh = (item.rect.height * h).roundToInt().coerceIn(min(BLUR_MIN_DIMENSION_PX, maxH), maxH)
        val patch = Bitmap.createBitmap(result, rx, ry, rw, rh)
        val smallW = min(rw, max(BLUR_MIN_DOWNSCALE_PX, rw / item.pixelBlocks.coerceAtLeast(BLUR_MIN_DIVISOR)))
        val smallH = min(rh, max(BLUR_MIN_DOWNSCALE_PX, rh / item.pixelBlocks.coerceAtLeast(BLUR_MIN_DIVISOR)))
        val down = Bitmap.createScaledBitmap(patch, smallW, smallH, true)
        val pixelated = Bitmap.createScaledBitmap(down, rw, rh, false)
        canvas.drawBitmap(pixelated, rx.toFloat(), ry.toFloat(), null)
        patch.recycle()
        down.recycle()
        pixelated.recycle()
    }

    private fun drawMarkupStroke(canvas: Canvas, item: PhotoMarkupItem.Stroke, w: Float, h: Float) {
        if (item.points.size < 2) return
        val p = Path().apply {
            moveTo(item.points.first().first * w, item.points.first().second * h)
            item.points.drop(1).forEach { lineTo(it.first * w, it.second * h) }
        }
        val minWidth = if (item.highlighter) HIGHLIGHTER_MIN_STROKE_PX else PEN_MIN_STROKE_PX
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.argb
            alpha = if (item.highlighter) HIGHLIGHTER_ALPHA else OPAQUE_ALPHA
            style = Paint.Style.STROKE
            strokeWidth = (item.strokeNorm * w).coerceAtLeast(minWidth)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(p, sp)
    }

    private fun drawMarkupShape(canvas: Canvas, item: PhotoMarkupItem.Shape, w: Float, h: Float) {
        val sx = item.start.first * w
        val sy = item.start.second * h
        val ex = item.end.first * w
        val ey = item.end.second * h
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.argb
            style = Paint.Style.STROKE
            strokeWidth = (item.strokeNorm * w).coerceAtLeast(PEN_MIN_STROKE_PX)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        when (item.tool) {
            PhotoMarkupTool.RECT -> canvas.drawRect(min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey), sp)
            PhotoMarkupTool.OVAL -> canvas.drawOval(RectF(min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey)), sp)
            PhotoMarkupTool.ARROW -> {
                canvas.drawLine(sx, sy, ex, ey, sp)
                val angle = kotlin.math.atan2((ey - sy).toDouble(), (ex - sx).toDouble())
                val headLen = max(ARROW_MIN_HEAD_PX, w * ARROW_HEAD_RATIO)
                val a1 = angle - ARROW_HALF_ANGLE_RAD
                val a2 = angle + ARROW_HALF_ANGLE_RAD
                canvas.drawLine(ex, ey, (ex - headLen * cos(a1)).toFloat(), (ey - headLen * sin(a1)).toFloat(), sp)
                canvas.drawLine(ex, ey, (ex - headLen * cos(a2)).toFloat(), (ey - headLen * sin(a2)).toFloat(), sp)
            }
            else -> {}
        }
    }

    private fun buildColorMatrix(adj: PhotoAdjustments, filter: PhotoFilterPreset): ColorMatrix? {
        if (adj == PhotoAdjustments() && filter == PhotoFilterPreset.ORIGINAL) return null
        val matrix = ColorMatrix()

        // Saturation + Sharpness crispness boost
        val sat = (1f + adj.saturation / 100f).coerceIn(0f, 2.2f)
        val satM = ColorMatrix().apply { setSaturation(sat) }
        matrix.postConcat(satM)

        // Contrast + Brightness
        val contrastGain = (1f + (adj.contrast + adj.sharpness * 0.25f) / 100f).coerceIn(0.3f, 2.5f)
        val brightOffset = (adj.brightness / 100f) * 180f + (1f - contrastGain) * 128f
        val warmthShift = (adj.warmth / 100f) * 28f
        matrix.postConcat(
            ColorMatrix(
                floatArrayOf(
                    contrastGain, 0f, 0f, 0f, brightOffset + warmthShift,
                    0f, contrastGain, 0f, 0f, brightOffset,
                    0f, 0f, contrastGain, 0f, brightOffset - warmthShift,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )

        // Filter preset
        when (filter) {
            PhotoFilterPreset.ORIGINAL -> {}
            PhotoFilterPreset.AUTO -> {
                matrix.postConcat(ColorMatrix().apply { setSaturation(AUTO_FILTER_SATURATION) })
                matrix.postConcat(ColorMatrix(autoFilterMatrix))
            }
            PhotoFilterPreset.VIVID -> {
                matrix.postConcat(ColorMatrix().apply { setSaturation(VIVID_FILTER_SATURATION) })
            }
            PhotoFilterPreset.WARM -> {
                matrix.postConcat(ColorMatrix(warmFilterMatrix))
            }
            PhotoFilterPreset.COOL -> {
                matrix.postConcat(ColorMatrix(coolFilterMatrix))
            }
            PhotoFilterPreset.BW -> {
                matrix.postConcat(ColorMatrix().apply { setSaturation(0f) })
            }
            PhotoFilterPreset.DOCUMENT -> {
                matrix.postConcat(ColorMatrix().apply { setSaturation(0f) })
                // High-contrast crisp document scan enhancement
                matrix.postConcat(ColorMatrix(documentFilterMatrix))
            }
        }
        return matrix
    }

    @Suppress("DEPRECATION")
    fun encodeBitmap(bitmap: Bitmap, format: PhotoExportFormat, quality: Int = 92): ByteArray {
        val bos = ByteArrayOutputStream()
        val cf = when (format) {
            PhotoExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
            PhotoExportFormat.PNG -> Bitmap.CompressFormat.PNG
            PhotoExportFormat.WEBP -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
        }
        bitmap.compress(cf, quality.coerceIn(MIN_ENCODE_QUALITY, MAX_ENCODE_QUALITY), bos)
        return bos.toByteArray()
    }
}
