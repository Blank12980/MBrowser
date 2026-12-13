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
private const val BRIGHTNESS_MIDPOINT = 127
private const val LABEL_LAYOUT_PADDING_PX = 6
private const val PILL_WIDTH_MIN_DIVISOR = 3
private const val PILL_ALPHA = 240
private const val PILL_CORNER_RADIUS_PX = 6f
private const val TEXT_OFFSET_X_PX = 3f
private const val TEXT_OFFSET_Y_PX = 2f
private const val FALLBACK_BG_R = 26
private const val FALLBACK_BG_G = 26
private const val FALLBACK_BG_B = 25
private val FALLBACK_BG_COLOR = Color.rgb(FALLBACK_BG_R, FALLBACK_BG_G, FALLBACK_BG_B)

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

fun decodeOriginalTranslationBitmap(bytes: ByteArray): Bitmap? {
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

data class PreparedRegionPatch(
    val cropRect: Rect,
    val repaired: Boolean,
    val backgroundColor: Int,
)

private const val SPILL_PNG_QUALITY = 100

class PreparedCleanCanvas(
    cleanBitmap: Bitmap,
    val patches: Map<String, PreparedRegionPatch>,
) : AutoCloseable {
    private var bitmap: Bitmap? = cleanBitmap
    private var spilledFile: java.io.File? = null

    val cleanBitmap: Bitmap
        @Synchronized get() {
            val active = bitmap
            if (active != null && !active.isRecycled) return active
            val disk = spilledFile
            if (disk != null && disk.isFile) {
                val opts = BitmapFactory.Options().apply { inMutable = true }
                val decoded = BitmapFactory.decodeFile(disk.absolutePath, opts)
                if (decoded != null) {
                    bitmap = decoded
                    return decoded
                }
            }
            return checkNotNull(bitmap) { "Cleaned canvas bitmap was already recycled" }
        }

    @Synchronized
    fun spillToDisk() {
        val active = bitmap ?: return
        if (active.isRecycled || spilledFile != null) return
        val tmp = java.io.File.createTempFile("mb_clean_", ".png")
        val saved = runCatching {
            tmp.outputStream().use { active.compress(Bitmap.CompressFormat.PNG, SPILL_PNG_QUALITY, it) }
        }.getOrDefault(false)
        if (saved) {
            spilledFile = tmp
            active.recycle()
            bitmap = null
        } else {
            tmp.delete()
        }
    }

    @Synchronized
    override fun close() {
        bitmap?.let { if (!it.isRecycled) it.recycle() }
        bitmap = null
        spilledFile?.delete()
        spilledFile = null
    }
}

private const val PATCH_PADDING_PX = 6
private const val LABEL_PAD_PX = 4
private const val DIRTY_TOLERANCE_PX = 2f
private const val TEXT_FIT_RATIO = 0.65f
private const val TEXT_SHRINK_FACTOR = 0.88f
private const val MIN_ROTATE_ANGLE = 4f
private const val CENTER_HALF_DIVISOR = 2f
private const val MAX_FONT_DIVISOR = 16f

suspend fun prepareCleanCanvas(
    source: Bitmap,
    regions: List<ImageTextRegion>,
    retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    lama: java.io.File? = null,
    migan: java.io.File? = null,
): PreparedCleanCanvas {
    val clean = source.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(clean)
    val patches = LinkedHashMap<String, PreparedRegionPatch>(regions.size)
    val repair = TranslationRetouching(retouch, lama, migan)
    var completed = false
    try {
        for (region in regions) {
            currentCoroutineContext().ensureActive()
            patches[region.block.id] = repairRegionToCanvas(source, canvas, region, retouch, repair)
        }
        completed = true
        return PreparedCleanCanvas(clean, patches)
    } finally {
        if (!completed) clean.recycle()
        repair.close()
    }
}

private suspend fun repairRegionToCanvas(
    source: Bitmap,
    canvas: Canvas,
    region: ImageTextRegion,
    retouch: TranslationRetouch,
    repair: TranslationRetouching,
): PreparedRegionPatch {
    val rawCropRect = imagePixelBounds(source, region.bounds)
    val cropRect = Rect(
        (rawCropRect.left - PATCH_PADDING_PX).coerceAtLeast(0),
        (rawCropRect.top - PATCH_PADDING_PX).coerceAtLeast(0),
        (rawCropRect.right + PATCH_PADDING_PX).coerceAtMost(source.width),
        (rawCropRect.bottom + PATCH_PADDING_PX).coerceAtMost(source.height),
    )
    var didRepair = false
    var bgColor = Color.rgb(26, 26, 25)
    val canRepair = !region.subtitle &&
        retouch != TranslationRetouch.OVERLAY &&
        cropRect.width() > 0 &&
        cropRect.height() > 0
    if (canRepair) {
        val crop = Bitmap.createBitmap(source, cropRect.left, cropRect.top, cropRect.width(), cropRect.height())
        val repaired = try { repair.restore(crop) } finally { if (crop !== source) crop.recycle() }
        if (repaired != null) {
            try {
                canvas.drawBitmap(repaired, cropRect.left.toFloat(), cropRect.top.toFloat(), null)
                bgColor = if (medianBrightness(repaired) > BRIGHTNESS_MIDPOINT) Color.WHITE else Color.BLACK
                didRepair = true
            } finally {
                repaired.recycle()
            }
        }
    }
    if (!didRepair && cropRect.width() > 0 && cropRect.height() > 0) {
        bgColor = sampleRegionBackgroundColor(source, cropRect, isCropBitmap = false)
    }
    return PreparedRegionPatch(cropRect, didRepair, bgColor)
}

fun typesetOntoCleanCanvas(
    prepared: PreparedCleanCanvas,
    regions: List<ImageTextRegion>,
    translations: Map<String, String>,
    onPainted: (Rect) -> Unit = {},
): Bitmap {
    val copy = prepared.cleanBitmap.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(copy)
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(226, 26, 26, 25) }
    var completed = false
    try {
        for (region in regions) {
            val text = translations[region.block.id] ?: continue
            val dirty = drawTypesetRegion(
                copy, canvas, textPaint, background, region, text, prepared.patches[region.block.id],
            )
            onPainted(dirty)
        }
        completed = true
        return copy
    } finally {
        if (!completed) copy.recycle()
    }
}

