package app.mbrowser.engine.book

import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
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
private const val DEFAULT_INITIAL_AUDIO_BYTES = 32 * 1024
private const val MIN_AUDIO_CAPACITY_BYTES = 4096
private const val BYTE_MASK = 0xFF
private const val MICROS_PER_SECOND = 1_000_000L
private const val MICROS_PER_MILLI = 1000L
private const val BITS_PER_BYTE = 8
private const val SHORT_MASK = 0xFF
private const val BITRATE_MAX_INDEX = 15
private const val SAMPLE_RATE_RESERVED_INDEX = 3
private const val MPEG_VERSION_RESERVED = 1
private const val MPEG_VERSION_1 = 3
private const val MPEG_VERSION_2 = 2
private const val MPEG_VERSION_25 = 0
private const val MPEG_LAYER_III = 1
private const val MPEG_LAYER_II = 2
private const val MPEG_LAYER_I = 3
private const val SAMPLES_PER_FRAME_L1 = 384
private const val SAMPLES_PER_FRAME_L2_OR_V1 = 1152
private const val SAMPLES_PER_FRAME_V2_L3 = 576
private const val FRAME_COEFF_L1 = 12_000
private const val FRAME_COEFF_L23_V1 = 144_000
private const val FRAME_COEFF_L23_V2 = 72_000
private const val L1_SLOT_BYTES = 4
private const val MIN_MPEG_FRAME_BYTES = 24
private const val MAX_MPEG_FRAME_BYTES = 16_384
private const val MONO_CHANNEL_MODE = 3
private const val HEADER_SYNC_BYTE_MASK = 0xE0
private const val VERSION_SHIFT = 3
private const val LAYER_SHIFT = 1
private const val BITRATE_SHIFT = 4
private const val SAMPLE_RATE_SHIFT = 2
private const val TWO_BIT_MASK = 0x03
private const val FOUR_BIT_MASK = 0x0F
private const val CHANNEL_MODE_SHIFT = 6
private const val ID3V2_HEADER_BYTES = 10
private const val ID3V2_FOOTER_FLAG = 0x10
private const val ID3V2_SYNCSAFE_MASK = 0x7F
private const val ID3_OFFSET_FLAGS = 5
private const val ID3_OFFSET_SIZE_0 = 6
private const val ID3_OFFSET_SIZE_1 = 7
private const val ID3_OFFSET_SIZE_2 = 8
private const val ID3_OFFSET_SIZE_3 = 9
private const val SYNCSAFE_SHIFT_0 = 21
private const val SYNCSAFE_SHIFT_1 = 14
private const val SYNCSAFE_SHIFT_2 = 7
private const val MP3_PREFIX_SCAN_LIMIT = 2048
private const val MIN_VBR_FRAME_BYTES = 40
private const val VBR_HEADER_SCAN_LIMIT = 48
private const val HEADER_FOUR_BYTES = 4
private const val VBR_HEADER_START_OFFSET = 4
private const val ID3V1_TAG_BYTES = 128
private const val ID3V1_PROBE_BYTES = 129
private const val STREAM_ENSURE_MIN_BYTES = 4096
private const val MPEG_STREAM_INIT_BUF = 16 * 1024
private const val RIFF_HEADER_BYTES = 12
private const val WAVE_TAG_OFFSET = 8
private const val WAV_CHUNK_HEADER_BYTES = 8
private const val WAV_CHUNK_ID_LEN = 4
private const val WAV_CHUNK_SIZE_OFFSET = 4
private const val WAV_MIN_FMT_BYTES = 16L
private const val WAV_MAX_FMT_BYTES = 4096L
private const val WAV_FMT_RATE_OFFSET = 4
private const val WAV_FMT_BITS_OFFSET = 14
private const val WAV_PCM_BITS = 16
private const val UINT32_MASK = 0xFFFFFFFFL
private const val SHIFT_16 = 16
private const val SHIFT_24 = 24
private const val SKIP_BUFFER_BYTES = 1024

