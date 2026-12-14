package app.mbrowser.engine.book

import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfNarrationAdapter
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.rust.AiRequestTelemetryDto
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class OfflinePiperNarrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mpegParserEstimatesExactWavFileDuration() {
        val wavFile = tempFolder.newFile("sample.wav")
        val wav = buildTestWavBytes(sampleRate = 22_050, durationSeconds = 2)
        wavFile.writeBytes(wav)
        val durationMs = MpegAudioFrameParser.estimateDurationMs(wavFile)
        assertEquals(2_000L, durationMs)
    }

    @Test
    fun orchestratorUsesLocalTtsSynthesizerAndPersistsWavChunk() = runBlocking {
        val wav = buildTestWavBytes(sampleRate = 22_050, durationSeconds = 2)
        val fakeSynth = object : LocalTtsSynthesizer {
            override fun voices() = listOf(
                LocalTtsVoiceInfo(LOCAL_PIPER_VOICE_DMITRI, "dmitri", "sts-dmitri", "Дмитрий", "ru", true),
            )
            override fun isVoiceReady(voiceKey: String) = true
            override suspend fun synthesizeWav(
                text: String,
                voiceKey: String,
                shouldCancel: () -> Boolean,
                onAudioChunk: (bytes: ByteArray, length: Int) -> Unit,
            ): Result<TtsSynthesisResult> {
                onAudioChunk(wav, wav.size)
                return Result.success(
                    TtsSynthesisResult(
                        audioBytes = wav,
                        mimeType = "audio/wav",
                        fileExtension = "wav",
                        telemetryLog = AiRequestTelemetryDto("id-1", 1L, "book_tts", "Piper", "dmitri", "TTS", "ok", "offline"),
                    ),
                )
            }
            override fun release() = Unit
        }
        val pipeline = ResolvedBookTtsPipeline(
            ttsModel = buildLocalPiperModelConfig(),
            ttsEndpoint = TtsEndpointConfig("Piper", "local://piper", "", "vits-piper-ru", voiceId = "dmitri", audioFormat = "wav"),
            llmEndpoint = null,
            skillName = "",
            skillContent = "",
            chunkMinChars = 50,
            chunkMaxChars = 400,
            localSynthesizer = fakeSynth,
            localVoiceKey = "dmitri",
        )
        val store = BookAudioChunkStore(tempFolder.newFolder("audio"))
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logs = mutableListOf<AiRequestTelemetryDto>()
        try {
            val orchestrator = BookTtsPipelineOrchestrator(
                bookId = "book-1",
                bookTitle = "Тест",
                chunkStore = store,
                ioScope = ioScope,
                onTelemetryLogs = { logs += it },
            )
            val plan = TtsChunkPlan(
                sectionIndex = 0,
                chunkIndex = 0,
                startParagraphIndex = 0,
                endParagraphIndex = 0,
                text = "Привет мир!",
                previousContext = "",
                textHash = "hash-0",
            )
            val saved = orchestrator.synthesizeToCache(plan, pipeline, useMarkup = false)
            assertTrue(saved.isSuccess)
            val (file, meta) = saved.getOrThrow()
            assertTrue(file.name.endsWith(".wav"))
            assertEquals(2_000L, meta.durationMs)
            assertEquals(1, logs.size)
            assertEquals("Piper", logs[0].provider)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun pdfNarrationAdapterBuildsPageSectionsFromTextLayer() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val pdfFile = tempFolder.newFile("sample.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage()
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Hello Chapter One")
                cs.endText()
            }
            val p2 = PDPage()
            doc.addPage(p2) // empty page skipped
            doc.save(pdfFile)
        }
        val src = LocalDocumentSource(name = "sample.pdf", path = pdfFile.absolutePath)
        val textSession = PdfTextExtractor.openSession(context, src)
        try {
            val doc = PdfNarrationAdapter.buildNarrationDocument("sample.pdf", src, textSession)
            assertEquals(1, doc.sections.size)
            assertEquals("Page 1", doc.sections[0].title)
            assertTrue(doc.sections[0].text.contains("Hello Chapter One"))
        } finally {
            textSession.close()
        }
    }

    private fun buildTestWavBytes(sampleRate: Int, durationSeconds: Int): ByteArray {
        val sampleCount = sampleRate * durationSeconds
        val dataSize = sampleCount * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        header.putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize)
        out.write(header.array())
        out.write(ByteArray(dataSize))
        return out.toByteArray()
    }
}
