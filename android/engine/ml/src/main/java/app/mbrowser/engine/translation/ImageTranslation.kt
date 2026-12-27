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


private const val FINGERPRINT_YIELD_ROWS = 64
private const val OCR_MIN_DIM_LIMIT = 640
private const val OCR_MAX_DIM_LIMIT = 2200
private const val OCR_MAX_PIXELS = 8_000_000L
private const val TILE_DUPLICATE_SAME_TEXT_IOU = 0.55f
private const val TILE_DUPLICATE_ANY_IOU = 0.68f
private const val TILE_LONGER_TEXT_IOU = 0.75f
private const val TILE_STEP_RATIO = 0.82f
private const val VERTICAL_ASPECT_RATIO = 1.5f
private const val VERTICAL_ROW_BUCKETS = 8

data class ImageTextRegion(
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

fun List<CachedImageText>.asImageRegions(group: String, source: String): List<ImageTextRegion> =
    mapIndexed { index, region ->
        ImageTextRegion(TranslationBlock("$group:$index", region.text, source.ifBlank { "und" }, region.kind, group),
            region.bounds, region.speechBubble, region.angle)
    }

fun List<ImageTextRegion>.withSoundEffects(mode: ComicSoundEffects): List<ImageTextRegion> = when (mode) {
    ComicSoundEffects.KEEP_ORIGINAL -> filter { it.block.kind != "sfx" }
    ComicSoundEffects.TRANSLATE -> this
    ComicSoundEffects.SUBTITLE -> map { if (it.block.kind == "sfx") it.copy(subtitle = true) else it }
}

suspend fun bitmapFingerprint(bitmap: Bitmap): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val row = IntArray(bitmap.width)
    val bytes = ByteBuffer.allocate(bitmap.width * 4)
    for (y in 0 until bitmap.height) {
        if (y % FINGERPRINT_YIELD_ROWS == 0) currentCoroutineContext().ensureActive()
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        bytes.asIntBuffer().put(row)
        digest.update(bytes.array())
    }
    return "${bitmap.width}x${bitmap.height}:" + digest.digest().joinToString("") { "%02x".format(it) }
}

fun decodeOcrBitmap(bytes: ByteArray, dimension: Int): Bitmap? {
    val opts = translationBitmapBounds(bytes) ?: return null
    var sample = 1
    val widthLimit = dimension.coerceIn(OCR_MIN_DIM_LIMIT, OCR_MAX_DIM_LIMIT)
    while (min(opts.outWidth, opts.outHeight) / sample > widthLimit ||
        opts.outWidth.toLong() * opts.outHeight / (sample.toLong() * sample) > OCR_MAX_PIXELS
    ) sample *= 2
    return decodeOrientedBitmap(bytes, sample)
}

private const val MAX_ORIGINAL_PIXELS = 16_000_000L
private const val MIN_ORIGINAL_PIXELS = 1_500_000L
private const val HEAP_BUDGET_DIVISOR = 20L
private const val ARGB_8888_BYTES_PER_PIXEL = 4L

fun decodeOriginalTranslationBitmap(bytes: ByteArray): Bitmap? {
    val opts = translationBitmapBounds(bytes) ?: return null
    // Leave room for the original, its editable copy and the encoded bridge payload.
    val maxPixels = minOf(
        MAX_ORIGINAL_PIXELS,
        Runtime.getRuntime().maxMemory() / HEAP_BUDGET_DIVISOR / ARGB_8888_BYTES_PER_PIXEL,
    ).coerceAtLeast(MIN_ORIGINAL_PIXELS)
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

fun encodeWebTranslationBitmap(bitmap: Bitmap): String? {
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
    val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && bitmap.width <= 16_380 && bitmap.height <= 16_380
    val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
    val quality = if (useWebp) 88 else 90
    val success = try { bitmap.compress(format, quality, output) } catch (_: IOException) { false }
    if (!success) return null
    val mime = if (useWebp) "webp" else "jpeg"
    return "data:image/$mime;base64," + android.util.Base64.encodeToString(encoded.toByteArray(), android.util.Base64.NO_WRAP)
}

suspend fun recognizeImageRegions(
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
            mergeTileOcrLines(recognize(tile), lines, tile.width, height, y, bitmap.height)
        } finally {
            if (tile !== bitmap) tile.recycle()
        }
        if (y + height == bitmap.height) break
        y += (tileHeight * TILE_STEP_RATIO).toInt().coerceAtLeast(1)
    }
    val ordered = sortRecognizedImageLines(lines, bitmap.width, bitmap.height, source)
    return ordered.mapIndexed { index, (line, angle) ->
        ImageTextRegion(
            block = TranslationBlock(
                id = "$group:$index",
                text = line.text,
                sourceLanguage = source.ifBlank { "und" },
                kind = if (line.soundEffect) "sfx" else "dialogue",
                imageGroup = group,
            ),
            bounds = line.bounds,
            speechBubble = line.speechBubble,
            angle = angle,
        )
    }
}

