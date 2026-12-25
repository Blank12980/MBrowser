package app.mbrowser.engine.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.PaddleOnnxOcrEngine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_GUTTER_WIDTH = 180
private const val REMAINING_MERGE_FACTOR = 1.25f
private const val MIN_SLICE_SEARCH_MARGIN = 24
private const val MIN_SLICE_STEP_PX = 200
private const val MIN_TAIL_HEIGHT_PX = 64
private const val SOBEL_MIN_DIM = 16
private const val SOBEL_TARGET_WIDTH = 320f
private const val SOBEL_EDGE_THRESHOLD = 95
private const val MIN_LUMA_VARIANCE = 16f
private const val ATLAS_MARGIN_PX = 8
private const val ATLAS_HEADER_H_PX = 18
private const val ATLAS_BG_R = 248
private const val ATLAS_BG_G = 248
private const val ATLAS_BG_B = 246
private const val ATLAS_BORDER_STROKE = 2f
private const val ATLAS_BADGE_TEXT_SIZE = 12f
private const val ATLAS_SFX_R = 234
private const val ATLAS_SFX_G = 88
private const val ATLAS_SFX_B = 12
private const val ATLAS_DIALOG_R = 21
private const val ATLAS_DIALOG_G = 91
private const val ATLAS_DIALOG_B = 93
private const val MIN_BADGE_WIDTH_PX = 44
private const val BADGE_CHAR_WIDTH_PX = 9
private const val BADGE_TEXT_PAD_X = 14
private const val BADGE_TEXT_X_OFFSET = 4f
private const val BADGE_TEXT_Y_OFFSET = 13f
private const val MIN_TRIMMED_ATLAS_H = 64
private const val WEBP_MIN_SDK = 30
private const val WEBP_QUALITY = 80
private const val OVERLAP_DEDUP_THRESHOLD = 0.72f
private const val BUBBLE_INNER_INSET = 0.12f
private const val HINT_MATCH_MARGIN = 0.03f

data class DomDedupResult(
    val unique: List<TranslationBlock>,
    val fanout: Map<String, List<String>>,
)

/** Deduplicates identical visible DOM blocks, mapping representative ID -> all duplicate IDs. */
fun dedupDomBlocks(blocks: List<TranslationBlock>): DomDedupResult {
    val seen = LinkedHashMap<String, String>(blocks.size)
    val unique = ArrayList<TranslationBlock>(blocks.size)
    val fanout = LinkedHashMap<String, MutableList<String>>(blocks.size)
    val whitespaceRegex = Regex("\\s+")
    for (block in blocks) {
        val text = block.text.trim()
        if (block.id.isBlank() || text.isEmpty()) continue
        val normKey = whitespaceRegex.replace(text, " ")
        val repId = seen[normKey]
        if (repId != null) {
            fanout.getValue(repId).add(block.id)
        } else {
            seen[normKey] = block.id
            fanout[block.id] = mutableListOf(block.id)
            unique += block
        }
    }
    return DomDedupResult(unique = unique, fanout = fanout)
}

data class GutterSlice(
    val yStart: Int,
    val height: Int,
)

/** Slices tall webtoon strips cleanly on minimal-energy horizontal gutters without overlapping tiles. */
fun computeGutterSlices(
    bitmap: Bitmap,
    aspectThreshold: Float = 2.2f,
    minHeight: Int = 1400,
    tileRatio: Float = 1.6f,
    gutterSearchPct: Float = 0.22f,
): List<GutterSlice> {
    val ratio = bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)
    if (ratio <= aspectThreshold || bitmap.height <= minHeight) {
        return listOf(GutterSlice(0, bitmap.height))
    }
    return FastVisionHelpers.findSlices(bitmap, tileRatio, gutterSearchPct)
}

/** Fast sub-millisecond Sobel gradient density filter to skip flat/empty art panels. */
fun tileHasTextEnergy(bitmap: Bitmap, minEdgeDensity: Float = 0.004f): Boolean =
    FastVisionHelpers.hasTextEnergy(bitmap, minEdgeDensity)

