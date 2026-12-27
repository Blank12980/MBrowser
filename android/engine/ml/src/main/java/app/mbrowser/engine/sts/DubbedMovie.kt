package app.mbrowser.engine.sts

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.SystemClock
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Encode only the mix. Pass compressed source samples to the muxer with their original timestamps.
internal class DubbedMovie(private val output: File, private val options: StsOptions) : Closeable {
    private val extractor = MediaExtractor()
    private val sourceTracks = mutableMapOf<Int, Int>()
    private val info = MediaCodec.BufferInfo()
    private var packet = ByteBuffer.allocateDirect(INITIAL_PACKET)
    private var muxer: MediaMuxer? = null
    private var encoder: MediaCodec? = null
    private var audioTrack = -1
    private var startUs = 0L
    private var frames = 0L
    private var rate = 0
    private var channels = 0
    private var lastAudioPtsUs = -1L
    private val lastSourcePtsByTrack = mutableMapOf<Int, Long>()
    private var done = false

    fun open(source: SpeechMedia.Document): Long {
        source.bind(extractor)
        val id = checkNotNull(extractor.track("audio/")) {
            mlStr(R.string.ml_media_no_audio_track, "No audio track found")
        }
        val audio = extractor.getTrackFormat(id)
        val video = extractor.track("video/")
        val writer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = writer
        if (video != null) {
            val format = extractor.getTrackFormat(video)
            if (format.containsKey(MediaFormat.KEY_ROTATION)) writer.setOrientationHint(format.getInteger(MediaFormat.KEY_ROTATION))
            sourceTracks[video] = addTrackOrThrow(
                writer,
                format,
                mlStr(R.string.ml_mp4_bad_video_codec, "Video codec is incompatible with MP4 export"),
            )
            extractor.selectTrack(video)
        }
        return if (audio.containsKey(MediaFormat.KEY_DURATION)) audio.getLong(MediaFormat.KEY_DURATION) / US_PER_MS else 0L
    }

