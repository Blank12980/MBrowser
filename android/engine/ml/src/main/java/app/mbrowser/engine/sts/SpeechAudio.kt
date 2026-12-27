package app.mbrowser.engine.sts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val RATE = 16_000
internal const val PER_MS = RATE / 1000
internal const val FULL_SCALE = 32768f
private const val FRAME = 512
private const val GAP = 14
private const val MIN_VOICE = 3
private const val PAD = 2
private const val NOISE = .004f
private const val FLOOR_GAIN = .15849f
private const val ATTACK = 150 * PER_MS
private const val RELEASE = 250 * PER_MS

data class AudioWindow(val startMs: Long, val samples: ShortArray, val rate: Int, val channels: Int) {
    val durationMs: Long
        get() = if (rate > 0 && channels > 0) samples.size.toLong() * 1000 / (rate.toLong() * channels) else 0L
    fun mono(): FloatArray {
        if (rate <= 0 || channels <= 0) return FloatArray(0)
        val frames = samples.size / channels
        val mono = FloatArray(frames) { i ->
            var sum = 0
            for (c in 0 until channels) sum += samples[i * channels + c]
            sum / (FULL_SCALE * channels)
        }
        return resample(mono, rate, RATE)
    }
}

internal fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
    require(from > 0 && to > 0) { "Sample rate must be positive" }
    if (from == to || input.isEmpty()) return input
    val step = from.toDouble() / to
    return FloatArray((input.size / step).roundToInt()) { i ->
        val pos = i * step
        val index = pos.toInt().coerceAtMost(input.lastIndex)
        val end = minOf(input.lastIndex, ((i + 1) * step).toInt())
        if (step >= 2) {
            var sum = 0f
            for (j in index until end) sum += input[j]
            if (end > index) sum / (end - index) else input[index]
        } else {
            val delta = input[minOf(index + 1, input.lastIndex)] - input[index]
            input[index] + (pos - index).toFloat() * delta
        }
    }
}

// Prefer a quiet cut in the final second, so a split is less likely to bisect a word.
internal fun speechBoundary(samples: ShortArray, rate: Int, channels: Int): Int {
    val frame = rate / 50 * channels
    val quietLimit = 200L * frame
    val minFrames = 4
    var quiet = 0
    for (end in samples.size downTo (samples.size - rate * channels + frame) step frame) {
        var magnitude = 0L
        for (i in end - frame until end) magnitude += kotlin.math.abs(samples[i].toInt())
        quiet = if (magnitude < quietLimit) quiet + 1 else 0
        if (quiet >= minFrames) return end + frame
    }
    return samples.size
}

internal data class Phrase(val offset: Int, val pcm: FloatArray) {
    val end get() = offset + pcm.size
}

internal fun detectSpeech(mono: FloatArray, detector: ((FloatArray) -> Boolean)? = null): List<Phrase> {
    val result = mutableListOf<Phrase>()
    var start = -1
    var last = 0
    var voiced = 0
    var floor = NOISE
    val frame = FloatArray(FRAME)
    for (i in mono.indices step FRAME) {
        frame.fill(0f)
        mono.copyInto(frame, 0, i, minOf(mono.size, i + FRAME))
        val rms = energy(frame)
        val active = detector?.invoke(frame) ?: (rms > floor)
        if (active) {
            if (start < 0) start = max(0, i - FRAME * PAD)
            last = i + FRAME
            voiced++
        } else {
            val smoothing = .08f
            floor = max(NOISE, floor + (rms * 2 - floor) * smoothing)
        }
        if (start >= 0 && (i - last >= GAP * FRAME || i + FRAME >= mono.size)) {
            if (voiced >= MIN_VOICE) result += Phrase(start, mono.copyOfRange(start, minOf(mono.size, last + PAD * FRAME)))
            start = -1
            voiced = 0
        }
    }
    return result
}

internal fun energy(pcm: FloatArray): Float {
    var squares = 0.0
    for (v in pcm) squares += v * v
    return sqrt(squares / max(1, pcm.size)).toFloat()
}

internal fun Float.toPcm(): Short = when {
    isNaN() -> 0
    this >= 1f -> Short.MAX_VALUE
    this <= -1f -> Short.MIN_VALUE
    else -> (this * FULL_SCALE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

internal fun pcmBytes(samples: FloatArray, wav: Boolean = false, sampleRate: Int = RATE): ByteArray {
    require(sampleRate > 0) { "Sample rate must be positive" }
    val count = samples.size * Short.SIZE_BYTES
    val header = if (wav) 44 else 0
    val buffer = ByteBuffer.allocate(count + header).order(ByteOrder.LITTLE_ENDIAN)
    if (wav) {
        val riffSize = count + header - 8
        val fmtSize = 16
        val depth: Short = 16
        buffer.put("RIFF".toByteArray()).putInt(riffSize).put("WAVEfmt ".toByteArray())
        buffer.putInt(fmtSize).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * Short.SIZE_BYTES)
        buffer.putShort(Short.SIZE_BYTES.toShort()).putShort(depth).put("data".toByteArray()).putInt(count)
    }
    for (sample in samples) buffer.putShort(sample.toPcm())
    return buffer.array()
}

internal data class Dub(val offset: Int, val pcm: FloatArray, val text: String) {
    val end get() = offset + pcm.size
}

internal fun mix(window: AudioWindow, clips: List<Dub>, reduceCenter: Boolean): ShortArray {
    if (clips.isEmpty()) return window.samples
    val result = window.samples.copyOf()
    val stereo = window.channels == 2
    val factor = window.rate.toDouble() / RATE
    val envelope = FloatArray(result.size / window.channels)
    val speech = FloatArray(envelope.size)
    for (clip in clips) {
        val start = (clip.offset * factor).roundToInt()
        val audio = resample(clip.pcm, RATE, window.rate)
        val attack = (ATTACK * factor).roundToInt()
        val release = (RELEASE * factor).roundToInt()
        val end = minOf(result.size / window.channels, start + audio.size + release)
        for (i in max(0, start - attack) until end) {
            val pos = i - start
            val fade = when {
                pos < 0 -> 1f + pos.toFloat() / attack
                pos >= audio.size -> 1f - (pos - audio.size).toFloat() / release
                else -> 1f
            }
            envelope[i] = max(envelope[i], fade)
            if (pos in audio.indices) speech[i] += audio[pos]
        }
    }
    for (i in envelope.indices) {
        if (envelope[i] == 0f) continue
        val index = i * window.channels
        val center = if (stereo && reduceCenter) {
            (window.samples[index] + window.samples[index + 1]) / (2 * FULL_SCALE)
        } else 0f
        for (channel in 0 until window.channels) {
            val original = window.samples[index + channel] / FULL_SCALE
            val bg = if (stereo && reduceCenter) original - center else original * FLOOR_GAIN
            result[index + channel] = (original + (bg - original) * envelope[i] + speech[i]).toPcm()
        }
    }
    return result
}
