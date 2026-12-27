package app.mbrowser.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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


object PhotoEditorEngine {
    private const val MAX_IMAGE_SOURCE_BYTES = 64L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 32 * 1024

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    fun clampCropRect(rect: NormalizedRect, minSize: Float = 0.08f): NormalizedRect {
        val safeMin = minSize.finiteOr(0.08f).coerceIn(0.01f, 0.9f)
        val l = rect.left.finiteOr(0f).coerceIn(0f, 1f - safeMin)
        val t = rect.top.finiteOr(0f).coerceIn(0f, 1f - safeMin)
        val r = rect.right.finiteOr(1f).coerceIn(l + safeMin, 1f)
        val b = rect.bottom.finiteOr(1f).coerceIn(t + safeMin, 1f)
        return NormalizedRect(l, t, r, b)
    }

    fun decodeSourceBitmap(context: Context, source: LocalMediaSource, maxEdgePx: Int = 3072): Bitmap {
        var tempCopy: File? = null
        try {
            val localFile: File? = when {
                source.bytes != null -> null
                source.path != null -> File(source.path)
                source.uri != null -> {
                    tempCopy = stageUriToTempFile(context, source.uri)
                    tempCopy
                }
                else -> error(docStr(R.string.doc_img_no_source, "Image source not specified"))
            }
            val openStream: () -> InputStream = {
                when {
                    source.bytes != null -> ByteArrayInputStream(source.bytes)
                    localFile != null -> localFile.inputStream()
                    else -> error(docStr(R.string.doc_img_no_source, "Image source not specified"))
                }
            }
            return decodeFromStreamFactory(openStream, maxEdgePx)
        } finally {
            runCatching { tempCopy?.delete() }
        }
    }

    private fun stageUriToTempFile(context: Context, uri: Uri): File {
        val input = checkNotNull(context.contentResolver.openInputStream(uri)) {
            docStr(R.string.doc_img_unavailable, "Image unavailable")
        }
        val tmp = File.createTempFile("mb_photo_src_", ".tmp", context.cacheDir)
        var ok = false
        try {
            input.use { src -> tmp.outputStream().use { out -> copyBoundedImageStream(src, out) } }
            ok = true
            return tmp
        } finally {
            if (!ok) tmp.delete()
        }
    }