class StreamingAudioBuffer(initialCapacity: Int = DEFAULT_INITIAL_AUDIO_BYTES) {
    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()

    private var buf = ByteArray(initialCapacity.coerceAtLeast(MIN_AUDIO_CAPACITY_BYTES))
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
        while (size < minBytes && !hasStreamEnded()) {
            try {
                dataAvailable.await()
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException(docStr(R.string.doc_stream_interrupted, "Audio stream wait interrupted"), ie)
            }
        }
        error?.let { throw IOException(it.message ?: docStr(R.string.doc_stream_error, "Audio stream error"), it) }
        size
    }

    /**
     * Reads at least 1 byte starting at [position], blocking until data arrives or EOF (-1).
     */
    fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (length <= 0 || position < 0L) return if (length <= 0) 0 else -1
        return lock.withLock {
            var interrupted = false
            while (position >= size.toLong() && !hasStreamEnded() && !interrupted) {
                try {
                    dataAvailable.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted = true
                }
            }
            when {
                interrupted || cancelled -> -1
                position >= size.toLong() -> {
                    error?.let { throw IOException(it.message ?: docStr(R.string.doc_stream_error, "Audio stream error"), it) }
                    -1
                }
                else -> {
                    val posInt = position.toInt()
                    val toCopy = minOf(length, size - posInt)
                    System.arraycopy(buf, posInt, dest, destOffset, toCopy)
                    toCopy
                }
            }
        }
    }

    private fun hasStreamEnded(): Boolean = completed || cancelled || error != null

    fun snapshotBytes(): ByteArray = lock.withLock { buf.copyOf(size) }

    fun availableFrom(position: Long): Int = lock.withLock {
        if (position < 0L || position >= size.toLong()) 0 else (size - position.toInt())
    }

    fun openInputStream(startOffset: Long = 0L): InputStream = object : InputStream() {
        private var pos = startOffset.coerceAtLeast(0L)

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and BYTE_MASK
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = readAt(pos, b, off, len)
            if (n > 0) pos += n.toLong()
            return n
        }
    }
}

data class MpegAudioFrame(
    val data: ByteArray,
    val sampleRate: Int,
    val channelCount: Int,
    val samplesPerFrame: Int,
    val bitrateKbps: Int,
    val durationUs: Long,
)

