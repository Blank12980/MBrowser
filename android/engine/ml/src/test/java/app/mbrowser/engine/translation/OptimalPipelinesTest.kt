package app.mbrowser.engine.translation

import app.mbrowser.rust.RustBridge
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

class OptimalPipelinesTest {

    @Test
    fun dedupDomBlocksCollapsesWhitespaceDuplicatesAndSkipsBlanks() {
        val blocks = listOf(
            TranslationBlock(id = "b1", text = "Hello   world"),
            TranslationBlock(id = "b2", text = "   "),
            TranslationBlock(id = "", text = "Ignored"),
            TranslationBlock(id = "b3", text = "  Hello world "),
            TranslationBlock(id = "b4", text = "Different line"),
        )
        val res = dedupDomBlocks(blocks)
        assertEquals(listOf("b1", "b4"), res.unique.map { it.id })
        assertEquals(listOf("b1", "b3"), res.fanout["b1"])
        assertEquals(listOf("b4"), res.fanout["b4"])
    }

    @Test
    fun parseTsvStreamLineParsesBadgesAndRejectsNoise() {
        assertEquals("1" to "Привет!", parseTsvStreamLine("1|Привет!"))
        assertEquals("12" to "Мир", parseTsvStreamLine("  #12 | Мир  "))
        assertEquals("3" to "Таб текст", parseTsvStreamLine("[3]\tТаб текст"))
        assertNull(parseTsvStreamLine(""))
        assertNull(parseTsvStreamLine("```tsv"))
        assertNull(parseTsvStreamLine("id|translation"))
        assertNull(parseTsvStreamLine("plain text without separator"))
    }

    @Test
    fun parseNumberedSlmOutputParsesValidIndicesOnly() {
        val raw = """
            [0] Привет!
            random commentary
            [1] Это тест.
            [5] Out of bounds
        """.trimIndent()
        val parsed = parseNumberedSlmOutput(raw, expectedCount = 2)
        assertEquals(mapOf(0 to "Привет!", 1 to "Это тест."), parsed)
    }

    @Test
    fun seriesGlossaryCacheStripsChaptersIsolatesIncognitoAndClears() {
        val dir = Files.createTempDirectory("mbrowser_glossary_test").toFile()
        try {
            val k1 = seriesKeyForUrl("https://manga.example/title/solo/chapter-12")
            val k2 = seriesKeyForUrl("https://manga.example/title/solo/chapter-13")
            val k3 = seriesKeyForUrl("https://manga.example/title/solo/42/")
            assertEquals(k1, k2)
            assertEquals(k1, k3)

            val cache = SeriesGlossaryCache(dir)
            val ch12Url = "https://manga.example/title/solo/chapter-12"
            val ch13Url = "https://manga.example/title/solo/chapter-13"

            cache.update(ch12Url, mapOf("Jinwoo" to "Джинву"), incognito = true)
            assertEquals(0, dir.listFiles()?.size ?: 0)
            assertEquals(mapOf("Jinwoo" to "Джинву"), cache.load(ch13Url, incognito = true))
            assertTrue(cache.load(ch13Url, incognito = false).isEmpty())

            cache.update(ch12Url, mapOf("Cha" to "Ча", "Guild" to "Гильдия"), incognito = false)
            assertTrue((dir.listFiles()?.size ?: 0) == 1)
            val reloaded = SeriesGlossaryCache(dir).load(ch13Url, incognito = false)
            assertEquals("Гильдия", reloaded["Guild"])

            val learned = cache.extractProperNouns(
                sources = listOf("Talk to Jinwoo now", "Where is Jinwoo going?"),
                translated = listOf("Поговори с Джинву сейчас", "Куда идёт Джинву?"),
            )
            assertEquals("Джинву", learned["Jinwoo"])

            cache.clearAll()
            assertTrue(cache.load(ch12Url, incognito = true).isEmpty())
            assertTrue(cache.load(ch12Url, incognito = false).isEmpty())
            assertEquals(0, dir.listFiles()?.size ?: 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prioritySlotMultiplexerCapsParallelism() = runBlocking {
        val mux = PrioritySlotMultiplexer(maxSlots = 2)
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val jobs = (0 until 6).map { idx ->
            async {
                mux.withSlot(StreamPriority.P1_CHAPTER) {
                    val cur = active.incrementAndGet()
                    peak.updateAndGet { prev -> max(prev, cur) }
                    delay(40)
                    active.decrementAndGet()
                    idx
                }
            }
        }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), jobs.awaitAll())
        assertTrue("Expected peak <= 2, was ${peak.get()}", peak.get() in 1..2)
    }

    @Test
    fun streamAtlasSomVlmSupportsSseJsonAndTtftHedgeFallback() = runBlocking {
        val server = startMockVlmServer()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            verifySseStream(base)
            verifyJsonFallback(base)
            verifyHedgeFallback(base)
        } finally {
            server.stop(0)
        }
    }

