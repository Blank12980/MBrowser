package app.mbrowser.engine.translation

import android.graphics.Bitmap
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import kotlin.math.abs

private const val MIN_BUBBLE_COVER_FRACTION = 0.7f
private const val FREE_TEXT_IOU_THRESHOLD = 0.8f
private const val BUBBLE_REUSE_FRACTION = 0.7f
private const val BUBBLE_INSET_RATIO = 0.12f
private const val FREE_TEXT_OVERLAP_MIN = 0.65f
private const val MAX_SFX_LETTERS = 12
private const val BUBBLE_GRID_COLS = 48
private const val BUBBLE_GRID_ROWS = 32
private const val CENTER_THIRD_DIVISOR = 3
private const val RGB_RED_SHIFT = 16
private const val RGB_GREEN_SHIFT = 8
private const val RGB_BYTE_MASK = 255
private const val BUBBLE_COLOR_TOLERANCE = 34
private const val ROW_MIN_COVERAGE_DIVISOR = 5
private const val MIN_INNER_SPAN_DIVISOR = 4
private const val MARGIN_LEFT_RATIO = 0.11f

private fun coveringBubble(text: NormalizedRect, detections: List<ComicDetection>): NormalizedRect? =
    detections.asSequence().filter { it.kind == ComicDetectionKind.BUBBLE }.map { it.bounds }
        .filter {
            it.contains(text.centerX, text.centerY, 0f) &&
                it.width >= text.width &&
                it.height >= text.height &&
                intersectionFraction(it, text) >= MIN_BUBBLE_COVER_FRACTION
        }
        .minByOrNull { it.width * it.height }

fun comicRecognitionAreas(detections: List<ComicDetection>): List<NormalizedRect> {
    val nonBubbles = detections.filter { it.kind != ComicDetectionKind.BUBBLE }
    val grouped = nonBubbles.groupBy { coveringBubble(it.bounds, detections) }
    val areas = grouped.flatMap { (bubble, texts) ->
        if (bubble == null) {
            texts.map { it.bounds }.fold(mutableListOf<NormalizedRect>()) { kept, next ->
                if (kept.none { intersectionFraction(it, next) > FREE_TEXT_IOU_THRESHOLD }) kept.add(next)
                kept
            }
        } else {
            listOf(NormalizedRect(texts.minOf { it.bounds.left }, texts.minOf { it.bounds.top },
                texts.maxOf { it.bounds.right }, texts.maxOf { it.bounds.bottom }))
        }
    }.toMutableList()
    val coveredBubbles = grouped.keys.filterNotNull()
    detections.asSequence().filter { it.kind == ComicDetectionKind.BUBBLE }.forEach { det ->
        val b = det.bounds
        val alreadyCovered = coveredBubbles.any { intersectionFraction(it, b) > BUBBLE_REUSE_FRACTION } ||
            areas.any { b.contains(it.centerX, it.centerY, 0f) }
        if (!alreadyCovered) {
            val insetX = b.width * BUBBLE_INSET_RATIO
            val insetY = b.height * BUBBLE_INSET_RATIO
            areas += NormalizedRect(b.left + insetX, b.top + insetY, b.right - insetX, b.bottom - insetY).clamped()
        }
    }
    return areas
}

fun attachComicLayout(lines: List<OcrLine>, detections: List<ComicDetection>): List<OcrLine> = lines.map { line ->
    val bubble = coveringBubble(line.bounds, detections)
    val freeText = detections.any { it.kind == ComicDetectionKind.FREE_TEXT &&
        intersectionFraction(line.bounds, it.bounds) >= FREE_TEXT_OVERLAP_MIN }
    val briefText = line.text.trim()
    val soundEffect = bubble == null && freeText && briefText.count(Char::isLetter) in 1..MAX_SFX_LETTERS &&
        briefText.none { it.isWhitespace() || it in ".。?？,，、" }
    line.copy(speechBubble = bubble, soundEffect = soundEffect)
}.groupBy { it.speechBubble }.flatMap { (bubble, items) ->
    if (bubble == null || items.size == 1) items else listOf(OcrLine(
        text = items.sortedBy { it.bounds.top }.joinToString(" ") { it.text },
        bounds = NormalizedRect(items.minOf { it.bounds.left }, items.minOf { it.bounds.top },
            items.maxOf { it.bounds.right }, items.maxOf { it.bounds.bottom }),
        words = items.flatMap { it.words }, confidence = items.map { it.confidence }.average().toFloat(), speechBubble = bubble,
    ))
}

/** Finds a conservative rectangle inside a flat speech bubble, using its actual background pixels. */
fun bubbleTextArea(bitmap: Bitmap, bubble: NormalizedRect, text: NormalizedRect): NormalizedRect? {
    val columns = BUBBLE_GRID_COLS
    val rows = BUBBLE_GRID_ROWS
    val rect = imagePixelBounds(bitmap, bubble)
    val bw = rect.width()
    val bh = rect.height()
    if (bw <= 0 || bh <= 0) return null
    val allPixels = IntArray(bw * bh)
    bitmap.getPixels(allPixels, 0, bw, rect.left, rect.top, bw, bh)
    fun sample(x: Int, y: Int): Int {
        val px = ((x + .5f) / columns * bw).toInt().coerceIn(0, bw - 1)
        val py = ((y + .5f) / rows * bh).toInt().coerceIn(0, bh - 1)
        return allPixels[py * bw + px]
    }
    val center = (columns / CENTER_THIRD_DIVISOR until columns * 2 / CENTER_THIRD_DIVISOR).flatMap { x ->
        (rows / CENTER_THIRD_DIVISOR until rows * 2 / CENTER_THIRD_DIVISOR).map { y -> sample(x, y) }
    }.sortedBy(::brightness)
    val background = center[center.size / 2]
    fun matches(x: Int, y: Int): Boolean {
        val pixel = sample(x, y)
        val dr = abs(((pixel ushr RGB_RED_SHIFT) and RGB_BYTE_MASK) - ((background ushr RGB_RED_SHIFT) and RGB_BYTE_MASK))
        val dg = abs(((pixel ushr RGB_GREEN_SHIFT) and RGB_BYTE_MASK) - ((background ushr RGB_GREEN_SHIFT) and RGB_BYTE_MASK))
        val db = abs((pixel and RGB_BYTE_MASK) - (background and RGB_BYTE_MASK))
        return dr <= BUBBLE_COLOR_TOLERANCE && dg <= BUBBLE_COLOR_TOLERANCE && db <= BUBBLE_COLOR_TOLERANCE
    }
    // Ignore letter-shaped holes and find the common inner span across the middle of the bubble.
    val firstRow = rows / 4
    val lastRow = rows * 3 / 4
    var left = (columns * MARGIN_LEFT_RATIO).toInt()
    var right = columns - left - 1
    for (y in firstRow..lastRow) {
        val row = (left..right).filter { matches(it, y) }
        if (row.size < columns / ROW_MIN_COVERAGE_DIVISOR) continue
        left = maxOf(left, row.first() + if (row.first() > left) 1 else 0)
        right = minOf(right, row.last() - if (row.last() < right) 1 else 0)
    }
    if (right - left < columns / MIN_INNER_SPAN_DIVISOR) return null
    val bounds = NormalizedRect(
        bubble.left + bubble.width * left / columns,
        bubble.top + bubble.height * firstRow / rows,
        bubble.left + bubble.width * (right + 1) / columns,
        bubble.top + bubble.height * (lastRow + 1) / rows,
    ).clamped()
    return bounds.takeIf { it.contains(text.centerX, text.centerY, 0f) }
}