data class MpegFrameHeaderInfo(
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
object MpegAudioFrameParser {
    private val BITRATE_V1_L1 = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448, 0)
    private val BITRATE_V1_L2 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0)
    private val BITRATE_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATE_V2_L1 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256, 0)
    private val BITRATE_V2_L23 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

    private val SAMPLE_RATES_V1 = intArrayOf(44100, 48000, 32000)
    private val SAMPLE_RATES_V2 = intArrayOf(22050, 24000, 16000)
    private val SAMPLE_RATES_V25 = intArrayOf(11025, 12000, 8000)

    fun parseHeader(b0: Int, b1: Int, b2: Int, b3: Int): MpegFrameHeaderInfo? {
        val u0 = b0 and BYTE_MASK
        val u1 = b1 and BYTE_MASK
        val u2 = b2 and BYTE_MASK
        val u3 = b3 and BYTE_MASK
        if (u0 != BYTE_MASK || (u1 and HEADER_SYNC_BYTE_MASK) != HEADER_SYNC_BYTE_MASK) return null

        val versionId = (u1 shr VERSION_SHIFT) and TWO_BIT_MASK
        val layer = (u1 shr LAYER_SHIFT) and TWO_BIT_MASK
        val bitrateIdx = (u2 shr BITRATE_SHIFT) and FOUR_BIT_MASK
        val sampleRateIdx = (u2 shr SAMPLE_RATE_SHIFT) and TWO_BIT_MASK
        val invalidIndices = versionId == MPEG_VERSION_RESERVED ||
            layer == 0 ||
            bitrateIdx == 0 ||
            bitrateIdx == BITRATE_MAX_INDEX ||
            sampleRateIdx == SAMPLE_RATE_RESERVED_INDEX
        if (invalidIndices) return null

        val isMpeg1 = versionId == MPEG_VERSION_1
        val bitrateKbps = lookupBitrate(isMpeg1, layer, bitrateIdx)
        val sampleRate = lookupSampleRate(versionId, sampleRateIdx)
        if (bitrateKbps <= 0 || sampleRate <= 0) return null

        val padding = (u2 shr 1) and 0x01
        val samplesPerFrame = computeSamplesPerFrame(isMpeg1, layer)
        val frameSizeBytes = computeFrameSizeBytes(isMpeg1, layer, bitrateKbps, sampleRate, padding)
        if (frameSizeBytes !in MIN_MPEG_FRAME_BYTES..MAX_MPEG_FRAME_BYTES) return null

        val channelMode = (u3 shr CHANNEL_MODE_SHIFT) and TWO_BIT_MASK
        return MpegFrameHeaderInfo(
            versionId = versionId,
            layer = layer,
            bitrateKbps = bitrateKbps,
            sampleRate = sampleRate,
            channelCount = if (channelMode == MONO_CHANNEL_MODE) 1 else 2,
            padding = padding,
            frameSizeBytes = frameSizeBytes,
            samplesPerFrame = samplesPerFrame,
        )
    }

    private fun lookupBitrate(isMpeg1: Boolean, layer: Int, bitrateIdx: Int): Int = when {
        isMpeg1 && layer == MPEG_LAYER_I -> BITRATE_V1_L1[bitrateIdx]
        isMpeg1 && layer == MPEG_LAYER_II -> BITRATE_V1_L2[bitrateIdx]
        isMpeg1 && layer == MPEG_LAYER_III -> BITRATE_V1_L3[bitrateIdx]
        !isMpeg1 && layer == MPEG_LAYER_I -> BITRATE_V2_L1[bitrateIdx]
        else -> BITRATE_V2_L23[bitrateIdx]
    }

    private fun lookupSampleRate(versionId: Int, sampleRateIdx: Int): Int = when (versionId) {
        MPEG_VERSION_1 -> SAMPLE_RATES_V1[sampleRateIdx]
        MPEG_VERSION_2 -> SAMPLE_RATES_V2[sampleRateIdx]
        MPEG_VERSION_25 -> SAMPLE_RATES_V25[sampleRateIdx]
        else -> 0
    }

    private fun computeSamplesPerFrame(isMpeg1: Boolean, layer: Int): Int = when {
        layer == MPEG_LAYER_I -> SAMPLES_PER_FRAME_L1
        layer == MPEG_LAYER_II || isMpeg1 -> SAMPLES_PER_FRAME_L2_OR_V1
        else -> SAMPLES_PER_FRAME_V2_L3
    }

    private fun computeFrameSizeBytes(
        isMpeg1: Boolean,
        layer: Int,
        bitrateKbps: Int,
        sampleRate: Int,
        padding: Int,
    ): Int = when {
        layer == MPEG_LAYER_I -> ((FRAME_COEFF_L1 * bitrateKbps) / sampleRate + padding) * L1_SLOT_BYTES
        isMpeg1 || layer == MPEG_LAYER_II -> (FRAME_COEFF_L23_V1 * bitrateKbps) / sampleRate + padding
        else -> (FRAME_COEFF_L23_V2 * bitrateKbps) / sampleRate + padding
    }

    /**
     * Parses ID3v2 header size (including the 10-byte header and optional 10-byte footer),
     * or returns -1 if [header10] does not start with an ID3v2 tag.
     */
    fun parseId3v2TotalSize(header10: ByteArray, offset: Int = 0): Int {
        if (offset + ID3V2_HEADER_BYTES > header10.size || !matchesAscii3(header10, offset, 'I', 'D', '3')) return -1
        val b6 = header10[offset + ID3_OFFSET_SIZE_0].toInt() and ID3V2_SYNCSAFE_MASK
        val b7 = header10[offset + ID3_OFFSET_SIZE_1].toInt() and ID3V2_SYNCSAFE_MASK
        val b8 = header10[offset + ID3_OFFSET_SIZE_2].toInt() and ID3V2_SYNCSAFE_MASK
        val b9 = header10[offset + ID3_OFFSET_SIZE_3].toInt() and ID3V2_SYNCSAFE_MASK
        val tagSize = (b6 shl SYNCSAFE_SHIFT_0) or (b7 shl SYNCSAFE_SHIFT_1) or (b8 shl SYNCSAFE_SHIFT_2) or b9
        val hasFooter = (header10[offset + ID3_OFFSET_FLAGS].toInt() and ID3V2_FOOTER_FLAG) != 0
        return ID3V2_HEADER_BYTES + tagSize + if (hasFooter) ID3V2_HEADER_BYTES else 0
    }

    private const val EBML_MAGIC_0 = 0x1A
    private const val EBML_MAGIC_1 = 0x45
    private const val EBML_MAGIC_2 = 0xDF
    private const val EBML_MAGIC_3 = 0xA3

    private fun isKnownNonMp3Container(prefix: ByteArray, len: Int): Boolean {
        if (len < HEADER_FOUR_BYTES) return false
        val isOgg = matchesAscii4(prefix, 0, 'O', 'g', 'g', 'S')
        val isRiff = matchesAscii4(prefix, 0, 'R', 'I', 'F', 'F')
        val isFlac = matchesAscii4(prefix, 0, 'f', 'L', 'a', 'C')
        val isEbml = (prefix[0].toInt() and BYTE_MASK) == EBML_MAGIC_0 &&
            (prefix[1].toInt() and BYTE_MASK) == EBML_MAGIC_1 &&
            (prefix[2].toInt() and BYTE_MASK) == EBML_MAGIC_2 &&
            (prefix[HEADER_FOUR_BYTES - 1].toInt() and BYTE_MASK) == EBML_MAGIC_3
        return isOgg || isRiff || isFlac || isEbml
    }

    fun isLikelyMp3Prefix(prefix: ByteArray, length: Int = prefix.size): Boolean {
        val len = minOf(length, prefix.size)
        if (isKnownNonMp3Container(prefix, len)) return false
        if (len >= HEADER_FOUR_BYTES - 1 && matchesAscii3(prefix, 0, 'I', 'D', '3')) return true
        val scanLimit = minOf(len - HEADER_FOUR_BYTES, MP3_PREFIX_SCAN_LIMIT)
        return (0..scanLimit).any { i -> hasConsecutiveMpegFrames(prefix, len, i) }
    }

    private fun hasConsecutiveMpegFrames(prefix: ByteArray, len: Int, offset: Int): Boolean {
        val first = parseHeader(
            prefix[offset].toInt(),
            prefix[offset + 1].toInt(),
            prefix[offset + 2].toInt(),
            prefix[offset + HEADER_FOUR_BYTES - 1].toInt(),
        ) ?: return false
        val nextOffset = offset + first.frameSizeBytes
        if (nextOffset + HEADER_FOUR_BYTES > len) return false
        val second = parseHeader(
            prefix[nextOffset].toInt(),
            prefix[nextOffset + 1].toInt(),
            prefix[nextOffset + 2].toInt(),
            prefix[nextOffset + HEADER_FOUR_BYTES - 1].toInt(),
        ) ?: return false
        return second.versionId == first.versionId &&
            second.layer == first.layer &&
            second.sampleRate == first.sampleRate
    }

    fun isVbrMetadataFrame(frameBytes: ByteArray): Boolean {
        if (frameBytes.size < MIN_VBR_FRAME_BYTES) return false
        val limit = minOf(frameBytes.size - HEADER_FOUR_BYTES, VBR_HEADER_SCAN_LIMIT)
        return (VBR_HEADER_START_OFFSET..limit).any { i ->
            matchesAscii4(frameBytes, i, 'X', 'i', 'n', 'g') ||
                matchesAscii4(frameBytes, i, 'I', 'n', 'f', 'o') ||
                matchesAscii4(frameBytes, i, 'V', 'B', 'R', 'I')
        }
    }

    private fun matchesAscii3(b: ByteArray, offset: Int, c0: Char, c1: Char, c2: Char): Boolean =
        b[offset].toInt() == c0.code && b[offset + 1].toInt() == c1.code && b[offset + 2].toInt() == c2.code

    private fun matchesAscii4(b: ByteArray, offset: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean =
        matchesAscii3(b, offset, c0, c1, c2) && b[offset + HEADER_FOUR_BYTES - 1].toInt() == c3.code

    fun estimateDurationMs(file: File): Long {
        if (!file.isFile || file.length() <= 0L) return 0L
        return runCatching {
            file.inputStream().buffered().use { input ->
                input.mark(RIFF_HEADER_BYTES + HEADER_FOUR_BYTES)
                val prefix = ByteArray(RIFF_HEADER_BYTES)
                val read = input.read(prefix)
                input.reset()
                if (read >= RIFF_HEADER_BYTES && WavHeaderParser.isWavPrefix(prefix, read)) {
                    val info = WavHeaderParser.parseUntilData(input) ?: return@runCatching 0L
                    val bytesPerSec = info.sampleRate.toLong() * info.channelCount * (info.bitsPerSample / BITS_PER_BYTE)
                    if (bytesPerSec > 0L) (info.dataSizeBytes * MICROS_PER_MILLI) / bytesPerSec else 0L
                } else {
                    val reader = MpegFrameStreamReader(input)
                    var totalUs = 0L
                    while (true) {
                        val frame = reader.nextFrame() ?: break
                        totalUs += frame.durationUs
                    }
                    totalUs / MICROS_PER_MILLI
                }
            }
        }.getOrDefault(0L)
    }

    fun estimateDurationMs(bytes: ByteArray): Long {
        if (bytes.isEmpty()) return 0L
        return runCatching {
            if (WavHeaderParser.isWavPrefix(bytes, bytes.size)) {
                bytes.inputStream().use { input ->
                    val info = WavHeaderParser.parseUntilData(input) ?: return@runCatching 0L
                    val bytesPerSec = info.sampleRate.toLong() * info.channelCount * (info.bitsPerSample / BITS_PER_BYTE)
                    if (bytesPerSec > 0L) (info.dataSizeBytes * MICROS_PER_MILLI) / bytesPerSec else 0L
                }
            } else if (isLikelyMp3Prefix(bytes, bytes.size)) {
                bytes.inputStream().use { input ->
                    val reader = MpegFrameStreamReader(input)
                    var totalUs = 0L
                    while (true) {
                        val frame = reader.nextFrame() ?: break
                        totalUs += frame.durationUs
                    }
                    totalUs / MICROS_PER_MILLI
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
class MpegFrameStreamReader(private val input: InputStream) {
    private var buf = ByteArray(MPEG_STREAM_INIT_BUF)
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
            if (buf.size - writePos < maxOf(STREAM_ENSURE_MIN_BYTES, needed - available())) {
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
            } else if (!ensureBytes(minOf(remaining, STREAM_ENSURE_MIN_BYTES))) {
                return false
            }
        }
        return true
    }

    fun nextFrame(): MpegAudioFrame? {
        while (ensureBytes(HEADER_FOUR_BYTES)) {
            when (val status = tryConsumeFrameOrAdvance()) {
                is FrameStep.Found -> return status.frame
                FrameStep.Eof -> return null
                FrameStep.Advance -> Unit
            }
        }
        return null
    }

    private sealed interface FrameStep {
        data class Found(val frame: MpegAudioFrame) : FrameStep
        data object Advance : FrameStep
        data object Eof : FrameStep
    }

    private fun tryConsumeFrameOrAdvance(): FrameStep {
        val id3Handled = handleLeadingMetadataTag()
        if (id3Handled != null) return id3Handled

        val hdr = parseHeaderAt(readPos)
        if (hdr == null || !matchesExpectedHeader(hdr)) {
            readPos++
            return FrameStep.Advance
        }
        if (expectedVersion == null && !confirmInitialFrameSync(hdr)) {
            return if (!ensureBytes(hdr.frameSizeBytes)) {
                FrameStep.Eof
            } else {
                // False sync inside metadata/garbage; advance 1 byte and keep searching
                readPos++
                FrameStep.Advance
            }
        }
        if (!ensureBytes(hdr.frameSizeBytes)) return FrameStep.Eof

        val frameBytes = ByteArray(hdr.frameSizeBytes)
        System.arraycopy(buf, readPos, frameBytes, 0, hdr.frameSizeBytes)
        readPos += hdr.frameSizeBytes
        return if (MpegAudioFrameParser.isVbrMetadataFrame(frameBytes)) {
            FrameStep.Advance
        } else {
            FrameStep.Found(
                MpegAudioFrame(
                    data = frameBytes,
                    sampleRate = hdr.sampleRate,
                    channelCount = hdr.channelCount,
                    samplesPerFrame = hdr.samplesPerFrame,
                    bitrateKbps = hdr.bitrateKbps,
                    durationUs = hdr.durationUs,
                ),
            )
        }
    }

    private fun handleLeadingMetadataTag(): FrameStep? {
        val step: FrameStep?
        if (matchesMagic("ID3")) {
            step = if (!ensureBytes(ID3V2_HEADER_BYTES)) {
                FrameStep.Eof
            } else {
                val totalId3 = MpegAudioFrameParser.parseId3v2TotalSize(buf, readPos)
                if (totalId3 >= ID3V2_HEADER_BYTES) {
                    if (skipBytesExact(totalId3)) FrameStep.Advance else FrameStep.Eof
                } else {
                    null
                }
            }
        } else if (matchesMagic("TAG") && available() <= ID3V1_TAG_BYTES && !ensureBytes(ID3V1_PROBE_BYTES)) {
            readPos = writePos
            step = FrameStep.Eof
        } else {
            step = null
        }
        return step
    }

    private fun matchesMagic(tag: String): Boolean =
        buf[readPos].toInt() == tag[0].code &&
            buf[readPos + 1].toInt() == tag[1].code &&
            buf[readPos + 2].toInt() == tag[2].code

    private fun parseHeaderAt(offset: Int): MpegFrameHeaderInfo? =
        MpegAudioFrameParser.parseHeader(
            buf[offset].toInt(),
            buf[offset + 1].toInt(),
            buf[offset + 2].toInt(),
            buf[offset + HEADER_FOUR_BYTES - 1].toInt(),
        )

    private fun matchesExpectedHeader(hdr: MpegFrameHeaderInfo): Boolean =
        expectedVersion == null || (
            hdr.versionId == expectedVersion &&
                hdr.layer == expectedLayer &&
                hdr.sampleRate == expectedSampleRate
            )

    private fun confirmInitialFrameSync(hdr: MpegFrameHeaderInfo): Boolean {
        if (!ensureBytes(hdr.frameSizeBytes)) return false
        if (ensureBytes(hdr.frameSizeBytes + HEADER_FOUR_BYTES)) {
            val nextHdr = parseHeaderAt(readPos + hdr.frameSizeBytes)
            val syncValid = nextHdr != null &&
                nextHdr.versionId == hdr.versionId &&
                nextHdr.layer == hdr.layer &&
                nextHdr.sampleRate == hdr.sampleRate
            if (!syncValid) return false
        }
        expectedVersion = hdr.versionId
        expectedLayer = hdr.layer
        expectedSampleRate = hdr.sampleRate
        return true
    }
}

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
