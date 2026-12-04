package app.mbrowser.engine

import kotlin.math.ceil

/** Time-weighted throughput across the last ten seconds, or the elapsed time at startup. */
internal class TransferRate {
    private data class Sample(val timeMs: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()

    fun update(timeMs: Long, bytes: Long): Long {
        val last = samples.lastOrNull()
        if (last != null && bytes < last.bytes) samples.clear()
        if (samples.lastOrNull()?.timeMs == timeMs) samples.removeLast()
        samples.addLast(Sample(timeMs, bytes))
        val cutoff = timeMs - 10_000L
        while (samples.size > 1 && samples[1].timeMs <= cutoff) samples.removeFirst()
        val start = samples.first()
        val windowStart = maxOf(start.timeMs, cutoff)
        val duration = timeMs - windowStart
        if (duration < 500L) return 0L
        val startBytes = if (windowStart == start.timeMs) start.bytes.toDouble() else {
            val next = samples[1]
            val fraction = (windowStart - start.timeMs).toDouble() / (next.timeMs - start.timeMs)
            start.bytes + (next.bytes - start.bytes) * fraction
        }
        return ((bytes - startBytes) * 1_000 / duration).toLong()
    }
}

internal fun estimateTransferSeconds(remainingBytes: Long, speedBytesPerSec: Long): Long? =
    if (remainingBytes > 0L && speedBytesPerSec > 0L) {
        ceil(remainingBytes.toDouble() / speedBytesPerSec).toLong()
    } else null

internal fun formatTransferTime(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600} ч ${seconds / 60 % 60} мин"
    seconds >= 60 -> "${seconds / 60} мин ${seconds % 60} с"
    else -> "$seconds с"
}
