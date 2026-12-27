package app.mbrowser.engine.book

import java.io.InputStream
import kotlin.math.abs

data class WavStreamInfo(
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val dataSizeBytes: Long,
)

object WavHeaderParser {
    fun isWavPrefix(prefix: ByteArray, length: Int = prefix.size): Boolean {
        val len = minOf(length, prefix.size)
        return len >= RIFF_HEADER_BYTES &&
            hasFourCc(prefix, 0, 'R', 'I', 'F', 'F') &&
            hasFourCc(prefix, WAVE_TAG_OFFSET, 'W', 'A', 'V', 'E')
    }

    private fun hasFourCc(b: ByteArray, off: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean =
        b[off].toInt() == c0.code &&
            b[off + 1].toInt() == c1.code &&
            b[off + 2].toInt() == c2.code &&
            b[off + HEADER_FOUR_BYTES - 1].toInt() == c3.code

    /**
     * Reads WAV header chunks from [input] until the start of the `data` chunk.
     * Returns null if not uncompressed 16-bit PCM WAV.
     */
    private data class WavFmtData(val audioFormat: Int, val channels: Int, val sampleRate: Int, val bitsPerSample: Int)

    fun parseUntilData(input: InputStream): WavStreamInfo? {
        val riff = readExactOrNull(input, RIFF_HEADER_BYTES) ?: return null
        if (!isWavPrefix(riff)) return null
        var fmtData: WavFmtData? = null
        var result: WavStreamInfo? = null
        var stopped = false

        while (!stopped) {
            val chunkHdr = readExactOrNull(input, WAV_CHUNK_HEADER_BYTES)
            val chunkId = chunkHdr?.let { String(it, 0, WAV_CHUNK_ID_LEN, Charsets.US_ASCII) }
            val chunkSize = chunkHdr?.let { leInt(it, WAV_CHUNK_SIZE_OFFSET).toLong() and UINT32_MASK } ?: -1L
            when (chunkId) {
                null -> stopped = true
                "fmt " -> {
                    fmtData = readFmtChunk(input, chunkSize)
                    if (fmtData == null) stopped = true
                }
                "data" -> {
                    result = fmtData?.takeIf {
                        it.audioFormat == 1 && it.bitsPerSample == WAV_PCM_BITS && it.channels in 1..2 && it.sampleRate > 0
                    }?.let { WavStreamInfo(it.sampleRate, it.channels, it.bitsPerSample, chunkSize) }
                    stopped = true
                }
                else -> if (!skipFully(input, chunkSize + (chunkSize and 1L))) stopped = true
            }
        }
        return result
    }

    private fun readFmtChunk(input: InputStream, chunkSize: Long): WavFmtData? {
        if (chunkSize !in WAV_MIN_FMT_BYTES..WAV_MAX_FMT_BYTES) return null
        val fmt = readExactOrNull(input, chunkSize.toInt()) ?: return null
        val parsed = WavFmtData(
            audioFormat = leShort(fmt, 0),
            channels = leShort(fmt, 2),
            sampleRate = leInt(fmt, WAV_FMT_RATE_OFFSET),
            bitsPerSample = leShort(fmt, WAV_FMT_BITS_OFFSET),
        )
        if (chunkSize % 2L == 1L) input.read()
        return parsed
    }

    private fun readExactOrNull(input: InputStream, count: Int): ByteArray? {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n < 0) return null
            offset += n
        }
        return out
    }

    private fun skipFully(input: InputStream, count: Long): Boolean {
        var remaining = count
        val scratch = ByteArray(SKIP_BUFFER_BYTES)
        while (remaining > 0L) {
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (n < 0) return false
            remaining -= n.toLong()
        }
        return true
    }

    private fun leShort(b: ByteArray, off: Int): Int =
        (b[off].toInt() and SHORT_MASK) or ((b[off + 1].toInt() and SHORT_MASK) shl BITS_PER_BYTE)

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and SHORT_MASK) or
            ((b[off + 1].toInt() and SHORT_MASK) shl BITS_PER_BYTE) or
            ((b[off + 2].toInt() and SHORT_MASK) shl SHIFT_16) or
            ((b[off + HEADER_FOUR_BYTES - 1].toInt() and SHORT_MASK) shl SHIFT_24)
}

/**
 * Pure-Kotlin 16-bit PCM helpers for seamless chunk transitions:
 * trims excessive digital silence at chunk edges, applies subtle anti-click fades,
 * and adapts sample rate / channel count to keep a single AudioTrack uninterrupted.
 */