private fun drawTypesetRegion(
    copy: Bitmap,
    canvas: Canvas,
    textPaint: TextPaint,
    background: Paint,
    region: ImageTextRegion,
    text: String,
    patch: PreparedRegionPatch?,
): Rect {
    val srcW = copy.width
    val srcH = copy.height
    val bubble = if (region.subtitle) null else region.speechBubble?.let { bubbleTextArea(copy, it, region.bounds) }
    val bounds = bubble ?: region.placedBounds()
    val originalWidth = (bounds.width * srcW).toInt().coerceAtLeast(1)
    val minSize = (srcW / 125f).coerceAtLeast(9f)
    val originalHeight = (bounds.height * srcH).toInt().coerceAtLeast(minSize.toInt()).toFloat()
    val (width, fitted) = fitTextLayout(text, textPaint, originalWidth, originalHeight, minSize, srcW, srcH)
    val centerX = (bounds.left + bounds.width / 2) * srcW
    val left = if (width == originalWidth) {
        bounds.left * srcW
    } else {
        (centerX - width / CENTER_HALF_DIVISOR).coerceIn(0f, (srcW - width).toFloat())
    }
    val centered = if (bubble != null) {
        (originalHeight - fitted.height - LABEL_PAD_PX).coerceAtLeast(0f) / CENTER_HALF_DIVISOR
    } else 0f
    val maxTop = (srcH - fitted.height - LABEL_PAD_PX).coerceAtLeast(0).toFloat()
    val top = (bounds.top * srcH + centered).coerceAtMost(maxTop)
    val label = RectF(left, top, left + width, (top + fitted.height + LABEL_PAD_PX).coerceAtMost(srcH.toFloat()))
    val cropRect = patch?.cropRect ?: imagePixelBounds(copy, region.bounds)
    val didRepair = patch?.repaired == true
    val angle = if (bubble == null && !region.subtitle && kotlin.math.abs(region.angle) >= MIN_ROTATE_ANGLE) {
        region.angle
    } else 0f
    paintLabelAndText(copy, canvas, textPaint, background, label, cropRect, patch, didRepair, angle, fitted, left, top)
    return computeDirtyPixelBounds(label, cropRect, angle, didRepair, srcW, srcH)
}

