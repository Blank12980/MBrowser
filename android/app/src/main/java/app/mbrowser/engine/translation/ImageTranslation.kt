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
    val maxPixels = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 20)
    if (opts.outWidth.toLong() * opts.outHeight > maxPixels) return null
    return decodeOrientedBitmap(bytes, 1)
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
    val webp = Build.VERSION.SDK_INT >= 30
    val format = if (webp) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
    val success = try { bitmap.compress(format, if (webp) 70 else 100, output) } catch (_: IOException) { false }
    if (!success) return null
    val mime = if (webp) "webp" else "png"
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
                    prior.text == line.text && intersectionFraction(prior.bounds, mapped) > .55f
                }
                if (duplicate == -1) lines += candidate
                else if (lines[duplicate].first.confidence < line.confidence ||
                    (lines[duplicate].first.speechBubble == null && candidate.first.speechBubble != null)
                ) lines[duplicate] = candidate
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
            val minSize = (source.width / 100f).coerceAtLeast(10f)
            val originalHeight = (bounds.height * source.height).coerceAtLeast(minSize)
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
            val repaired = if (!region.subtitle && retouch != TranslationRetouch.OVERLAY && fitted.height + 4 <= originalHeight) {
                val crop = cropImage(source, region.bounds)
                try { repair.restore(crop) } finally { if (crop !== source) crop.recycle() }
            } else null
            if (repaired == null && fitted.height + 4 > originalHeight) {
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
            val originalLeft = (region.bounds.left * source.width).toInt()
            val originalTop = (region.bounds.top * source.height).toInt()
            if (repaired != null) {
                canvas.drawBitmap(repaired, originalLeft.toFloat(), originalTop.toFloat(), null)
            }
            canvas.save()
            canvas.rotate(angle, label.centerX(), label.centerY())
            if (repaired == null) {
                textPaint.color = Color.WHITE
                canvas.drawRoundRect(label, 3f, 3f, background)
            } else {
                textPaint.color = if (brightness(repaired.getPixel(0, 0)) > 127) Color.BLACK else Color.WHITE
            }
            canvas.translate(left + 3, top + 2)
            fitted.draw(canvas)
            canvas.restore()
            if (angle != 0f) Matrix().apply { setRotate(angle, label.centerX(), label.centerY()) }.mapRect(dirty)
            if (repaired != null) dirty.union(originalLeft.toFloat(), originalTop.toFloat(),
                (originalLeft + repaired.width).toFloat(), (originalTop + repaired.height).toFloat())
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