object PcmBoundaryProcessor {
    fun bytesLeToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val sampleCount = length / 2
        val out = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and SHORT_MASK
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl BITS_PER_BYTE) or lo).toShort()
        }
        return out
    }

    fun trimLeadingSilence(
        pcm: ShortArray,
        channels: Int,
        sampleRate: Int,
        maxKeepMs: Int = 15,
        threshold: Int = 140,
    ): ShortArray {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = pcm.size / ch
        if (totalFrames == 0) return pcm
        val firstActiveFrame = findActiveFrame(pcm, ch, totalFrames, threshold, reverse = false)
        if (firstActiveFrame < 0) return ShortArray(0)
        val keepFrames = ((sampleRate.toLong() * maxKeepMs) / MICROS_PER_MILLI).toInt().coerceAtLeast(0)
        val startFrame = (firstActiveFrame - keepFrames).coerceAtLeast(0)
        if (startFrame == 0) return pcm
        return pcm.copyOfRange(startFrame * ch, totalFrames * ch)
    }

    fun trimTrailingSilence(
        pcm: ShortArray,
        channels: Int,
        sampleRate: Int,
        maxKeepMs: Int = 40,
        threshold: Int = 140,
    ): ShortArray {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = pcm.size / ch
        if (totalFrames == 0) return pcm
        val lastActiveFrame = findActiveFrame(pcm, ch, totalFrames, threshold, reverse = true)
        if (lastActiveFrame < 0) return ShortArray(0)
        val keepFrames = ((sampleRate.toLong() * maxKeepMs) / MICROS_PER_MILLI).toInt().coerceAtLeast(0)
        val endFrame = (lastActiveFrame + 1 + keepFrames).coerceAtMost(totalFrames)
        if (endFrame == totalFrames) return pcm
        return pcm.copyOfRange(0, endFrame * ch)
    }

    private fun findActiveFrame(
        pcm: ShortArray,
        ch: Int,
        totalFrames: Int,
        threshold: Int,
        reverse: Boolean,
    ): Int {
        val indices = if (reverse) (totalFrames - 1) downTo 0 else 0 until totalFrames
        for (f in indices) {
            val base = f * ch
            if ((0 until ch).any { c -> abs(pcm[base + c].toInt()) >= threshold }) return f
        }
        return -1
    }

    fun applyFadeIn(pcm: ShortArray, channels: Int, sampleRate: Int, fadeMs: Int = 4) {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = pcm.size / ch
        val fadeFrames = minOf(totalFrames, ((sampleRate.toLong() * fadeMs) / MICROS_PER_MILLI).toInt())
        if (fadeFrames <= 1) return
        for (f in 0 until fadeFrames) {
            val gain = f.toFloat() / fadeFrames.toFloat()
            val base = f * ch
            for (c in 0 until ch) {
                pcm[base + c] = (pcm[base + c] * gain).toInt().toShort()
            }
        }
    }

    fun applyFadeOut(pcm: ShortArray, channels: Int, sampleRate: Int, fadeMs: Int = 4) {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = pcm.size / ch
        val fadeFrames = minOf(totalFrames, ((sampleRate.toLong() * fadeMs) / MICROS_PER_MILLI).toInt())
        if (fadeFrames <= 1) return
        val start = totalFrames - fadeFrames
        for (i in 0 until fadeFrames) {
            val gain = (fadeFrames - 1 - i).toFloat() / fadeFrames.toFloat()
            val base = (start + i) * ch
            for (c in 0 until ch) {
                pcm[base + c] = (pcm[base + c] * gain).toInt().toShort()
            }
        }
    }

    /**
     * Converts interleaved 16-bit PCM to match an already-running AudioTrack's sample rate and channel count.
     */
    fun convertFormat(
        pcm: ShortArray,
        srcRate: Int,
        srcChannels: Int,
        dstRate: Int,
        dstChannels: Int,
    ): ShortArray {
        if (pcm.isEmpty()) return pcm
        if (srcRate == dstRate && srcChannels == dstChannels) return pcm

        val chAdjusted = adaptChannelCount(pcm, srcChannels, dstChannels)
        if (srcRate == dstRate || srcRate <= 0 || dstRate <= 0) return chAdjusted

        val ch = dstChannels.coerceAtLeast(1)
        val srcFrames = chAdjusted.size / ch
        if (srcFrames <= 1) return chAdjusted
        val dstFrames = ((srcFrames.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val out = ShortArray(dstFrames * ch)
        val ratio = (srcFrames - 1).toDouble() / (dstFrames - 1).coerceAtLeast(1).toDouble()
        for (df in 0 until dstFrames) {
            val pos = df * ratio
            val idx0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
            val frac = pos - idx0
            for (c in 0 until ch) {
                val s0 = chAdjusted[idx0 * ch + c].toDouble()
                val s1 = chAdjusted[idx1 * ch + c].toDouble()
                out[df * ch + c] = (s0 + (s1 - s0) * frac).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        return out
    }

    private fun adaptChannelCount(pcm: ShortArray, srcChannels: Int, dstChannels: Int): ShortArray = when {
        srcChannels == 1 && dstChannels == 2 -> ShortArray(pcm.size * 2).also { out ->
            for (i in pcm.indices) {
                val s = pcm[i]
                out[i * 2] = s
                out[i * 2 + 1] = s
            }
        }
        srcChannels == 2 && dstChannels == 1 -> ShortArray(pcm.size / 2).also { out ->
            for (i in out.indices) {
                out[i] = ((pcm[i * 2].toInt() + pcm[i * 2 + 1].toInt()) / 2).toShort()
            }
        }
        else -> pcm
    }
}
