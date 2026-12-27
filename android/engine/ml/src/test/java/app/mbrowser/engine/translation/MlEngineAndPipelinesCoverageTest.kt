package app.mbrowser.engine.translation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.OcrWord
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
class MlEngineAndPipelinesCoverageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun memoryCache(): PageTranslationCache {
        val store = LinkedHashMap<String, ByteArray>()
        return PageTranslationCache(
            readDisk = { host, key -> store["$host|$key"] ?: ByteArray(0) },
            writeDisk = { host, key, _, bytes -> store["$host|$key"] = bytes },
        )
    }

    private class FakePagePipelineHost(
        app: Application,
        glossaryDir: java.io.File,
        override val cache: PageTranslationCache,
        override val translationEngine: TranslationEngine,
        override val settings: TranslationSettings = TranslationSettings(),
        override val concurrency: ConcurrencyAndCacheSettings = ConcurrencyAndCacheSettings(maxParallelAiRequests = 2),
        override val composeImages: Boolean = false,
        override val primaryVlm: AtlasVlmEndpoint? = null,
        override val llmModelJson: String? = null,
        override val incognito: Boolean = false,
    ) : PagePipelineHost {
        override val profileId = "default"
        override val tabId = "tab-1"
        override val documentId = "doc-1"
        override val documentUrl = "https://manga.example/series/chapter-1"
        override val sourceUrl = "https://manga.example/series/chapter-1"
        override val targetLanguage = "ru"
        override val documentLanguage = "en"
        override val models = TranslationModelStore(app)
        override val ocrManager = OcrEngineManager(app)
        override val glossaryCache = SeriesGlossaryCache(glossaryDir)
        override val fallbackVlm: AtlasVlmEndpoint? = null

        val domApplied = mutableListOf<TranslatedBlockResultDto>()
        val overlaysApplied = mutableListOf<List<ImageOverlayBlockDto>>()
        val swappedImages = mutableListOf<String>()
        val savedLogs = mutableListOf<AiRequestTelemetryDto>()
        var captureResult: CapturedPipelineImage? = null
        var completedCount = 0
        var failedCount = 0
        var cachedCount = 0

        override suspend fun captureImage(imageId: String, imageUrl: String): CapturedPipelineImage? = captureResult

        override suspend fun swapImage(capture: CapturedPipelineImage, dataUrl: String): Boolean {
            swappedImages += dataUrl
            return true
        }

        override suspend fun applyOverlays(capture: CapturedPipelineImage, blocks: List<ImageOverlayBlockDto>) {
            overlaysApplied += blocks
        }

        override suspend fun applyDomBatch(results: List<TranslatedBlockResultDto>) {
            domApplied += results
        }

        override fun saveLogs(logs: List<AiRequestTelemetryDto>) {
            savedLogs += logs
        }

        override fun onImageStage(
            job: ImageJobInput,
            stage: ImageTranslationStage,
            progress: Int,
            detail: String,
            total: Int,
        ) {
            if (stage == ImageTranslationStage.FAILED) failedCount++
        }

        override fun onImageCompleted(fromCache: Boolean, noText: Boolean, failed: Boolean, detail: String) {
            completedCount++
            if (fromCache) cachedCount++
        }

        override fun onTextProgress(progress: TranslationBatchProgress) {
            assertTrue(progress.totalBlocks >= 0)
        }
    }

    @Test
    fun translationEngineValidatesInputsTranslatesViaLlmAndServesCache() = runTest {
        val cache = memoryCache()
        var callCount = 0
        val engine = TranslationEngine(cache = cache) { reqJson ->
            callCount++
            val parsed = org.json.JSONObject(reqJson)
            val arr = parsed.getJSONArray("items")
            val out = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                TranslatedBlockResultDto(obj.getString("id"), "RU:${obj.getString("text")}")
            }
            TextTranslationBatchResponseDto(blocks = out)
        }
        val scope = cache.pageKey("default", "example.org", "https://example.org/p", "ru")
        val modelJson = """{"provider":"openai","baseUrl":"https://api.example/v1","modelId":"gpt-4o-mini","apiKey":"k"}"""
        val settings = TranslationSettings(nativeEngine = TranslationEngineKind.LLM)

        assertTrue(engine.translate(emptyList(), "ru", TranslationEngineKind.LLM, settings, scope, modelJson).blocks.isEmpty())

        val dup = listOf(TranslationBlock("b1", "A"), TranslationBlock("b1", "B"))
        assertTrue(runCatching { engine.translate(dup, "ru", TranslationEngineKind.LLM, settings, scope, modelJson) }.isFailure)
        assertTrue(runCatching {
            engine.translate(listOf(TranslationBlock("b1", "A")), "ru", TranslationEngineKind.LEGACY, settings, scope)
        }.isFailure)
        assertTrue(runCatching {
            engine.translate(
                listOf(TranslationBlock("b1", "A")),
                "ru",
                TranslationEngineKind.LLM,
                settings.copy(offlineOnly = true),
                scope,
                modelJson,
            )
        }.isFailure)
        assertTrue(runCatching {
            engine.translate(listOf(TranslationBlock("b1", "A")), "ru", TranslationEngineKind.LLM, settings, scope, null)
        }.isFailure)

        val blocks = listOf(TranslationBlock("b1", "Hello"), TranslationBlock("b2", "World"))
        val first = engine.translate(blocks, "ru", TranslationEngineKind.LLM, settings, scope, modelJson)
        assertEquals(2, first.blocks.size)
        assertEquals("RU:Hello", first.blocks.first { it.id == "b1" }.translatedText)
        val firstCalls = callCount
        assertTrue(firstCalls >= 1)

        val second = engine.translate(blocks, "ru", TranslationEngineKind.LLM, settings, scope, modelJson)
        assertEquals(firstCalls, callCount)
        assertTrue(second.allFromCache)

        assertEquals(
            TranslationOcr.PADDLE,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "en-US", hasPaddle = true),
        )
        assertEquals(
            TranslationOcr.ML_KIT,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "ru", hasPaddle = false),
        )
        assertEquals(
            TranslationOcr.MANGA,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "ja", hasPaddle = true),
        )
        assertTrue(TranslationStage.entries.all { it.label.isNotBlank() })
        assertTrue(ImageTranslationStage.entries.all { it.label.isNotBlank() })
        assertFalse(ImageTranslationStage.DONE.isInFlight)
        assertTrue(ImageTranslationStage.OCR.isInFlight)

        val prog = TranslationProgressState(
            active = true,
            stage = TranslationStage.TRANSLATING,
            totalTextBlocks = 10,
            completedTextBlocks = 5,
            totalTextBatches = 2,
            totalImages = 4,
            completedImages = 1,
            noTextImages = 1,
            activeImageWorkers = 1,
            inFlightImageProgressSum = 0.5f,
        )
        assertEquals(2, prog.processedImages)
        assertEquals(1, prog.queuedImages)
        assertEquals(0.5f, prog.textFraction!!, 0.001f)
        assertTrue(prog.imageFraction!! > 0.5f)
        assertTrue(prog.overallFraction!! in 0.5f..0.7f)
        assertTrue(prog.percent in 50..70)
        assertEquals(1f, prog.copy(stage = TranslationStage.READY).overallFraction!!, 0.001f)
    }

    @Test
    fun pageTranslationPipelinesCoverHybridAndOfflineEmptyFastPaths() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cache = memoryCache()
        val engine = TranslationEngine(cache = cache) { reqJson ->
            val arr = org.json.JSONObject(reqJson).getJSONArray("items")
            val out = (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                TranslatedBlockResultDto(obj.getString("id"), "TR:${obj.getString("text")}")
            }
            TextTranslationBatchResponseDto(blocks = out)
        }
        val modelJson = """{"provider":"openai","baseUrl":"https://api.example/v1","modelId":"gpt-4o-mini","apiKey":"k"}"""
        val glossaryDir = tmp.newFolder("gloss")

        val emptyHost = FakePagePipelineHost(app, glossaryDir, cache, engine)
        val emptyOff = PageTranslationPipelines.runOfflineDualGearPage(emptyHost, emptyList(), emptyList())
        assertEquals(0, emptyOff.cachedCount)

        val hybridDomHost = FakePagePipelineHost(
            app = app,
            glossaryDir = glossaryDir,
            cache = cache,
            translationEngine = engine,
            settings = TranslationSettings(useSeriesGlossary = true),
            primaryVlm = AtlasVlmEndpoint("gpt-4o-mini", "gpt-4o-mini", "https://api.example/v1", "k", "openai", Proxy.NO_PROXY),
            llmModelJson = modelJson,
            concurrency = ConcurrencyAndCacheSettings(maxParallelAiRequests = 2),
        )
        val domBlocks = listOf(
            DomBlockInput("d1", "Hello Naruto and Sakura", "en"),
            DomBlockInput("d2", "Hello Naruto and Sakura", "en"),
            DomBlockInput("d3", "Naruto smiled again", "en"),
        )
        PageTranslationPipelines.runHybridAtlasSomPage(hybridDomHost, domBlocks, emptyList())
        assertEquals(3, hybridDomHost.domApplied.size)
        assertTrue(hybridDomHost.domApplied.all { it.translatedText.startsWith("TR:") })

        val singleWorkerHybrid = FakePagePipelineHost(
            app = app,
            glossaryDir = glossaryDir,
            cache = cache,
            translationEngine = engine,
            primaryVlm = AtlasVlmEndpoint("gpt-4o-mini", "gpt-4o-mini", "https://api.example/v1", "k", "openai", Proxy.NO_PROXY),
            llmModelJson = modelJson,
            concurrency = ConcurrencyAndCacheSettings(maxParallelAiRequests = 1),
        )
        PageTranslationPipelines.runHybridAtlasSomPage(singleWorkerHybrid, listOf(DomBlockInput("d4", "Solo line")), emptyList())
        assertEquals(1, singleWorkerHybrid.domApplied.size)
    }

    @Test
    fun imageTranslationSlmHelpersAndPaddleVlLoopbackWork() = runTest {
        val tall = Bitmap.createBitmap(200, 500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val c = Canvas(tall)
        val p = Paint().apply { color = Color.BLACK }
        c.drawRect(20f, 40f, 180f, 100f, p)
        c.drawRect(20f, 380f, 180f, 440f, p)

        val regions = recognizeImageRegions(tall, "grp", "ja") {
            listOf(
                OcrLine(
                    text = "縦",
                    bounds = NormalizedRect(0.6f, 0.1f, 0.7f, 0.7f),
                    words = listOf(
                        OcrWord("a", NormalizedRect(0.1f, 0.1f, 0.3f, 0.2f)),
                        OcrWord("b", NormalizedRect(0.4f, 0.2f, 0.6f, 0.3f)),
                    ),
                ),
                OcrLine(
                    text = "縦",
                    bounds = NormalizedRect(0.6f, 0.1f, 0.7f, 0.7f),
                    words = emptyList(),
                    confidence = 0.9f,
                ),
                OcrLine(
                    text = "次",
                    bounds = NormalizedRect(0.2f, 0.1f, 0.3f, 0.7f),
                    words = emptyList(),
                ),
            )
        }
        assertTrue(regions.isNotEmpty())
        assertTrue(intersectionFraction(NormalizedRect(0f, 0f, 1f, 1f), NormalizedRect(0.5f, 0.5f, 1f, 1f)) > 0.9f)
        assertEquals(0f, intersectionFraction(NormalizedRect(0f, 0f, 0.2f, 0.2f), NormalizedRect(0.8f, 0.8f, 1f, 1f)), 0.001f)

        val clean = prepareCleanCanvas(tall, regions.take(1), TranslationRetouch.FILL, incognito = false)
        clean.spillToDisk()
        val rendered = typesetOntoCleanCanvas(clean, regions.take(1), mapOf(regions.first().block.id to "Перевод строки"))
        assertNotNull(encodeWebTranslationBitmap(rendered))
        rendered.recycle()
        clean.close()

        val composed = composeTranslationImage(
            tall,
            listOf(ImageTextRegion(TranslationBlock("x", "Hi", "en"), NormalizedRect(0.1f, 0.1f, 0.5f, 0.25f), angle = 10f)),
            mapOf("x" to "Привет мир"),
            TranslationRetouch.OVERLAY,
        )
        assertNotNull(composed)
        composed.recycle()

        val slmRaw = """
            [0] Первая
            [1] Вторая
            bad line
            [9] Skip
        """.trimIndent()
        val parsedSlm = parseNumberedSlmOutput(slmRaw, expectedCount = 2)
        assertEquals(mapOf(0 to "Первая", 1 to "Вторая"), parsedSlm)
        val emptySlm = LocalSlmTranslator.polishWithHyMt2(emptyList(), "ru", tmp.newFile("m.gguf"))
        assertTrue(emptySlm.texts.isEmpty())

        assertTrue(runCatching { paddleVlOcr(tall, "  ", Proxy.NO_PROXY) }.isFailure)
        assertTrue(runCatching { paddleVlOcr(tall, "ftp://evil.example", Proxy.NO_PROXY) }.isFailure)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/layout-parsing") { ex ->
            val body = """
                {
                  "result": {
                    "layoutParsingResults": [{
                      "prunedResult": {
                        "parsing_res_list": [
                          {"block_label":"text","block_content":"Hello OCR","block_bbox":[10,20,100,60]},
                          {"block_label":"image","block_content":"skip","block_bbox":[0,0,50,50]}
                        ]
                      }
                    }]
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/fail/layout-parsing") { ex ->
            ex.sendResponseHeaders(500, 0)
            ex.responseBody.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val ocrLines = paddleVlOcr(tall, base, Proxy.NO_PROXY)
            assertEquals(1, ocrLines.size)
            assertEquals("Hello OCR", ocrLines.single().text)
            assertTrue(runCatching { paddleVlOcr(tall, "$base/fail", Proxy.NO_PROXY) }.isFailure)
        } finally {
            server.stop(0)
        }
        val bos = ByteArrayOutputStream()
        tall.compress(Bitmap.CompressFormat.PNG, 100, bos)
        assertNotNull(decodeOcrBitmap(bos.toByteArray(), 640))
        tall.recycle()
    }
}