data class AtlasCrop(
    val cropId: String,
    val imageId: String,
    val regionId: String,
    val bitmap: Bitmap,
    val isSfx: Boolean = false,
    val ocrHint: String = "",
)

data class SpriteAtlas(
    val atlasId: String,
    val isExpress: Boolean,
    val width: Int,
    val height: Int,
    val cropIds: List<String>,
    val dataUrl: String,
)

/** Packs detected speech/SFX crops into Express (512px, <=8 crops) + 768px WebP Set-of-Mark atlases. */
fun buildSomAtlases(
    crops: List<AtlasCrop>,
    expressCount: Int = 8,
    expressSize: Int = 512,
    atlasSize: Int = 768,
): List<SpriteAtlas> {
    if (crops.isEmpty()) return emptyList()
    val atlases = mutableListOf<SpriteAtlas>()
    var queue: List<AtlasCrop> = crops
    if (expressCount > 0) {
        val firstChunk = crops.take(expressCount)
        val rest = crops.drop(expressCount)
        val (expAtlas, overflow) = SomAtlasPacker.packShelfAtlas(
            "atlas_0_express", firstChunk, expressSize, isExpress = true,
        )
        atlases += expAtlas
        queue = overflow + rest
    }
    var seq = 1
    while (queue.isNotEmpty()) {
        val (atlas, remaining) = SomAtlasPacker.packShelfAtlas("atlas_$seq", queue, atlasSize, isExpress = false)
        atlases += atlas
        queue = remaining
        seq++
    }
    return atlases
}

/** Deduplicates overlapping detector boxes and extracts uncovered bubble inner rects. */
fun selectHybridBoxCandidates(
    detections: List<ComicDetection>,
    tile: Bitmap,
    dbNetDetDir: File?,
    paddleEngine: PaddleOnnxOcrEngine,
): List<Pair<NormalizedRect, Boolean>> {
    val kept = FastVisionHelpers.dedupDialogueAndSfx(detections)
    FastVisionHelpers.appendUncoveredBubbles(detections, kept)
    val hasDbNet = dbNetDetDir != null && File(dbNetDetDir, "inference.onnx").isFile
    return when {
        kept.isNotEmpty() -> kept.map { it.bounds to (it.kind == ComicDetectionKind.FREE_TEXT) }
        hasDbNet -> paddleEngine.detectTranslationRegions(tile, dbNetDetDir!!).map { it to false }
        else -> emptyList()
    }
}

fun mapTileRectToFull(rect: NormalizedRect, slice: GutterSlice, fullHeight: Int): NormalizedRect =
    NormalizedRect(
        left = rect.left,
        top = (rect.top * slice.height + slice.yStart) / fullHeight.coerceAtLeast(1),
        right = rect.right,
        bottom = (rect.bottom * slice.height + slice.yStart) / fullHeight.coerceAtLeast(1),
    ).clamped()

fun collectOcrHintText(rect: NormalizedRect, hints: List<OcrLine>): String {
    if (hints.isEmpty()) return ""
    return hints.filter { hint ->
        rect.contains(hint.bounds.centerX, hint.bounds.centerY, HINT_MATCH_MARGIN)
    }.joinToString(" ") { it.text.trim() }.trim()
}

private data class AtlasPackPaints(
    val border: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ATLAS_BORDER_STROKE
    },
    val badge: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL },
    val text: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = ATLAS_BADGE_TEXT_SIZE
        isFakeBoldText = true
    },
)

