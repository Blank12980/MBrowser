package app.mbrowser.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.content.FileProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.engine.sts.SpeechMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

@LargeTest
class SpeechProcessorDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun document(file: File) = SpeechMedia.Document(
        context, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
    )

    @Test
    fun wavToDubbedMp4WithTimedSubtitles() = runBlocking {
        withAudio { mp4, srt ->
            assertTrue(srt.readText().contains("00:00:00,000 --> 00:00:00,500\nПривет"))
            assertAac(mp4)
        }
    }

    @Test
    fun dubbedVideoKeepsVideoAndOptionalOriginalAacPackets() = runBlocking {
        withAudio { mp4, srt ->
            val input = File(mp4.parentFile, "${mp4.name}.video.mp4")
            val dubbed = File(mp4.parentFile, "${mp4.name}.dubbed.mp4")
            try {
                makeVideo(mp4, input)
                SpeechFixture.process(context, keepOriginal = true) { processor ->
                    processor.export(document(input), dubbed, srt) {}
                }
                val video = packets(input, 0, MediaFormat.MIMETYPE_VIDEO_AVC)
                val sound = packets(input, 1, MediaFormat.MIMETYPE_AUDIO_AAC)
                assertEquals(video, packets(dubbed, 0, MediaFormat.MIMETYPE_VIDEO_AVC))
                assertEquals(sound, packets(dubbed, 2, MediaFormat.MIMETYPE_AUDIO_AAC))
                assertNotEquals(sound, packets(dubbed, 1, MediaFormat.MIMETYPE_AUDIO_AAC))
            } finally {
                input.delete()
                dubbed.delete()
            }
        }
    }

    private suspend fun withAudio(check: suspend (File, File) -> Unit) {
        val shared = File(context.cacheDir, "shared").apply { mkdirs() }
        val src = File(shared, "sample-${UUID.randomUUID()}.wav")
        val mp4 = File(shared, "${src.name}.mp4")
        val srt = File(shared, "${src.name}.srt")
        try {
            src.writeBytes(SpeechFixture.tone(320, 16000))
            SpeechFixture.process(context) { processor ->
                var count = 0
                processor.export(document(src), mp4, srt) { count = it.phrases }
                assertEquals(1, count)
            }
            check(mp4, srt)
        } finally {
            src.delete()
            mp4.delete()
            srt.delete()
        }
    }

    // x264 baseline SPS, PPS and a black 64x64 IDR generated from the FFmpeg color source.
    private fun makeVideo(audio: File, movie: File) {
        fun nal(hex: String) = ByteBuffer.wrap(("00000001" + hex).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 64, 64)
        format.setByteBuffer("csd-0", nal("6742c00ada109b011000000300100000030140f1226a"))
        format.setByteBuffer("csd-1", nal("68ce0fc8"))
        val black = nal("6588843a2628000902c9c9c9d75d75d75d75d75d75e0")
        val muxer = MediaMuxer(movie.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val source = MediaExtractor()
        try {
            source.setDataSource(audio.absolutePath)
            source.selectTrack(0)
            val video = muxer.addTrack(format)
            val sound = muxer.addTrack(source.getTrackFormat(0))
            val info = MediaCodec.BufferInfo()
            muxer.start()
            repeat(10) {
                info.set(0, black.capacity(), it * 100_000L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(video, black, info)
            }
            val packet = ByteBuffer.allocate(8192)
            while (source.sampleTime >= 0) {
                packet.clear()
                info.set(0, source.readSampleData(packet, 0), source.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(sound, packet, info)
                source.advance()
            }
            muxer.stop()
        } finally {
            source.release()
            muxer.release()
        }
    }

    private fun packets(file: File, track: Int, mime: String): List<Byte> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            assertEquals(mime, extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(track)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteBuffer.allocate(8192)
            var count = 0
            while (extractor.sampleTime >= 0) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                digest.update(buffer.array(), 0, size)
                count++
                extractor.advance()
            }
            assertTrue(count >= 10)
            return digest.digest().toList()
        } finally {
            extractor.release()
        }
    }

    private fun assertAac(file: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, format.getString(MediaFormat.KEY_MIME))
            assertTrue(format.getLong(MediaFormat.KEY_DURATION) in 900_000..1_200_000)
            extractor.selectTrack(0)
            assertTrue(extractor.readSampleData(ByteBuffer.allocate(8192), 0) > 0)
        } finally {
            extractor.release()
        }
    }
}
