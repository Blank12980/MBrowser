package app.mbrowser.engine.book

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

/**
 * Thread-safe progressive byte buffer for live TTS streaming.
 * Producer threads append HTTP audio bytes as they arrive while the audio decoder
 * reads concurrently from byte 0 without waiting for the download to finish.
 */
class StreamingAudioBuffer(initialCapacity: Int = 32 * 1024) {
    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()

    private var buf = ByteArray(initialCapacity.coerceAtLeast(4096))
    private var size = 0
    private var completed = false
    private var cancelled = false
    private var error: Throwable? = null

    val currentSize: Int
        get() = lock.withLock { size }

    val isCompleted: Boolean
        get() = lock.withLock { completed }

    val isCancelled: Boolean
        get() = lock.withLock { cancelled }

    val failure: Throwable?
        get() = lock.withLock { error }

    fun append(src: ByteArray, offset: Int = 0, length: Int = src.size) {
        if (length <= 0) return
        lock.withLock {
            if (completed || cancelled || error != null) return
            val needed = size + length
            if (needed > buf.size) {
                var newCap = buf.size
                while (newCap < needed) {
                    newCap = (newCap * 2).coerceAtLeast(needed)
                }
                buf = buf.copyOf(newCap)
            }
            System.arraycopy(src, offset, buf, size, length)
            size += length
            dataAvailable.signalAll()
        }
    }

