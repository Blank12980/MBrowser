package app.mbrowser.engine.book

import java.io.File
import java.io.InputStream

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
        if (needed < 0 || needed > MAX_MPEG_READER_BUF_BYTES) return false
        while (available() < needed && !eof) {
            if (readPos > 0) {
                val rem = available()
                if (rem > 0) System.arraycopy(buf, readPos, buf, 0, rem)
                readPos = 0
                writePos = rem
            }
            val requiredTotal = writePos.toLong() + maxOf(STREAM_ENSURE_MIN_BYTES, needed - available()).toLong()
            if (requiredTotal > MAX_MPEG_READER_BUF_BYTES.toLong()) return false
            if (buf.size < requiredTotal) {
                var newCap = buf.size.toLong()
                while (newCap < requiredTotal) newCap = minOf(MAX_MPEG_READER_BUF_BYTES.toLong(), newCap * 2L)
                buf = buf.copyOf(newCap.toInt())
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

