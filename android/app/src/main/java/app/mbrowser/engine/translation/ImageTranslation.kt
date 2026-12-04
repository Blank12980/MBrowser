package app.mbrowser.engine.translation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.exifinterface.media.ExifInterface
import android.os.Build
import app.mbrowser.engine.PhotoEditorEngine
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.rust.ImageOverlayBlockDto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.math.min

internal data class ImageTextRegion(
    val block: TranslationBlock,
    val bounds: NormalizedRect,
    val speechBubble: NormalizedRect? = null,
    val angle: Float = 0f,
    val subtitle: Boolean = false,
) {
    fun atSource(documentId: String, pageId: String, locator: String) = copy(block = block.copy(
        source = TranslationSourceRef(documentId, pageId, TranslationSourceKind.RASTER, locator),
        region = bounds,
    ))

    fun inPage(area: NormalizedRect): ImageTextRegion {
        fun NormalizedRect.mapToPage() = NormalizedRect(
            area.left + left * area.width, area.top + top * area.height,
            area.left + right * area.width, area.top + bottom * area.height,
        ).clamped()
        val mapped = bounds.mapToPage()
        return copy(block = block.copy(region = mapped), bounds = mapped, speechBubble = speechBubble?.mapToPage())
    }

    fun placedBounds(): NormalizedRect {
        if (!subtitle) return bounds
        val height = bounds.height.coerceIn(.025f, .075f)
        val top = if (bounds.bottom + height + .006f <= 1f) bounds.bottom + .006f else (bounds.top - height - .006f).coerceAtLeast(0f)
        val width = (bounds.width * 1.3f).coerceIn(.16f, .8f)
        val left = (bounds.centerX - width / 2f).coerceIn(0f, 1f - width)
        return NormalizedRect(left, top, left + width, top + height)
    }

    fun overlay(text: String) = ImageOverlayBlockDto(
        id = block.id,
        xPct = placedBounds().left * 100.0,
        yPct = placedBounds().top * 100.0,
        wPct = placedBounds().width * 100.0,
        hPct = placedBounds().height * 100.0,
        translatedText = text,
    )
}

@Serializable
internal data class CachedImageText(
    val text: String,
    val bounds: NormalizedRect,
    val kind: String = "dialogue",
    val speechBubble: NormalizedRect? = null,
    val angle: Float = 0f,
)

internal fun List<CachedImageText>.asImageRegions(group: String, source: String): List<ImageTextRegion> =
    mapIndexed { index, region ->
        ImageTextRegion(TranslationBlock("$group:$index", region.text, source.ifBlank { "und" }, region.kind, group),
            region.bounds, region.speechBubble, region.angle)
    }

internal fun List<ImageTextRegion>.withSoundEffects(mode: ComicSoundEffects): List<ImageTextRegion> = when (mode) {
    ComicSoundEffects.KEEP_ORIGINAL -> filter { it.block.kind != "sfx" }
    ComicSoundEffects.TRANSLATE -> this
    ComicSoundEffects.SUBTITLE -> map { if (it.block.kind == "sfx") it.copy(subtitle = true) else it }
}

internal suspend fun bitmapFingerprint(bitmap: Bitmap): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val row = IntArray(bitmap.width)
    val bytes = ByteBuffer.allocate(bitmap.width * 4)
    for (y in 0 until bitmap.height) {
        if (y % 64 == 0) currentCoroutineContext().ensureActive()
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        bytes.asIntBuffer().put(row)
        digest.update(bytes.array())
    }
    return "${bitmap.width}x${bitmap.height}:" + digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun decodeOcrBitmap(bytes: ByteArray, dimension: Int): Bitmap? {
    val opts = translationBitmapBounds(bytes) ?: return null
    var sample = 1
    val widthLimit = dimension.coerceIn(640, 2200)
    while (min(opts.outWidth, opts.outHeight) / sample > widthLimit ||
        opts.outWidth.toLong() * opts.outHeight / (sample.toLong() * sample) > 8_000_000L
    ) sample *= 2
    return decodeOrientedBitmap(bytes, sample)
}

