package app.mbrowser.engine.sts

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import app.mbrowser.engine.translation.TranslationModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class SpeechTranscriptionAndG2pTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun kotlinG2pFallbackVerbalizesNumbersAndPlacesStressMarks() {
        val ipa = kotlinRussianPhonesFallback("Привет 12 и 2026")
        assertTrue(ipa.contains("prʲivʲˈet"))
        assertTrue(ipa.contains("ˈ"))
        assertFalse(ipa.any { it.isDigit() })
        val devoiced = kotlinRussianPhonesFallback("дуб")
        assertTrue(devoiced.endsWith("p"))
    }

    @Test
    fun transcriptDeduplicatorMergesOverlappingBoundariesCleanly() {
        var cues = emptyList<TranscriptCue>()
        cues = TranscriptDeduplicator.merge(cues, TranscriptCue(0L, 4_000L, "Привет, как твои дела"))
        cues = TranscriptDeduplicator.merge(cues, TranscriptCue(3_200L, 6_000L, "твои дела сегодня утром?"))
        assertEquals(2, cues.size)
        assertEquals("сегодня утром?", cues[1].text)

        // Pure duplicate within overlap extends end timestamp instead of repeating.
        cues = TranscriptDeduplicator.merge(cues, TranscriptCue(5_600L, 7_100L, "сегодня утром?"))
        assertEquals(2, cues.size)
        assertEquals(7_100L, cues[1].endMs)
    }

    @Test
    fun transcriptFormatterEmitsSrtAndMarkdown() {
        val cues = listOf(
            TranscriptCue(500L, 3_250L, "Первая фраза.", "ru"),
            TranscriptCue(65_000L, 68_000L, "Вторая минута.", "ru"),
        )
        val srt = TranscriptFormatter.toSrt(cues)
        assertTrue(srt.contains("00:00:00,500 --> 00:00:03,250"))
        assertTrue(srt.contains("00:01:05,000 --> 00:01:08,000"))

        val md = TranscriptFormatter.toMarkdown("Лекция", cues, "en")
        assertTrue(md.startsWith("# Лекция"))
        assertTrue(md.contains("Language: `en`"))
        assertTrue(md.contains("**[01:05]** Вторая минута."))
    }

    @Test
    fun windowBufferRetainsOverlapAndComputesExactTimestamps() {
        val wb = WindowBuffer(seekMs = 0L, overlapMs = 1_500L)
        val format = MediaFormat.createAudioFormat("audio/raw", 16_000, 1).apply {
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }
        wb.configure(format)

        // Feed 4 seconds + 100 samples to trigger first window rollover (FIRST_SECONDS = 4s).
        val totalSamples = 4 * 16_000 + 100
        val raw = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(totalSamples) { idx -> raw.putShort((idx % 1000).toShort()) }
        val info = MediaCodec.BufferInfo().apply { set(0, totalSamples * 2, 0L, 0) }

        val first = wb.append(raw, info)
        assertTrue(first != null)
        assertEquals(0L, first!!.startMs)
        assertEquals(4_000L, first.durationMs)

        val tail = wb.finish()
        assertTrue(tail != null)
        // Next window must start 1.5s earlier due to overlap: 4000 - 1500 = 2500ms.
        assertEquals(2_500L, tail!!.startMs)
    }

    @Test
    fun transcribeOnlyModeAllowsAutoLanguageAndSkipsMarianAndPiper() {
        val store = TranslationModelStore(RuntimeEnvironment.getApplication())
        val models = SpeechModels(store, StsOptions(mode = StsMode.TRANSCRIBE_ONLY, source = "auto"), null)
        val failure = runCatching { models.prepareTranscriber() }.exceptionOrNull()
        assertTrue(failure != null)
        val msg = failure?.message.orEmpty()
        assertFalse(msg.contains("marian", ignoreCase = true))
        assertFalse(msg.contains("dmitri", ignoreCase = true))
    }
}
