package app.mbrowser.engine.ocr

import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object PaddleOnnxOcrHelpers {
    fun extractDbNetBoxes(
        probMap: FloatArray,
        width: Int,
        height: Int,
        threshold: Float = 0.30f,
    ): List<NormalizedRect> {
        val area = width.toLong() * height.toLong()
        val validDims = width > 0 && height > 0 && area <= Int.MAX_VALUE
        if (!validDims || probMap.size.toLong() < area) return emptyList()
        val visited = BooleanArray(area.toInt())
        val queue = IntArray(area.toInt())
        val rawBoxes = mutableListOf<NormalizedRect>()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val startIdx = y * width + x
                if (!visited[startIdx] && probMap[startIdx] >= threshold) {
                    traceDbNetComponent(probMap, visited, queue, width, height, x, y, threshold)
                        ?.let { rawBoxes += it }
                }
            }
        }
        return sortBoxesReadingOrder(rawBoxes)
    }

    private fun traceDbNetComponent(
        probMap: FloatArray,
        visited: BooleanArray,
        queue: IntArray,
        width: Int,
        height: Int,
        startX: Int,
        startY: Int,
        threshold: Float,
    ): NormalizedRect? {
        var head = 0
        var tail = 0
        val startIdx = startY * width + startX
        queue[tail++] = startIdx
        visited[startIdx] = true
        var minX = startX
        var maxX = startX
        var minY = startY
        var maxY = startY
        var count = 0
        while (head < tail) {
            val idx = queue[head++]
            val cx = idx % width
            val cy = idx / width
            count++
            if (cx < minX) minX = cx
            if (cx > maxX) maxX = cx
            if (cy < minY) minY = cy
            if (cy > maxY) maxY = cy
            tail = enqueueNeighbors(probMap, visited, queue, tail, width, height, cx, cy, threshold)
        }
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        val passesFilter = count >= MIN_DB_COMPONENT_PIXELS && bw >= MIN_DB_BOX_WIDTH && bh >= MIN_DB_BOX_HEIGHT
        if (!passesFilter) return null
        // DBNet unclip expansion (~12% horizontally, ~28% vertically) to cover ascenders/descenders
        val padX = max(2f, bw * 0.08f)
        val padY = max(2f, bh * 0.24f)
        return NormalizedRect(
            left = (minX - padX) / width.toFloat(),
            top = (minY - padY) / height.toFloat(),
            right = (maxX + 1 + padX) / width.toFloat(),
            bottom = (maxY + 1 + padY) / height.toFloat(),
        ).clamped()
    }

    private fun enqueueNeighbors(
        probMap: FloatArray,
        visited: BooleanArray,
        queue: IntArray,
        tailStart: Int,
        width: Int,
        height: Int,
        cx: Int,
        cy: Int,
        threshold: Float,
    ): Int {
        var tail = tailStart
        for (d in CARDINAL_DX.indices) {
            val nx = cx + CARDINAL_DX[d]
            val ny = cy + CARDINAL_DY[d]
            val inside = nx in 0 until width && ny in 0 until height
            if (inside) {
                val nIdx = ny * width + nx
                if (!visited[nIdx] && probMap[nIdx] >= threshold) {
                    visited[nIdx] = true
                    queue[tail++] = nIdx
                }
            }
        }
        return tail
    }

    private fun <T> sortByReadingOrder(items: List<T>, boundsOf: (T) -> NormalizedRect): List<T> {
        if (items.size <= 1) return items
        val sorted = items.sortedWith(compareBy({ boundsOf(it).centerY }, { boundsOf(it).left }))
        val rows = mutableListOf<MutableList<T>>()
        var anchorCenterY = 0f
        var anchorHeight = 0f
        for (item in sorted) {
            val rect = boundsOf(item)
            val sameRow = rows.isNotEmpty() && run {
                val avgH = ((anchorHeight + rect.height) * 0.5f).coerceAtLeast(0.01f)
                kotlin.math.abs(rect.centerY - anchorCenterY) <= avgH * SAME_LINE_CENTER_RATIO
            }
            if (sameRow) {
                rows.last().add(item)
            } else {
                rows.add(mutableListOf(item))
                anchorCenterY = rect.centerY
                anchorHeight = rect.height
            }
        }
        return rows.flatMap { row -> row.sortedBy { boundsOf(it).left } }
    }

    fun sortBoxesReadingOrder(boxes: List<NormalizedRect>): List<NormalizedRect> =
        sortByReadingOrder(boxes) { it }

    fun sortLinesReadingOrder(lines: List<OcrLine>): List<OcrLine> =
        sortByReadingOrder(lines) { it.bounds }

    fun decodeCtcGreedy(
        logits: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        dict: List<String>,
    ): Pair<String, Float> {
        val total = timeSteps.toLong() * numClasses.toLong()
        val validDims = timeSteps > 0 && numClasses > 1 && total <= Int.MAX_VALUE
        if (!validDims || logits.size.toLong() < total) {
            return "" to 0f
        }
        // PaddleOCR dict: index 0 is CTC blank; 1..dict.size map to dict[idx-1]; optional final space class.
        val appendSpaceIndex = if (numClasses >= dict.size + 2) dict.size + 1 else -1
        val sb = StringBuilder()
        var prevIndex = 0
        var confSum = 0f
        var confCount = 0

        for (t in 0 until timeSteps) {
            val base = t * numClasses
            var bestIdx = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (c in 0 until numClasses) {
                val v = logits[base + c]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIndex) {
                val ch = when {
                    bestIdx in 1..dict.size -> dict[bestIdx - 1]
                    bestIdx == appendSpaceIndex -> " "
                    else -> ""
                }
                if (ch.isNotEmpty()) {
                    sb.append(ch)
                    confSum += bestVal.coerceIn(0f, 1f)
                    confCount++
                }
            }
            prevIndex = bestIdx
        }
        val text = sb.toString().trim()
        val conf = if (confCount > 0) (confSum / confCount).coerceIn(0.1f, 1f) else 0f
        return text to conf
    }

    fun buildProportionalLine(text: String, lineRect: NormalizedRect, conf: Float): OcrLine {
        val baseLine = XiaomiOcrEngine.buildLineWithProportionalWords(text, lineRect)
        return baseLine.copy(
            words = baseLine.words.map { it.copy(confidence = conf) },
            confidence = conf,
        )
    }
}

