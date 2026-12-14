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
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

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
 * - Drains all ready [android.media.MediaCodec] PCM output buffers BEFORE blocking on network frame reads.
 * - Smoothly re-buffers (pause + 450 ms cushion + resume) on mid-stream network stalls instead
 *   of producing choppy audio dropouts.
 * - Keeps ONE continuous [AudioTrack] across chunk boundaries with gentle digital-silence trimming
 *   and 6 ms anti-click fades.
 * - Fires [onChunkCompleted] at the exact audible playback-head boundary without handoff races.
 */
class BookAudioPlayer(
    private val context: Context,
    private val onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    private val onChunkCompleted: (handedOffGaplessly: Boolean) -> Unit,
    private val onPausedExternally: () -> Unit,
    private val onPlaybackError: (String) -> Unit,
    private val onBufferingChanged: (Boolean) -> Unit = {},
) : BookAudioDecodeSink {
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
        private const val TAIL_HOLD_MS = 120L
        private const val DEFAULT_SAMPLE_RATE = 24_000
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_SAMPLE_RATE = 96_000
        private const val MIN_AUDIO_BUFFER_BYTES = 4096
        private const val BUFFER_SIZE_MULTIPLIER = 4
        private const val BYTES_PER_SAMPLE = 2
        private const val WRITE_SLICE_SAMPLES = 2048
        private const val WRITE_RETRY_SLEEP_MS = 8L
        private const val PAUSE_POLL_MS = 50L
        private const val QUEUE_DRAIN_POLL_MS = 35L
        private const val HEAD_STALL_TIMEOUT_MS = 300L
        private const val PROGRESS_TICK_MS = 120L
        private const val WORKER_JOIN_TIMEOUT_MS = 250L
        private const val PROBE_BUFFER_BYTES = 2048
        private const val MILLIS_PER_SECOND = 1000L
        private const val UINT32_MASK = 0xFFFFFFFFL
        private const val DUCK_VOLUME = 0.35f
        private const val FULL_VOLUME = 1.0f
        private const val MIN_SPEED = 0.5f
        private const val MAX_SPEED = 2.5f
        private const val SPEED_EPSILON = 0.01f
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
    private val decoder = BookAudioDecoder(context.cacheDir, this)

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
    @Volatile private var trackSampleRate = DEFAULT_SAMPLE_RATE
    @Volatile private var trackChannels = 1
    @Volatile private var workerThread: Thread? = null

    private var activeQueue = LinkedBlockingQueue<AudioChunkSource>()
    private val queuedKeys = mutableSetOf<String>()
    private val queueLock = Any()
    @Volatile private var decodingInProgress = false
    private val activeSpans = CopyOnWriteArrayList<ChunkFrameSpan>()
    private var activePcmSink: ChunkPcmSink? = null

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
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> runCatching { activeTrack?.setVolume(DUCK_VOLUME) }
            AudioManager.AUDIOFOCUS_GAIN -> runCatching { activeTrack?.setVolume(FULL_VOLUME) }
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isPlayingState) return
            val track = activeTrack
            val sampleRate = trackSampleRate.coerceAtLeast(1)
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED && trackStarted) {
                val headFrames = runCatching { track.playbackHeadPosition.toLong() and UINT32_MASK }.getOrDefault(0L)
                if (!drainCompletedSpans(headFrames)) return
                reportCurrentSpanProgress(headFrames, sampleRate)
            }
            if (isPlayingState) handler.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    private fun drainCompletedSpans(headFrames: Long): Boolean {
        while (activeSpans.isNotEmpty()) {
            val front = activeSpans.firstOrNull()?.takeIf { it.endFrame != Long.MAX_VALUE && headFrames >= it.endFrame }
                ?: return true
            activeSpans.remove(front)
            synchronized(queueLock) { queuedKeys.remove(front.chunkKey) }
            val hasNext = activeSpans.isNotEmpty() || synchronized(queueLock) {
                activeQueue.isNotEmpty() || decodingInProgress
            }
            onChunkCompleted(hasNext)
            if (!hasNext) {
                isPlayingState = false
                stopTicker()
                return false
            }
        }
        return true
    }

    private fun reportCurrentSpanProgress(headFrames: Long, sampleRate: Int) {
        val current = activeSpans.firstOrNull() ?: return
        val playedInSpan = (headFrames - current.startFrame).coerceAtLeast(0L)
        val posMs = current.seekBaseMs + (playedInSpan * MILLIS_PER_SECOND) / sampleRate
        val durMs = if (current.endFrame != Long.MAX_VALUE) {
            current.seekBaseMs + ((current.endFrame - current.startFrame).coerceAtLeast(0L) * MILLIS_PER_SECOND) / sampleRate
        } else {
            val writtenMs = current.seekBaseMs +
                ((totalWrittenFrames.get() - current.startFrame).coerceAtLeast(0L) * MILLIS_PER_SECOND) / sampleRate
            maxOf(posMs, writtenMs, current.estimatedDurationMs)
        }
        onProgress(posMs.coerceAtMost(durMs.coerceAtLeast(posMs)), durMs)
    }

    fun playFile(file: File, speed: Float, chunkKey: String = file.absolutePath, startOffsetMs: Long = 0L) {
        playSource(AudioChunkSource.CachedFile(chunkKey, file), speed, startOffsetMs)
    }

    fun queueNextFile(file: File?, chunkKey: String = file?.absolutePath.orEmpty(), estimatedDurationMs: Long = 0L) {
        if (file == null || !file.isFile || file.length() <= 0L) return
        enqueueNextSource(
            AudioChunkSource.CachedFile(chunkKey.ifBlank { file.absolutePath }, file, estimatedDurationMs),
        )
    }

    fun playSource(source: AudioChunkSource, speed: Float, startOffsetMs: Long = 0L) {
        currentSpeed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val gen = sessionGen.incrementAndGet()
        stopWorkerAndReleaseTrack()
        if (!requestFocus()) {
            onPlaybackError(docStr(R.string.doc_audio_focus_failed, "Failed to obtain audio focus"))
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

    fun isChunkQueuedOrPlaying(chunkKey: String): Boolean = synchronized(queueLock) { chunkKey in queuedKeys }

    fun pause() {
        isPlayingState = false
        stopTicker()
        pauseLock.withLock { isPaused = true }
        runCatching { activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.pause() }
        setBufferingUi(false)
    }

    fun resume() {
        if (workerThread?.isAlive != true || !requestFocus()) return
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
            onPlaybackError(docStr(R.string.doc_audio_resume_failed, "Failed to resume playback"))
            return
        }
        isPlayingState = true
        startTicker()
    }

    fun seekTo(ms: Long) {
        val current = activeSpans.firstOrNull() ?: return
        val remainingQueued = synchronized(queueLock) {
            (activeSpans.drop(1).map { it.source } + activeQueue.toList()).distinctBy { it.chunkKey }
        }
        val wasPaused = isPaused
        playSource(current.source, currentSpeed, startOffsetMs = ms.coerceAtLeast(0L))
        remainingQueued.forEach { enqueueNextSource(it) }
        if (wasPaused) pause()
    }

    fun setSpeed(speed: Float) {
        currentSpeed = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val track = activeTrack ?: return
        val canApply = track.state == AudioTrack.STATE_INITIALIZED && isPlayingState && trackStarted && !isRebuffering
        if (canApply) applySpeedIfNeeded(track, currentSpeed)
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

    override fun setBufferingUi(buffering: Boolean) {
        handler.post { onBufferingChanged(buffering) }
    }

    override fun isSessionActive(gen: Long): Boolean = sessionGen.get() == gen && !Thread.currentThread().isInterrupted

    override fun waitIfPaused(gen: Long): Boolean {
        pauseLock.withLock {
            while (isPaused && isSessionActive(gen)) {
                try {
                    pauseCond.await(PAUSE_POLL_MS, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        return isSessionActive(gen)
    }

    private fun runPlaybackLoop(gen: Long, queue: LinkedBlockingQueue<AudioChunkSource>, initialSeekMs: Long) {
        try {
            runCatching { playbackLoopBody(gen, queue, initialSeekMs) }
                .onFailure { failure -> handlePlaybackLoopFailure(gen, failure) }
        } finally {
            synchronized(queueLock) { decodingInProgress = false }
        }
    }

    private fun playbackLoopBody(gen: Long, queue: LinkedBlockingQueue<AudioChunkSource>, initialSeekMs: Long) {
        var seekMs = initialSeekMs
        while (isSessionActive(gen)) {
            val nextSource = synchronized(queueLock) {
                queue.poll().also { decodingInProgress = it != null }
            }
            if (nextSource != null) {
                decodeSourceIntoTrack(gen, nextSource, seekMs)
                seekMs = 0L
            } else {
                ensureTrackStartedIfBuffered(forceStart = true, gen = gen)
                val attachedNext = awaitTrackDrainOrNextSource(gen, queue)
                if (attachedNext != null) {
                    decodeSourceIntoTrack(gen, attachedNext, 0L)
                } else {
                    notifyAudibleCompletion(gen)
                    return
                }
            }
        }
    }

    private fun awaitTrackDrainOrNextSource(gen: Long, queue: LinkedBlockingQueue<AudioChunkSource>): AudioChunkSource? {
        val track = activeTrack ?: return null
        val written = totalWrittenFrames.get()
        if (track.state != AudioTrack.STATE_INITIALIZED || written <= 0L) return null
        var lastHead = -1L
        var lastAdvanceAt = System.currentTimeMillis()
        var attachedNext: AudioChunkSource? = null
        var draining = true
        while (draining && isSessionActive(gen) && waitIfPaused(gen)) {
            val arrived = try {
                queue.poll(QUEUE_DRAIN_POLL_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (arrived != null) {
                synchronized(queueLock) { decodingInProgress = true }
                attachedNext = arrived
                draining = false
            } else {
                val head = runCatching { track.playbackHeadPosition.toLong() and UINT32_MASK }.getOrDefault(written)
                if (head != lastHead) {
                    lastHead = head
                    lastAdvanceAt = System.currentTimeMillis()
                }
                if (head >= written || System.currentTimeMillis() - lastAdvanceAt >= HEAD_STALL_TIMEOUT_MS) {
                    draining = false
                }
            }
        }
        return attachedNext
    }

    private fun notifyAudibleCompletion(gen: Long) {
        if (!isSessionActive(gen)) return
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

    private fun handlePlaybackLoopFailure(gen: Long, failure: Throwable) {
        if (!isSessionActive(gen)) return
        val msg = failure.message?.takeIf { it.isNotBlank() }
            ?: docStr(R.string.doc_audio_playback_error, "Audio playback error")
        handler.post {
            if (sessionGen.get() == gen) {
                isPlayingState = false
                stopTicker()
                setBufferingUi(false)
                onPlaybackError(msg)
            }
        }
    }

    private fun decodeSourceIntoTrack(gen: Long, source: AudioChunkSource, seekOffsetMs: Long) {
        if (!isSessionActive(gen)) return
        val startFrame = totalWrittenFrames.get()
        val estDur = source.estimatedDurationMs.takeIf { it > 0L } ?: when (source) {
            is AudioChunkSource.CachedFile -> MpegAudioFrameParser.estimateDurationMs(source.file)
            is AudioChunkSource.LiveStream -> 0L
        }
        val span = ChunkFrameSpan(source.chunkKey, source, startFrame, estimatedDurationMs = estDur, seekBaseMs = seekOffsetMs)
        activeSpans.add(span)
        synchronized(queueLock) { decodingInProgress = false }

        val probe = ByteArray(PROBE_BUFFER_BYTES)
        val probeLen = readSourceProbe(source, probe)
        if (probeLen <= 0 || !isSessionActive(gen)) {
            span.endFrame = totalWrittenFrames.get()
            return
        }

        activePcmSink = ChunkPcmSink(gen)
        val isWav = WavHeaderParser.isWavPrefix(probe, probeLen)
        val isMp3 = !isWav && MpegAudioFrameParser.isLikelyMp3Prefix(probe, probeLen)
        when {
            isMp3 -> decoder.decodeMp3Streaming(gen, source, seekOffsetMs)
            isWav -> decoder.decodeWavStreaming(gen, source, seekOffsetMs)
            else -> decoder.decodeWithMediaExtractor(gen, source, seekOffsetMs)
        }
        activePcmSink = null
        ensureTrackStartedIfBuffered(forceStart = true, gen = gen)

        span.endFrame = totalWrittenFrames.get()
        val sr = trackSampleRate.coerceAtLeast(1)
        val actualDuration = seekOffsetMs + ((span.endFrame - span.startFrame).coerceAtLeast(0L) * MILLIS_PER_SECOND) / sr
        if (actualDuration > 0L) span.estimatedDurationMs = actualDuration
    }

    private fun readSourceProbe(source: AudioChunkSource, probe: ByteArray): Int = when (source) {
        is AudioChunkSource.CachedFile -> FileInputStream(source.file).use { it.read(probe).coerceAtLeast(0) }
        is AudioChunkSource.LiveStream -> {
            if (!source.buffer.isCompleted && source.buffer.currentSize < LIVE_STREAM_PREBUFFER_BYTES) {
                setBufferingUi(true)
                source.buffer.waitUntilAvailableOrComplete(minBytes = LIVE_STREAM_PREBUFFER_BYTES)
                setBufferingUi(false)
            }
            source.buffer.readAt(0L, probe, 0, probe.size).coerceAtLeast(0)
        }
    }

    override fun emitPcm(gen: Long, rawPcm: ShortArray, srcRate: Int, srcChannels: Int): Boolean =
        activePcmSink?.emit(rawPcm, srcRate, srcChannels) ?: false

    override fun finishPcm(gen: Long) {
        activePcmSink?.finish()
    }

    override fun checkUnderrunAndEnterRebufferIfNeeded(gen: Long) {
        val track = activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED } ?: return
        val canRebuffer = isSessionActive(gen) && trackStarted && !isRebuffering && !isPaused
        if (!canRebuffer) return
        val head = runCatching { track.playbackHeadPosition.toLong() and UINT32_MASK }.getOrDefault(0L)
        val bufferedFrames = (totalWrittenFrames.get() - head).coerceAtLeast(0L)
        val guardFrames = (trackSampleRate.toLong() * UNDERRUN_GUARD_PCM_MS) / MILLIS_PER_SECOND
        if (bufferedFrames < guardFrames) {
            isRebuffering = true
            val resumeCushion = (trackSampleRate.toLong() * REBUFFER_RESUME_PCM_MS) / MILLIS_PER_SECOND
            rebufferTargetFrames = head + resumeCushion
            runCatching { track.pause() }
            setBufferingUi(true)
        }
    }

    private fun ensureTrackStartedIfBuffered(forceStart: Boolean, gen: Long) {
        if (!isSessionActive(gen) || isPaused) return
        val track = activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED } ?: return
        val written = totalWrittenFrames.get()
        if (written <= 0L) return

        val shouldStartInitial = !trackStarted &&
            (forceStart || written >= (trackSampleRate.toLong() * INITIAL_START_PCM_MS) / MILLIS_PER_SECOND)
        val shouldResumeRebuffer = trackStarted && isRebuffering && (forceStart || written >= rebufferTargetFrames)
        if (shouldStartInitial) {
            trackStarted = true
            startTrackPlayback(track)
        } else if (shouldResumeRebuffer) {
            isRebuffering = false
            startTrackPlayback(track)
        }
    }

    private fun startTrackPlayback(track: AudioTrack) {
        runCatching {
            track.play()
            applySpeedIfNeeded(track, currentSpeed)
        }
        setBufferingUi(false)
    }

    private inner class ChunkPcmSink(private val gen: Long) {
        private var seenActiveAudio = false
        private var tailHold: ShortArray? = null

        fun emit(rawPcm: ShortArray, srcRate: Int, srcChannels: Int): Boolean {
            if (rawPcm.isEmpty() || !isSessionActive(gen)) return isSessionActive(gen)
            val track = ensureAudioTrack(srcRate, srcChannels, gen) ?: return false
            val adapted = PcmBoundaryProcessor.convertFormat(rawPcm, srcRate, srcChannels, trackSampleRate, trackChannels)
            if (adapted.isEmpty()) return true

            val processed = if (!seenActiveAudio) {
                val trimmed = PcmBoundaryProcessor.trimLeadingSilence(
                    adapted, trackChannels, trackSampleRate, maxKeepMs = KEEP_LEADING_SILENCE_MS, threshold = SILENCE_THRESHOLD,
                )
                if (trimmed.isEmpty()) return true
                seenActiveAudio = true
                PcmBoundaryProcessor.applyFadeIn(trimmed, trackChannels, trackSampleRate, fadeMs = EDGE_FADE_MS)
                trimmed
            } else {
                adapted
            }

            val holdTargetSamples = ((trackSampleRate.toLong() * TAIL_HOLD_MS) / MILLIS_PER_SECOND).toInt() * trackChannels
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
                remaining, trackChannels, trackSampleRate, maxKeepMs = KEEP_TRAILING_SILENCE_MS, threshold = SILENCE_THRESHOLD,
            )
            if (trimmed.isNotEmpty()) {
                PcmBoundaryProcessor.applyFadeOut(trimmed, trackChannels, trackSampleRate, fadeMs = EDGE_FADE_MS)
                writePcmToTrack(track, trimmed, gen)
            }
        }
    }

    private fun ensureAudioTrack(sampleRate: Int, channelCount: Int, gen: Long): AudioTrack? {
        activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }?.let { return it }
        if (!isSessionActive(gen)) return null
        val safeRate = sampleRate.coerceIn(MIN_SAMPLE_RATE, MAX_SAMPLE_RATE)
        val safeChannels = if (channelCount <= 1) 1 else 2
        val channelMask = if (safeChannels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(safeRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(MIN_AUDIO_BUFFER_BYTES)
        val targetBuf = maxOf(
            minBuf * BUFFER_SIZE_MULTIPLIER,
            ((safeRate.toLong() * safeChannels * BYTES_PER_SAMPLE * TRACK_RING_BUFFER_MS) / MILLIS_PER_SECOND).toInt(),
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(safeRate)
                    .setChannelMask(channelMask)
                    .build(),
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
        var ok = true
        while (ok && offset < samples.size) {
            if (!isSessionActive(gen) || !waitIfPaused(gen)) {
                ok = false
            } else {
                val toWrite = minOf(WRITE_SLICE_SAMPLES, samples.size - offset)
                val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                when {
                    written > 0 -> {
                        offset += written
                        totalWrittenFrames.addAndGet((written / trackChannels.coerceAtLeast(1)).toLong())
                        ensureTrackStartedIfBuffered(forceStart = false, gen = gen)
                    }
                    written == 0 -> {
                        ensureTrackStartedIfBuffered(forceStart = true, gen = gen)
                        if (!sleepWriteRetry()) ok = false
                    }
                    else -> ok = false
                }
            }
        }
        return ok
    }

    private fun sleepWriteRetry(): Boolean = try {
        Thread.sleep(WRITE_RETRY_SLEEP_MS)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private fun applySpeedIfNeeded(track: AudioTrack, speed: Float) {
        runCatching {
            val params = track.playbackParams
            if (abs(params.speed - speed) > SPEED_EPSILON) track.playbackParams = params.setSpeed(speed)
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
            runCatching { prevThread.join(WORKER_JOIN_TIMEOUT_MS) }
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
                    .build(),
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