    private fun startMockVlmServer(): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/sse/chat/completions") { ex ->
            ex.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
            ex.sendResponseHeaders(200, 0)
            val c1 = """data: {"choices":[{"delta":{"content":"1|При"}}]}""" + "\n\n"
            val c2 = """data: {"choices":[{"delta":{"content":"вет!\n2|Готово"}}],""" +
                """"usage":{"prompt_tokens":120,"completion_tokens":8}}""" + "\n\n"
            ex.responseBody.use { out ->
                out.write(c1.toByteArray(Charsets.UTF_8))
                out.write(c2.toByteArray(Charsets.UTF_8))
                out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        createContext("/json/chat/completions") { ex ->
            val payload = """
                {"choices":[{"message":{"content":"1|Ответ JSON"}}],
                "usage":{"prompt_tokens":50,"completion_tokens":4}}
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        createContext("/slow/chat/completions") { ex ->
            Thread.sleep(450)
            val err = "timeout".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(500, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }
        createContext("/fast/chat/completions") { ex ->
            ex.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
            ex.sendResponseHeaders(200, 0)
            val line = """data: {"choices":[{"delta":{"content":"1|Быстрый резерв"}}]}""" + "\n\n"
            ex.responseBody.use { out ->
                out.write(line.toByteArray(Charsets.UTF_8))
                out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        start()
    }

    private suspend fun verifySseStream(base: String) {
        val streamed = mutableListOf<Pair<String, String>>()
        val sseRes = streamAtlasSomVlm(
            atlasId = "atlas_0_express",
            atlasDataUrl = "data:image/webp;base64,UklGRg==",
            cropIds = listOf("1", "2"),
            targetLanguage = "ru",
            primary = AtlasVlmEndpoint("m1", "test-vlm", "$base/sse", "k", "local"),
            onLine = { id, tr -> streamed += id to tr },
        )
        assertNull(sseRes.error)
        assertEquals(mapOf("1" to "Привет!", "2" to "Готово"), sseRes.translations)
        assertEquals(listOf("1" to "Привет!", "2" to "Готово"), streamed)
        assertEquals(120, sseRes.logs.single().inputTokens)
        assertEquals(8, sseRes.logs.single().outputTokens)
    }

    private suspend fun verifyJsonFallback(base: String) {
        val jsonRes = streamAtlasSomVlm(
            atlasId = "atlas_1",
            atlasDataUrl = "data:image/webp;base64,UklGRg==",
            cropIds = listOf("1"),
            targetLanguage = "ru",
            primary = AtlasVlmEndpoint("m2", "json-vlm", "$base/json", "k", "local"),
        )
        assertNull(jsonRes.error)
        assertEquals(mapOf("1" to "Ответ JSON"), jsonRes.translations)
    }

    private suspend fun verifyHedgeFallback(base: String) {
        val hedgeRes = streamAtlasSomVlm(
            atlasId = "atlas_hedge",
            atlasDataUrl = "data:image/webp;base64,UklGRg==",
            cropIds = listOf("1"),
            targetLanguage = "ru",
            primary = AtlasVlmEndpoint("m-slow", "slow-vlm", "$base/slow", "k", "local"),
            fallback = AtlasVlmEndpoint("m-fast", "fast-vlm", "$base/fast", "k", "local"),
            hedgeMs = 150L,
        )
        assertNull(hedgeRes.error)
        assertEquals(mapOf("1" to "Быстрый резерв"), hedgeRes.translations)
    }

    @Test
    fun translationSettingsPreservesLegacyJsonDefaultsAndRoundTripsNewModes() {
        val legacy = RustBridge.json.decodeFromString<TranslationSettings>(
            """{"nativeEngine":"LEGACY","offlineOnly":false}""",
        )
        assertEquals(TranslationPipelineMode.HYBRID, legacy.pipelineMode)
        assertTrue(legacy.dualGearPolish)
        assertTrue(legacy.useSeriesGlossary)
        assertFalse(legacy.offlineOnly)

        val custom = TranslationSettings(
            nativeEngine = TranslationEngineKind.HY_MT2,
            imageEngine = TranslationEngineKind.HY_MT2,
            ocr = TranslationOcr.PADDLE_TINY,
            retouch = TranslationRetouch.MIGAN,
            offlineOnly = true,
            pipelineMode = TranslationPipelineMode.OFFLINE,
            dualGearPolish = false,
            useSeriesGlossary = false,
        )
        val encoded = RustBridge.json.encodeToString(custom)
        val decoded = RustBridge.json.decodeFromString<TranslationSettings>(encoded)
        assertEquals(custom, decoded)
        assertEquals(TranslationPipelineMode.OFFLINE, decoded.effectivePipelineMode())
    }
}
