package app.mbrowser.engine.ocr

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.OcrSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class XiaomiPaddleAndOcrManagerCoverageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun startLoopbackServer(handler: (String, String, String?) -> Pair<Int, String>): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val auth = exchange.requestHeaders.getFirst("Authorization")
            val (code, resp) = handler(path, body, auth)
            val bytes = resp.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server to "http://127.0.0.1:${server.address.port}/v1"
    }

    @Test
    fun xiaomiOcrParsesStructuredMarkdownArrayAndErrorResponses() = runTest {
        val capturedAuth = mutableListOf<String?>()
        val mode = AtomicInteger(0)
        val (server, baseUrl) = startLoopbackServer { _, _, auth ->
            capturedAuth += auth
            when (mode.get()) {
                0 -> 200 to """
                    {"choices":[{"message":{"content":"```json\n[{\"text\":\"Hello world\",\"box\":[100,200,300,800]},{\"text\":\"Normalized line\",\"box\":[0.4,0.1,0.5,0.9]},{\"text\":\"No box line\"},{\"text\":\"   \"},123]\n```"}}]}
                """.trimIndent()
                1 -> 200 to """
                    {"choices":[{"message":{"content":[{"type":"text","text":"First part"},{"type":"text","text":"Second part"}]}}]}
                """.trimIndent()
                2 -> 200 to """
                    {"choices":[{"message":{"content":"# Title\n\nParagraph text"}}]}
                """.trimIndent()
                else -> 500 to """{"error":"boom"}"""
            }
        }
        try {
            val engine = XiaomiOcrEngine()
            val bmp = Bitmap.createBitmap(1800, 400, Bitmap.Config.ARGB_8888)
            val cfg = XiaomiOcrEngine.EndpointConfig(baseUrl = baseUrl, modelName = "", apiKey = "secret-key")

            val structured = engine.recognize(bmp, cfg, markdownMode = false).getOrThrow()
            assertEquals(OcrEngineKind.XIAOMI_OCR_0, structured.engine)
            assertEquals(3, structured.lines.size)
            assertEquals("Hello world", structured.lines[0].text)
            assertEquals(2, structured.lines[0].words.size)
            assertEquals(0.2f, structured.lines[0].bounds.left, 0.01f)
            assertEquals(0.1f, structured.lines[0].bounds.top, 0.01f)
            assertEquals("Bearer secret-key", capturedAuth.first())

            mode.set(1)
            val arrayContent = engine.recognize(
                Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888),
                cfg.copy(apiKey = ""),
                markdownMode = false,
            ).getOrThrow()
            assertTrue(arrayContent.fullText.contains("First part"))
            assertTrue(arrayContent.fullText.contains("Second part"))

            mode.set(2)
            val md = engine.recognize(
                Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888),
                cfg,
                markdownMode = true,
            ).getOrThrow()
            assertEquals("# Title\n\nParagraph text", md.markdown)
            assertEquals(2, md.lines.size)

            mode.set(3)
            assertTrue(engine.recognize(bmp, cfg, markdownMode = false).isFailure)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun xiaomiOcrValidatesUrlsAndEdgePayloads() {
        val engine = XiaomiOcrEngine()
        assertEquals("http://127.0.0.1:8080/chat/completions", engine.validateEndpointUrl("http://127.0.0.1:8080/"))
        assertEquals("http://localhost:11434/v1/chat/completions", engine.validateEndpointUrl("http://localhost:11434/v1"))
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            engine.validateEndpointUrl("https://api.example.com/v1/chat/completions"),
        )
        assertTrue(runCatching { engine.validateEndpointUrl("http://example.com/v1") }.isFailure)
        assertTrue(runCatching { engine.validateEndpointUrl("ftp://127.0.0.1/v1") }.isFailure)
        assertTrue(runCatching { engine.validateEndpointUrl("") }.isFailure)
        assertEquals("", engine.extractAssistantContent("not-json"))
        assertEquals("", engine.extractAssistantContent("""{"choices":[]}"""))
        assertEquals("123", engine.extractAssistantContent("""{"choices":[{"message":{"content":123}}]}"""))
        val emptyWords = XiaomiOcrEngine.buildLineWithProportionalWords("   ", NormalizedRect(0f, 0f, 1f, 1f))
        assertTrue(emptyWords.words.isEmpty())
    }

    @Test
    fun paddleDbNetExtractionSortingAndCtcDecodingWorkCorrectly() = runTest {
        assertTrue(PaddleOnnxOcrEngine.extractDbNetBoxes(FloatArray(0), 0, 10).isEmpty())
        assertTrue(PaddleOnnxOcrEngine.extractDbNetBoxes(FloatArray(5), 4, 4).isEmpty())
        assertTrue(PaddleOnnxOcrEngine.sortBoxesReadingOrder(emptyList()).isEmpty())
        val single = listOf(NormalizedRect(0.1f, 0.2f, 0.3f, 0.4f))
        assertEquals(single, PaddleOnnxOcrEngine.sortBoxesReadingOrder(single))

        val w = 64
        val h = 64
        val prob = FloatArray(w * h)
        fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, v: Float) {
            for (y in y0..y1) {
                for (x in x0..x1) prob[y * w + x] = v
            }
        }
        fillRect(36, 8, 52, 14, 0.9f)
        fillRect(6, 9, 24, 15, 0.9f)
        fillRect(10, 34, 30, 42, 0.85f)
        fillRect(50, 50, 51, 51, 0.9f)

        val boxes = PaddleOnnxOcrEngine.extractDbNetBoxes(prob, w, h, threshold = 0.3f)
        assertEquals(3, boxes.size)
        assertTrue(boxes[0].left < boxes[1].left)
        assertTrue(boxes[2].top > boxes[0].bottom)

        assertEquals("" to 0f, PaddleOnnxOcrEngine.decodeCtcGreedy(FloatArray(0), 0, 3, listOf("a")))
        val dict = listOf("H", "i")
        val classes = 4
        val logits = floatArrayOf(
            0.9f, 0.0f, 0.0f, 0.0f,
            0.1f, 0.8f, 0.0f, 0.0f,
            0.1f, 0.85f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.9f,
            0.1f, 0.0f, 0.7f, 0.0f,
        )
        val (text, conf) = PaddleOnnxOcrEngine.decodeCtcGreedy(logits, 5, classes, dict)
        assertEquals("H i", text)
        assertTrue(conf in 0.7f..0.9f)

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val paddle = PaddleOnnxOcrEngine(OcrModelStore(ctx))
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        assertTrue(paddle.recognize(bmp).isFailure)
        paddle.releaseSessions()
    }

    @Test
    fun ocrEngineManagerHandlesCachingKillSwitchFallbackAndAutoSummary() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val store = OcrModelStore(ctx)
        store.clearPaddleModels()
        store.installedTesseractCodes().forEach(store::deleteTesseractLanguage)
        val manager = OcrEngineManager(ctx, store)
        val bmp = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)

        val primaryHits = AtomicInteger(0)
        val fallbackHits = AtomicInteger(0)
        val failPrimary = AtomicInteger(0)
        val (primarySrv, primaryUrl) = startLoopbackServer { _, _, _ ->
            primaryHits.incrementAndGet()
            if (failPrimary.get() == 1) {
                500 to """{"error":"down"}"""
            } else {
                200 to """{"choices":[{"message":{"content":"Cached text"}}]}"""
            }
        }
        val (fallbackSrv, fallbackUrl) = startLoopbackServer { _, _, _ ->
            fallbackHits.incrementAndGet()
            200 to """{"choices":[{"message":{"content":"Fallback text"}}]}"""
        }
        try {
            val baseSettings = OcrSettings(
                preferredEngine = OcrEngineKind.XIAOMI_OCR_0.wire,
                xiaomiBaseUrl = primaryUrl,
                allowVisionFallback = true,
            )
            val first = manager.recognize("k1", bmp, baseSettings, markdownMode = true, cacheResult = true).getOrThrow()
            val second = manager.recognize("k1", bmp, baseSettings, markdownMode = true, cacheResult = true).getOrThrow()
            assertEquals("Cached text", first.fullText)
            assertEquals("Cached text", second.fullText)
            assertEquals(1, primaryHits.get())

            manager.recognize("k1", bmp, baseSettings, markdownMode = true, cacheResult = true, incognito = true).getOrThrow()
            assertEquals(2, primaryHits.get())

            manager.clearCache()
            manager.recognize("k1", bmp, baseSettings, markdownMode = true, cacheResult = true).getOrThrow()
            assertEquals(3, primaryHits.get())

            val blocked = manager.recognize("k2", bmp, baseSettings, proxyForUrl = { null })
            assertTrue(blocked.isFailure)

            failPrimary.set(1)
            val fbCfg = XiaomiOcrEngine.EndpointConfig(baseUrl = fallbackUrl, modelName = "vision-fb")
            val fbRes = manager.recognize(
                "k3",
                bmp,
                baseSettings.copy(preferredEngine = OcrEngineKind.AUTO.wire),
                visionFallbackEndpoint = fbCfg,
            ).getOrThrow()
            assertEquals("Fallback text", fbRes.fullText)
            assertEquals(1, fallbackHits.get())

            val noEngine = manager.recognize(
                "k4",
                bmp,
                OcrSettings(preferredEngine = OcrEngineKind.AUTO.wire, xiaomiBaseUrl = "", allowVisionFallback = false),
            )
            assertTrue(noEngine.isFailure)

            val noXiaomi = manager.recognize(
                "k5",
                bmp,
                OcrSettings(preferredEngine = OcrEngineKind.XIAOMI_OCR_0.wire, xiaomiBaseUrl = "", allowVisionFallback = false),
            )
            assertTrue(noXiaomi.isFailure)

            assertTrue(manager.availabilitySummary(OcrSettings(xiaomiBaseUrl = primaryUrl), false).contains("Xiaomi"))
            File(store.tessdataDir, "eng.traineddata").writeBytes(ByteArray(12_000) { 1 })
            assertEquals(OcrEngineKind.TESSERACT_5, manager.resolvedEngine(OcrSettings(preferredEngine = "AUTO")))
            assertTrue(manager.availabilitySummary(OcrSettings(), false).contains("Tesseract"))

            store.paddleDetFile.writeBytes(ByteArray(110_000) { 1 })
            store.paddleRecFile.writeBytes(ByteArray(110_000) { 1 })
            store.paddleDictFile.writeBytes(ByteArray(128) { 65 })
            assertEquals(OcrEngineKind.PADDLE_OCR, manager.resolvedEngine(OcrSettings(preferredEngine = "AUTO")))
            assertTrue(manager.availabilitySummary(OcrSettings(), false).isNotBlank())
        } finally {
            primarySrv.stop(0)
            fallbackSrv.stop(0)
            store.clearPaddleModels()
            store.deleteTesseractLanguage("eng")
        }
    }

    @Test
    fun ocrModelStoreImportsDeletesAndBuildsProxies() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val store = OcrModelStore(ctx)
        val resolverShadow = Shadows.shadowOf(ctx.contentResolver)
        val payload = ByteArray(128) { (it % 90 + 32).toByte() }
        val roles = listOf("paddle_det", "paddle_rec", "paddle_dict", "rus_traineddata", "deu")
        for (role in roles) {
            val uri = Uri.parse("content://app.mbrowser.test/$role")
            resolverShadow.registerInputStream(uri, ByteArrayInputStream(payload))
            val saved = store.importModelFile(uri, role).getOrThrow()
            assertTrue(saved.isFile)
            assertEquals(payload.size.toLong(), saved.length())
        }
        val badUri = Uri.parse("content://app.mbrowser.test/traversal")
        resolverShadow.registerInputStream(badUri, ByteArrayInputStream(payload))
        assertTrue(store.importModelFile(badUri, "../evil").isFailure)

        val tinyUri = Uri.parse("content://app.mbrowser.test/tiny")
        resolverShadow.registerInputStream(tinyUri, ByteArrayInputStream(ByteArray(8)))
        assertTrue(store.importModelFile(tinyUri, "fra").isFailure)

        assertTrue(store.downloadTesseractLanguage("unknown_pack_xyz").isFailure)
        assertTrue(store.validateModelUrl("https://huggingface.co/model.onnx"))
        assertFalse(store.validateModelUrl("http://huggingface.co/model.onnx"))
        assertEquals(Proxy.NO_PROXY, OcrModelStore.buildJavaProxy("DIRECT", "127.0.0.1", 8080))
        assertEquals(Proxy.NO_PROXY, OcrModelStore.buildJavaProxy("HTTP", "", 8080))
        assertEquals(Proxy.NO_PROXY, OcrModelStore.buildJavaProxy("HTTP", "127.0.0.1", 0))
        assertEquals(Proxy.Type.HTTP, OcrModelStore.buildJavaProxy("HTTP", "127.0.0.1", 8080).type())
        assertEquals(Proxy.Type.SOCKS, OcrModelStore.buildJavaProxy("SOCKS5", "127.0.0.1", 1080).type())

        File(store.tessdataDir, "rus.traineddata").writeBytes(ByteArray(12_000) { 2 })
        assertTrue("rus" in store.installedTesseractCodes())
        assertTrue(store.isTesseractReady(listOf("eng", "rus")))
        assertEquals("rus", store.resolveTesseractLanguageSpec(listOf("rus", "jpn")))
        assertTrue(store.availableTesseractLanguages().size >= 8)
        store.deleteTesseractLanguage("../bad")
        store.deleteTesseractLanguage("rus")
        store.deleteTesseractLanguage("deu")
        store.clearPaddleModels()
        assertFalse(store.paddleStatus().ready)
    }
}
