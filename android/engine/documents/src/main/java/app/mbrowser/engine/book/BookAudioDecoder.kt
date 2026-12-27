package app.mbrowser.engine.book

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

internal interface BookAudioDecodeSink {
    fun isSessionActive(gen: Long): Boolean
    fun waitIfPaused(gen: Long): Boolean
    fun setBufferingUi(buffering: Boolean)
    fun checkUnderrunAndEnterRebufferIfNeeded(gen: Long)
    fun emitPcm(gen: Long, rawPcm: ShortArray, srcRate: Int, srcChannels: Int): Boolean
    fun finishPcm(gen: Long)
}

internal class BookAudioDecoder(
    private val cacheDir: File,
    private val sink: BookAudioDecodeSink,
) {
    companion object {
        private const val SOURCE_BUFFERED_BYTES = 16 * 1024
        private const val MICROS_PER_MILLI = 1000L
        private const val INPUT_TIMEOUT_US = 5_000L
        private const val DRAIN_TIMEOUT_US = 10_000L
        private const val WAV_READ_BUFFER_BYTES = 4096
        private const val PCM_BYTES_PER_SAMPLE = 2
        private const val BYTE_MASK = 0xFF
    }

    private data class OutputStreamFormat(
        var sampleRate: Int,
        var channelCount: Int,
        var outputDone: Boolean = false,
    )

    fun openSourceStream(source: AudioChunkSource): InputStream = when (source) {
        is AudioChunkSource.CachedFile -> FileInputStream(source.file).buffered(SOURCE_BUFFERED_BYTES)
        is AudioChunkSource.LiveStream -> source.buffer.openInputStream(0L)
    }

    fun decodeMp3Streaming(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        val liveBuffer = (source as? AudioChunkSource.LiveStream)?.buffer
        openSourceStream(source).use { input ->
            val reader = MpegFrameStreamReader(input)
            val firstFrame = seekToFirstMp3Frame(gen, reader, seekOffsetMs) ?: return
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_MPEG,
                firstFrame.sampleRate,
                firstFrame.channelCount,
            )
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
            var codecStarted = false
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                codecStarted = true
                pumpMp3FramesThroughCodec(gen, codec, reader, firstFrame, liveBuffer)
                sink.finishPcm(gen)
            } finally {
                if (codecStarted) runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        }
    }

    private fun seekToFirstMp3Frame(
        gen: Long,
        reader: MpegFrameStreamReader,
        seekOffsetMs: Long,
    ): MpegAudioFrame? {
        var frame = reader.nextFrame() ?: return null
        var skippedUs = 0L
        val targetSeekUs = seekOffsetMs * MICROS_PER_MILLI
        while (targetSeekUs > 0L && skippedUs + frame.durationUs < targetSeekUs) {
            if (!sink.isSessionActive(gen)) return null
            skippedUs += frame.durationUs
            frame = reader.nextFrame() ?: return null
        }
        return frame
    }

    private fun pumpMp3FramesThroughCodec(
        gen: Long,
        codec: MediaCodec,
        reader: MpegFrameStreamReader,
        firstFrame: MpegAudioFrame,
        liveBuffer: StreamingAudioBuffer?,
    ) {
        val outState = OutputStreamFormat(firstFrame.sampleRate, firstFrame.channelCount)
        val info = MediaCodec.BufferInfo()
        var pendingFrame: MpegAudioFrame? = firstFrame
        var inputDone = false
        var ptsUs = 0L

        while (!outState.outputDone && sink.isSessionActive(gen)) {
            if (!sink.waitIfPaused(gen)) return
            val initialWait = if (inputDone) DRAIN_TIMEOUT_US else 0L
            if (!drainCodecOutputs(gen, codec, info, initialWait, outState)) return
            if (!outState.outputDone && !inputDone) {
                val inIdx = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (inIdx >= 0) {
                    if (pendingFrame == null && liveBuffer != null && !liveBuffer.isCompleted) {
                        sink.checkUnderrunAndEnterRebufferIfNeeded(gen)
                    }
                    val frame = pendingFrame ?: reader.nextFrame()
                    pendingFrame = null
                    val fedDuration = feedMp3Frame(codec, inIdx, frame, ptsUs)
                    if (fedDuration < 0L) inputDone = true else ptsUs += fedDuration
                } else if (!drainCodecOutputs(gen, codec, info, INPUT_TIMEOUT_US, outState)) {
                    return
                }
            }
        }
    }

    private fun feedMp3Frame(codec: MediaCodec, inIdx: Int, frame: MpegAudioFrame?, ptsUs: Long): Long {
        if (frame == null) {
            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return -1L
        }
        val inBuf = codec.getInputBuffer(inIdx)
        return if (inBuf != null && inBuf.capacity() >= frame.data.size) {
            inBuf.clear()
            inBuf.put(frame.data)
            codec.queueInputBuffer(inIdx, 0, frame.data.size, ptsUs, 0)
            frame.durationUs
        } else {
            codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
            0L
        }
    }

    private fun drainCodecOutputs(
        gen: Long,
        codec: MediaCodec,
        info: MediaCodec.BufferInfo,
        initialTimeoutUs: Long,
        outState: OutputStreamFormat,
    ): Boolean {
        var waitUs = initialTimeoutUs
        var keepDraining = true
        var result = true
        while (keepDraining && sink.isSessionActive(gen)) {
            val outIdx = codec.dequeueOutputBuffer(info, waitUs)
            waitUs = 0L
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outFmt = codec.outputFormat
                    outState.sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    outState.channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                outIdx >= 0 -> {
                    val emitted = emitDecodedBuffer(gen, codec, outIdx, info, outState)
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    codec.releaseOutputBuffer(outIdx, false)
                    if (!emitted) {
                        result = false
                        keepDraining = false
                    } else if (eos) {
                        outState.outputDone = true
                        keepDraining = false
                    }
                }
                else -> keepDraining = false
            }
        }
        return result && sink.isSessionActive(gen)
    }

    private fun emitDecodedBuffer(
        gen: Long,
        codec: MediaCodec,
        outIdx: Int,
        info: MediaCodec.BufferInfo,
        outState: OutputStreamFormat,
    ): Boolean {
        if (info.size <= 0) return true
        val outBuf = codec.getOutputBuffer(outIdx) ?: return true
        outBuf.position(info.offset)
        outBuf.limit(info.offset + info.size)
        val raw = ByteArray(info.size)
        outBuf.get(raw)
        val shorts = PcmBoundaryProcessor.bytesLeToShorts(raw, raw.size)
        return sink.emitPcm(gen, shorts, outState.sampleRate, outState.channelCount)
    }

    fun decodeWavStreaming(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        val liveBuffer = (source as? AudioChunkSource.LiveStream)?.buffer
        openSourceStream(source).use { input ->
            val info = WavHeaderParser.parseUntilData(input) ?: run {
                decodeWithMediaExtractor(gen, source, seekOffsetMs)
                return
            }
            val bytesPerFrame = info.channelCount * PCM_BYTES_PER_SAMPLE
            var bytesToSkip = ((seekOffsetMs * info.sampleRate) / MICROS_PER_MILLI) * bytesPerFrame
            var remainingDataBytes = info.dataSizeBytes.takeIf { it > 0L } ?: Long.MAX_VALUE
            val buf = ByteArray(WAV_READ_BUFFER_BYTES)
            while (bytesToSkip > 0L && remainingDataBytes > 0L && sink.isSessionActive(gen)) {
                val maxRead = minOf(buf.size.toLong(), bytesToSkip, remainingDataBytes).toInt()
                val n = input.read(buf, 0, maxRead)
                if (n < 0) return
                bytesToSkip -= n.toLong()
                if (remainingDataBytes != Long.MAX_VALUE) remainingDataBytes -= n.toLong()
            }
            if (streamWavPcmLoop(gen, input, info, liveBuffer, buf, remainingDataBytes)) {
                sink.finishPcm(gen)
            }
        }
    }

    private fun streamWavPcmLoop(
        gen: Long,
        input: InputStream,
        info: WavStreamInfo,
        liveBuffer: StreamingAudioBuffer?,
        buf: ByteArray,
        initialRemainingBytes: Long,
    ): Boolean {
        var carryByte = -1
        var remaining = initialRemainingBytes
        var finished = remaining <= 0L
        while (!finished && sink.isSessionActive(gen)) {
            if (!sink.waitIfPaused(gen)) return false
            if (liveBuffer != null && !liveBuffer.isCompleted) {
                sink.checkUnderrunAndEnterRebufferIfNeeded(gen)
            }
            val toRead = if (remaining == Long.MAX_VALUE) buf.size else minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n < 0) {
                finished = true
            } else if (n > 0) {
                if (remaining != Long.MAX_VALUE) remaining -= n.toLong()
                val combined = prependCarryByte(carryByte, buf, n)
                val evenLen = combined.size and 1.inv()
                carryByte = if (evenLen < combined.size) combined[combined.size - 1].toInt() and BYTE_MASK else -1
                if (evenLen > 0) {
                    val shorts = PcmBoundaryProcessor.bytesLeToShorts(combined, evenLen)
                    if (!sink.emitPcm(gen, shorts, info.sampleRate, info.channelCount)) return false
                }
                if (remaining <= 0L) finished = true
            }
        }
        return true
    }

    private fun prependCarryByte(carryByte: Int, buf: ByteArray, length: Int): ByteArray =
        if (carryByte >= 0) {
            ByteArray(length + 1).also {
                it[0] = carryByte.toByte()
                System.arraycopy(buf, 0, it, 1, length)
            }
        } else {
            buf.copyOf(length)
        }

    fun decodeWithMediaExtractor(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        val (targetFile, tempFile) = resolveExtractorTargetFile(gen, source) ?: return
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        try {
            extractor.setDataSource(targetFile.absolutePath)
            val (trackIdx, audioFormat) = findFirstAudioTrack(extractor) ?: return
            extractor.selectTrack(trackIdx)
            if (seekOffsetMs > 0L) {
                extractor.seekTo(seekOffsetMs * MICROS_PER_MILLI, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return
            val outState = OutputStreamFormat(
                sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                channelCount = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            )
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(audioFormat, null, null, 0)
                start()
            }
            codecStarted = true
            pumpExtractorThroughCodec(gen, extractor, codec, outState)
            sink.finishPcm(gen)
        } finally {
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            tempFile?.delete()
        }
    }

    private fun resolveExtractorTargetFile(gen: Long, source: AudioChunkSource): Pair<File, File?>? = when (source) {
        is AudioChunkSource.CachedFile -> source.file to null
        is AudioChunkSource.LiveStream -> {
            sink.setBufferingUi(true)
            try {
                source.buffer.waitUntilAvailableOrComplete(Int.MAX_VALUE)
            } finally {
                sink.setBufferingUi(false)
            }
            val bytes = if (sink.isSessionActive(gen)) source.buffer.snapshotBytes() else ByteArray(0)
            if (bytes.isEmpty()) {
                null
            } else {
                val safeExt = source.fileExtension.filter { it.isLetterOrDigit() }.ifBlank { "mp3" }.take(8)
                val tmp = File.createTempFile("mb_tts_stream_", ".$safeExt", cacheDir)
                var ok = false
                try {
                    tmp.writeBytes(bytes)
                    ok = true
                    tmp to tmp
                } finally {
                    if (!ok) tmp.delete()
                }
            }
        }
    }

    private fun findFirstAudioTrack(extractor: MediaExtractor): Pair<Int, MediaFormat>? {
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) return i to fmt
        }
        return null
    }

    private fun pumpExtractorThroughCodec(
        gen: Long,
        extractor: MediaExtractor,
        codec: MediaCodec,
        outState: OutputStreamFormat,
    ) {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        while (!outState.outputDone && sink.isSessionActive(gen)) {
            if (!sink.waitIfPaused(gen)) return
            if (!inputDone) inputDone = feedExtractorSample(extractor, codec)
            val waitUs = if (inputDone) DRAIN_TIMEOUT_US else 0L
            if (!drainCodecOutputs(gen, codec, info, waitUs, outState)) return
        }
    }

    private fun feedExtractorSample(extractor: MediaExtractor, codec: MediaCodec): Boolean {
        val inIdx = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIdx < 0) return false
        val inBuf = codec.getInputBuffer(inIdx)
        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
        return if (sampleSize < 0) {
            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            true
        } else {
            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
            extractor.advance()
            false
        }
    }
}
