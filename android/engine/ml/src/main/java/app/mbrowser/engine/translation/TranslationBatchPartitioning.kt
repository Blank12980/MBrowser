package app.mbrowser.engine.translation

import app.mbrowser.rust.RustBridge
import kotlinx.serialization.encodeToString

internal const val BATCH_INPUT_BYTES = 7_000
internal const val LLM_PARALLEL_BATCH_INPUT_BYTES = 2_400
internal const val BATCH_OUTPUT_TOKENS = 4_096
internal const val MAX_BLOCKS = 32
internal const val LLM_PARALLEL_MAX_BLOCKS = 10

data class TranslationPiece(
    val originalId: String,
    val block: TranslationBlock,
    val partIndex: Int = 0,
)

fun boundedTranslationBatches(
    blocks: List<TranslationBlock>,
    configuredLimit: Int = 0,
    compactForParallelLlm: Boolean = false,
): List<List<TranslationPiece>> {
    val maxBlocks = when {
        configuredLimit > 0 -> configuredLimit.coerceAtMost(MAX_BLOCKS)
        compactForParallelLlm -> LLM_PARALLEL_MAX_BLOCKS
        else -> MAX_BLOCKS
    }
    val budgetBytes = if (compactForParallelLlm && configuredLimit <= 0) {
        LLM_PARALLEL_BATCH_INPUT_BYTES
    } else {
        BATCH_INPUT_BYTES
    }
    val pieces = mutableListOf<TranslationPiece>()
    val pieceCosts = mutableListOf<Long>()
    val model = blocks.map { block ->
        val parts = splitLongBlock(block.text, maxBytes = budgetBytes)
        val sizes = parts.mapIndexed { idx, part ->
            pieces.add(TranslationPiece(block.id, block.copy(text = part), partIndex = idx))
            (part.encodeToByteArray().size.toLong() + 96L).also { pieceCosts.add(it) }
        }
        val defaultKind = if (block.imageGroup == null) TranslationSourceKind.SELECTION else TranslationSourceKind.RASTER
        LocalTranslationBlock(block.id, block.source ?: TranslationSourceRef("local", "window", defaultKind,
            block.imageGroup ?: block.id), block.imageGroup, block.region, sizes)
    }
    val ends = if (RustBridge.isNativeLoaded) {
        RustBridge.planTranslationDocument(RustBridge.json.encodeToString(model), budgetBytes.toLong(), maxBlocks)
    } else {
        partitionWindowFallback(pieceCosts.toLongArray(), budgetBytes.toLong(), maxBlocks)
    }
    val rawBatches = partitionRanges(ends).map { pieces.subList(it.first, it.last + 1) }
    // For parallel LLM mode with many blocks, make the very first viewport batch extra snappy (<= 6 items)
    // so visible text paints in ~1-2s while the remaining parallel batches complete simultaneously!
    if (compactForParallelLlm && rawBatches.size >= 2 && rawBatches[0].size > FIRST_VIEWPORT_BATCH_LIMIT) {
        val first = rawBatches[0]
        return listOf(
            first.subList(0, FIRST_VIEWPORT_BATCH_LIMIT),
            first.subList(FIRST_VIEWPORT_BATCH_LIMIT, first.size),
        ) + rawBatches.drop(1)
    }
    return rawBatches
}

fun translationWindows(costs: LongArray, budget: Long, maxItems: Int): List<IntRange> {
    val ends = if (RustBridge.isNativeLoaded) {
        RustBridge.partitionTranslationWindow(costs, budget, maxItems)
    } else {
        partitionWindowFallback(costs, budget, maxItems)
    }
    return partitionRanges(ends)
}

fun partitionWindowFallback(costs: LongArray, budget: Long, maxItems: Int): IntArray {
    val safeBudget = budget.coerceAtLeast(1L)
    val safeMax = maxItems.coerceAtLeast(1)
    val ends = mutableListOf<Int>()
    var start = 0
    var used = 0L
    for (index in costs.indices) {
        val cost = costs[index].coerceIn(1L, safeBudget)
        if (index > start && (index - start >= safeMax || cost > safeBudget - used)) {
            ends.add(index)
            start = index
            used = 0L
        }
        used += cost
    }
    if (start < costs.size) ends.add(costs.size)
    return ends.toIntArray()
}

private fun partitionRanges(ends: IntArray): List<IntRange> {
    var start = 0
    return ends.map { end ->
        (start until end).also { start = end }
    }
}

internal fun splitLongBlock(text: String, maxBytes: Int = BATCH_INPUT_BYTES): List<String> {
    val limit = (maxBytes - 96).coerceAtLeast(512)
    if (text.encodeToByteArray().size <= limit) return listOf(text)
    val lines = java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
    lines.setText(text)
    val pieces = mutableListOf<String>()
    var start = 0
    var previous = 0
    var cost = 0
    var next = lines.next()
    while (next != java.text.BreakIterator.DONE) {
        val added = text.substring(previous, next).encodeToByteArray().size
        if (added > limit) {
            if (previous > start) pieces += text.substring(start, previous).trim()
            appendOversizedSlice(text, previous, next, limit, pieces)
            start = next
            previous = next
            cost = 0
        } else {
            if (cost + added > limit) {
                pieces += text.substring(start, previous).trim()
                start = previous
                cost = 0
            }
            cost += added
            previous = next
        }
        next = lines.next()
    }
    if (start < text.length) pieces += text.substring(start).trim()
    return pieces.filter(String::isNotBlank)
}

private fun appendOversizedSlice(
    text: String,
    from: Int,
    until: Int,
    limit: Int,
    pieces: MutableList<String>,
) {
    var chunkStart = from
    while (chunkStart < until) {
        var chunkEnd = (chunkStart + (limit / 3).coerceAtLeast(128)).coerceAtMost(until)
        chunkEnd = avoidSplittingSurrogatePair(text, chunkStart, chunkEnd, until)
        while (chunkEnd > chunkStart + 1 && text.substring(chunkStart, chunkEnd).encodeToByteArray().size > limit) {
            chunkEnd -= ((chunkEnd - chunkStart) / 2).coerceAtLeast(1)
            chunkEnd = avoidSplittingSurrogatePair(text, chunkStart, chunkEnd, until)
        }
        pieces += text.substring(chunkStart, chunkEnd).trim()
        chunkStart = chunkEnd
    }
}

private fun avoidSplittingSurrogatePair(text: String, start: Int, end: Int, until: Int): Int {
    if (end in (start + 1) until until &&
        Character.isHighSurrogate(text[end - 1]) &&
        Character.isLowSurrogate(text[end])
    ) {
        return if (end - 1 > start) end - 1 else (end + 1).coerceAtMost(until)
    }
    return end
}