    fun complete() {
        lock.withLock {
            if (!completed) {
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    fun fail(t: Throwable) {
        lock.withLock {
            if (error == null) {
                error = t
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    fun cancel() {
        lock.withLock {
            if (!cancelled) {
                cancelled = true
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    /**
     * Blocks until at least [minBytes] are buffered or the stream completes/fails/cancels.
     */
    fun waitUntilAvailableOrComplete(minBytes: Int): Int = lock.withLock {
        while (size < minBytes && !completed && !cancelled && error == null) {
            try {
                dataAvailable.await()
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Прервано ожидание аудиопотока", ie)
            }
        }
        error?.let { throw IOException(it.message ?: "Ошибка аудиопотока", it) }
        size
    }

    /**
     * Reads at least 1 byte starting at [position], blocking until data arrives or EOF (-1).
     */
    fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (length <= 0) return 0
        if (position < 0L) return -1
        lock.withLock {
            while (position >= size.toLong() && !completed && !cancelled && error == null) {
                try {
                    dataAvailable.await()
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                }
            }
            if (cancelled) return -1
            if (position >= size.toLong()) {
                error?.let { throw IOException(it.message ?: "Ошибка аудиопотока", it) }
                return -1
            }
            val posInt = position.toInt()
            val avail = size - posInt
            val toCopy = minOf(length, avail)
            System.arraycopy(buf, posInt, dest, destOffset, toCopy)
            return toCopy
        }
    }

    fun snapshotBytes(): ByteArray = lock.withLock { buf.copyOf(size) }

    fun availableFrom(position: Long): Int = lock.withLock {
        if (position < 0L || position >= size.toLong()) 0 else (size - position.toInt())
    }

    fun openInputStream(startOffset: Long = 0L): InputStream = object : InputStream() {
        private var pos = startOffset.coerceAtLeast(0L)

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = readAt(pos, b, off, len)
            if (n > 0) pos += n.toLong()
            return n
        }
    }
}

internal data class MpegAudioFrame(
    val data: ByteArray,
    val sampleRate: Int,
    val channelCount: Int,
    val samplesPerFrame: Int,
    val bitrateKbps: Int,
    val durationUs: Long,
)

internal data class MpegFrameHeaderInfo(
    val versionId: Int,
    val layer: Int,
    val bitrateKbps: Int,
    val sampleRate: Int,
    val channelCount: Int,
    val padding: Int,
    val frameSizeBytes: Int,
    val samplesPerFrame: Int,
) {
    val durationUs: Long
        get() = (samplesPerFrame.toLong() * 1_000_000L) / sampleRate.coerceAtLeast(1)
}

/**
 * Pure-Kotlin streaming MPEG-1/2/2.5 Layer I/II/III frame parser with ID3v2 skipping.
 * Enables zero-wait frame-by-frame feeding of MediaCodec("audio/mpeg") directly from live HTTP streams.
 */
internal object MpegAudioFrameParser {
    private val BITRATE_V1_L1 = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0)
    private val BITRATE_V1_L2 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0)
    private val BITRATE_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATE_V2_L1 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0)
    private val BITRATE_V2_L23 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    private val SAMPLE_RATES_V1 = intArrayOf(44100, 48000, 32000)
    private val SAMPLE_RATES_V2 = intArrayOf(22050, 24000, 16000)
    private val SAMPLE_RATES_V25 = intArrayOf(11025, 12000, 8000)

    fun parseHeader(b0: Int, b1: Int, b2: Int, b3: Int): MpegFrameHeaderInfo? {
        val u0 = b0 and 0xFF
        val u1 = b1 and 0xFF
        val u2 = b2 and 0xFF
        val u3 = b3 and 0xFF
        if (u0 != 0xFF || (u1 and 0xE0) != 0xE0) return null

        val versionId = (u1 shr 3) and 0x03
        if (versionId == 1) return null // reserved
        val layer = (u1 shr 1) and 0x03
        if (layer == 0) return null // reserved

        val bitrateIdx = (u2 shr 4) and 0x0F
        if (bitrateIdx == 0 || bitrateIdx == 15) return null
        val sampleRateIdx = (u2 shr 2) and 0x03
        if (sampleRateIdx == 3) return null
        val padding = (u2 shr 1) and 0x01

        val isMpeg1 = versionId == 3
        val bitrateKbps = when {
            isMpeg1 && layer == 3 -> BITRATE_V1_L1[bitrateIdx]
            isMpeg1 && layer == 2 -> BITRATE_V1_L2[bitrateIdx]
            isMpeg1 && layer == 1 -> BITRATE_V1_L3[bitrateIdx]
            !isMpeg1 && layer == 3 -> BITRATE_V2_L1[bitrateIdx]
            else -> BITRATE_V2_L23[bitrateIdx]
        }
        if (bitrateKbps <= 0) return null

        val sampleRate = when (versionId) {
            3 -> SAMPLE_RATES_V1[sampleRateIdx]
            2 -> SAMPLE_RATES_V2[sampleRateIdx]
            0 -> SAMPLE_RATES_V25[sampleRateIdx]
            else -> return null
        }

        val samplesPerFrame = when {
            layer == 3 -> 384
            layer == 2 -> 1152
            isMpeg1 -> 1152
            else -> 576
        }

        val frameSizeBytes = when {
            layer == 3 -> ((12_000 * bitrateKbps) / sampleRate + padding) * 4
            isMpeg1 || layer == 2 -> (144_000 * bitrateKbps) / sampleRate + padding
            else -> (72_000 * bitrateKbps) / sampleRate + padding
        }
        if (frameSizeBytes < 24 || frameSizeBytes > 16_384) return null

        val channelMode = (u3 shr 6) and 0x03
        val channelCount = if (channelMode == 3) 1 else 2

        return MpegFrameHeaderInfo(
            versionId = versionId,
            layer = layer,
            bitrateKbps = bitrateKbps,
            sampleRate = sampleRate,
            channelCount = channelCount,
            padding = padding,
            frameSizeBytes = frameSizeBytes,
            samplesPerFrame = samplesPerFrame,
        )
    }

    /**
     * Parses ID3v2 header size (including the 10-byte header and optional 10-byte footer),
     * or returns -1 if [header10] does not start with an ID3v2 tag.
     */
    fun parseId3v2TotalSize(header10: ByteArray, offset: Int = 0): Int {
        if (offset + 10 > header10.size) return -1
        if (header10[offset].toInt() != 'I'.code ||
            header10[offset + 1].toInt() != 'D'.code ||
            header10[offset + 2].toInt() != '3'.code
        ) return -1
        val b6 = header10[offset + 6].toInt() and 0x7F
        val b7 = header10[offset + 7].toInt() and 0x7F
        val b8 = header10[offset + 8].toInt() and 0x7F
        val b9 = header10[offset + 9].toInt() and 0x7F
        val tagSize = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
        val hasFooter = (header10[offset + 5].toInt() and 0x10) != 0
        return 10 + tagSize + if (hasFooter) 10 else 0
    }

    fun isLikelyMp3Prefix(prefix: ByteArray, length: Int = prefix.size): Boolean {
        val len = minOf(length, prefix.size)
        if (len >= 3 &&
            prefix[0].toInt() == 'I'.code &&
            prefix[1].toInt() == 'D'.code &&
            prefix[2].toInt() == '3'.code
        ) return true
        val scanLimit = minOf(len - 4, 2048)
        for (i in 0..scanLimit) {
            if (parseHeader(prefix[i].toInt(), prefix[i + 1].toInt(), prefix[i + 2].toInt(), prefix[i + 3].toInt()) != null) {
                return true
            }
        }
        return false
    }

    fun isVbrMetadataFrame(frameBytes: ByteArray): Boolean {
        if (frameBytes.size < 40) return false
        val limit = minOf(frameBytes.size - 4, 48)
        for (i in 4..limit) {
            val b0 = frameBytes[i].toInt()
            val b1 = frameBytes[i + 1].toInt()
            val b2 = frameBytes[i + 2].toInt()
            val b3 = frameBytes[i + 3].toInt()
            if ((b0 == 'X'.code && b1 == 'i'.code && b2 == 'n'.code && b3 == 'g'.code) ||
                (b0 == 'I'.code && b1 == 'n'.code && b2 == 'f'.code && b3 == 'o'.code) ||
                (b0 == 'V'.code && b1 == 'B'.code && b2 == 'R'.code && b3 == 'I'.code)
            ) {
                return true
            }
        }
        return false
    }

    fun estimateDurationMs(file: File): Long {
        if (!file.isFile || file.length() <= 0L) return 0L
        return runCatching {
            file.inputStream().buffered().use { input ->
                val reader = MpegFrameStreamReader(input)
                var totalUs = 0L
                while (true) {
                    val frame = reader.nextFrame() ?: break
                    totalUs += frame.durationUs
                }
                totalUs / 1000L
            }
        }.getOrDefault(0L)
    }

    fun estimateDurationMs(bytes: ByteArray): Long {
        if (bytes.isEmpty()) return 0L
        return runCatching {
            if (WavHeaderParser.isWavPrefix(bytes, bytes.size)) {
                bytes.inputStream().use { input ->
                    val info = WavHeaderParser.parseUntilData(input) ?: return@runCatching 0L
                    val bytesPerSec = info.sampleRate.toLong() * info.channelCount * (info.bitsPerSample / 8)
                    if (bytesPerSec > 0L) (info.dataSizeBytes * 1000L) / bytesPerSec else 0L
                }
            } else if (isLikelyMp3Prefix(bytes, bytes.size)) {
                bytes.inputStream().use { input ->
                    val reader = MpegFrameStreamReader(input)
                    var totalUs = 0L
                    while (true) {
                        val frame = reader.nextFrame() ?: break
                        totalUs += frame.durationUs
                    }
                    totalUs / 1000L
                }
            } else {
                0L
            }
        }.getOrDefault(0L)
    }
}

/**
 * Incrementally extracts complete MPEG audio frames from a streaming [InputStream].
 */
internal class MpegFrameStreamReader(private val input: InputStream) {
    private var buf = ByteArray(16 * 1024)
    private var readPos = 0
    private var writePos = 0
    private var eof = false
    private var expectedVersion: Int? = null
    private var expectedLayer: Int? = null
    private var expectedSampleRate: Int? = null

    private fun available(): Int = writePos - readPos

    private fun ensureBytes(needed: Int): Boolean {
        while (available() < needed && !eof) {
            if (readPos > 0) {
                val rem = available()
                if (rem > 0) System.arraycopy(buf, readPos, buf, 0, rem)
                readPos = 0
                writePos = rem
            }
            if (buf.size - writePos < maxOf(4096, needed - available())) {
                var newCap = buf.size * 2
                while (newCap < writePos + needed) newCap *= 2
                buf = buf.copyOf(newCap)
            }
            val n = input.read(buf, writePos, buf.size - writePos)
            if (n < 0) {
                eof = true
            } else if (n > 0) {
                writePos += n
            }
        }
        return available() >= needed
    }

    private fun skipBytesExact(count: Int): Boolean {
        var remaining = count
        while (remaining > 0) {
            val avail = available()
            if (avail > 0) {
                val step = minOf(avail, remaining)
                readPos += step
                remaining -= step
            } else {
                if (!ensureBytes(minOf(remaining, 4096))) return false
            }
        }
        return true
    }

    fun nextFrame(): MpegAudioFrame? {
        while (true) {
            if (!ensureBytes(4)) return null

            // Skip ID3v2 header if present at stream start or boundary
            if (buf[readPos].toInt() == 'I'.code &&
                buf[readPos + 1].toInt() == 'D'.code &&
                buf[readPos + 2].toInt() == '3'.code
            ) {
                if (!ensureBytes(10)) return null
                val totalId3 = MpegAudioFrameParser.parseId3v2TotalSize(buf, readPos)
                if (totalId3 >= 10) {
                    if (!skipBytesExact(totalId3)) return null
                    continue
                }
            }

            // Skip trailing ID3v1 tag ("TAG" = 128 bytes at EOF)
            if (buf[readPos].toInt() == 'T'.code &&
                buf[readPos + 1].toInt() == 'A'.code &&
                buf[readPos + 2].toInt() == 'G'.code &&
                available() <= 128 &&
                !ensureBytes(129)
            ) {
                readPos = writePos
                return null
            }

            val hdr = MpegAudioFrameParser.parseHeader(
                buf[readPos].toInt(),
                buf[readPos + 1].toInt(),
                buf[readPos + 2].toInt(),
                buf[readPos + 3].toInt(),
            )
            if (hdr == null) {
                readPos++
                continue
            }

            // On first frame, verify consistency with the following frame header if stream has more data
            if (expectedVersion == null) {
                if (!ensureBytes(hdr.frameSizeBytes)) return null
                if (ensureBytes(hdr.frameSizeBytes + 4)) {
                    val nextOffset = readPos + hdr.frameSizeBytes
                    val nextHdr = MpegAudioFrameParser.parseHeader(
                        buf[nextOffset].toInt(),
                        buf[nextOffset + 1].toInt(),
                        buf[nextOffset + 2].toInt(),
                        buf[nextOffset + 3].toInt(),
                    )
                    if (nextHdr == null ||
                        nextHdr.versionId != hdr.versionId ||
                        nextHdr.layer != hdr.layer ||
                        nextHdr.sampleRate != hdr.sampleRate
                    ) {
                        // False sync match inside metadata/garbage; advance 1 byte and keep searching
                        readPos++
                        continue
                    }
                }
                expectedVersion = hdr.versionId
                expectedLayer = hdr.layer
                expectedSampleRate = hdr.sampleRate
            } else {
                if (hdr.versionId != expectedVersion ||
                    hdr.layer != expectedLayer ||
                    hdr.sampleRate != expectedSampleRate
                ) {
                    readPos++
                    continue
                }
                if (!ensureBytes(hdr.frameSizeBytes)) return null
            }

            val frameBytes = ByteArray(hdr.frameSizeBytes)
            System.arraycopy(buf, readPos, frameBytes, 0, hdr.frameSizeBytes)
            readPos += hdr.frameSizeBytes
            if (MpegAudioFrameParser.isVbrMetadataFrame(frameBytes)) {
                continue
            }
            return MpegAudioFrame(
                data = frameBytes,
                sampleRate = hdr.sampleRate,
                channelCount = hdr.channelCount,
                samplesPerFrame = hdr.samplesPerFrame,
                bitrateKbps = hdr.bitrateKbps,
                durationUs = hdr.durationUs,
            )
        }
    }
}

internal data class WavStreamInfo(
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val dataSizeBytes: Long,
)

internal object WavHeaderParser {
    fun isWavPrefix(prefix: ByteArray, length: Int = prefix.size): Boolean {
        val len = minOf(length, prefix.size)
        return len >= 12 &&
            prefix[0].toInt() == 'R'.code &&
            prefix[1].toInt() == 'I'.code &&
            prefix[2].toInt() == 'F'.code &&
            prefix[3].toInt() == 'F'.code &&
            prefix[8].toInt() == 'W'.code &&
            prefix[9].toInt() == 'A'.code &&
            prefix[10].toInt() == 'V'.code &&
            prefix[11].toInt() == 'E'.code
    }

    /**
     * Reads WAV header chunks from [input] until the start of the `data` chunk.
     * Returns null if not uncompressed 16-bit PCM WAV.
     */
    fun parseUntilData(input: InputStream): WavStreamInfo? {
        val riff = readExactOrNull(input, 12) ?: return null
        if (!isWavPrefix(riff)) return null

        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0

        while (true) {
            val chunkHdr = readExactOrNull(input, 8) ?: return null
            val chunkId = String(chunkHdr, 0, 4, Charsets.US_ASCII)
            val chunkSize = leInt(chunkHdr, 4).toLong() and 0xFFFFFFFFL
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16L || chunkSize > 4096L) return null
                    val fmt = readExactOrNull(input, chunkSize.toInt()) ?: return null
                    audioFormat = leShort(fmt, 0)
                    channels = leShort(fmt, 2)
                    sampleRate = leInt(fmt, 4)
                    bitsPerSample = leShort(fmt, 14)
                    if (chunkSize % 2L == 1L) input.read()
                }
                "data" -> {
                    if (audioFormat != 1 || bitsPerSample != 16 || channels !in 1..2 || sampleRate <= 0) {
                        return null
                    }
                    return WavStreamInfo(
                        sampleRate = sampleRate,
                        channelCount = channels,
                        bitsPerSample = bitsPerSample,
                        dataSizeBytes = chunkSize,
                    )
                }
                else -> {
                    val toSkip = chunkSize + (chunkSize and 1L)
                    if (!skipFully(input, toSkip)) return null
                }
            }
        }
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
        val scratch = ByteArray(1024)
        while (remaining > 0L) {
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (n < 0) return false
            remaining -= n.toLong()
        }
        return true
    }

    private fun leShort(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}

/**
 * Pure-Kotlin 16-bit PCM helpers for seamless chunk transitions:
 * trims excessive digital silence at chunk edges, applies subtle anti-click fades,
 * and adapts sample rate / channel count to keep a single AudioTrack uninterrupted.
 */
internal object PcmBoundaryProcessor {
    fun bytesLeToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val sampleCount = length / 2
        val out = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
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
        var firstActiveFrame = -1
        for (f in 0 until totalFrames) {
            var active = false
            for (c in 0 until ch) {
                if (abs(pcm[f * ch + c].toInt()) >= threshold) {
                    active = true
                    break
                }
            }
            if (active) {
                firstActiveFrame = f
                break
            }
        }
        if (firstActiveFrame < 0) return ShortArray(0)
        val keepFrames = ((sampleRate.toLong() * maxKeepMs) / 1000L).toInt().coerceAtLeast(0)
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
        var lastActiveFrame = -1
        for (f in (totalFrames - 1) downTo 0) {
            var active = false
            for (c in 0 until ch) {
                if (abs(pcm[f * ch + c].toInt()) >= threshold) {
                    active = true
                    break
                }
            }
            if (active) {
                lastActiveFrame = f
                break
            }
        }
        if (lastActiveFrame < 0) return ShortArray(0)
        val keepFrames = ((sampleRate.toLong() * maxKeepMs) / 1000L).toInt().coerceAtLeast(0)
        val endFrame = (lastActiveFrame + 1 + keepFrames).coerceAtMost(totalFrames)
        if (endFrame == totalFrames) return pcm
        return pcm.copyOfRange(0, endFrame * ch)
    }

    fun applyFadeIn(pcm: ShortArray, channels: Int, sampleRate: Int, fadeMs: Int = 4) {
        val ch = channels.coerceAtLeast(1)
        val totalFrames = pcm.size / ch
        val fadeFrames = minOf(totalFrames, ((sampleRate.toLong() * fadeMs) / 1000L).toInt())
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
        val fadeFrames = minOf(totalFrames, ((sampleRate.toLong() * fadeMs) / 1000L).toInt())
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

        val chAdjusted = when {
            srcChannels == dstChannels -> pcm
            srcChannels == 1 && dstChannels == 2 -> {
                ShortArray(pcm.size * 2).also { out ->
                    for (i in pcm.indices) {
                        val s = pcm[i]
                        out[i * 2] = s
                        out[i * 2 + 1] = s
                    }
                }
            }
            srcChannels == 2 && dstChannels == 1 -> {
                val frames = pcm.size / 2
                ShortArray(frames).also { out ->
                    for (i in 0 until frames) {
                        out[i] = ((pcm[i * 2].toInt() + pcm[i * 2 + 1].toInt()) / 2).toShort()
                    }
                }
            }
            else -> pcm
        }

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
}