private object FastVisionHelpers {
    fun findSlices(bitmap: Bitmap, tileRatio: Float, gutterSearchPct: Float): List<GutterSlice> {
        val w = min(bitmap.width, MAX_GUTTER_WIDTH)
        val thumb = if (bitmap.width > w) {
            val th = ((bitmap.height.toFloat() / bitmap.width) * w).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, w, th, false)
        } else bitmap
        val scaleY = bitmap.height.toFloat() / thumb.height.coerceAtLeast(1)
        val rowEnergy = FloatArray(thumb.height)
        val rowPixels = IntArray(thumb.width)
        try {
            for (ty in 0 until thumb.height) {
                thumb.getPixels(rowPixels, 0, thumb.width, 0, ty, thumb.width, 1)
                rowEnergy[ty] = computeRowContrastEnergy(rowPixels)
            }
        } finally {
            if (thumb !== bitmap) thumb.recycle()
        }
        val targetTileH = (bitmap.width * tileRatio).roundToInt().coerceAtLeast(bitmap.width)
        val slices = mutableListOf<GutterSlice>()
        var y = 0
        while (y < bitmap.height) {
            val remaining = bitmap.height - y
            if (remaining <= (targetTileH * REMAINING_MERGE_FACTOR).roundToInt()) {
                slices += GutterSlice(y, remaining)
                break
            }
            val cutY = pickLowestEnergyRow(y, targetTileH, gutterSearchPct, scaleY, rowEnergy, bitmap.height)
            slices += GutterSlice(y, cutY - y)
            y = cutY
        }
        return slices.ifEmpty { listOf(GutterSlice(0, bitmap.height)) }
    }

    private fun pickLowestEnergyRow(
        y: Int,
        targetTileH: Int,
        gutterSearchPct: Float,
        scaleY: Float,
        rowEnergy: FloatArray,
        bitmapH: Int,
    ): Int {
        val nominalCut = y + targetTileH
        val margin = (targetTileH * gutterSearchPct).roundToInt().coerceAtLeast(MIN_SLICE_SEARCH_MARGIN)
        val searchLo = ((nominalCut - margin) / scaleY).roundToInt().coerceIn(0, rowEnergy.lastIndex)
        val searchHi = ((nominalCut + margin) / scaleY).roundToInt().coerceIn(searchLo, rowEnergy.lastIndex)
        var bestIdx = (nominalCut / scaleY).roundToInt().coerceIn(searchLo, searchHi)
        var bestScore = Float.MAX_VALUE
        for (i in searchLo..searchHi) {
            if (rowEnergy[i] < bestScore) {
                bestScore = rowEnergy[i]
                bestIdx = i
            }
        }
        val maxCut = (bitmapH - MIN_TAIL_HEIGHT_PX).coerceAtLeast(y + 1)
        val minCut = (y + MIN_SLICE_STEP_PX).coerceAtMost(maxCut)
        return (bestIdx * scaleY).roundToInt().coerceIn(minCut, maxCut)
    }

    private fun computeRowContrastEnergy(row: IntArray): Float {
        if (row.size < 2) return 0f
        var diffSum = 0L
        var prev = brightness(row[0])
        for (x in 1 until row.size) {
            val cur = brightness(row[x])
            diffSum += abs(cur - prev)
            prev = cur
        }
        return diffSum.toFloat() / row.size
    }

    fun hasTextEnergy(bitmap: Bitmap, minEdgeDensity: Float): Boolean {
        val valid = bitmap.width >= SOBEL_MIN_DIM && bitmap.height >= SOBEL_MIN_DIM
        if (!valid) return false
        val scale = min(1f, SOBEL_TARGET_WIDTH / bitmap.width.coerceAtLeast(1))
        val tw = (bitmap.width * scale).roundToInt().coerceAtLeast(SOBEL_MIN_DIM)
        val th = (bitmap.height * scale).roundToInt().coerceAtLeast(SOBEL_MIN_DIM)
        val small = if (tw < bitmap.width) Bitmap.createScaledBitmap(bitmap, tw, th, false) else bitmap
        val pixels = IntArray(tw * th)
        try {
            small.getPixels(pixels, 0, tw, 0, 0, tw, th)
        } finally {
            if (small !== bitmap) small.recycle()
        }
        val luma = IntArray(pixels.size) { brightness(pixels[it]) }
        var strongEdges = 0
        var sum = 0L
        var sumSq = 0L
        for (y in 1 until th - 1) {
            val row = y * tw
            for (x in 1 until tw - 1) {
                val idx = row + x
                val v = luma[idx]
                sum += v
                sumSq += v.toLong() * v.toLong()
                val gx = abs(
                    luma[idx + 1 - tw] + 2 * luma[idx + 1] + luma[idx + 1 + tw] -
                        luma[idx - 1 - tw] - 2 * luma[idx - 1] - luma[idx - 1 + tw],
                )
                val gy = abs(
                    luma[idx - 1 + tw] + 2 * luma[idx + tw] + luma[idx + 1 + tw] -
                        luma[idx - 1 - tw] - 2 * luma[idx - tw] - luma[idx + 1 - tw],
                )
                if (gx + gy > SOBEL_EDGE_THRESHOLD) strongEdges++
            }
        }
        val innerCount = ((tw - 2) * (th - 2)).coerceAtLeast(1)
        val mean = sum.toFloat() / innerCount
        val variance = (sumSq.toFloat() / innerCount) - mean * mean
        return strongEdges.toFloat() / innerCount >= minEdgeDensity && variance >= MIN_LUMA_VARIANCE
    }

    fun dedupDialogueAndSfx(detections: List<ComicDetection>): MutableList<ComicDetection> {
        val kept = mutableListOf<ComicDetection>()
        val candidates = detections.filter {
            it.kind == ComicDetectionKind.DIALOGUE || it.kind == ComicDetectionKind.FREE_TEXT
        }
        for (det in candidates) {
            val overlaps = kept.any { boxOverlapRatio(det.bounds, it.bounds) > OVERLAP_DEDUP_THRESHOLD }
            if (!overlaps) kept += det
        }
        return kept
    }

    private fun boxOverlapRatio(a: NormalizedRect, b: NormalizedRect): Float {
        val iw = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
        val ih = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        val area = minOf(a.width * a.height, b.width * b.height)
        return if (area > 0f) iw * ih / area else 0f
    }

    fun appendUncoveredBubbles(detections: List<ComicDetection>, kept: MutableList<ComicDetection>) {
        val bubbles = detections.filter { it.kind == ComicDetectionKind.BUBBLE }
        for (bubble in bubbles) {
            val covered = kept.any { bubble.bounds.contains(it.bounds.centerX, it.bounds.centerY, 0f) }
            if (!covered) {
                val ix = bubble.bounds.width * BUBBLE_INNER_INSET
                val iy = bubble.bounds.height * BUBBLE_INNER_INSET
                val inner = NormalizedRect(
                    bubble.bounds.left + ix,
                    bubble.bounds.top + iy,
                    bubble.bounds.right - ix,
                    bubble.bounds.bottom - iy,
                ).clamped()
                kept += ComicDetection(inner, ComicDetectionKind.DIALOGUE, bubble.score)
            }
        }
    }
}

