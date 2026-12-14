package app.mbrowser.engine

import app.mbrowser.data.biStr
import kotlin.math.ceil

private const val RATE_WINDOW_MS = 10_000L
private const val MIN_RATE_DURATION_MS = 500L
private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3600L

/** Time-weighted throughput across the last ten seconds, or the elapsed time at startup. */
class TransferRate {
    private data class Sample(val timeMs: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()

    fun update(timeMs: Long, bytes: Long): Long {
        val last = samples.lastOrNull()
        if (last != null && bytes < last.bytes) samples.clear()
        if (samples.lastOrNull()?.timeMs == timeMs) samples.removeLast()
        samples.addLast(Sample(timeMs, bytes))
        val cutoff = timeMs - RATE_WINDOW_MS
        while (samples.size > 1 && samples[1].timeMs <= cutoff) samples.removeFirst()
        val start = samples.first()
        val windowStart = maxOf(start.timeMs, cutoff)
        val duration = timeMs - windowStart
        if (duration < MIN_RATE_DURATION_MS) return 0L
        val startBytes = if (windowStart == start.timeMs) start.bytes.toDouble() else {
            val next = samples[1]
            val fraction = (windowStart - start.timeMs).toDouble() / (next.timeMs - start.timeMs)
            start.bytes + (next.bytes - start.bytes) * fraction
        }
        return ((bytes - startBytes) * MILLIS_PER_SECOND / duration).toLong()
    }
}

fun estimateTransferSeconds(remainingBytes: Long, speedBytesPerSec: Long): Long? =
    if (remainingBytes > 0L && speedBytesPerSec > 0L) {
        ceil(remainingBytes.toDouble() / speedBytesPerSec).toLong()
    } else null

fun formatTransferTime(seconds: Long): String = when {
    seconds >= SECONDS_PER_HOUR -> {
        val h = seconds / SECONDS_PER_HOUR
        val m = seconds / SECONDS_PER_MINUTE % SECONDS_PER_MINUTE
        biStr("${h}h ${m}m", "$h ч $m мин")
    }
    seconds >= SECONDS_PER_MINUTE -> {
        val m = seconds / SECONDS_PER_MINUTE
        val s = seconds % SECONDS_PER_MINUTE
        biStr("${m}m ${s}s", "$m мин $s с")
    }
    else -> biStr("${seconds}s", "$seconds с")
}