private const val MIN_INTRA_OP_THREADS = 2
private const val MAX_INTRA_OP_THREADS = 4
private const val MIN_DB_COMPONENT_PIXELS = 8
private const val MIN_DB_BOX_WIDTH = 6
private const val MIN_DB_BOX_HEIGHT = 4
private const val SAME_LINE_CENTER_RATIO = 0.55f
private val CARDINAL_DX = intArrayOf(-1, 1, 0, 0)
private val CARDINAL_DY = intArrayOf(0, 0, -1, 1)

internal fun configuredIntraOpThreads(): Int =
    Runtime.getRuntime().availableProcessors().coerceIn(MIN_INTRA_OP_THREADS, MAX_INTRA_OP_THREADS)

private const val MAX_SINGLE_LINE_HEIGHT_PX = 42
private const val INK_DELTA_THRESHOLD = 36
private const val MIN_INK_RATIO = 0.03f
private const val MIN_GAP_ROWS = 3
private const val BAND_PAD_PX = 2
private const val MIN_BAND_HEIGHT_PX = 10
private const val DBNET_SPLIT_MIN_HEIGHT_PX = 76
private const val REC_MIN_HEIGHT_PX = 16
private const val REC_MAX_HEIGHT_PX = 128
private const val REC_DEFAULT_HEIGHT_PX = 48
private const val MIN_CROP_DIM_PX = 4
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE_MASK = 0xFF
private const val LUM_R = 299
private const val LUM_G = 587
private const val LUM_B = 114
private const val LUM_DIV = 1000

internal fun inferRecInputHeight(session: OrtSession): Int {
    val node = session.inputInfo.values.firstOrNull()?.info as? TensorInfo
    val h = node?.shape?.getOrNull(2)?.toInt() ?: -1
    return if (h in REC_MIN_HEIGHT_PX..REC_MAX_HEIGHT_PX) h else REC_DEFAULT_HEIGHT_PX
}