internal fun decodeOriginalTranslationBitmap(bytes: ByteArray): Bitmap? {
    val opts = translationBitmapBounds(bytes) ?: return null
    // Leave room for the original, its editable copy and the encoded bridge payload.
    val maxPixels = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 20).coerceAtLeast(1_500_000L)
    var sample = 1
    while ((opts.outWidth.toLong() / sample) * (opts.outHeight.toLong() / sample) > maxPixels) {
        sample *= 2
    }
    return decodeOrientedBitmap(bytes, sample)
}

private fun translationBitmapBounds(bytes: ByteArray): BitmapFactory.Options? =
    BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
    }.takeIf { it.outWidth > 0 && it.outHeight > 0 }

private fun decodeOrientedBitmap(bytes: ByteArray, sample: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val output = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val orientation = runCatching {
        ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    return PhotoEditorEngine.orientDecodedBitmap(output, orientation)
}

internal fun encodeWebTranslationBitmap(bitmap: Bitmap): String? {
    val maxBytes = 8 * 1024 * 1024
    val encoded = ByteArrayOutputStream()
    val output = object : OutputStream() {
        override fun write(value: Int) {
            if (encoded.size() == maxBytes) throw IOException("Image payload exceeds bridge limit")
            encoded.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > maxBytes - encoded.size()) throw IOException("Image payload exceeds bridge limit")
            encoded.write(bytes, offset, length)
        }
    }
    val useWebp = Build.VERSION.SDK_INT >= 30 && bitmap.width <= 16_380 && bitmap.height <= 16_380
    val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
    val quality = if (useWebp) 88 else 90
    val success = try { bitmap.compress(format, quality, output) } catch (_: IOException) { false }
    if (!success) return null
    val mime = if (useWebp) "webp" else "jpeg"
    return "data:image/$mime;base64," + android.util.Base64.encodeToString(encoded.toByteArray(), android.util.Base64.NO_WRAP)
}

internal suspend fun recognizeImageRegions(
    bitmap: Bitmap,
    group: String,
    source: String,
    recognize: suspend (Bitmap) -> List<OcrLine>,
): List<ImageTextRegion> {
    val lines = mutableListOf<Pair<OcrLine, Float>>()
    val tileHeight = (bitmap.width * 1.6f).toInt().coerceAtLeast(1).coerceAtMost(bitmap.height)
    var y = 0
    while (y < bitmap.height) {
        currentCoroutineContext().ensureActive()
        val height = min(tileHeight, bitmap.height - y)
        val tile = Bitmap.createBitmap(bitmap, 0, y, bitmap.width, height)
        try {
            val recognized = recognize(tile)
            for (line in recognized) {
                if (line.text.isBlank()) continue
                fun toImage(bounds: NormalizedRect) = bounds.copy(
                    top = (bounds.top * height + y) / bitmap.height,
                    bottom = (bounds.bottom * height + y) / bitmap.height,
                ).clamped()
                val mapped = toImage(line.bounds)
                val candidate = line.copy(bounds = mapped, speechBubble = line.speechBubble?.let(::toImage)) to
                    ocrLineAngle(line, tile.width, tile.height)
                val duplicate = lines.indexOfFirst { (prior) ->
                    val iou = intersectionFraction(prior.bounds, mapped)
                    (prior.text == line.text && iou > .55f) || iou > .68f
                }
                if (duplicate == -1) lines += candidate
                else {
                    val existing = lines[duplicate]
                    val preferNew = when {
                        existing.first.speechBubble == null && candidate.first.speechBubble != null -> true
                        line.text.length > existing.first.text.length && intersectionFraction(existing.first.bounds, mapped) > .75f -> true
                        else -> existing.first.confidence < line.confidence
                    }
                    if (preferNew) lines[duplicate] = candidate
                }
            }
        } finally {
            if (tile !== bitmap) tile.recycle()
        }
        if (y + height == bitmap.height) break
        y += (tileHeight * .82f).toInt().coerceAtLeast(1)
    }
    val vertical = source.startsWith("ja") &&
        lines.count { (line) -> line.bounds.height * bitmap.height > line.bounds.width * bitmap.width * 1.5f } > lines.size / 2
    val ordered = if (vertical) lines.sortedWith(
        compareBy<Pair<OcrLine, Float>> { ((it.first.speechBubble ?: it.first.bounds).top * 8).toInt() }
            .thenByDescending { (it.first.speechBubble ?: it.first.bounds).right },
    ) else lines.sortedWith(compareBy({ it.first.bounds.top }, { it.first.bounds.left }))
    return ordered.mapIndexed { index, (line, angle) ->
        ImageTextRegion(
            TranslationBlock("$group:$index", line.text, source.ifBlank { "und" }, if (line.soundEffect) "sfx" else "dialogue", group),
            line.bounds, line.speechBubble, angle,
        )
    }
}

