package app.mbrowser.engine.book

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

sealed class AudioChunkSource(
    val chunkKey: String,
    val estimatedDurationMs: Long = 0L,
) {
    class CachedFile(
        chunkKey: String,
        val file: File,
        estimatedDurationMs: Long = 0L,
    ) : AudioChunkSource(chunkKey, estimatedDurationMs)

    class LiveStream(
        chunkKey: String,
        val buffer: StreamingAudioBuffer,
        val fileExtension: String = "mp3",
        estimatedDurationMs: Long = 0L,
    ) : AudioChunkSource(chunkKey, estimatedDurationMs)
}

/**
 * Single-AudioTrack gapless streaming audio player for book narration.
 *
 * Key stability guarantees:
 * - Pre-fills a real jitter buffer (>= 12 KB compressed / >= 350 ms decoded PCM) before starting
 *   [AudioTrack.play] to eliminate startup stutter and underruns over mobile networks/proxies.
 * - Drains all ready [MediaCodec] PCM output buffers BEFORE blocking on network frame reads.
 * - Smoothly re-buffers (pause + 400 ms cushion + resume) on mid-stream network stalls instead
 *   of producing choppy audio dropouts.
 * - Keeps ONE continuous [AudioTrack] across chunk boundaries with gentle digital-silence trimming
 *   (preserving whispers and natural sentence pauses) and 6 ms anti-click fades.
 * - Fires [onChunkCompleted] at the exact audible playback-head boundary without handoff races.
 */