private fun fitTextLayout(
    text: String,
    textPaint: TextPaint,
    originalWidth: Int,
    originalHeight: Float,
    minSize: Float,
    srcW: Int,
    srcH: Int,
): Pair<Int, StaticLayout> {
    var width = originalWidth
    textPaint.textSize = (originalHeight * TEXT_FIT_RATIO).coerceIn(minSize, srcW / MAX_FONT_DIVISOR + minSize)
    fun layout(w: Int) =
        StaticLayout.Builder.obtain(text, 0, text.length, textPaint, (w - LABEL_LAYOUT_PADDING_PX).coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
    var fitted = layout(width)
    while (fitted.height + LABEL_PAD_PX > originalHeight && textPaint.textSize > minSize) {
        textPaint.textSize = (textPaint.textSize * TEXT_SHRINK_FACTOR).coerceAtLeast(minSize)
        fitted = layout(width)
    }
    if (fitted.height + LABEL_PAD_PX > originalHeight) {
        width = maxOf(originalWidth, (srcW / PILL_WIDTH_MIN_DIVISOR).coerceAtLeast(1))
        fitted = layout(width)
        if (fitted.height + LABEL_PAD_PX > srcH) {
            width = srcW
            fitted = layout(width)
        }
    }
    return width to fitted
}

private fun paintLabelAndText(
    copy: Bitmap,
    canvas: Canvas,
    textPaint: TextPaint,
    background: Paint,
    label: RectF,
    cropRect: Rect,
    patch: PreparedRegionPatch?,
    didRepair: Boolean,
    angle: Float,
    fitted: StaticLayout,
    left: Float,
    top: Float,
) {
    val repairedCovers = didRepair &&
        label.left >= cropRect.left - DIRTY_TOLERANCE_PX &&
        label.top >= cropRect.top - DIRTY_TOLERANCE_PX &&
        label.right <= cropRect.right + DIRTY_TOLERANCE_PX &&
        label.bottom <= cropRect.bottom + DIRTY_TOLERANCE_PX
    canvas.save()
    canvas.rotate(angle, label.centerX(), label.centerY())
    if (!repairedCovers) {
        val pillBg = patch?.backgroundColor ?: sampleRegionBackgroundColor(copy, cropRect, isCropBitmap = false)
        background.color = Color.argb(PILL_ALPHA, Color.red(pillBg), Color.green(pillBg), Color.blue(pillBg))
        textPaint.color = if (brightness(pillBg) > BRIGHTNESS_MIDPOINT) Color.BLACK else Color.WHITE
        canvas.drawRoundRect(label, PILL_CORNER_RADIUS_PX, PILL_CORNER_RADIUS_PX, background)
    } else {
        textPaint.color = if ((patch?.backgroundColor ?: Color.BLACK) == Color.WHITE) Color.BLACK else Color.WHITE
    }
    canvas.translate(left + TEXT_OFFSET_X_PX, top + TEXT_OFFSET_Y_PX)
    fitted.draw(canvas)
    canvas.restore()
}

private fun computeDirtyPixelBounds(
    label: RectF,
    cropRect: Rect,
    angle: Float,
    didRepair: Boolean,
    srcW: Int,
    srcH: Int,
): Rect {
    val dirty = RectF(label)
    if (angle != 0f) Matrix().apply { setRotate(angle, label.centerX(), label.centerY()) }.mapRect(dirty)
    if (didRepair) {
        dirty.union(
            cropRect.left.toFloat(),
            cropRect.top.toFloat(),
            cropRect.right.toFloat(),
            cropRect.bottom.toFloat(),
        )
    }
    return Rect(
        kotlin.math.floor(dirty.left).toInt().coerceAtLeast(0),
        kotlin.math.floor(dirty.top).toInt().coerceAtLeast(0),
        kotlin.math.ceil(dirty.right).toInt().coerceAtMost(srcW),
        kotlin.math.ceil(dirty.bottom).toInt().coerceAtMost(srcH),
    )
}

suspend fun composeTranslationImage(
    source: Bitmap,
    regions: List<ImageTextRegion>,
    translations: Map<String, String>,
    retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    lama: java.io.File? = null,
    onPainted: (Rect) -> Unit = {},
    migan: java.io.File? = null,
): Bitmap = prepareCleanCanvas(source, regions, retouch, lama, migan).use { prepared ->
    typesetOntoCleanCanvas(prepared, regions, translations, onPainted)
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
    if (w <= 0 || h <= 0) return FALLBACK_BG_COLOR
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
    if (samples.isEmpty()) return FALLBACK_BG_COLOR
    samples.sortBy(::brightness)
    return samples[samples.size / 2]
}