private fun ocrLineAngle(line: OcrLine, width: Int, height: Int): Float {
    if (line.words.size < 2 || line.speechBubble != null) return 0f
    val first = line.words.minBy { it.bounds.centerX }.bounds
    val last = line.words.maxBy { it.bounds.centerX }.bounds
    val dx = (last.centerX - first.centerX) * width
    if (dx <= 1f) return 0f
    val dy = (last.centerY - first.centerY) * height
    val angle = Math.toDegrees(kotlin.math.atan2(dy, dx).toDouble()).toFloat()
    return angle.takeIf { kotlin.math.abs(it) in 4f..26f } ?: 0f
}

internal fun intersectionFraction(left: NormalizedRect, right: NormalizedRect): Float {
    val width = (minOf(left.right, right.right) - maxOf(left.left, right.left)).coerceAtLeast(0f)
    val height = (minOf(left.bottom, right.bottom) - maxOf(left.top, right.top)).coerceAtLeast(0f)
    val area = minOf(left.width * left.height, right.width * right.height)
    return if (area > 0) width * height / area else 0f
}

internal suspend fun composeTranslationImage(
    source: Bitmap,
    regions: List<ImageTextRegion>,
    translations: Map<String, String>,
    retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    lama: java.io.File? = null,
    onPainted: (Rect) -> Unit = {},
): Bitmap {
    val repair = TranslationRetouching(retouch, lama)
    val copy = source.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(copy)
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(226, 26, 26, 25) }
    try {
        for (region in regions) {
            currentCoroutineContext().ensureActive()
            val text = translations[region.block.id] ?: continue
            val placed = region.placedBounds()
            val bubble = if (region.subtitle) null else region.speechBubble?.let { bubbleTextArea(source, it, region.bounds) }
            val bounds = bubble ?: placed
            val originalWidth = (bounds.width * source.width).toInt().coerceAtLeast(1)
            val minSize = (source.width / 125f).coerceAtLeast(9f)
            val originalHeight = (bounds.height * source.height).toInt().coerceAtLeast(minSize.toInt()).toFloat()
            var width = originalWidth
            val centerX = (bounds.left + bounds.width / 2) * source.width
            val maxSize = source.width / 16f + minSize
            textPaint.textSize = (originalHeight * .65f).coerceIn(minSize, maxSize)
            fun layout() = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, (width - 6).coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
            var fitted = layout()
            while (fitted.height + 4 > originalHeight && textPaint.textSize > minSize) {
                textPaint.textSize = (textPaint.textSize * .88f).coerceAtLeast(minSize)
                fitted = layout()
            }
            val rawCropRect = imagePixelBounds(source, region.bounds)
            val pad = 6
            val cropRect = Rect(
                (rawCropRect.left - pad).coerceAtLeast(0),
                (rawCropRect.top - pad).coerceAtLeast(0),
                (rawCropRect.right + pad).coerceAtMost(source.width),
                (rawCropRect.bottom + pad).coerceAtMost(source.height),
            )
            val repaired = if (!region.subtitle && retouch != TranslationRetouch.OVERLAY && cropRect.width() > 0 && cropRect.height() > 0) {
                val crop = Bitmap.createBitmap(source, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
                try { repair.restore(crop) } finally { if (crop !== source) crop.recycle() }
            } else null
            if (fitted.height + 4 > originalHeight) {
                width = maxOf(originalWidth, (source.width / 3).coerceAtLeast(1))
                fitted = layout()
                if (fitted.height + 4 > source.height) {
                    width = source.width
                    fitted = layout()
                }
            }
            val left = if (width == originalWidth) bounds.left * source.width else {
                (centerX - width / 2f).coerceIn(0f, (source.width - width).toFloat())
            }
            val centered = if (bubble != null) (originalHeight - fitted.height - 4f).coerceAtLeast(0f) / 2f else 0f
            val top = (bounds.top * source.height + centered).coerceAtMost((source.height - fitted.height - 4).coerceAtLeast(0).toFloat())
            val label = RectF(left, top, left + width, (top + fitted.height + 4).coerceAtMost(source.height.toFloat()))
            val dirty = RectF(label)
            val angle = if (bubble == null && !region.subtitle && kotlin.math.abs(region.angle) >= 4f) region.angle else 0f
            if (repaired != null) {
                canvas.drawBitmap(repaired, cropRect.left.toFloat(), cropRect.top.toFloat(), null)
            }
            val repairedCoversLabel = repaired != null &&
                label.left >= cropRect.left - 2f &&
                label.top >= cropRect.top - 2f &&
                label.right <= cropRect.right + 2f &&
                label.bottom <= cropRect.bottom + 2f
            canvas.save()
            canvas.rotate(angle, label.centerX(), label.centerY())
            if (repaired == null || !repairedCoversLabel) {
                val pillBg = sampleRegionBackgroundColor(repaired ?: source, cropRect, repaired != null)
                background.color = Color.argb(240, Color.red(pillBg), Color.green(pillBg), Color.blue(pillBg))
                textPaint.color = if (brightness(pillBg) > 127) Color.BLACK else Color.WHITE
                canvas.drawRoundRect(label, 6f, 6f, background)
            } else {
                textPaint.color = if (medianBrightness(repaired) > 127) Color.BLACK else Color.WHITE
            }
            canvas.translate(left + 3, top + 2)
            fitted.draw(canvas)
            canvas.restore()
            if (angle != 0f) Matrix().apply { setRotate(angle, label.centerX(), label.centerY()) }.mapRect(dirty)
            if (repaired != null) dirty.union(
                cropRect.left.toFloat(),
                cropRect.top.toFloat(),
                cropRect.right.toFloat(),
                cropRect.bottom.toFloat(),
            )
            repaired?.recycle()
            onPainted(Rect(
                kotlin.math.floor(dirty.left).toInt().coerceAtLeast(0),
                kotlin.math.floor(dirty.top).toInt().coerceAtLeast(0),
                kotlin.math.ceil(dirty.right).toInt().coerceAtMost(source.width),
                kotlin.math.ceil(dirty.bottom).toInt().coerceAtMost(source.height),
            ))
        }
        return copy
    } catch (failure: Throwable) {
        copy.recycle()
        throw failure
    } finally {
        repair.close()
    }
}

