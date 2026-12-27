package app.mbrowser.engine.book

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.io.File
import java.io.FileInputStream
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

internal object BookAudioTrackHelper {
    const val LIVE_STREAM_PREBUFFER_BYTES = 12 * 1024
    const val TRACK_RING_BUFFER_MS = 900L
    const val INITIAL_START_PCM_MS = 350L
    const val REBUFFER_RESUME_PCM_MS = 450L
    const val UNDERRUN_GUARD_PCM_MS = 55L
    const val SILENCE_THRESHOLD = 48
    const val KEEP_LEADING_SILENCE_MS = 25
    const val KEEP_TRAILING_SILENCE_MS = 85
    const val EDGE_FADE_MS = 6
    const val TAIL_HOLD_MS = 120L
    const val DEFAULT_SAMPLE_RATE = 24_000
    const val MIN_SAMPLE_RATE = 8_000
    const val MAX_SAMPLE_RATE = 96_000
    const val MIN_AUDIO_BUFFER_BYTES = 4096
    const val BUFFER_SIZE_MULTIPLIER = 4
    const val BYTES_PER_SAMPLE = 2
    const val WRITE_SLICE_SAMPLES = 2048
    const val WRITE_RETRY_SLEEP_MS = 8L
    const val PAUSE_POLL_MS = 50L
    const val QUEUE_DRAIN_POLL_MS = 35L
    const val HEAD_STALL_TIMEOUT_MS = 1_500L
    const val PROGRESS_TICK_MS = 120L
    const val WORKER_JOIN_TIMEOUT_MS = 2_000L
    const val PROBE_BUFFER_BYTES = 2048
    const val MILLIS_PER_SECOND = 1000L
    const val UINT32_MASK = 0xFFFFFFFFL
    const val DUCK_VOLUME = 0.35f
    const val FULL_VOLUME = 1.0f
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.5f
    const val SPEED_EPSILON = 0.01f

    fun readSourceProbe(
        source: AudioChunkSource,
        probe: ByteArray,
        setBufferingUi: (Boolean) -> Unit,
    ): Int = when (source) {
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

    fun createInitializedTrack(sampleRate: Int, channelCount: Int): Triple<AudioTrack, Int, Int>? {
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
        return if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            null
        } else {
            Triple(track, safeRate, safeChannels)
        }
    }

    fun applySpeedIfNeeded(track: AudioTrack, speed: Float) {
        runCatching {
            val params = track.playbackParams
            if (abs(params.speed - speed) > SPEED_EPSILON) track.playbackParams = params.setSpeed(speed)
        }
    }

