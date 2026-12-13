package app.mbrowser.engine.sts

import app.mbrowser.engine.book.TtsEndpointConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class SpeechPipelineTest {
    private fun tone(n: Int) = FloatArray(n) { (.25 * sin(2 * PI * 240 * it / RATE)).toFloat() }
    private val endpoint = TtsEndpointConfig("fixture", "http://localhost", "", "voice")
    private val cloud = StsCloud(endpoint, endpoint, "voice instructions")

    @Test
    fun networkBoundarySendsPcmOnlyForExplicitAudioMode() {
        val batch = listOf(Phrase(0, tone(RATE)))
        val hybrid = CloudSpeech(cloud, StsOptions(mode = StsMode.HYBRID))
        val text = hybrid.payload(batch, listOf("hello")).toString()
        assertTrue(text.contains("hello"))
        assertFalse(text.contains("input_audio"))
        assertFalse(text.contains("wav"))
        assertThrows(IllegalArgumentException::class.java) { hybrid.payload(batch, null) }
        assertThrows(IllegalArgumentException::class.java) { CloudSpeech(cloud, StsOptions()).payload(batch, null) }
        val audio = CloudSpeech(cloud, StsOptions(mode = StsMode.CLOUD)).payload(batch, null)
        val parts = audio.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        val encoded = parts.getJSONObject(1).getJSONObject("input_audio").getString("data")
        val wav = ByteBuffer.wrap(Base64.getDecoder().decode(encoded)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000, wav.getInt(24))
        assertEquals(32000, wav.getInt(40))
        assertEquals(32044, wav.limit())
    }

    @Test
    fun streamingReplyReordersAndRejectsWrongIdsAndMismatchedSpeech() = runBlocking {
        val segments = """{"segments":[{"id":1,"is_speech":false},{"id":0,"is_speech":true,"subtitle_text":"Привет","tts_text":"other"}]}"""
        val sse = segments.chunked(7).joinToString("") { """data: {"choices":[{"delta":{"content":${JSONObject.quote(it)}}}]}""" + "\n\n" }
        assertEquals(listOf(Line("Привет", "Привет"), null), parseTranslation(sse.byteInputStream(), 2))
        val bad = segments.replace("\"id\":1", "\"id\":0")
        val reply = """{"choices":[{"message":{"content":${JSONObject.quote(bad)}}}]}"""
        assertTrue(runCatching { parseTranslation(reply.byteInputStream(), 2) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { parseTranslation(sse.byteInputStream(), 1) }.isFailure)
    }

    @Test
    fun speechWindowsHaveSilenceGuardAndBoundedStretch() {
        val silence = FloatArray(RATE)
        val mono = silence + tone(RATE) + silence + tone(RATE) + silence
        val spans = detectSpeech(mono)
        assertTrue(detectSpeech(silence).isEmpty())
        assertEquals(2, spans.size)
        assertTrue(spans.first().offset in 14000..16000)
        assertTrue(spans.last().offset in 45000..48000)
        val raw = silence + tone(3 * RATE) + silence
        val clip = SpeechTiming.fit(raw, Phrase(0, tone(RATE * 2)), 45000, 0, "Реплика")
        assertTrue(clip.end in 43000..44000)
        assertTrue(energy(clip.pcm) in .13f.. .16f)
        assertEquals(0f, clip.pcm.first(), 0f)
        assertEquals(0f, clip.pcm.last(), 0f)
        val next = SpeechTiming.fit(tone(RATE), spans.first(), null, clip.end, "Продолжение")
        assertEquals(clip.end, next.offset)
    }

    @Test
    fun duckingPreservesStereoOutsideSpeechAndAvoidsClipping() {
        val original = ShortArray(RATE * 6) { 20000 }
        val window = AudioWindow(0, original, RATE, 2)
        val mixed = mix(window, listOf(Dub(RATE, FloatArray(RATE), "")), false)
        assertEquals(20000, mixed.first().toInt())
        assertEquals(20000, mixed.last().toInt())
        assertTrue(mixed[RATE * 3] in 3100..3200)
        assertEquals(0, mix(window, listOf(Dub(RATE, FloatArray(RATE), "")), true)[RATE * 3].toInt())
        assertEquals(Short.MAX_VALUE, mix(window, listOf(Dub(RATE, FloatArray(RATE) { 1f }, "")), false)[RATE * 3])
        assertEquals(20000, original[RATE * 3].toInt())
    }

    @Test
    fun pipelineKeepsPlaybackOrderAndSuppressesSilentRequests() = runBlocking {
        val requests = mutableListOf<Int>()
        val engine = object : DubbingEngine {
            override suspend fun translate(phrases: List<Phrase>): List<Line> {
                val n = requests.size
                requests += phrases.size
                if (n == 0) delay(50)
                return phrases.map { Line("$n", "$n") }
            }
            override suspend fun speak(line: Line) = tone(4000)
        }
        val audio = tone(RATE).map { it.toPcm() }.toShortArray()
        val stream = flowOf(
            AudioWindow(0, audio, RATE, 1), AudioWindow(1000, ShortArray(RATE), RATE, 1),
            AudioWindow(2000, audio, RATE, 1),
        )
        val results = mutableListOf<String>()
        StsPipeline(engine).run(stream) { w, clips -> results += "${w.startMs}-${clips.firstOrNull()?.text}" }
        assertEquals(listOf("0-0", "1000-null", "2000-1"), results)
        assertEquals(listOf(1, 1), requests)
    }

    @Test
    fun quietCutsDontDropSamplesAndAttackNeverOverwritesPreviousSpeech() {
        val samples = ShortArray(RATE * 4) { 5000 }
        assertEquals(samples.size, speechBoundary(samples, RATE, 1))
        samples.fill(0, RATE * 3, RATE * 3 + 4000)
        val split = speechBoundary(samples, RATE, 1)
        assertTrue(split in RATE * 3 until RATE * 3 + 4000)
        val adjacent = listOf(Dub(0, FloatArray(RATE) { .5f }, "One"), Dub(RATE, FloatArray(RATE) { -.4f }, "Two"))
        val mixed = mix(AudioWindow(0, samples, RATE, 1), adjacent, false)
        assertTrue(mixed[RATE - 2] > 16000)
        assertTrue(mixed[RATE] < -10000)
    }

    @Test
    fun overflowRetainsUnfinishedVoiceAndNeverRepeatsTheSubtitle() = runBlocking {
        val engine = object : DubbingEngine {
            override suspend fun translate(phrases: List<Phrase>) = listOf(Line("One", "One"))
            override suspend fun speak(line: Line) = tone(RATE * 2)
        }
        val pcm = tone(RATE).map { it.toPcm() }.toShortArray()
        val pipeline = StsPipeline(engine)
        pipeline.run(flowOf(AudioWindow(0, pcm, RATE, 1))) { _, clips ->
            assertEquals("One", clips.single().text)
        }
        val tail = pipeline.remaining().single()
        assertTrue(tail.end > 0)
        assertEquals("", tail.text)
        assertEquals(-RATE, tail.offset)
    }

    @Test
    fun senseVoicePreprocessingAndCtcRespectModelContract() {
        val meta = mapOf(
            "neg_mean" to List(560) { "0" }.joinToString(","), "inv_stddev" to List(560) { "1" }.joinToString(","),
            "lfr_window_size" to "7", "lfr_window_shift" to "6",
        )
        val frames = SenseVoiceFeatures(meta).extract(tone(RATE))
        assertEquals(17, frames.size)
        assertEquals(560, frames[0].size)
        // 240 Hz at -12 dBFS, checked against a reference Kaldi-style log-Mel transform.
        assertEquals(10.8583f, frames[0][0], .01f)
        assertEquals(22.6192f, frames[0][8], .01f)
        assertEquals(11.0892f, frames[12][510], .01f)
        assertTrue(frames.all { row -> row.all { it.isFinite() } && row.any { abs(it) > 1 } })
        val logits = FloatBuffer.wrap(floatArrayOf(0f, 1f, 0f, 2f, 3f, 1f, 0f, 3f))
        assertEquals("aa", decodeCtc(logits, 2, mapOf(1 to "a")))
        val ipa = russianPhones("Привет 12")
        assertTrue(ipa.contains("prʲivʲˈet"))
        assertTrue(ipa.contains("ˈ"))
        assertFalse(ipa.any { it.isDigit() })
    }

    @Test
    fun parserAcceptsMultilineWrappedJsonAndSkipsBlankAndSilentClips() = runBlocking {
        val raw = """
            Result:
            ```json
            {"segments":[{"id":0,"is_speech":true,"subtitle_text":""},{"id":1,"is_speech":true,"subtitle_text":"Первая\nстрока"}]}
            ```
        """.trimIndent()
        val reply = """{"choices":[{"message":{"content":${JSONObject.quote(raw)}}}]}"""
        assertEquals(listOf(null, Line("Первая строка", "Первая строка")), parseTranslation(reply.byteInputStream(), 2))

        val engine = object : DubbingEngine {
            override suspend fun translate(phrases: List<Phrase>) = listOf(Line("Пусто", "Пусто"), Line("Живой", "Живой"))
            override suspend fun speak(line: Line) = if (line.subtitle == "Пусто") FloatArray(0) else tone(RATE)
        }
        val pcm = (tone(RATE) + FloatArray(RATE) + tone(RATE)).map { it.toPcm() }.toShortArray()
        val texts = mutableListOf<String>()
        StsPipeline(engine).run(flowOf(AudioWindow(0, pcm, RATE, 1))) { _, clips ->
            texts += clips.map { it.text }
        }
        assertEquals(listOf("Живой"), texts)

        val openRouter = TtsEndpointConfig("or", " https://openrouter.ai/api/v1 ", " key ", "meta/muse-ember")
        val orSpeech = CloudSpeech(StsCloud(openRouter, openRouter, ""), StsOptions(mode = StsMode.HYBRID))
        val body = orSpeech.requestBody(listOf(Phrase(0, tone(RATE))), listOf("hi"), limitReasoning = true)
        assertEquals(64, body.getJSONObject("reasoning").getInt("max_tokens"))
        assertTrue(body.getJSONObject("reasoning").getBoolean("exclude"))
    }
}