class BookAudioPlayer(
    private val context: Context,
    private val onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    private val onChunkCompleted: (handedOffGaplessly: Boolean) -> Unit,
    private val onPausedExternally: () -> Unit,
    private val onPlaybackError: (String) -> Unit,
    private val onBufferingChanged: (Boolean) -> Unit = {},
) {
    companion object {
        private const val LIVE_STREAM_PREBUFFER_BYTES = 12 * 1024
        private const val TRACK_RING_BUFFER_MS = 900L
        private const val INITIAL_START_PCM_MS = 350L
        private const val REBUFFER_RESUME_PCM_MS = 450L
        private const val UNDERRUN_GUARD_PCM_MS = 55L
        private const val SILENCE_THRESHOLD = 48
        private const val KEEP_LEADING_SILENCE_MS = 25
        private const val KEEP_TRAILING_SILENCE_MS = 85
        private const val EDGE_FADE_MS = 6
    }

    private data class ChunkFrameSpan(
        val chunkKey: String,
        val source: AudioChunkSource,
        val startFrame: Long,
        @Volatile var endFrame: Long = Long.MAX_VALUE,
        @Volatile var estimatedDurationMs: Long = 0L,
        @Volatile var seekBaseMs: Long = 0L,
    )

    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val sessionGen = AtomicLong(0L)
    private val totalWrittenFrames = AtomicLong(0L)

    private val pauseLock = ReentrantLock()
    private val pauseCond = pauseLock.newCondition()
    @Volatile private var isPaused = false
    @Volatile private var isPlayingState = false
    @Volatile private var currentSpeed = 1.0f

    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var trackStarted = false
    @Volatile private var isRebuffering = false
    @Volatile private var rebufferTargetFrames = 0L
    @Volatile private var trackSampleRate = 24_000
    @Volatile private var trackChannels = 1
    @Volatile private var workerThread: Thread? = null

    private var activeQueue = LinkedBlockingQueue<AudioChunkSource>()
    private val queuedKeys = mutableSetOf<String>()
    private val queueLock = Any()
    @Volatile private var decodingInProgress = false
    private val activeSpans = CopyOnWriteArrayList<ChunkFrameSpan>()

    private var noisyReceiverRegistered = false
    private var focusRequest: AudioFocusRequest? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlayingState) {
                pause()
                onPausedExternally()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (isPlayingState) {
                    pause()
                    onPausedExternally()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                runCatching { activeTrack?.setVolume(0.35f) }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                runCatching { activeTrack?.setVolume(1.0f) }
            }
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isPlayingState) return
            val track = activeTrack
            val sampleRate = trackSampleRate.coerceAtLeast(1)
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED && trackStarted) {
                val headFrames = runCatching {
                    track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                }.getOrDefault(0L)

                while (activeSpans.isNotEmpty()) {
                    val front = activeSpans.firstOrNull() ?: break
                    if (front.endFrame != Long.MAX_VALUE && headFrames >= front.endFrame) {
                        activeSpans.remove(front)
                        synchronized(queueLock) { queuedKeys.remove(front.chunkKey) }
                        val hasNext = activeSpans.isNotEmpty() || synchronized(queueLock) {
                            activeQueue.isNotEmpty() || decodingInProgress
                        }
                        onChunkCompleted(hasNext)
                        if (!hasNext) {
                            isPlayingState = false
                            stopTicker()
                            return
                        }
                    } else {
                        break
                    }
                }

                val current = activeSpans.firstOrNull()
                if (current != null) {
                    val playedInSpan = (headFrames - current.startFrame).coerceAtLeast(0L)
                    val posMs = current.seekBaseMs + (playedInSpan * 1000L) / sampleRate
                    val durMs = if (current.endFrame != Long.MAX_VALUE) {
                        current.seekBaseMs + ((current.endFrame - current.startFrame).coerceAtLeast(0L) * 1000L) / sampleRate
                    } else {
                        val writtenInSpanMs = current.seekBaseMs +
                            ((totalWrittenFrames.get() - current.startFrame).coerceAtLeast(0L) * 1000L) / sampleRate
                        maxOf(posMs, writtenInSpanMs, current.estimatedDurationMs)
                    }
                    onProgress(posMs.coerceAtMost(durMs.coerceAtLeast(posMs)), durMs)
                }
            }
            if (isPlayingState) {
                handler.postDelayed(this, 120L)
            }
        }
    }

    fun playFile(file: File, speed: Float, chunkKey: String = file.absolutePath, startOffsetMs: Long = 0L) {
        playSource(AudioChunkSource.CachedFile(chunkKey, file), speed, startOffsetMs)
    }

    fun queueNextFile(file: File?, chunkKey: String = file?.absolutePath.orEmpty(), estimatedDurationMs: Long = 0L) {
        if (file == null || !file.isFile || file.length() <= 0L) return
        enqueueNextSource(
            AudioChunkSource.CachedFile(
                chunkKey = chunkKey.ifBlank { file.absolutePath },
                file = file,
                estimatedDurationMs = estimatedDurationMs,
            )
        )
    }

    fun playSource(source: AudioChunkSource, speed: Float, startOffsetMs: Long = 0L) {
        currentSpeed = speed.coerceIn(0.5f, 2.5f)
        val gen = sessionGen.incrementAndGet()
        stopWorkerAndReleaseTrack()

        if (!requestFocus()) {
            onPlaybackError("Не удалось получить аудиофокус")
            return
        }
        registerNoisyReceiverIfNeeded()

        val newQueue = LinkedBlockingQueue<AudioChunkSource>()
        synchronized(queueLock) {
            activeQueue = newQueue
            queuedKeys.clear()
            queuedKeys.add(source.chunkKey)
            decodingInProgress = false
            newQueue.offer(source)
        }
        activeSpans.clear()
        totalWrittenFrames.set(0L)
        trackStarted = false
        isRebuffering = false
        rebufferTargetFrames = 0L
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        isPlayingState = true
        onProgress(startOffsetMs, source.estimatedDurationMs)
        startTicker()

        val thread = Thread({ runPlaybackLoop(gen, newQueue, startOffsetMs) }, "BookAudioStreamer-$gen").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
        workerThread = thread
        thread.start()
    }

    fun enqueueNextSource(source: AudioChunkSource) {
        if (!isPlayingState && !isPaused) return
        synchronized(queueLock) {
            if (source.chunkKey in queuedKeys) return
            queuedKeys.add(source.chunkKey)
            activeQueue.offer(source)
        }
    }

    fun isChunkQueuedOrPlaying(chunkKey: String): Boolean = synchronized(queueLock) {
        chunkKey in queuedKeys
    }

    fun pause() {
        isPlayingState = false
        stopTicker()
        pauseLock.withLock {
            isPaused = true
        }
        runCatching {
            activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.pause()
        }
        setBufferingUi(false)
    }

    fun resume() {
        if (workerThread?.isAlive != true) return
        if (!requestFocus()) return
        registerNoisyReceiverIfNeeded()
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        runCatching {
            activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED && trackStarted && !isRebuffering }?.let { track ->
                track.play()
                applySpeedIfNeeded(track, currentSpeed)
            }
        }.onFailure {
            onPlaybackError("Не удалось возобновить воспроизведение")
            return
        }
        isPlayingState = true
        startTicker()
    }

    fun seekTo(ms: Long) {
        val current = activeSpans.firstOrNull() ?: return
        val remainingQueued = synchronized(queueLock) {
            val fromSpans = activeSpans.drop(1).map { it.source }
            val fromQueue = activeQueue.toList()
            (fromSpans + fromQueue).distinctBy { it.chunkKey }
        }
        val wasPaused = isPaused
        playSource(current.source, currentSpeed, startOffsetMs = ms.coerceAtLeast(0L))
        remainingQueued.forEach { enqueueNextSource(it) }
        if (wasPaused) {
            pause()
        }
    }

    fun setSpeed(speed: Float) {
        currentSpeed = speed.coerceIn(0.5f, 2.5f)
        val track = activeTrack ?: return
        if (isPlayingState && trackStarted && !isRebuffering && track.state == AudioTrack.STATE_INITIALIZED) {
            applySpeedIfNeeded(track, currentSpeed)
        }
    }

    fun stopAndRelease() {
        sessionGen.incrementAndGet()
        isPlayingState = false
        stopTicker()
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        stopWorkerAndReleaseTrack()
        synchronized(queueLock) {
            activeQueue.clear()
            queuedKeys.clear()
            decodingInProgress = false
        }
        activeSpans.clear()
        setBufferingUi(false)
        unregisterNoisyReceiver()
        abandonFocus()
    }

    private fun setBufferingUi(buffering: Boolean) {
        handler.post { onBufferingChanged(buffering) }
    }

    private fun isSessionActive(gen: Long): Boolean = sessionGen.get() == gen && !Thread.currentThread().isInterrupted

    private fun waitIfPaused(gen: Long): Boolean {
        pauseLock.withLock {
            while (isPaused && isSessionActive(gen)) {
                try {
                    pauseCond.await(50L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        return isSessionActive(gen)
    }

    private fun runPlaybackLoop(
        gen: Long,
        queue: LinkedBlockingQueue<AudioChunkSource>,
        initialSeekMs: Long,
    ) {
        var seekMs = initialSeekMs
        try {
            while (isSessionActive(gen)) {
                val nextSource = synchronized(queueLock) {
                    val item = queue.poll()
                    decodingInProgress = item != null
                    item
                }
                if (nextSource == null) {
                    // Ensure short single chunks start playing even if below initial prebuffer threshold
                    ensureTrackStartedIfBuffered(forceStart = true, gen = gen)

                    // Wait while the AudioTrack drains so newly prefetched chunks can still attach gaplessly
                    val track = activeTrack
                    val written = totalWrittenFrames.get()
                    if (track != null && track.state == AudioTrack.STATE_INITIALIZED && written > 0L) {
                        var lastHead = -1L
                        var lastAdvanceAt = System.currentTimeMillis()
                        var attachedNext: AudioChunkSource? = null
                        while (isSessionActive(gen)) {
                            if (!waitIfPaused(gen)) return
                            val arrived = try {
                                queue.poll(35L, TimeUnit.MILLISECONDS)
                            } catch (_: InterruptedException) {
                                return
                            }
                            if (arrived != null) {
                                synchronized(queueLock) { decodingInProgress = true }
                                attachedNext = arrived
                                break
                            }
                            val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(written)
                            if (head >= written) break
                            if (head != lastHead) {
                                lastHead = head
                                lastAdvanceAt = System.currentTimeMillis()
                            } else if (System.currentTimeMillis() - lastAdvanceAt >= 300L) {
                                break
                            }
                        }
                        if (attachedNext != null) {
                            decodeSourceIntoTrack(gen, attachedNext, 0L)
                            continue
                        }
                    }
                    // Audible playback completely finished with no next source queued
                    if (isSessionActive(gen)) {
                        handler.post {
                            if (sessionGen.get() == gen && activeSpans.isNotEmpty()) {
                                val finished = activeSpans.firstOrNull()
                                if (finished != null) {
                                    activeSpans.remove(finished)
                                    synchronized(queueLock) { queuedKeys.remove(finished.chunkKey) }
                                }
                                isPlayingState = false
                                stopTicker()
                                setBufferingUi(false)
                                onChunkCompleted(false)
                            }
                        }
                    }
                    return
                }
                decodeSourceIntoTrack(gen, nextSource, seekMs)
                seekMs = 0L
            }
        } catch (t: Throwable) {
            if (isSessionActive(gen)) {
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Ошибка воспроизведения аудио"
                handler.post {
                    if (sessionGen.get() == gen) {
                        isPlayingState = false
                        stopTicker()
                        setBufferingUi(false)
                        onPlaybackError(msg)
                    }
                }
            }
        } finally {
            synchronized(queueLock) { decodingInProgress = false }
        }
    }

    private fun decodeSourceIntoTrack(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        if (!isSessionActive(gen)) return
        val startFrame = totalWrittenFrames.get()
        val estDur = source.estimatedDurationMs.takeIf { it > 0L } ?: when (source) {
            is AudioChunkSource.CachedFile -> MpegAudioFrameParser.estimateDurationMs(source.file)
            is AudioChunkSource.LiveStream -> 0L
        }
        val span = ChunkFrameSpan(
            chunkKey = source.chunkKey,
            source = source,
            startFrame = startFrame,
            estimatedDurationMs = estDur,
            seekBaseMs = seekOffsetMs,
        )
        activeSpans.add(span)
        synchronized(queueLock) { decodingInProgress = false }

        // Pre-buffer live streams cleanly before starting decode so AudioTrack never starves on frame 1
        val probe = ByteArray(2048)
        val probeLen = when (source) {
            is AudioChunkSource.CachedFile -> {
                FileInputStream(source.file).use { fis -> fis.read(probe).coerceAtLeast(0) }
            }
            is AudioChunkSource.LiveStream -> {
                if (!source.buffer.isCompleted && source.buffer.currentSize < LIVE_STREAM_PREBUFFER_BYTES) {
                    setBufferingUi(true)
                    source.buffer.waitUntilAvailableOrComplete(minBytes = LIVE_STREAM_PREBUFFER_BYTES)
                    setBufferingUi(false)
                }
                source.buffer.readAt(0L, probe, 0, probe.size).coerceAtLeast(0)
            }
        }
        if (probeLen <= 0 || !isSessionActive(gen)) {
            span.endFrame = totalWrittenFrames.get()
            return
        }

        val isWav = WavHeaderParser.isWavPrefix(probe, probeLen)
        val isMp3 = !isWav && MpegAudioFrameParser.isLikelyMp3Prefix(probe, probeLen)

        when {
            // Completed cached files decode cleanest & fastest via MediaExtractor+MediaCodec or MP3 parser
            isMp3 -> decodeMp3Streaming(gen, source, seekOffsetMs)
            isWav -> decodeWavStreaming(gen, source, seekOffsetMs)
            else -> decodeWithMediaExtractor(gen, source, seekOffsetMs)
        }

        // Flush short chunks into playback if track hadn't hit initial prebuffer threshold yet
        ensureTrackStartedIfBuffered(forceStart = true, gen = gen)

        span.endFrame = totalWrittenFrames.get()
        val sr = trackSampleRate.coerceAtLeast(1)
        val actualDuration = seekOffsetMs + ((span.endFrame - span.startFrame).coerceAtLeast(0L) * 1000L) / sr
        if (actualDuration > 0L) {
            span.estimatedDurationMs = actualDuration
        }
    }

    private fun openSourceStream(source: AudioChunkSource): InputStream = when (source) {
        is AudioChunkSource.CachedFile -> FileInputStream(source.file).buffered(16 * 1024)
        is AudioChunkSource.LiveStream -> source.buffer.openInputStream(0L)
    }

    /**
     * Progressive MP3 decoder:
     * - Drains ALL available MediaCodec PCM output buffers BEFORE blocking on network frame reads.
     * - Smoothly enters re-buffering if live network stalls instead of stuttering AudioTrack.
     */
    private fun decodeMp3Streaming(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        val liveBuffer = (source as? AudioChunkSource.LiveStream)?.buffer
        openSourceStream(source).use { input ->
            val reader = MpegFrameStreamReader(input)
            var firstFrame = reader.nextFrame() ?: return
            var skippedUs = 0L
            val targetSeekUs = seekOffsetMs * 1000L
            while (targetSeekUs > 0L && skippedUs + firstFrame.durationUs < targetSeekUs) {
                if (!isSessionActive(gen)) return
                skippedUs += firstFrame.durationUs
                firstFrame = reader.nextFrame() ?: return
            }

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

                var outRate = firstFrame.sampleRate
                var outChannels = firstFrame.channelCount
                val sink = ChunkPcmSink(gen)
                val info = MediaCodec.BufferInfo()

                var pendingFrame: MpegAudioFrame? = firstFrame
                var inputDone = false
                var outputDone = false
                var ptsUs = 0L

                fun drainOutputs(timeoutUs: Long): Boolean {
                    var waitUs = timeoutUs
                    while (isSessionActive(gen)) {
                        val outIdx = codec.dequeueOutputBuffer(info, waitUs)
                        waitUs = 0L // subsequent drains in the same pass are non-blocking
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val outFmt = codec.outputFormat
                                outRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                outChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            outIdx >= 0 -> {
                                if (info.size > 0) {
                                    val outBuf = codec.getOutputBuffer(outIdx)
                                    if (outBuf != null) {
                                        outBuf.position(info.offset)
                                        outBuf.limit(info.offset + info.size)
                                        val raw = ByteArray(info.size)
                                        outBuf.get(raw)
                                        val shorts = PcmBoundaryProcessor.bytesLeToShorts(raw, raw.size)
                                        if (!sink.emit(shorts, outRate, outChannels)) {
                                            codec.releaseOutputBuffer(outIdx, false)
                                            return false
                                        }
                                    }
                                }
                                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                                codec.releaseOutputBuffer(outIdx, false)
                                if (eos) {
                                    outputDone = true
                                    return true
                                }
                            }
                            else -> return true
                        }
                    }
                    return false
                }

                while (!outputDone && isSessionActive(gen)) {
                    if (!waitIfPaused(gen)) return

                    // 1. Always drain already-decoded PCM first (non-blocking) so audio never waits on network
                    if (!drainOutputs(if (inputDone) 10_000L else 0L)) return
                    if (outputDone) break

                    // 2. Feed next MP3 frame into MediaCodec
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(5_000L)
                        if (inIdx >= 0) {
                            // Before a potentially blocking network read, guard against AudioTrack underrun
                            if (pendingFrame == null && liveBuffer != null && !liveBuffer.isCompleted) {
                                checkUnderrunAndEnterRebufferIfNeeded(gen)
                            }
                            val frame = pendingFrame ?: reader.nextFrame()
                            pendingFrame = null
                            if (frame == null) {
                                codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val inBuf = codec.getInputBuffer(inIdx)
                                if (inBuf != null && inBuf.capacity() >= frame.data.size) {
                                    inBuf.clear()
                                    inBuf.put(frame.data)
                                    codec.queueInputBuffer(inIdx, 0, frame.data.size, ptsUs, 0)
                                    ptsUs += frame.durationUs
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                                }
                            }
                        } else {
                            // Input buffers full: wait briefly for an output buffer to free up
                            if (!drainOutputs(5_000L)) return
                        }
                    }
                }
                sink.finish()
            } finally {
                if (codecStarted) runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        }
    }

    private fun decodeWavStreaming(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        val liveBuffer = (source as? AudioChunkSource.LiveStream)?.buffer
        openSourceStream(source).use { input ->
            val info = WavHeaderParser.parseUntilData(input) ?: run {
                decodeWithMediaExtractor(gen, source, seekOffsetMs)
                return
            }
            val bytesPerFrame = info.channelCount * 2
            var bytesToSkip = ((seekOffsetMs * info.sampleRate) / 1000L) * bytesPerFrame
            val scratch = ByteArray(4096)
            while (bytesToSkip > 0L && isSessionActive(gen)) {
                val n = input.read(scratch, 0, minOf(scratch.size.toLong(), bytesToSkip).toInt())
                if (n < 0) return
                bytesToSkip -= n.toLong()
            }

            val sink = ChunkPcmSink(gen)
            val buf = ByteArray(4096)
            var carryByte = -1
            while (isSessionActive(gen)) {
                if (!waitIfPaused(gen)) return
                if (liveBuffer != null && !liveBuffer.isCompleted) {
                    checkUnderrunAndEnterRebufferIfNeeded(gen)
                }
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                val combined = if (carryByte >= 0) {
                    ByteArray(n + 1).also {
                        it[0] = carryByte.toByte()
                        System.arraycopy(buf, 0, it, 1, n)
                        carryByte = -1
                    }
                } else {
                    buf.copyOf(n)
                }
                val evenLen = combined.size and 1.inv()
                if (evenLen < combined.size) {
                    carryByte = combined[combined.size - 1].toInt() and 0xFF
                }
                if (evenLen > 0) {
                    val shorts = PcmBoundaryProcessor.bytesLeToShorts(combined, evenLen)
                    if (!sink.emit(shorts, info.sampleRate, info.channelCount)) return
                }
            }
            sink.finish()
        }
    }

    private fun decodeWithMediaExtractor(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        var tempFile: File? = null
        val targetFile = when (source) {
            is AudioChunkSource.CachedFile -> source.file
            is AudioChunkSource.LiveStream -> {
                setBufferingUi(true)
                source.buffer.waitUntilAvailableOrComplete(Int.MAX_VALUE)
                setBufferingUi(false)
                if (!isSessionActive(gen)) return
                val bytes = source.buffer.snapshotBytes()
                if (bytes.isEmpty()) return
                File.createTempFile("mb_tts_stream_", ".${source.fileExtension}", context.cacheDir).also {
                    it.writeBytes(bytes)
                    tempFile = it
                }
            }
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var codecStarted = false
        try {
            extractor.setDataSource(targetFile.absolutePath)
            var audioTrackIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || audioFormat == null) return
            extractor.selectTrack(audioTrackIdx)
            if (seekOffsetMs > 0L) {
                extractor.seekTo(seekOffsetMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return
            var outRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var outChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()
            codecStarted = true

            val sink = ChunkPcmSink(gen)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && isSessionActive(gen)) {
                if (!waitIfPaused(gen)) return

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                var waitUs = if (inputDone) 10_000L else 0L
                while (isSessionActive(gen)) {
                    val outIdx = codec.dequeueOutputBuffer(info, waitUs)
                    waitUs = 0L
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            outRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            outChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        outIdx >= 0 -> {
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null) {
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    val raw = ByteArray(info.size)
                                    outBuf.get(raw)
                                    val shorts = PcmBoundaryProcessor.bytesLeToShorts(raw, raw.size)
                                    if (!sink.emit(shorts, outRate, outChannels)) {
                                        codec.releaseOutputBuffer(outIdx, false)
                                        return
                                    }
                                }
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIdx, false)
                            if (eos) {
                                outputDone = true
                                break
                            }
                        }
                        else -> break
                    }
                }
            }
            sink.finish()
        } finally {
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            tempFile?.delete()
        }
    }

    private fun checkUnderrunAndEnterRebufferIfNeeded(gen: Long) {
        if (!isSessionActive(gen) || !trackStarted || isRebuffering || isPaused) return
        val track = activeTrack ?: return
        if (track.state != AudioTrack.STATE_INITIALIZED) return
        val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        val bufferedFrames = (totalWrittenFrames.get() - head).coerceAtLeast(0L)
        val guardFrames = (trackSampleRate.toLong() * UNDERRUN_GUARD_PCM_MS) / 1000L
        if (bufferedFrames < guardFrames) {
            isRebuffering = true
            val resumeCushion = (trackSampleRate.toLong() * REBUFFER_RESUME_PCM_MS) / 1000L
            rebufferTargetFrames = head + resumeCushion
            runCatching { track.pause() }
            setBufferingUi(true)
        }
    }

    private fun ensureTrackStartedIfBuffered(forceStart: Boolean, gen: Long) {
        if (!isSessionActive(gen) || isPaused) return
        val track = activeTrack ?: return
        if (track.state != AudioTrack.STATE_INITIALIZED) return
        val written = totalWrittenFrames.get()
        if (written <= 0L) return

        if (!trackStarted) {
            val minStartFrames = (trackSampleRate.toLong() * INITIAL_START_PCM_MS) / 1000L
            if (forceStart || written >= minStartFrames) {
                trackStarted = true
                runCatching {
                    track.play()
                    applySpeedIfNeeded(track, currentSpeed)
                }
                setBufferingUi(false)
            }
        } else if (isRebuffering) {
            if (forceStart || written >= rebufferTargetFrames) {
                isRebuffering = false
                runCatching {
                    track.play()
                    applySpeedIfNeeded(track, currentSpeed)
                }
                setBufferingUi(false)
            }
        }
    }

    /**
     * Manages per-chunk PCM boundary hygiene:
     * - trims dead digital silence (< -56 dBFS) at start/end while keeping natural speech cadence,
     * - applies smooth 6 ms anti-click fades at chunk boundaries.
     */
    private inner class ChunkPcmSink(private val gen: Long) {
        private var seenActiveAudio = false
        private var tailHold: ShortArray? = null

        fun emit(rawPcm: ShortArray, srcRate: Int, srcChannels: Int): Boolean {
            if (rawPcm.isEmpty() || !isSessionActive(gen)) return isSessionActive(gen)
            val track = ensureAudioTrack(srcRate, srcChannels, gen) ?: return false
            val adapted = PcmBoundaryProcessor.convertFormat(
                pcm = rawPcm,
                srcRate = srcRate,
                srcChannels = srcChannels,
                dstRate = trackSampleRate,
                dstChannels = trackChannels,
            )
            if (adapted.isEmpty()) return true

            val processed = if (!seenActiveAudio) {
                val trimmed = PcmBoundaryProcessor.trimLeadingSilence(
                    pcm = adapted,
                    channels = trackChannels,
                    sampleRate = trackSampleRate,
                    maxKeepMs = KEEP_LEADING_SILENCE_MS,
                    threshold = SILENCE_THRESHOLD,
                )
                if (trimmed.isEmpty()) return true
                seenActiveAudio = true
                PcmBoundaryProcessor.applyFadeIn(trimmed, trackChannels, trackSampleRate, fadeMs = EDGE_FADE_MS)
                trimmed
            } else {
                adapted
            }

            // Hold ~120ms tail so excess dead silence can be cleanly trimmed right before the next chunk
            val holdTargetSamples = ((trackSampleRate.toLong() * 120L) / 1000L).toInt() * trackChannels
            val combined = tailHold?.let { prev ->
                ShortArray(prev.size + processed.size).also {
                    System.arraycopy(prev, 0, it, 0, prev.size)
                    System.arraycopy(processed, 0, it, prev.size, processed.size)
                }
            } ?: processed

            return if (combined.size > holdTargetSamples) {
                val flushLen = combined.size - holdTargetSamples
                val toFlush = combined.copyOfRange(0, flushLen)
                tailHold = combined.copyOfRange(flushLen, combined.size)
                writePcmToTrack(track, toFlush, gen)
            } else {
                tailHold = combined
                true
            }
        }

        fun finish() {
            val remaining = tailHold ?: return
            tailHold = null
            if (!isSessionActive(gen)) return
            val track = activeTrack ?: return
            val trimmed = PcmBoundaryProcessor.trimTrailingSilence(
                pcm = remaining,
                channels = trackChannels,
                sampleRate = trackSampleRate,
                maxKeepMs = KEEP_TRAILING_SILENCE_MS,
                threshold = SILENCE_THRESHOLD,
            )
            if (trimmed.isNotEmpty()) {
                PcmBoundaryProcessor.applyFadeOut(trimmed, trackChannels, trackSampleRate, fadeMs = EDGE_FADE_MS)
                writePcmToTrack(track, trimmed, gen)
            }
        }
    }

    private fun ensureAudioTrack(sampleRate: Int, channelCount: Int, gen: Long): AudioTrack? {
        activeTrack?.let { existing ->
            if (existing.state == AudioTrack.STATE_INITIALIZED) return existing
        }
        if (!isSessionActive(gen)) return null
        val safeRate = sampleRate.coerceIn(8_000, 96_000)
        val safeChannels = if (channelCount <= 1) 1 else 2
        val channelMask = if (safeChannels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(safeRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)
        val targetBuf = maxOf(
            minBuf * 4,
            ((safeRate.toLong() * safeChannels * 2 * TRACK_RING_BUFFER_MS) / 1000L).toInt(),
        )

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(safeRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(targetBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        trackSampleRate = safeRate
        trackChannels = safeChannels
        trackStarted = false
        isRebuffering = false
        activeTrack = track
        return track
    }

    private fun writePcmToTrack(track: AudioTrack, samples: ShortArray, gen: Long): Boolean {
        var offset = 0
        val slice = 2048
        while (offset < samples.size) {
            if (!isSessionActive(gen)) return false
            if (!waitIfPaused(gen)) return false
            val toWrite = minOf(slice, samples.size - offset)
            val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
            when {
                written > 0 -> {
                    offset += written
                    val frames = written / trackChannels.coerceAtLeast(1)
                    totalWrittenFrames.addAndGet(frames.toLong())
                    ensureTrackStartedIfBuffered(forceStart = false, gen = gen)
                }
                written == 0 -> {
                    // Track buffer is completely full -> definitely start playback if waiting on prebuffer!
                    ensureTrackStartedIfBuffered(forceStart = true, gen = gen)
                    try {
                        Thread.sleep(8L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                else -> return false
            }
        }
        return true
    }

    private fun applySpeedIfNeeded(track: AudioTrack, speed: Float) {
        runCatching {
            val params = track.playbackParams
            if (kotlin.math.abs(params.speed - speed) > 0.01f) {
                track.playbackParams = params.setSpeed(speed)
            }
        }
    }

    private fun stopWorkerAndReleaseTrack() {
        val prevThread = workerThread
        workerThread = null
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        prevThread?.interrupt()
        if (prevThread != null && prevThread !== Thread.currentThread()) {
            runCatching { prevThread.join(250L) }
        }
        val track = activeTrack
        activeTrack = null
        trackStarted = false
        isRebuffering = false
        if (track != null) {
            runCatching {
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
            .also { focusRequest = it }
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
    }

    private fun registerNoisyReceiverIfNeeded() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                context,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { context.unregisterReceiver(noisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun startTicker() {
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
    }

    private fun stopTicker() {
        handler.removeCallbacks(progressTicker)
    }
}