private fun mergeTileOcrLines(
    recognized: List<OcrLine>,
    lines: MutableList<Pair<OcrLine, Float>>,
    tileWidth: Int,
    tileHeight: Int,
    tileOffsetY: Int,
    imageHeight: Int,
) {
    fun toImage(bounds: NormalizedRect) = bounds.copy(
        top = (bounds.top * tileHeight + tileOffsetY) / imageHeight,
        bottom = (bounds.bottom * tileHeight + tileOffsetY) / imageHeight,
    ).clamped()

    for (line in recognized) {
        if (line.text.isBlank()) continue
        val mapped = toImage(line.bounds)
        val candidate = line.copy(bounds = mapped, speechBubble = line.speechBubble?.let(::toImage)) to
            ocrLineAngle(line, tileWidth, tileHeight)
        val duplicate = lines.indexOfFirst { (prior) ->
            val iou = intersectionFraction(prior.bounds, mapped)
            (prior.text == line.text && iou > TILE_DUPLICATE_SAME_TEXT_IOU) || iou > TILE_DUPLICATE_ANY_IOU
        }
        if (duplicate == -1) {
            lines += candidate
        } else if (shouldReplaceRecognizedLine(lines[duplicate].first, candidate.first, line, mapped)) {
            lines[duplicate] = candidate
        }
    }
}

private fun shouldReplaceRecognizedLine(
    existing: OcrLine,
    candidate: OcrLine,
    rawLine: OcrLine,
    mapped: NormalizedRect,
): Boolean = when {
    existing.speechBubble == null && candidate.speechBubble != null -> true
    rawLine.text.length > existing.text.length && intersectionFraction(existing.bounds, mapped) > TILE_LONGER_TEXT_IOU -> true
    else -> existing.confidence < rawLine.confidence
}

private fun sortRecognizedImageLines(
    lines: List<Pair<OcrLine, Float>>,
    imageWidth: Int,
    imageHeight: Int,
    source: String,
): List<Pair<OcrLine, Float>> {
    val verticalCount = lines.count { (line) ->
        line.bounds.height * imageHeight > line.bounds.width * imageWidth * VERTICAL_ASPECT_RATIO
    }
    val vertical = source.startsWith("ja") && verticalCount > lines.size / 2
    return if (vertical) {
        lines.sortedWith(
            compareBy<Pair<OcrLine, Float>> { ((it.first.speechBubble ?: it.first.bounds).top * VERTICAL_ROW_BUCKETS).toInt() }
                .thenByDescending { (it.first.speechBubble ?: it.first.bounds).right },
        )
    } else {
        lines.sortedWith(compareBy({ it.first.bounds.top }, { it.first.bounds.left }))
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

fun intersectionFraction(left: NormalizedRect, right: NormalizedRect): Float {
    val width = (minOf(left.right, right.right) - maxOf(left.left, right.left)).coerceAtLeast(0f)
    val height = (minOf(left.bottom, right.bottom) - maxOf(left.top, right.top)).coerceAtLeast(0f)
    val area = minOf(left.width * left.height, right.width * right.height)
    return if (area > 0) width * height / area else 0f
}