private object SomAtlasPacker {
    fun packShelfAtlas(
        atlasId: String,
        crops: List<AtlasCrop>,
        maxSide: Int,
        isExpress: Boolean,
    ): Pair<SpriteAtlas, List<AtlasCrop>> {
        val fullCanvasBmp = Bitmap.createBitmap(maxSide, maxSide, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(fullCanvasBmp)
        canvas.drawColor(Color.rgb(ATLAS_BG_R, ATLAS_BG_G, ATLAS_BG_B))
        val paints = AtlasPackPaints()
        var xCur = ATLAS_MARGIN_PX
        var yCur = ATLAS_MARGIN_PX
        var shelfH = 0
        var usedY = ATLAS_MARGIN_PX
        val placedIds = mutableListOf<String>()
        var remaining = emptyList<AtlasCrop>()
        try {
            for ((idx, crop) in crops.withIndex()) {
                val (pw, ph) = computeCellSize(crop, maxSide)
                if (xCur + pw + ATLAS_MARGIN_PX > maxSide && xCur > ATLAS_MARGIN_PX) {
                    xCur = ATLAS_MARGIN_PX
                    yCur += shelfH + ATLAS_MARGIN_PX
                    shelfH = 0
                }
                if (yCur + ph + ATLAS_HEADER_H_PX + ATLAS_MARGIN_PX > maxSide && placedIds.isNotEmpty()) {
                    remaining = crops.drop(idx)
                    break
                }
                val boxH = ph + ATLAS_HEADER_H_PX
                drawAtlasCropTile(canvas, paints, crop, xCur, yCur, pw, ph, boxH)
                placedIds += crop.cropId
                xCur += pw + ATLAS_MARGIN_PX
                shelfH = max(shelfH, boxH)
                usedY = max(usedY, yCur + shelfH + ATLAS_MARGIN_PX)
            }
            val finalH = usedY.coerceIn(MIN_TRIMMED_ATLAS_H, maxSide)
            val trimmed = Bitmap.createBitmap(fullCanvasBmp, 0, 0, maxSide, finalH)
            return try {
                val url = encodeAtlasDataUrl(trimmed)
                SpriteAtlas(atlasId, isExpress, trimmed.width, trimmed.height, placedIds, url) to remaining
            } finally {
                if (trimmed !== fullCanvasBmp) trimmed.recycle()
            }
        } finally {
            fullCanvasBmp.recycle()
        }
    }

    private fun computeCellSize(crop: AtlasCrop, maxSide: Int): Pair<Int, Int> {
        val maxCell = maxSide - 2 * ATLAS_MARGIN_PX
        val cw = crop.bitmap.width.coerceAtLeast(1)
        val ch = crop.bitmap.height.coerceAtLeast(1)
        val scale = minOf(1f, maxCell.toFloat() / cw, (maxCell - ATLAS_HEADER_H_PX).toFloat() / ch)
        var pw = if (scale < 1f) (cw * scale).roundToInt().coerceAtLeast(SOBEL_MIN_DIM) else cw
        var ph = if (scale < 1f) (ch * scale).roundToInt().coerceAtLeast(SOBEL_MIN_DIM) else ch
        if (ph + ATLAS_HEADER_H_PX > maxCell) {
            val fit = minOf(maxCell.toFloat() / pw, (maxCell - ATLAS_HEADER_H_PX).toFloat() / ph)
            pw = (pw * fit).roundToInt().coerceAtLeast(SOBEL_MIN_DIM)
            ph = (ph * fit).roundToInt().coerceAtLeast(SOBEL_MIN_DIM)
        }
        return pw to ph
    }

    private fun drawAtlasCropTile(
        canvas: Canvas,
        paints: AtlasPackPaints,
        crop: AtlasCrop,
        x: Int,
        y: Int,
        pw: Int,
        ph: Int,
        boxH: Int,
    ) {
        val accent = if (crop.isSfx) {
            Color.rgb(ATLAS_SFX_R, ATLAS_SFX_G, ATLAS_SFX_B)
        } else {
            Color.rgb(ATLAS_DIALOG_R, ATLAS_DIALOG_G, ATLAS_DIALOG_B)
        }
        paints.border.color = accent
        paints.badge.color = accent
        canvas.drawRect(x.toFloat(), y.toFloat(), (x + pw).toFloat(), (y + boxH).toFloat(), paints.border)
        val badgeW = min(pw, max(MIN_BADGE_WIDTH_PX, crop.cropId.length * BADGE_CHAR_WIDTH_PX + BADGE_TEXT_PAD_X))
        canvas.drawRect(
            x.toFloat(),
            y.toFloat(),
            (x + badgeW).toFloat(),
            (y + ATLAS_HEADER_H_PX).toFloat(),
            paints.badge,
        )
        canvas.drawText("#${crop.cropId}", x + BADGE_TEXT_X_OFFSET, y + BADGE_TEXT_Y_OFFSET, paints.text)
        val dstRect = Rect(x, y + ATLAS_HEADER_H_PX, x + pw, y + ATLAS_HEADER_H_PX + ph)
        canvas.drawBitmap(crop.bitmap, null, dstRect, null)
    }

    private fun encodeAtlasDataUrl(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        val useWebp = Build.VERSION.SDK_INT >= WEBP_MIN_SDK
        val fmt = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
        bitmap.compress(fmt, WEBP_QUALITY, baos)
        val mime = if (useWebp) "webp" else "jpeg"
        val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
        return "data:image/$mime;base64,$b64"
    }
}
