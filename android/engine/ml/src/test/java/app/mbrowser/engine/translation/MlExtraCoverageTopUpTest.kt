package app.mbrowser.engine.translation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.OcrModelStore
import app.mbrowser.engine.ocr.PaddleOnnxOcrEngine
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.sts.SpeechMedia
import app.mbrowser.engine.sts.bind
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class MlExtraCoverageTopUpTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun fastVisionHelpersDeduplicateMapAndCollectHints() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val paddle = PaddleOnnxOcrEngine(OcrModelStore(ctx))
        val tile = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val detections = listOf(
            ComicDetection(NormalizedRect(0.1f, 0.1f, 0.5f, 0.3f), ComicDetectionKind.DIALOGUE, 0.9f),
            ComicDetection(NormalizedRect(0.11f, 0.11f, 0.49f, 0.29f), ComicDetectionKind.DIALOGUE, 0.8f),
            ComicDetection(NormalizedRect(0.2f, 0.5f, 0.4f, 0.6f), ComicDetectionKind.FREE_TEXT, 0.85f),
            ComicDetection(NormalizedRect(0.05f, 0.05f, 0.55f, 0.35f), ComicDetectionKind.BUBBLE, 0.95f),
            ComicDetection(NormalizedRect(0.6f, 0.6f, 0.95f, 0.95f), ComicDetectionKind.BUBBLE, 0.92f),
        )
        val candidates = selectHybridBoxCandidates(detections, tile, dbNetDetDir = null, paddleEngine = paddle)
        assertEquals(3, candidates.size)
        assertTrue(candidates.any { it.second })

        val slice = GutterSlice(yStart = 200, height = 400)
        val mapped = mapTileRectToFull(NormalizedRect(0.1f, 0.25f, 0.8f, 0.75f), slice, fullHeight = 1000)
        assertEquals(0.3f, mapped.top, 0.01f)
        assertEquals(0.5f, mapped.bottom, 0.01f)

        val hints = listOf(
            OcrLine("Hello", NormalizedRect(0.12f, 0.12f, 0.25f, 0.20f), emptyList()),
            OcrLine("World", NormalizedRect(0.26f, 0.12f, 0.40f, 0.20f), emptyList()),
            OcrLine("Far", NormalizedRect(0.8f, 0.8f, 0.9f, 0.9f), emptyList()),
        )
        assertEquals("Hello World", collectOcrHintText(NormalizedRect(0.1f, 0.1f, 0.5f, 0.3f), hints))
        assertEquals("", collectOcrHintText(NormalizedRect(0.1f, 0.1f, 0.5f, 0.3f), emptyList()))
    }

    @Test
    fun translationEngineRetriesLogsAndHandlesIncompleteAndLegacyBranches() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val store = LinkedHashMap<String, ByteArray>()
        val cache = PageTranslationCache(
            readDisk = { host, key -> store["$host|$key"] ?: ByteArray(0) },
            writeDisk = { host, key, _, bytes -> store["$host|$key"] = bytes },
        )
        val scope = cache.pageKey("p1", "example.com", "https://example.com", "ru", null)
        val attempts = AtomicInteger(0)
        val seenLogs = mutableListOf<AiRequestTelemetryDto>()
        val engine = TranslationEngine(
            cache = cache,
            models = null,
            llmBatchExecutor = { reqJson ->
                val attempt = attempts.incrementAndGet()
                assertTrue(reqJson.contains("items"))
                val log = AiRequestTelemetryDto(
                    id = "log-$attempt",
                    timestampMs = 1L,
                    feature = "translate",
                    provider = "mock",
                    modelName = "m1",
                    role = "LLM",
                    status = if (attempt == 1) "error" else "ok",
                    proxyUsed = "direct",
                )
                if (attempt == 1) {
                    TextTranslationBatchResponseDto(error = "transient", logs = listOf(log))
                } else {
                    TextTranslationBatchResponseDto(
                        blocks = listOf(TranslatedBlockResultDto("0", "Привет")),
                        logs = listOf(log),
                    )
                }
            },
        )
        val reply = engine.translate(
            blocks = listOf(TranslationBlock("b1", "Hello")),
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = TranslationSettings(sourceLanguage = "en", structuredOutput = false),
            scope = scope,
            modelJson = """{"id":"m1","modelName":"gpt","baseUrl":"https://api.example.com/v1"}""",
            onLogs = { seenLogs += it },
        )
        assertEquals("Привет", reply.blocks.single().translatedText)
        assertEquals(2, attempts.get())
        assertEquals(2, seenLogs.size)

        val cachedReply = engine.translate(
            blocks = listOf(TranslationBlock("b1", "Hello")),
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = TranslationSettings(sourceLanguage = "en", structuredOutput = false),
            scope = scope,
            modelJson = """{"id":"m1","modelName":"gpt","baseUrl":"https://api.example.com/v1"}""",
        )
        assertEquals("Привет", cachedReply.blocks.single().translatedText)
        assertEquals(2, attempts.get())

        val emptyProg = TranslationProgressState()
        assertEquals(null, emptyProg.overallFraction)
        assertEquals(0, emptyProg.percent)

        val legacyErr = runCatching {
            engine.translate(
                blocks = listOf(TranslationBlock("b2", "Hello")),
                target = "ru",
                kind = TranslationEngineKind.LEGACY,
                settings = TranslationSettings(),
                scope = scope,
            )
        }
        assertTrue(legacyErr.isFailure)

        assertEquals(
            TranslationOcr.MANGA,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "ja-JP"),
        )
        assertEquals(
            TranslationOcr.PADDLE,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.PADDLE), "en"),
        )
        val longBlock = TranslationBlock("long", "Word ".repeat(2000))
        val split = boundedTranslationBatches(listOf(longBlock))
        assertTrue(split.flatten().size >= 2)
        val badExtract = runCatching {
            SpeechMedia.Document(ctx, Uri.parse("file:///tmp/a.mp3")).bind(MediaExtractor())
        }
        assertTrue(badExtract.isFailure)
        val liveBind = runCatching {
            SpeechMedia.LivePcm(emptyFlow()).bind(MediaExtractor())
        }
        assertTrue(liveBind.isFailure)
    }

    @Test
    fun fastVisionSlicesEnergyAtlasesAndPriorityMultiplexerWork() = runTest {
        val tall = Bitmap.createBitmap(200, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            for (y in 50 until 1150 step 100) {
                for (x in 20..180 step 2) setPixel(x, y, Color.BLACK)
            }
        }
        val slices = computeGutterSlices(tall)
        assertTrue(slices.isNotEmpty())
        assertTrue(tileHasTextEnergy(tall))

        val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertTrue(!tileHasTextEnergy(blank))

        val crops = (1..10).map { idx ->
            val bmp = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            AtlasCrop(idx.toString(), "img-$idx", "reg-$idx", bmp, isSfx = false, ocrHint = "Hi $idx")
        }
        val atlases = buildSomAtlases(crops, expressCount = 4, expressSize = 256, atlasSize = 384)
        assertTrue(atlases.size >= 2)
        assertTrue(atlases.first().isExpress)
        crops.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }

        assertEquals("1" to "Привет", parseTsvStreamLine("1|Привет"))
        assertEquals("12" to "Тест", parseTsvStreamLine("#12 | Тест"))
        assertEquals("3" to "Давай", parseTsvStreamLine("3\tДавай"))
        assertEquals(null, parseTsvStreamLine("invalid line"))
        assertEquals(null, parseTsvStreamLine("  "))

        val mux = PrioritySlotMultiplexer(1)
        val first = async {
            mux.withSlot(StreamPriority.P0_EXPRESS) {
                delay(120)
                "first"
            }
        }
        delay(20)
        val waiter = async {
            mux.withSlot(StreamPriority.P1_CHAPTER) { "second" }
        }
        delay(20)
        waiter.cancel()
        val ctxApp = ApplicationProvider.getApplicationContext<Application>()
        val deadProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 1))
        val ocrStore = OcrModelStore(ctxApp, HttpFileTransfer()) { _, _ ->
            HttpFileTransfer.Options(proxy = deadProxy, routeKey = "dead")
        }
        assertTrue(ocrStore.downloadTesseractLanguage("rus", proxy = deadProxy).isFailure)
        assertTrue(ocrStore.downloadPaddleOcrPack("cjk_en", proxy = deadProxy).isFailure)
        assertTrue(ocrStore.downloadPaddleOcrPack("english", proxy = deadProxy).isFailure)
        assertTrue(ocrStore.downloadPaddleOcrPack("cyrillic_latin", proxy = deadProxy).isFailure)

        val okVlm = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        okVlm.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            val gap = "${'\n'}${'\n'}"
            val payload = """data: {"choices":[{"delta":{"content":"1|Готово"}}]}""" + gap + "data: [DONE]" + gap
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        okVlm.start()
        try {
            val vlmUrl = "http://127.0.0.1:${okVlm.address.port}/v1"
            val ep = AtlasVlmEndpoint("p", "m", vlmUrl, "k", "p")
            val directRes = streamAtlasSomVlm(
                atlasId = "a2",
                atlasDataUrl = "data:image/png;base64,AA==",
                cropIds = listOf("1"),
                targetLanguage = "ru",
                primary = ep,
                fallback = null,
                glossary = emptyMap(),
                ocrHints = emptyMap(),
                onLine = { _, _ -> Unit },
            )
            assertEquals("Готово", directRes.translations["1"])

            val mgr = OcrEngineManager(ctxApp, ocrStore)
            val routed = mgr.recognize(
                cacheKey = "route-k",
                bitmap = blank,
                settings = OcrSettings(preferredEngine = OcrEngineKind.AUTO.wire, allowVisionFallback = true),
                visionFallbackEndpoint = XiaomiOcrEngine.EndpointConfig(baseUrl = vlmUrl, modelName = "m"),
                proxyForUrl = { deadProxy },
            )
            assertTrue(routed.isFailure)
        } finally {
            okVlm.stop(0)
        }

        val failEngine = TranslationEngine(
            cache = PageTranslationCache(
                readDisk = { _, _ -> ByteArray(0) },
                writeDisk = { _, _, _, _ -> Unit },
            ),
            models = null,
            llmBatchExecutor = { _ -> TextTranslationBatchResponseDto(error = "always-fail") },
        )
        val failScope = PageTranslationCache(
            readDisk = { _, _ -> ByteArray(0) },
            writeDisk = { _, _, _, _ -> Unit },
        ).pageKey("p1", "example.com", "https://example.com", "ru", null)
        assertTrue(
            runCatching {
                failEngine.translate(
                    blocks = listOf(TranslationBlock("f1", "Hi")),
                    target = "ru",
                    kind = TranslationEngineKind.LLM,
                    settings = TranslationSettings(),
                    scope = failScope,
                    modelJson = """{"id":"m1","modelName":"gpt","baseUrl":"https://api.example.com/v1"}""",
                )
            }.isFailure,
        )
        assertTrue(
            runCatching {
                failEngine.translate(
                    blocks = listOf(TranslationBlock("f2", "Hi")),
                    target = "ru",
                    kind = TranslationEngineKind.HY_MT2,
                    settings = TranslationSettings(),
                    scope = failScope,
                )
            }.isFailure,
        )

        assertEquals("first", first.await())
    }

    @Test
    fun streamAtlasSomVlmHedgesPrimaryFailureToFallback() = runTest {
        val primaryServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        primaryServer.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            val err = """{"error":"primary failed"}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(500, err.size.toLong())
            exchange.responseBody.use { it.write(err) }
        }
        primaryServer.start()
        val fallbackServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fallbackServer.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            val gap = "${'\n'}${'\n'}"
            val payload = """data: {"choices":[{"delta":{"content":"1|Привет"}}]}""" + gap + "data: [DONE]" + gap
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        fallbackServer.start()
        try {
            val primary = AtlasVlmEndpoint(
                modelId = "pm1",
                modelName = "m1",
                baseUrl = "http://127.0.0.1:${primaryServer.address.port}/v1",
                apiKey = "k",
                providerName = "p",
            )
            val fallback = AtlasVlmEndpoint(
                modelId = "fm2",
                modelName = "m2",
                baseUrl = "http://127.0.0.1:${fallbackServer.address.port}/v1",
                apiKey = "k",
                providerName = "f",
            )
            val streamed = mutableListOf<Pair<String, String>>()
            val res = streamAtlasSomVlm(
                atlasId = "a1",
                atlasDataUrl = "data:image/png;base64,AA==",
                cropIds = listOf("1"),
                targetLanguage = "ru",
                primary = primary,
                fallback = fallback,
                glossary = mapOf("Hero" to "Герой"),
                ocrHints = mapOf("1" to "Hello"),
                onLine = { k, v -> streamed += k to v },
            )
            assertEquals("Привет", res.translations["1"])
            assertEquals(2, res.logs.size)
        } finally {
            primaryServer.stop(0)
            fallbackServer.stop(0)
        }
    }
}