    private fun copyBoundedImageStream(src: InputStream, out: java.io.OutputStream) {
        var total = 0L
        val buf = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val n = src.read(buf)
            if (n < 0) break
            total += n
            check(total <= MAX_IMAGE_SOURCE_BYTES) {
                docStr(R.string.doc_doc_too_large, "File exceeds built-in viewer limit")
            }
            out.write(buf, 0, n)
        }
    }

    private fun decodeFromStreamFactory(openStream: () -> InputStream, maxEdgePx: Int): Bitmap {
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
        // Apply color adjustments, privacy blurs, and markups in SOURCE coordinate space FIRST
        // so crop/rotate/flip/straighten can never shift a blur or redaction off PII.
        val working = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        var committed = false
        try {
            val canvas = Canvas(working)
            val cm = buildColorMatrix(state.adjustments, state.filter)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                if (cm != null) colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(source, 0f, 0f, paint)
            for (item in state.markups) {
                drawMarkupItem(canvas, working, item)
            }
            val transformed = transformAndCropSource(working, state, maxOutputEdge)
            val finalCanvas = Canvas(transformed)
            drawVignetteIfNeeded(finalCanvas, transformed.width, transformed.height, state.adjustments.vignette)
            committed = true
            return transformed
        } finally {
            working.recycle()
            if (!committed) {
                // Any owned intermediate inside transformAndCropSource is recycled in its own finally.
            }
        }
    }

    private fun transformAndCropSource(source: Bitmap, state: PhotoEditState, maxOutputEdge: Int): Bitmap {
        val safeEdge = maxOutputEdge.coerceAtLeast(1)
        val oriented = orientForEdit(source, state)
        var straightened: Bitmap? = null
        var result: Bitmap? = null
        try {
            straightened = straightenIfNeeded(oriented, state.straightenDegrees)
            if (oriented !== source && oriented !== straightened) oriented.recycle()
            result = cropAndScaleBitmap(straightened, state.cropRect, safeEdge)
            return result
        } finally {
            recycleIfUnowned(oriented, source, straightened, result)
            recycleIfUnowned(straightened, source, oriented, result)
        }
    }

    private fun recycleIfUnowned(candidate: Bitmap?, vararg keepRefs: Bitmap?) {
        if (candidate != null && !candidate.isRecycled && keepRefs.none { it === candidate }) {
            candidate.recycle()
        }
    }

    private fun orientForEdit(source: Bitmap, state: PhotoEditState): Bitmap {
        val geoMatrix = Matrix()
        val turns = ((state.rotationQuarterTurns % QUARTER_ROTATION_COUNT) + QUARTER_ROTATION_COUNT) % QUARTER_ROTATION_COUNT
        if (turns != 0) geoMatrix.postRotate(turns * QUARTER_TURN_DEGREES)
        if (state.flipHorizontal || state.flipVertical) {
            geoMatrix.postScale(if (state.flipHorizontal) -1f else 1f, if (state.flipVertical) -1f else 1f)
        }
        return if (geoMatrix.isIdentity) source else Bitmap.createBitmap(source, 0, 0, source.width, source.height, geoMatrix, true)
    }

    private fun straightenIfNeeded(oriented: Bitmap, rawDegrees: Float): Bitmap {
        val safeStraighten = rawDegrees.finiteOr(0f).coerceIn(-MAX_STRAIGHTEN_DEGREES, MAX_STRAIGHTEN_DEGREES)
        if (kotlin.math.abs(safeStraighten) < MIN_STRAIGHTEN_DEGREES) return oriented
        val rad = Math.toRadians(safeStraighten.toDouble())
        val c = kotlin.math.abs(cos(rad))
        val s = kotlin.math.abs(sin(rad))
        val fw = oriented.width.toDouble().coerceAtLeast(1.0)
        val fh = oriented.height.toDouble().coerceAtLeast(1.0)
        val zoomFactor = max((fw * c + fh * s) / fw, (fh * c + fw * s) / fh).toFloat()
        val out = Bitmap.createBitmap(oriented.width, oriented.height, Bitmap.Config.ARGB_8888)
        val m = Matrix().apply {
            postTranslate(-oriented.width * 0.5f, -oriented.height * 0.5f)
            postRotate(safeStraighten)
            postScale(zoomFactor, zoomFactor)
            postTranslate(oriented.width * 0.5f, oriented.height * 0.5f)
        }
        Canvas(out).drawBitmap(oriented, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun cropAndScaleBitmap(source: Bitmap, rawCrop: NormalizedRect, safeEdge: Int): Bitmap {
        val crop = clampCropRect(rawCrop)
        val cx = (crop.left * source.width).roundToInt().coerceIn(0, source.width - 1)
        val cy = (crop.top * source.height).roundToInt().coerceIn(0, source.height - 1)
        val cw = (crop.width * source.width).roundToInt().coerceIn(1, source.width - cx)
        val ch = (crop.height * source.height).roundToInt().coerceIn(1, source.height - cy)
        val cropped = Bitmap.createBitmap(source, cx, cy, cw, ch)
        val longest = max(cropped.width, cropped.height)
        if (longest <= safeEdge) return cropped
        val s = safeEdge.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            cropped,
            (cropped.width * s).roundToInt().coerceAtLeast(1),
            (cropped.height * s).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    private const val MAX_STRAIGHTEN_DEGREES = 45f

    private fun drawVignetteIfNeeded(canvas: Canvas, width: Int, height: Int, vignette: Float) {
        val safeVignette = vignette.finiteOr(0f)
        if (safeVignette <= 1f) return
        val alpha = ((safeVignette / 100f) * VIGNETTE_ALPHA_SCALE).roundToInt().coerceIn(0, MAX_VIGNETTE_ALPHA)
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
        val rLeft = item.rect.left.finiteOr(0f).coerceIn(0f, 1f)
        val rTop = item.rect.top.finiteOr(0f).coerceIn(0f, 1f)
        val rRight = item.rect.right.finiteOr(rLeft).coerceIn(rLeft, 1f)
        val rBottom = item.rect.bottom.finiteOr(rTop).coerceIn(rTop, 1f)
        val rx = (rLeft * w).roundToInt().coerceIn(0, result.width - 1)
        val ry = (rTop * h).roundToInt().coerceIn(0, result.height - 1)
        val maxW = (result.width - rx).coerceAtLeast(1)
        val maxH = (result.height - ry).coerceAtLeast(1)
        val rw = ((rRight - rLeft) * w).roundToInt().coerceIn(min(BLUR_MIN_DIMENSION_PX, maxW), maxW)
        val rh = ((rBottom - rTop) * h).roundToInt().coerceIn(min(BLUR_MIN_DIMENSION_PX, maxH), maxH)
        val divisor = item.pixelBlocks.coerceAtLeast(BLUR_MIN_DIVISOR)
        val smallW = (rw / divisor).coerceIn(1, max(1, rw / BLUR_MIN_DOWNSCALE_PX))
        val smallH = (rh / divisor).coerceIn(1, max(1, rh / BLUR_MIN_DOWNSCALE_PX))
        var patch: Bitmap? = null
        var down: Bitmap? = null
        var pixelated: Bitmap? = null
        try {
            patch = Bitmap.createBitmap(result, rx, ry, rw, rh)
            down = Bitmap.createScaledBitmap(patch, smallW, smallH, true)
            pixelated = Bitmap.createScaledBitmap(down, rw, rh, false)
            val srcPaint = Paint().apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
                isFilterBitmap = false
            }
            canvas.drawBitmap(pixelated, rx.toFloat(), ry.toFloat(), srcPaint)
        } finally {
            if (pixelated != null && pixelated !== down && pixelated !== patch) pixelated.recycle()
            if (down != null && down !== patch) down.recycle()
            if (patch != null) patch.recycle()
        }
    }

    private fun drawMarkupStroke(canvas: Canvas, item: PhotoMarkupItem.Stroke, w: Float, h: Float) {
        val validPts = item.points.filter { it.first.isFinite() && it.second.isFinite() }
        if (validPts.size < 2) return
        val p = Path().apply {
            moveTo(validPts.first().first * w, validPts.first().second * h)
            validPts.drop(1).forEach { lineTo(it.first * w, it.second * h) }
        }
        val minWidth = if (item.highlighter) HIGHLIGHTER_MIN_STROKE_PX else PEN_MIN_STROKE_PX
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.argb
            alpha = if (item.highlighter) HIGHLIGHTER_ALPHA else OPAQUE_ALPHA
            style = Paint.Style.STROKE
            strokeWidth = (item.strokeNorm.finiteOr(0.01f) * w).coerceAtLeast(minWidth)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(p, sp)
    }

    private fun drawMarkupShape(canvas: Canvas, item: PhotoMarkupItem.Shape, w: Float, h: Float) {
        val sx = item.start.first.finiteOr(0f) * w
        val sy = item.start.second.finiteOr(0f) * h
        val ex = item.end.first.finiteOr(0f) * w
        val ey = item.end.second.finiteOr(0f) * h
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.argb
            style = Paint.Style.STROKE
            strokeWidth = (item.strokeNorm.finiteOr(0.01f) * w).coerceAtLeast(PEN_MIN_STROKE_PX)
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
        val sat = (1f + adj.saturation.finiteOr(0f) / 100f).coerceIn(0f, 2.2f)
        val satM = ColorMatrix().apply { setSaturation(sat) }
        matrix.postConcat(satM)

        // Contrast + Brightness
        val contrastGain = (1f + (adj.contrast.finiteOr(0f) + adj.sharpness.finiteOr(0f) * 0.25f) / 100f).coerceIn(0.3f, 2.5f)
        val brightOffset = (adj.brightness.finiteOr(0f) / 100f) * 180f + (1f - contrastGain) * 128f
        val warmthShift = (adj.warmth.finiteOr(0f) / 100f) * 28f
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

    fun encodeBitmap(bitmap: Bitmap, format: PhotoExportFormat, quality: Int = 92): ByteArray {
        val clampedQuality = quality.coerceIn(MIN_ENCODE_QUALITY, MAX_ENCODE_QUALITY)
        val bos = ByteArrayOutputStream()
        val cf = when (format) {
            PhotoExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
            PhotoExportFormat.PNG -> Bitmap.CompressFormat.PNG
            PhotoExportFormat.WEBP -> resolveWebpCompressFormat(clampedQuality)
        }
        if (format == PhotoExportFormat.JPEG && bitmap.hasAlpha()) {
            val flattened = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            try {
                val c = Canvas(flattened)
                c.drawColor(Color.WHITE)
                c.drawBitmap(bitmap, 0f, 0f, null)
                flattened.compress(cf, clampedQuality, bos)
            } finally {
                flattened.recycle()
            }
        } else {
            bitmap.compress(cf, clampedQuality, bos)
        }
        return bos.toByteArray()
    }

    private fun resolveWebpCompressFormat(quality: Int): Bitmap.CompressFormat =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            if (quality >= MAX_ENCODE_QUALITY) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.valueOf("WEBP")
        }
}
