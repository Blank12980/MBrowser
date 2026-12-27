package app.mbrowser.engine.book

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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

    private val trackLock = Any()
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeWorkerSession: WorkerSession? = null
    @Volatile private var trackStarted = false
    @Volatile private var isRebuffering = false
    @Volatile private var rebufferTargetFrames = 0L
    @Volatile private var trackSampleRate = BookAudioTrackHelper.DEFAULT_SAMPLE_RATE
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
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> runCatching { activeTrack?.setVolume(BookAudioTrackHelper.DUCK_VOLUME) }
            AudioManager.AUDIOFOCUS_GAIN -> runCatching { activeTrack?.setVolume(BookAudioTrackHelper.FULL_VOLUME) }
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isPlayingState) return
            val track = activeTrack
            val sampleRate = trackSampleRate.coerceAtLeast(1)
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED && trackStarted) {
                val headFrames = runCatching { track.playbackHeadPosition.toLong() and BookAudioTrackHelper.UINT32_MASK }.getOrDefault(0L)
                if (!drainCompletedSpans(headFrames)) return
                reportCurrentSpanProgress(headFrames, sampleRate)
            }
            if (isPlayingState) handler.postDelayed(this, BookAudioTrackHelper.PROGRESS_TICK_MS)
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
        val (posMs, durMs) = BookAudioTrackHelper.computeSpanProgress(
            current,
            headFrames,
            totalWrittenFrames.get(),
            sampleRate,
        )
        onProgress(posMs, durMs)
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
        startSource(source, speed, startOffsetMs, startPaused = false)
    }

    private fun startSource(
        source: AudioChunkSource,
        speed: Float,
        startOffsetMs: Long,
        startPaused: Boolean,
    ) {
        currentSpeed = speed.coerceIn(BookAudioTrackHelper.MIN_SPEED, BookAudioTrackHelper.MAX_SPEED)
        val gen = sessionGen.incrementAndGet()
        stopWorkerAndReleaseTrack()
        if (!startPaused) {
            if (!requestFocus()) {
                onPlaybackError(docStr(R.string.doc_audio_focus_failed, "Failed to obtain audio focus"))
                return
            }
            registerNoisyReceiverIfNeeded()
        }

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
            isPaused = startPaused
            pauseCond.signalAll()
        }
        isPlayingState = !startPaused
        onProgress(startOffsetMs, source.estimatedDurationMs)
        if (!startPaused) startTicker()

        val session = WorkerSession(gen)
        val thread = Thread({ runPlaybackLoop(session, newQueue, startOffsetMs) }, "BookAudioStreamer-$gen").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
        activeWorkerSession = session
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
        unregisterNoisyReceiver()
        abandonFocus()
    }

    fun resume(): Boolean {
        if (workerThread?.isAlive != true || !requestFocus()) return false
        registerNoisyReceiverIfNeeded()
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        val resumed = runCatching {
            activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED && trackStarted && !isRebuffering }?.let { track ->
                track.play()
                BookAudioTrackHelper.applySpeedIfNeeded(track, currentSpeed)
            }
            true
        }.getOrElse {
            pauseLock.withLock { isPaused = true }
            unregisterNoisyReceiver()
            abandonFocus()
            onPlaybackError(docStr(R.string.doc_audio_resume_failed, "Failed to resume playback"))
            false
        }
        if (resumed) {
            isPlayingState = true
            startTicker()
        }
        return resumed
    }

    fun seekTo(ms: Long) {
        val current = activeSpans.firstOrNull() ?: return
        val remainingQueued = synchronized(queueLock) {
            (activeSpans.drop(1).map { it.source } + activeQueue.toList()).distinctBy { it.chunkKey }
        }
        val wasPaused = isPaused
        startSource(current.source, currentSpeed, startOffsetMs = ms.coerceAtLeast(0L), startPaused = wasPaused)
        remainingQueued.forEach { enqueueNextSource(it) }
    }

    fun setSpeed(speed: Float) {
        currentSpeed = speed.coerceIn(BookAudioTrackHelper.MIN_SPEED, BookAudioTrackHelper.MAX_SPEED)
        val track = activeTrack ?: return
        val canApply = track.state == AudioTrack.STATE_INITIALIZED && isPlayingState && trackStarted && !isRebuffering
        if (canApply) BookAudioTrackHelper.applySpeedIfNeeded(track, currentSpeed)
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
                    pauseCond.await(BookAudioTrackHelper.PAUSE_POLL_MS, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        return isSessionActive(gen)
    }

    private fun runPlaybackLoop(
        session: WorkerSession,
        queue: LinkedBlockingQueue<AudioChunkSource>,
        initialSeekMs: Long,
    ) {
        val gen = session.gen
        try {
            runCatching { playbackLoopBody(gen, queue, initialSeekMs) }
                .onFailure { failure -> handlePlaybackLoopFailure(gen, failure) }
        } finally {
            synchronized(queueLock) { decodingInProgress = false }
            if (session.detachedForWorkerRelease) {
                BookAudioTrackHelper.releaseTrackInstance(session.track)
                session.track = null
            }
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
                queue.poll(BookAudioTrackHelper.QUEUE_DRAIN_POLL_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            if (arrived != null) {
                synchronized(queueLock) { decodingInProgress = true }
                attachedNext = arrived
                draining = false
            } else {
                val head = runCatching { track.playbackHeadPosition.toLong() and BookAudioTrackHelper.UINT32_MASK }.getOrDefault(written)
                if (head != lastHead) {
                    lastHead = head
                    lastAdvanceAt = System.currentTimeMillis()
                }
                if (head >= written || System.currentTimeMillis() - lastAdvanceAt >= BookAudioTrackHelper.HEAD_STALL_TIMEOUT_MS) {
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

        val probe = ByteArray(BookAudioTrackHelper.PROBE_BUFFER_BYTES)
        val probeLen = BookAudioTrackHelper.readSourceProbe(source, probe, ::setBufferingUi)
        if (probeLen <= 0 || !isSessionActive(gen)) {
            span.endFrame = totalWrittenFrames.get()
            return
        }

        activePcmSink = newPcmSink(gen)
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
        val spanFrames = (span.endFrame - span.startFrame).coerceAtLeast(0L)
        val actualDuration = seekOffsetMs + (spanFrames * BookAudioTrackHelper.MILLIS_PER_SECOND) / sr
        if (actualDuration > 0L) span.estimatedDurationMs = actualDuration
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
        val head = runCatching { track.playbackHeadPosition.toLong() and BookAudioTrackHelper.UINT32_MASK }.getOrDefault(0L)
        val bufferedFrames = (totalWrittenFrames.get() - head).coerceAtLeast(0L)
        val guardFrames = (
            trackSampleRate.toLong() * BookAudioTrackHelper.UNDERRUN_GUARD_PCM_MS
            ) / BookAudioTrackHelper.MILLIS_PER_SECOND
        if (bufferedFrames < guardFrames) {
            isRebuffering = true
            val resumeCushion = (
                trackSampleRate.toLong() * BookAudioTrackHelper.REBUFFER_RESUME_PCM_MS
                ) / BookAudioTrackHelper.MILLIS_PER_SECOND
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

        val shouldStartInitial = !trackStarted && (
            forceStart || written >= (
                trackSampleRate.toLong() * BookAudioTrackHelper.INITIAL_START_PCM_MS
                ) / BookAudioTrackHelper.MILLIS_PER_SECOND
            )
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
            BookAudioTrackHelper.applySpeedIfNeeded(track, currentSpeed)
        }
        setBufferingUi(false)
    }

    private fun newPcmSink(gen: Long): ChunkPcmSink = ChunkPcmSink(
        isActive = { isSessionActive(gen) },
        ensureTrack = { rate, ch -> ensureAudioTrack(rate, ch, gen) },
        currentTrack = { activeTrack },
        sampleRate = { trackSampleRate },
        channels = { trackChannels },
        writePcm = { track, samples -> writePcmToTrack(track, samples, gen) },
    )

    private fun ensureAudioTrack(sampleRate: Int, channelCount: Int, gen: Long): AudioTrack? {
        val existing = activeTrack?.takeIf { it.state == AudioTrack.STATE_INITIALIZED }
        if (existing != null) return existing
        if (!isSessionActive(gen)) return null
        val (track, safeRate, safeChannels) = BookAudioTrackHelper.createInitializedTrack(sampleRate, channelCount)
            ?: return null
        trackSampleRate = safeRate
        trackChannels = safeChannels
        trackStarted = false
        isRebuffering = false
        synchronized(trackLock) {
            if (activeWorkerSession?.gen == gen) activeWorkerSession?.track = track
            activeTrack = track
        }
        return track
    }

    private fun writePcmToTrack(track: AudioTrack, samples: ShortArray, gen: Long): Boolean =
        BookAudioTrackHelper.writePcmSlices(
            track = track,
            samples = samples,
            trackChannels = trackChannels,
            isActiveAndReady = { isSessionActive(gen) && waitIfPaused(gen) },
            onFramesWritten = { totalWrittenFrames.addAndGet(it) },
            onEnsureStarted = { force -> ensureTrackStartedIfBuffered(forceStart = force, gen = gen) },
        )

    private fun stopWorkerAndReleaseTrack() {
        val prevThread = workerThread
        val prevSession = activeWorkerSession
        workerThread = null
        activeWorkerSession = null
        pauseLock.withLock {
            isPaused = false
            pauseCond.signalAll()
        }
        prevThread?.interrupt()
        if (prevThread != null && prevThread !== Thread.currentThread()) {
            runCatching { prevThread.join(BookAudioTrackHelper.WORKER_JOIN_TIMEOUT_MS) }
        }
        // Detach activeTrack so a subsequent session never shares an AudioTrack with a dying worker.
        val trackToRelease = synchronized(trackLock) {
            val existing = activeTrack
            activeTrack = null
            trackStarted = false
            isRebuffering = false
            if (prevThread != null && prevThread.isAlive && prevSession != null) {
                prevSession.detachedForWorkerRelease = true
                null
            } else {
                prevSession?.track ?: existing
            }
        }
        BookAudioTrackHelper.releaseTrackInstance(trackToRelease)
    }

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: BookAudioTrackHelper.buildFocusRequest(focusChangeListener).also { focusRequest = it }
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() { focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } } }

    private fun registerNoisyReceiverIfNeeded() {
        if (noisyReceiverRegistered) return
        noisyReceiverRegistered = BookAudioTrackHelper.registerNoisyReceiver(context, noisyReceiver)
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        BookAudioTrackHelper.unregisterNoisyReceiver(context, noisyReceiver)
        noisyReceiverRegistered = false
    }

    private fun startTicker() {
        handler.removeCallbacks(progressTicker)
        handler.post(progressTicker)
    }

    private fun stopTicker() { handler.removeCallbacks(progressTicker) }
}
