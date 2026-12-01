package app.mbrowser.engine.translation

import android.graphics.Bitmap
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import kotlin.math.abs

private fun coveringBubble(text: NormalizedRect, detections: List<ComicDetection>): NormalizedRect? =
    detections.asSequence().filter { it.kind == ComicDetectionKind.BUBBLE }.map { it.bounds }
        .filter { it.contains(text.centerX, text.centerY, 0f) && it.width >= text.width && it.height >= text.height &&
            intersectionFraction(it, text) >= .7f }
        .minByOrNull { it.width * it.height }

internal fun comicRecognitionAreas(detections: List<ComicDetection>): List<NormalizedRect> {
    val grouped = detections.filter { it.kind != ComicDetectionKind.BUBBLE }
        .groupBy { coveringBubble(it.bounds, detections) }
    return grouped.flatMap { (bubble, texts) ->
        if (bubble == null) {
            texts.map { it.bounds }.fold(mutableListOf<NormalizedRect>()) { kept, next ->
                if (kept.none { intersectionFraction(it, next) > .8f }) kept.add(next)
                kept
            }
        } else {
            listOf(NormalizedRect(texts.minOf { it.bounds.left }, texts.minOf { it.bounds.top },
                texts.maxOf { it.bounds.right }, texts.maxOf { it.bounds.bottom }))
        }
    }
}

internal fun attachComicLayout(lines: List<OcrLine>, detections: List<ComicDetection>): List<OcrLine> = lines.map { line ->
    val bubble = coveringBubble(line.bounds, detections)
    val freeText = detections.any { it.kind == ComicDetectionKind.FREE_TEXT &&
        intersectionFraction(line.bounds, it.bounds) >= .65f }
    val briefText = line.text.trim()
    val soundEffect = bubble == null && freeText && briefText.count(Char::isLetter) in 1..12 &&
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
internal fun bubbleTextArea(bitmap: Bitmap, bubble: NormalizedRect, text: NormalizedRect): NormalizedRect? {
    val columns = 48
    val rows = 32
    fun sample(x: Int, y: Int): Int = bitmap.getPixel(
        ((bubble.left + bubble.width * (x + .5f) / columns) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1),
        ((bubble.top + bubble.height * (y + .5f) / rows) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1),
    )
    val center = (columns / 3 until columns * 2 / 3).flatMap { x ->
        (rows / 3 until rows * 2 / 3).map { y -> sample(x, y) }
    }.sortedBy(::brightness)
    val background = center[center.size / 2]
    fun matches(x: Int, y: Int): Boolean {
        val pixel = sample(x, y)
        return abs(((pixel ushr 16) and 255) - ((background ushr 16) and 255)) <= 34 &&
            abs(((pixel ushr 8) and 255) - ((background ushr 8) and 255)) <= 34 &&
            abs((pixel and 255) - (background and 255)) <= 34
    }
    // Ignore letter-shaped holes and find the common inner span across the middle of the bubble.
    val firstRow = rows / 4
    val lastRow = rows * 3 / 4
    var left = (columns * .11f).toInt()
    var right = columns - left - 1
    for (y in firstRow..lastRow) {
        val row = (left..right).filter { matches(it, y) }
        if (row.size < columns / 5) continue
        left = maxOf(left, row.first() + if (row.first() > left) 1 else 0)
        right = minOf(right, row.last() - if (row.last() < right) 1 else 0)
    }
    if (right - left < columns / 4) return null
    val bounds = NormalizedRect(bubble.left + bubble.width * left / columns,
        bubble.top + bubble.height * firstRow / rows, bubble.left + bubble.width * (right + 1) / columns,
        bubble.top + bubble.height * (lastRow + 1) / rows).clamped()
    return bounds.takeIf { it.contains(text.centerX, text.centerY, 0f) }
}