    private fun start(window: AudioWindow): MediaCodec {
        rate = window.rate
        channels = window.channels
        startUs = window.startMs * US_PER_MS
        val type = MediaFormat.MIMETYPE_AUDIO_AAC
        val format = MediaFormat.createAudioFormat(type, rate, channels)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, minOf(BIT_RATE, rate * channels * BITS_PER_SAMPLE))
        return MediaCodec.createEncoderByType(type).also {
            encoder = it
            it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            it.start()
        }
    }

    suspend fun write(window: AudioWindow, clips: List<Dub>) {
        val codec = encoder ?: start(window)
        val pcm = mix(window, clips, options.reduceCenter)
        var offset = 0
        var last = SystemClock.elapsedRealtime()
        while (offset < pcm.size) {
            currentCoroutineContext().ensureActive()
            check(SystemClock.elapsedRealtime() - last < STALL_MS) {
                mlStr(R.string.ml_mp4_encoder_stall, "Encoder stopped responding")
            }
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) {
                val input = checkNotNull(codec.getInputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val n = minOf(input.remaining(), pcm.size - offset) / channels * channels
                check(n > 0)
                input.put(pcm, offset, n)
                codec.queueInputBuffer(index, 0, n * Short.SIZE_BYTES, timestamp(), 0)
                frames += n / channels
                offset += n
                last = SystemClock.elapsedRealtime()
            }
            drain(codec, 0)
        }
        if (audioTrack >= 0) copyUntil(timestamp())
    }

    private fun timestamp() = startUs + frames * US_PER_SEC / rate

    private fun beginMuxing(codec: MediaCodec) {
        val writer = checkNotNull(muxer)
        audioTrack = writer.addTrack(codec.outputFormat)
        if (options.keepOriginal) {
            val id = checkNotNull(extractor.track("audio/"))
            val format = extractor.getTrackFormat(id)
            sourceTracks[id] = addTrackOrThrow(
                writer,
                format,
                mlStr(
                    R.string.ml_mp4_bad_orig_audio,
                    "Original audio track is incompatible with MP4. Disable Keep original track",
                ),
            )
            extractor.selectTrack(id)
        }
        writer.start()
    }

    private fun addTrackOrThrow(writer: MediaMuxer, format: MediaFormat, message: String): Int = try {
        writer.addTrack(format)
    } catch (e: IllegalArgumentException) {
        throw IllegalStateException(message, e)
    } catch (e: IllegalStateException) {
        throw IllegalStateException(message, e)
    }

    private fun drain(codec: MediaCodec, wait: Long) {
        var nextWait = wait
        while (true) {
            val index = codec.dequeueOutputBuffer(info, nextWait)
            nextWait = 0L
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                beginMuxing(codec)
                continue
            }
            if (index < 0) return
            try {
                val hasAudioData = info.size > 0 &&
                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                    audioTrack >= 0
                if (hasAudioData) {
                    val pts = maxOf(lastAudioPtsUs + 1L, info.presentationTimeUs.coerceAtLeast(0L))
                    info.presentationTimeUs = pts
                    lastAudioPtsUs = pts
                    checkNotNull(muxer).writeSampleData(audioTrack, checkNotNull(codec.getOutputBuffer(index)), info)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    done = true
                    return
                }
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
        }
    }

    private suspend fun copyUntil(endUs: Long) {
        while (extractor.sampleTrackIndex >= 0 && extractor.sampleTime < endUs) {
            currentCoroutineContext().ensureActive()
            val trackIndex = extractor.sampleTrackIndex
            val id = sourceTracks[trackIndex] ?: run {
                extractor.advance()
                continue
            }
            check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
                mlStr(R.string.ml_track_protected, "Protected track")
            }
            val n = readSampleResizing()
            check(n >= 0) { mlStr(R.string.ml_track_corrupt, "Corrupted track") }
            val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            val rawPts = extractor.sampleTime.coerceAtLeast(0L)
            val prevPts = lastSourcePtsByTrack[id] ?: -1L
            val monoPts = maxOf(prevPts + 1L, rawPts)
            lastSourcePtsByTrack[id] = monoPts
            info.set(0, n, monoPts, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            checkNotNull(muxer).writeSampleData(id, packet, info)
            extractor.advance()
        }
    }

    private fun readSampleResizing(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val sampleSize = extractor.sampleSize
            if (sampleSize > packet.capacity()) growPacketBuffer(sampleSize)
        }
        while (true) {
            packet.clear()
            val n = try {
                extractor.readSampleData(packet, 0)
            } catch (tooSmall: IllegalArgumentException) {
                if (packet.capacity() >= MAX_PACKET_BYTES) throw tooSmall
                growPacketBuffer(packet.capacity().toLong() * 2L)
                continue
            }
            if (n >= packet.capacity() && packet.capacity() < MAX_PACKET_BYTES) {
                growPacketBuffer(packet.capacity().toLong() * 2L)
            } else {
                return n
            }
        }
    }

    private fun growPacketBuffer(requiredBytes: Long) {
        check(requiredBytes <= MAX_PACKET_BYTES) { mlStr(R.string.ml_track_corrupt, "Corrupted track") }
        var newCapacity = packet.capacity().toLong()
        while (newCapacity < requiredBytes) newCapacity *= 2L
        packet = ByteBuffer.allocateDirect(minOf(newCapacity, MAX_PACKET_BYTES.toLong()).toInt())
    }

    suspend fun finish() {
        val codec = checkNotNull(encoder) { mlStr(R.string.ml_track_empty, "Empty audio track") }
        val start = SystemClock.elapsedRealtime()
        var queued = false
        while (!done) {
            currentCoroutineContext().ensureActive()
            check(SystemClock.elapsedRealtime() - start < STALL_MS) {
                mlStr(R.string.ml_mp4_finish_err, "Failed to finalize MP4 output")
            }
            if (!queued) {
                val index = codec.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, timestamp(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queued = true
                }
            }
            drain(codec, WAIT_US)
        }
        copyUntil(Long.MAX_VALUE)
        checkNotNull(muxer).stop()
    }

    override fun close() {
        runCatching { encoder?.release() }
        runCatching { extractor.release() }
        runCatching { muxer?.release() }
    }

    private companion object {
        const val BIT_RATE = 160_000
        const val BITS_PER_SAMPLE = 4
        const val INITIAL_PACKET = 8 * 1024 * 1024
        const val MAX_PACKET_BYTES = 64 * 1024 * 1024
    }
}