private fun medianBrightness(bitmap: Bitmap): Int {
    val cols = 5
    val rows = 5
    val samples = IntArray(cols * rows)
    var idx = 0
    for (r in 0 until rows) {
        val y = ((r + 0.5f) / rows * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        for (c in 0 until cols) {
            val x = ((c + 0.5f) / cols * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
            samples[idx++] = brightness(bitmap.getPixel(x, y))
        }
    }
    samples.sort()
    return samples[samples.size / 2]
}

private fun sampleRegionBackgroundColor(bitmap: Bitmap, cropRect: Rect, isCropBitmap: Boolean): Int {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return Color.rgb(26, 26, 25)
    val left = if (isCropBitmap) 0 else cropRect.left.coerceIn(0, w - 1)
    val top = if (isCropBitmap) 0 else cropRect.top.coerceIn(0, h - 1)
    val right = if (isCropBitmap) w - 1 else (cropRect.right - 1).coerceIn(left, w - 1)
    val bottom = if (isCropBitmap) h - 1 else (cropRect.bottom - 1).coerceIn(top, h - 1)
    val samples = mutableListOf<Int>()
    val stepX = ((right - left) / 6).coerceAtLeast(1)
    val stepY = ((bottom - top) / 6).coerceAtLeast(1)
    var x = left
    while (x <= right) {
        samples += bitmap.getPixel(x, top)
        samples += bitmap.getPixel(x, bottom)
        x += stepX
    }
    var y = top
    while (y <= bottom) {
        samples += bitmap.getPixel(left, y)
        samples += bitmap.getPixel(right, y)
        y += stepY
    }
    if (samples.isEmpty()) return Color.rgb(26, 26, 25)
    samples.sortBy(::brightness)
    return samples[samples.size / 2]
}