internal fun cropNormalized(bitmap: Bitmap, box: NormalizedRect): Bitmap? {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return null
    val x1 = (box.left * w).roundToInt().coerceIn(0, w - 1)
    val y1 = (box.top * h).roundToInt().coerceIn(0, h - 1)
    val x2 = (box.right * w).roundToInt().coerceIn(x1 + 1, w)
    val y2 = (box.bottom * h).roundToInt().coerceIn(y1 + 1, h)
    val cw = x2 - x1
    val ch = y2 - y1
    return if (cw >= MIN_CROP_DIM_PX && ch >= MIN_CROP_DIM_PX) Bitmap.createBitmap(bitmap, x1, y1, cw, ch) else null
}

internal fun splitCropIntoLineBitmaps(
    crop: Bitmap,
    fallbackDetect: (Bitmap) -> List<NormalizedRect>,
): List<Bitmap> {
    var result: List<Bitmap> = listOf(crop)
    if (crop.height > MAX_SINGLE_LINE_HEIGHT_PX) {
        val validBands = findHorizontalInkBands(crop)
        if (validBands.size > 1) {
            result = cropBandsSafe(crop, validBands)
        } else if (crop.height > DBNET_SPLIT_MIN_HEIGHT_PX) {
            val localBoxes = fallbackDetect(crop)
            val detCrops = if (localBoxes.size > 1) cropAllSafe(crop, localBoxes) else emptyList()
            if (detCrops.isNotEmpty()) result = detCrops
        }
    }
    return result
}

private fun cropBandsSafe(crop: Bitmap, bands: List<Pair<Int, Int>>): List<Bitmap> {
    val created = mutableListOf<Bitmap>()
    var completed = false
    try {
        bands.forEach { (y1, y2) -> created += Bitmap.createBitmap(crop, 0, y1, crop.width, y2 - y1) }
        completed = true
    } finally {
        if (!completed) created.forEach { if (!it.isRecycled) it.recycle() }
    }
    return created
}

private fun cropAllSafe(crop: Bitmap, boxes: List<NormalizedRect>): List<Bitmap> {
    val detCrops = mutableListOf<Bitmap>()
    var completed = false
    try {
        boxes.forEach { box -> cropNormalized(crop, box)?.let { detCrops += it } }
        completed = true
    } finally {
        if (!completed) detCrops.forEach { if (!it.isRecycled) it.recycle() }
    }
    return detCrops
}

private fun findHorizontalInkBands(crop: Bitmap): List<Pair<Int, Int>> {
    val w = crop.width
    val h = crop.height
    val pixels = IntArray(w * h)
    crop.getPixels(pixels, 0, w, 0, 0, w, h)
    val bg = medianEdgeLuma(pixels, w, h)
    val bands = mutableListOf<Pair<Int, Int>>()
    var start: Int? = null
    var gap = 0
    for (y in 0 until h) {
        val rowActive = countRowInk(pixels, y * w, w, bg).toFloat() / w.coerceAtLeast(1) > MIN_INK_RATIO
        if (rowActive) {
            if (start == null) start = y
            gap = 0
        } else if (start != null && ++gap >= MIN_GAP_ROWS) {
            bands += (start - BAND_PAD_PX).coerceAtLeast(0) to (y - gap + MIN_GAP_ROWS).coerceAtMost(h)
            start = null
            gap = 0
        }
    }
    if (start != null) bands += (start - BAND_PAD_PX).coerceAtLeast(0) to h
    return bands.filter { (y1, y2) -> (y2 - y1) >= MIN_BAND_HEIGHT_PX }
}

private fun medianEdgeLuma(pixels: IntArray, w: Int, h: Int): Int {
    val border = IntArray(w * 2)
    for (x in 0 until w) {
        border[x] = pixelLuma(pixels[x])
        border[w + x] = pixelLuma(pixels[(h - 1) * w + x])
    }
    border.sort()
    return border[border.size / 2]
}

private fun countRowInk(pixels: IntArray, rowOffset: Int, w: Int, bg: Int): Int {
    var ink = 0
    for (x in 0 until w) {
        if (kotlin.math.abs(pixelLuma(pixels[rowOffset + x]) - bg) > INK_DELTA_THRESHOLD) ink++
    }
    return ink
}

private fun pixelLuma(px: Int): Int {
    val r = ((px ushr RED_SHIFT) and BYTE_MASK) * LUM_R
    val g = ((px ushr GREEN_SHIFT) and BYTE_MASK) * LUM_G
    val b = (px and BYTE_MASK) * LUM_B
    return (r + g + b) / LUM_DIV
}