    fun releaseTrackInstance(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track.pause()
                track.flush()
                track.stop()
            }
        }
        runCatching { track.release() }
    }

    fun buildFocusRequest(listener: AudioManager.OnAudioFocusChangeListener): AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(listener)
            .build()

    fun computeSpanProgress(
        current: ChunkFrameSpan,
        headFrames: Long,
        totalWrittenFrames: Long,
        sampleRate: Int,
    ): Pair<Long, Long> {
        val playedInSpan = (headFrames - current.startFrame).coerceAtLeast(0L)
        val posMs = current.seekBaseMs + (playedInSpan * MILLIS_PER_SECOND) / sampleRate
        val durMs = if (current.endFrame != Long.MAX_VALUE) {
            current.seekBaseMs + ((current.endFrame - current.startFrame).coerceAtLeast(0L) * MILLIS_PER_SECOND) / sampleRate
        } else {
            val writtenMs = current.seekBaseMs +
                ((totalWrittenFrames - current.startFrame).coerceAtLeast(0L) * MILLIS_PER_SECOND) / sampleRate
            maxOf(posMs, writtenMs, current.estimatedDurationMs)
        }
        return posMs.coerceAtMost(durMs.coerceAtLeast(posMs)) to durMs
    }

    fun writePcmSlices(
        track: AudioTrack,
        samples: ShortArray,
        trackChannels: Int,
        isActiveAndReady: () -> Boolean,
        onFramesWritten: (Long) -> Unit,
        onEnsureStarted: (forceStart: Boolean) -> Unit,
    ): Boolean {
        var offset = 0
        var ok = true
        while (ok && offset < samples.size) {
            if (!isActiveAndReady()) {
                ok = false
            } else {
                val toWrite = minOf(WRITE_SLICE_SAMPLES, samples.size - offset)
                val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                when {
                    written > 0 -> {
                        offset += written
                        onFramesWritten((written / trackChannels.coerceAtLeast(1)).toLong())
                        onEnsureStarted(false)
                    }
                    written == 0 -> {
                        onEnsureStarted(true)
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

    fun registerNoisyReceiver(
        context: android.content.Context,
        receiver: android.content.BroadcastReceiver,
    ): Boolean = runCatching {
        androidx.core.content.ContextCompat.registerReceiver(
            context,
            receiver,
            android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        true
    }.getOrDefault(false)

    fun unregisterNoisyReceiver(
        context: android.content.Context,
        receiver: android.content.BroadcastReceiver,
    ) {
        runCatching { context.unregisterReceiver(receiver) }
    }
}

internal data class ChunkFrameSpan(
    val chunkKey: String,
    val source: AudioChunkSource,
    val startFrame: Long,
    @Volatile var endFrame: Long = Long.MAX_VALUE,
    @Volatile var estimatedDurationMs: Long = 0L,
    @Volatile var seekBaseMs: Long = 0L,
)

internal class WorkerSession(
    val gen: Long,
    @Volatile var track: AudioTrack? = null,
    @Volatile var detachedForWorkerRelease: Boolean = false,
)

internal class ChunkPcmSink(
    private val isActive: () -> Boolean,
    private val ensureTrack: (srcRate: Int, srcChannels: Int) -> AudioTrack?,
    private val currentTrack: () -> AudioTrack?,
    private val sampleRate: () -> Int,
    private val channels: () -> Int,
    private val writePcm: (track: AudioTrack, samples: ShortArray) -> Boolean,
) {
    private var seenActiveAudio = false
    private var tailHold: ShortArray? = null

    fun emit(rawPcm: ShortArray, srcRate: Int, srcChannels: Int): Boolean {
        if (rawPcm.isEmpty() || !isActive()) return isActive()
        val track = ensureTrack(srcRate, srcChannels) ?: return false
        val targetRate = sampleRate()
        val targetChannels = channels()
        val adapted = PcmBoundaryProcessor.convertFormat(
            rawPcm, srcRate, srcChannels, targetRate, targetChannels,
        )
        if (adapted.isEmpty()) return true

        val processed = if (!seenActiveAudio) {
            val trimmed = PcmBoundaryProcessor.trimLeadingSilence(
                adapted,
                targetChannels,
                targetRate,
                maxKeepMs = BookAudioTrackHelper.KEEP_LEADING_SILENCE_MS,
                threshold = BookAudioTrackHelper.SILENCE_THRESHOLD,
            )
            if (trimmed.isEmpty()) return true
            seenActiveAudio = true
            PcmBoundaryProcessor.applyFadeIn(
                trimmed, targetChannels, targetRate, fadeMs = BookAudioTrackHelper.EDGE_FADE_MS,
            )
            trimmed
        } else {
            adapted
        }

        val holdTargetSamples = (
            (targetRate.toLong() * BookAudioTrackHelper.TAIL_HOLD_MS) /
                BookAudioTrackHelper.MILLIS_PER_SECOND
            ).toInt() * targetChannels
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
            writePcm(track, toFlush)
        } else {
            tailHold = combined
            true
        }
    }

    fun finish() {
        val remaining = tailHold ?: return
        tailHold = null
        if (!isActive()) return
        val track = currentTrack() ?: return
        val targetRate = sampleRate()
        val targetChannels = channels()
        val trimmed = PcmBoundaryProcessor.trimTrailingSilence(
            remaining,
            targetChannels,
            targetRate,
            maxKeepMs = BookAudioTrackHelper.KEEP_TRAILING_SILENCE_MS,
            threshold = BookAudioTrackHelper.SILENCE_THRESHOLD,
        )
        if (trimmed.isNotEmpty()) {
            PcmBoundaryProcessor.applyFadeOut(
                trimmed, targetChannels, targetRate, fadeMs = BookAudioTrackHelper.EDGE_FADE_MS,
            )
            writePcm(track, trimmed)
        }
    }
}
