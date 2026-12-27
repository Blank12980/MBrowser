package app.mbrowser.engine.sts

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val US_PER_SEC = 1_000_000L
internal const val US_PER_MS = 1000L
internal const val WAIT_US = 10_000L
internal const val STALL_MS = 30_000L
private const val VOICE_LIMIT = 30 * RATE * Short.SIZE_BYTES
private const val FIRST_SECONDS = 4
private const val WINDOW_SECONDS = 10
private const val MAX_RATE = 96_000

sealed interface SpeechMedia {
    class Document(val context: Context, val uri: Uri) : SpeechMedia
    class Web(val data: MediaDataSource) : SpeechMedia
    class LivePcm(val chunks: Flow<AudioWindow>) : SpeechMedia
}

internal fun SpeechMedia.bind(extractor: MediaExtractor) {
    when (this) {
        is SpeechMedia.Document -> {
            require(uri.scheme == "content") {
                mlStr(R.string.ml_media_pick_file, "Select a file using the system file picker")
            }
            extractor.setDataSource(context, uri, null)
        }
        is SpeechMedia.Web -> extractor.setDataSource(data)
        is SpeechMedia.LivePcm -> error("LivePcm does not use MediaExtractor")
    }
}

internal fun MediaExtractor.track(prefix: String): Int? = (0 until trackCount).firstOrNull {
    getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
}

internal suspend fun decodeVoice(data: MediaDataSource): FloatArray {
    val buffer = ByteArrayOutputStream()
    decode(SpeechMedia.Web(data)).collect { window ->
        val bytes = pcmBytes(window.mono())
        check(buffer.size() + bytes.size <= VOICE_LIMIT) {
            mlStr(R.string.ml_tts_too_long, "TTS response too long")
        }
        buffer.write(bytes)
    }
    val pcm = ByteBuffer.wrap(buffer.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return FloatArray(pcm.remaining()) { pcm.get() / FULL_SCALE }
}

internal fun decode(source: SpeechMedia, startMs: Long = 0, overlapMs: Long = 0L): Flow<AudioWindow> = flow {
    if (source is SpeechMedia.LivePcm) {
        source.chunks.collect { emit(it) }
        return@flow
    }
    val extractor = MediaExtractor()
    try {
        source.bind(extractor)
        val track = checkNotNull(extractor.track("audio/")) {
            mlStr(R.string.ml_media_no_avail_audio, "No available audio track")
        }
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        if (startMs > 0) extractor.seekTo(startMs * US_PER_MS, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            val windows = WindowBuffer(startMs, overlapMs)
            pump(extractor, decoder, windows) { emit(it) }
            windows.finish()?.let { emit(it) }
        } finally {
            decoder.release()
        }
    } finally {
        extractor.release()
    }
}

private suspend fun pump(
    extractor: MediaExtractor,
    codec: MediaCodec,
    windows: WindowBuffer,
    output: suspend (AudioWindow) -> Unit,
) {
    val info = MediaCodec.BufferInfo()
    var eof = false
    var last = SystemClock.elapsedRealtime()
    while (true) {
        currentCoroutineContext().ensureActive()
        check(SystemClock.elapsedRealtime() - last < STALL_MS) {
            mlStr(R.string.ml_media_decoder_stall, "Decoder stopped responding")
        }
        if (!eof) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) {
                val (reachedEof, fedBytes) = feed(extractor, codec, index)
                eof = reachedEof
                if (eof || fedBytes > 0) last = SystemClock.elapsedRealtime()
            }
        }
        val index = codec.dequeueOutputBuffer(info, if (eof) WAIT_US else 0)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) windows.configure(codec.outputFormat)
        if (index >= 0) {
            if (!windows.configured) windows.configure(codec.outputFormat)
            val complete = try {
                if (info.size > 0) windows.append(checkNotNull(codec.getOutputBuffer(index)), info) else null
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
            if (complete != null) output(complete)
            if (info.size > 0 || (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                last = SystemClock.elapsedRealtime()
            }
            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
        }
    }
}

private fun feed(extractor: MediaExtractor, codec: MediaCodec, index: Int): Pair<Boolean, Int> {
    val input = checkNotNull(codec.getInputBuffer(index))
    val n = extractor.readSampleData(input, 0)
    val eof = n < 0
    if (eof) {
        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    } else {
        check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
            mlStr(R.string.ml_track_protected, "Protected track")
        }
        codec.queueInputBuffer(index, 0, n, extractor.sampleTime.coerceAtLeast(0L), 0)
        extractor.advance()
    }
    return eof to n.coerceAtLeast(0)
}

internal class WindowBuffer(private val seekMs: Long, private val overlapMs: Long = 0L) {
    private var rate = 0
    val configured: Boolean get() = rate > 0
    private var channels = 0
    private var baseUs = -1L
    private var frames = 0L
    private var buffer = ShortArray(0)
    private var used = 0

    fun configure(format: MediaFormat) {
        val newRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val count = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        check(count in 1..2 && newRate in 8000..MAX_RATE) {
            mlStr(R.string.ml_media_audio_channels, "Mono or stereo track up to 96 kHz required")
        }
        check(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) {
            mlStr(R.string.ml_media_pcm16, "16-bit PCM required")
        }
        check(rate == 0 || (rate == newRate && count == channels)) {
            mlStr(R.string.ml_media_fmt_changed, "Audio format changed")
        }
        if (rate == 0) {
            rate = newRate
            channels = count
            buffer = ShortArray(FIRST_SECONDS * rate * channels)
        }
    }

    fun append(data: ByteBuffer, info: MediaCodec.BufferInfo): AudioWindow? {
        check(rate > 0)
        val safePtsUs = info.presentationTimeUs.coerceAtLeast(0L)
        val start = maxOf(seekMs * US_PER_MS, safePtsUs)
        data.position(info.offset.coerceIn(0, data.capacity()))
        data.limit((info.offset + info.size).coerceIn(data.position(), data.capacity()))
        val pcm = data.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val skip = ((start - safePtsUs) * rate / US_PER_SEC * channels).coerceAtLeast(0L)
        if (skip >= pcm.remaining()) return null
        if (baseUs < 0) baseUs = start
        pcm.position(skip.toInt())
        val n = minOf(pcm.remaining(), buffer.size - used)
        pcm.get(buffer, used, n)
        used += n
        if (used < buffer.size) return null
        return rollWindow(pcm)
    }

    private fun rollWindow(pcm: java.nio.ShortBuffer): AudioWindow? {
        val full = buffer
        used = if (overlapMs > 0L) full.size else speechBoundary(full, rate, channels)
        val overlapSamples = if (overlapMs > 0L) {
            val wantedFrames = (overlapMs * rate / US_PER_MS).toInt()
            minOf(wantedFrames * channels, used / 2)
        } else 0
        val tailRemaining = full.size - used + overlapSamples
        val result = finish()
        frames = maxOf(0L, frames - overlapSamples / channels)
        val nextCapacity = maxOf(WINDOW_SECONDS * rate * channels, tailRemaining + pcm.remaining())
        buffer = ShortArray(nextCapacity)
        full.copyInto(buffer, 0, full.size - tailRemaining)
        used = tailRemaining + pcm.remaining()
        pcm.get(buffer, tailRemaining, pcm.remaining())
        return result
    }

    fun finish(): AudioWindow? {
        if (used == 0) return null
        val time = (baseUs + frames * US_PER_SEC / rate) / US_PER_MS
        val samples = if (used == buffer.size) buffer else buffer.copyOf(used)
        frames += used / channels
        used = 0
        return AudioWindow(time, samples, rate, channels)
    }
}
