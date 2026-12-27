package app.mbrowser.engine.sts

import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object SpeechTiming {
    private const val FADE = 12 * PER_MS
    private const val MAX_PAUSE = 130 * PER_MS
    private const val MAX_BORROW = 1200 * PER_MS
    private const val GUARD = 90 * PER_MS
    private const val MIN_SLOT = 250 * PER_MS
    private const val HOP = 20 * PER_MS
    private const val SEARCH = 8 * PER_MS
    private const val MAX_SPEED = 1.35
    private const val HARD_SPEED = 1.50
    private const val QUIET = .007f
    private const val GAIN_LIMIT = 3.98f
    private const val TARGET = .145f
    private const val SEARCH_STEP = 4

    fun fit(raw: FloatArray, source: Phrase, next: Int?, earliest: Int, text: String): Dub =
        checkNotNull(fitOrNull(raw, source, next, earliest, text)) {
            mlStr(R.string.ml_synth_silence, "Synthesizer returned silence")
        }

    fun fitOrNull(raw: FloatArray, source: Phrase, next: Int?, earliest: Int, text: String): Dub? {
        val start = max(source.offset, earliest)
        val target = max(MIN_SLOT, source.end - start)
        val deadline = min(source.end + MAX_BORROW, next?.minus(GUARD) ?: source.end)
        val room = max(MIN_SLOT, deadline - start)
        val trimmed = compact(raw, target)
        if (trimmed.isEmpty()) return null
        val speed = (trimmed.size.toDouble() / room).coerceIn(1.0, if (next == null) MAX_SPEED else HARD_SPEED)
        val fitted = if (speed > 1.0) stretch(trimmed, speed) else trimmed
        val rms = energy(fitted)
        if (!rms.isFinite() || rms <= 0f) return null
        val gain = min(GAIN_LIMIT, TARGET / rms)
        for (i in fitted.indices) {
            val ramp = minOf(i, fitted.lastIndex - i, FADE).toFloat() / FADE
            val sample = fitted[i] * gain * ramp
            fitted[i] = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        }
        return Dub(start, fitted, text)
    }

    private fun compact(input: FloatArray, target: Int): FloatArray {
        val first = input.indexOfFirst { it.isFinite() && abs(it) > QUIET }
        if (first < 0) return FloatArray(0)
        val start = max(0, first - FADE)
        val end = min(input.size, input.indexOfLast { it.isFinite() && abs(it) > QUIET } + FADE)
        val result = FloatArray(end - start)
        var count = 0
        var quiet = 0
        var remove = result.size - target
        for (i in start until end) {
            val sample = if (input[i].isFinite()) input[i] else 0f
            quiet = if (abs(sample) < QUIET) quiet + 1 else 0
            if (remove > 0 && quiet > MAX_PAUSE) remove-- else result[count++] = sample
        }
        return result.copyOf(count)
    }

    // WSOLA. Search around the absolute analysis position to avoid accumulating pitch-period drift.
    private fun stretch(input: FloatArray, speed: Double): FloatArray {
        val output = FloatArray((input.size / speed).roundToInt())
        input.copyInto(output, 0, 0, min(output.size, HOP * 2))
        for (offset in HOP until output.size step HOP) {
            val length = min(output.size - offset, HOP * 2)
            val expected = (offset * speed).roundToInt().coerceAtMost(input.size - length)
            val limit = min(input.size - length, expected + SEARCH)
            val overlap = min(HOP, length)
            var best = expected
            var score = Double.NEGATIVE_INFINITY
            for (pos in max(0, expected - SEARCH)..limit step SEARCH_STEP) {
                val value = similarity(input, pos, output, offset, overlap)
                if (value > score) {
                    best = pos
                    score = value
                }
            }
            for (i in 0 until length) {
                val alpha = min(i, overlap).toFloat() / overlap
                output[offset + i] += (input[best + i] - output[offset + i]) * alpha
            }
        }
        return output
    }

    private fun similarity(a: FloatArray, i: Int, b: FloatArray, j: Int, n: Int): Double {
        var dot = 0.0
        var power = 1e-9
        for (k in 0 until n step 2) {
            dot += a[i + k] * b[j + k]
            power += a[i + k] * a[i + k]
        }
        return dot / sqrt(power)
    }
}
