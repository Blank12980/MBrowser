package app.mbrowser.engine.translation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class OfflineTranslationPipelineTest {

    @Test
    fun offlineOnlyRemapsOnlineEnginesAndPaddleVlToOffline() {
        val onlineDefaults = TranslationSettings(
            nativeEngine = TranslationEngineKind.LEGACY,
            imageEngine = TranslationEngineKind.LLM,
            ocr = TranslationOcr.PADDLE_VL,
            offlineOnly = true,
            modelId = "",
        )
        assertEquals(TranslationEngineKind.ML_KIT, onlineDefaults.engine(false))
        assertEquals(TranslationEngineKind.ML_KIT, onlineDefaults.engine(true))
        assertEquals(TranslationOcr.PADDLE, onlineDefaults.effectiveOcr())

        val withMarianPack = onlineDefaults.copy(modelId = "marian-en-ru")
        assertEquals(TranslationEngineKind.MARIAN, withMarianPack.engine(false))
        assertEquals(TranslationEngineKind.MARIAN, withMarianPack.engine(true))
    }

    @Test
    fun repetitionLoopDetectionAndTrimmingStopsGreedyDecodeHangsSafely() {
        assertFalse(hasRepetitionLoop(listOf(10, 20, 30, 40, 20, 30)))
        assertTrue(hasRepetitionLoop(listOf(10, 42, 42, 42, 42, 42)))
        assertEquals(listOf(10, 42), trimRepetitionLoop(listOf(10, 42, 42, 42, 42, 42)))

        val cycle2 = listOf(5, 6, 10, 11, 10, 11, 10, 11, 10, 11)
        assertTrue(hasRepetitionLoop(cycle2))
        assertEquals(listOf(5, 6, 10, 11, 10, 11), trimRepetitionLoop(cycle2))

        val cycle3 = listOf(1, 2, 3, 4, 2, 3, 4, 2, 3, 4, 2, 3, 4)
        assertTrue(hasRepetitionLoop(cycle3))
        assertEquals(listOf(1, 2, 3, 4, 2, 3, 4), trimRepetitionLoop(cycle3))
    }

    @Test
    fun mangaOcrAutomaticallySwitchesToLatinMultilingualOcrOnEnglishOrKoreanPages() {
        val mangaWithDetector = TranslationSettings(
            ocr = TranslationOcr.MANGA,
            comicDetector = true,
            modelId = "marian-en-ru",
        )
        // English or Korean pages must not run Japanese-only Manga OCR
        assertEquals(TranslationOcr.PADDLE, resolveEffectiveOcrForLanguage(mangaWithDetector, "en", hasPaddle = true))
        assertEquals(TranslationOcr.ML_KIT, resolveEffectiveOcrForLanguage(mangaWithDetector, "en", hasPaddle = false))
        assertEquals(TranslationOcr.PADDLE, resolveEffectiveOcrForLanguage(mangaWithDetector, "ko", hasPaddle = true))

        // Japanese or unknown source keeps Manga OCR
        assertEquals(TranslationOcr.MANGA, resolveEffectiveOcrForLanguage(mangaWithDetector, "ja", hasPaddle = true))
        assertEquals(TranslationOcr.MANGA, resolveEffectiveOcrForLanguage(mangaWithDetector, "und", hasPaddle = true))
    }

    @Test
    fun offlineCacheIdentityIgnoresOnlineLlmModelChanges() {
        val settings = TranslationSettings(
            nativeEngine = TranslationEngineKind.MARIAN,
            modelId = "marian-en-ru",
            offlineOnly = true,
        )

        val marianIdA = TranslationEngine.computeCacheIdentity(
            kind = TranslationEngineKind.MARIAN,
            packIdentity = "marian-en-ru@1",
            target = "ru",
            settings = settings,
            modelId = "llm-a",
            modelName = "gpt-4o",
            baseUrl = "https://a.example",
        )
        val marianIdB = TranslationEngine.computeCacheIdentity(
            kind = TranslationEngineKind.MARIAN,
            packIdentity = "marian-en-ru@1",
            target = "ru",
            settings = settings,
            modelId = "llm-b",
            modelName = "claude-4",
            baseUrl = "https://b.example",
        )
        assertEquals(marianIdA, marianIdB)

        val llmIdA = TranslationEngine.computeCacheIdentity(
            kind = TranslationEngineKind.LLM,
            packIdentity = "",
            target = "ru",
            settings = settings,
            modelId = "llm-a",
            modelName = "gpt-4o",
            baseUrl = "https://a.example",
        )
        val llmIdB = TranslationEngine.computeCacheIdentity(
            kind = TranslationEngineKind.LLM,
            packIdentity = "",
            target = "ru",
            settings = settings,
            modelId = "llm-b",
            modelName = "claude-4",
            baseUrl = "https://b.example",
        )
        assertFalse(llmIdA == llmIdB)
    }

    @Test
    fun parallelLlmBatchesRunConcurrentlyAndDeliverCompletedBatchesProgressively() = runBlocking {
        val disk = ConcurrentHashMap<String, ByteArray>()
        val cache = PageTranslationCache(
            readDisk = { host, key -> disk["$host::$key"] ?: ByteArray(0) },
            writeDisk = { host, key, _, bytes -> disk["$host::$key"] = bytes },
        )
        val activeCalls = AtomicInteger(0)
        val maxConcurrentCalls = AtomicInteger(0)
        val totalCalls = AtomicInteger(0)
        val twoConcurrent = CompletableDeferred<Unit>()
        val releaseFirstBatch = CompletableDeferred<Unit>()
        val firstBatchDelivered = CompletableDeferred<Unit>()
        val deliveredBatches = Collections.synchronizedList(mutableListOf<List<String>>())
        val progressSnapshots = Collections.synchronizedList(mutableListOf<TranslationBatchProgress>())

        val engine = TranslationEngine(
            cache = cache,
            models = null,
            llmBatchExecutor = { payloadJson ->
                val active = activeCalls.incrementAndGet()
                val peak = maxConcurrentCalls.accumulateAndGet(active, ::maxOf)
                if (peak >= 2) {
                    twoConcurrent.complete(Unit)
                    releaseFirstBatch.complete(Unit)
                }
                totalCalls.incrementAndGet()
                try {
                    val obj = RustBridge.json.parseToJsonElement(payloadJson) as JsonObject
                    val items = obj["items"] as JsonArray
                    val firstText = ((items.first() as JsonObject)["text"] as JsonPrimitive).content
                    withTimeout(5_000L) {
                        if (firstText.contains("Block 0 ")) {
                            twoConcurrent.await()
                            releaseFirstBatch.await()
                        } else {
                            firstBatchDelivered.await()
                        }
                    }
                    val translated = items.map { el ->
                        val item = el as JsonObject
                        val id = (item["id"] as JsonPrimitive).content
                        val text = (item["text"] as JsonPrimitive).content
                        TranslatedBlockResultDto(id, "RU:$text")
                    }
                    TextTranslationBatchResponseDto(blocks = translated)
                } finally {
                    activeCalls.decrementAndGet()
                }
            },
        )

        val blocks = (0 until 22).map { i ->
            TranslationBlock(
                id = "blk-$i",
                text = "Block $i sample sentence for parallel LLM batch translation verification.",
                sourceLanguage = "en",
            )
        }
        val settings = TranslationSettings(
            nativeEngine = TranslationEngineKind.LLM,
            batchItems = 0, // auto compact parallel batching (first batch <= 6, rest <= 10)
        )
        val scope = cache.pageKey("p1", "example.com", "https://example.com/article", "ru")
        val modelJson = """{"id":"llm-fast","modelName":"gpt-4o-mini","baseUrl":"https://api.example/v1"}"""

        val reply = engine.translate(
            blocks = blocks,
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = settings,
            scope = scope,
            modelJson = modelJson,
            maxParallelRequests = 4,
            onBatch = { batch ->
                val ids = batch.map { it.id }
                deliveredBatches.add(ids)
                if ("blk-0" in ids) firstBatchDelivered.complete(Unit)
            },
            onProgress = { progressSnapshots.add(it) },
        )

        assertEquals(22, reply.blocks.size)
        assertTrue("Expected >= 3 compact parallel batches, got ${totalCalls.get()}", totalCalls.get() >= 3)
        assertTrue("Expected concurrent LLM calls >= 2, was ${maxConcurrentCalls.get()}", maxConcurrentCalls.get() >= 2)
        // First fast batch (6 items) should be delivered BEFORE the slower 280ms batch!
        assertTrue("Expected multiple progressive onBatch emissions", deliveredBatches.size >= 3)
        assertEquals(6, deliveredBatches.first().size)
        assertTrue("First viewport batch should arrive first", "blk-0" in deliveredBatches.first())
        assertTrue(progressSnapshots.any { it.activeWorkers >= 2 })
        assertEquals(22, progressSnapshots.last().completedBlocks)

        // Second call hits cache instantaneously with 0 network calls!
        val beforeSecond = totalCalls.get()
        val cachedReply = engine.translate(
            blocks = blocks,
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = settings,
            scope = scope,
            modelJson = modelJson,
            maxParallelRequests = 4,
        )
        assertEquals(beforeSecond, totalCalls.get())
        assertEquals(22, cachedReply.blocks.size)
        assertTrue(cachedReply.cacheHits >= 3)
    }

    @Test
    fun translationProgressStateComputesSmoothWeightedProgressAcrossTextAndImages() {
        val state = TranslationProgressState(
            active = true,
            stage = TranslationStage.TRANSLATING,
            totalTextBlocks = 40,
            completedTextBlocks = 20,
            totalTextBatches = 4,
            completedTextBatches = 2,
            activeTextWorkers = 2,
            totalImages = 10,
            completedImages = 3,
            noTextImages = 1,
            failedImages = 0,
            activeImageWorkers = 2,
            inFlightImageProgressSum = 1.0f, // e.g. 2 images at 50% each
        )
        assertEquals(4, state.processedImages)
        assertEquals(4, state.queuedImages) // 10 - 4 processed - 2 active = 4 queued
        assertEquals(0.5f, state.textFraction!!, 0.001f)
        assertEquals(0.5f, state.imageFraction!!, 0.001f)
        assertNotNull(state.overallFraction)
        assertEquals(50, state.percent)

        val doneImg = ImageTranslationStatus("img-1", "https://a/1.png", ImageTranslationStage.DONE)
        assertFalse(doneImg.stage.isInFlight)
        assertEquals(100, doneImg.progress)
        val ocrImg = ImageTranslationStatus("img-2", "https://a/2.png", ImageTranslationStage.OCR)
        assertTrue(ocrImg.stage.isInFlight)
        assertEquals(2, ocrImg.stage.stepIndex)
    }

    @Test
    fun replyTracksAllFromCacheStoreCacheBypassAndSingleSlotConcurrency() = runBlocking {
        val disk = ConcurrentHashMap<String, ByteArray>()
        val cache = PageTranslationCache(
            readDisk = { host, key -> disk["$host::$key"] ?: ByteArray(0) },
            writeDisk = { host, key, _, bytes -> disk["$host::$key"] = bytes },
        )
        val activeCalls = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val calls = AtomicInteger(0)
        val engine = TranslationEngine(
            cache = cache,
            models = null,
            llmBatchExecutor = { payloadJson ->
                val cur = activeCalls.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                val n = calls.incrementAndGet()
                try {
                    delay(20L)
                    val obj = RustBridge.json.parseToJsonElement(payloadJson) as JsonObject
                    val items = obj["items"] as JsonArray
                    TextTranslationBatchResponseDto(
                        blocks = items.map { el ->
                            val item = el as JsonObject
                            val id = (item["id"] as JsonPrimitive).content
                            val text = (item["text"] as JsonPrimitive).content
                            TranslatedBlockResultDto(id, "V$n:$text")
                        },
                    )
                } finally {
                    activeCalls.decrementAndGet()
                }
            },
        )
        val blocks = (0 until 15).map { i -> TranslationBlock("b-$i", "Sample block $i text", "en") }
        val settings = TranslationSettings(nativeEngine = TranslationEngineKind.LLM, batchItems = 5)
        val scope = cache.pageKey("p1", "example.com", "https://example.com/single", "ru")
        val modelJson = """{"id":"llm-1","modelName":"gpt-4o-mini","baseUrl":"https://api.example/v1"}"""

        val fresh = engine.translate(
            blocks = blocks,
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = settings,
            scope = scope,
            modelJson = modelJson,
            useCache = true,
            storeCache = true,
            maxParallelRequests = 1,
        )
        assertFalse(fresh.allFromCache)
        assertEquals(1, maxConcurrent.get())

        val cached = engine.translate(
            blocks = blocks,
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = settings,
            scope = scope,
            modelJson = modelJson,
            useCache = true,
            maxParallelRequests = 1,
        )
        assertTrue(cached.allFromCache)

        val bypassed = engine.translate(
            blocks = blocks,
            target = "ru",
            kind = TranslationEngineKind.LLM,
            settings = settings,
            scope = scope,
            modelJson = modelJson,
            useCache = false,
            storeCache = true,
            maxParallelRequests = 1,
        )
        assertFalse(bypassed.allFromCache)
        assertEquals(6, calls.get())
        assertTrue(bypassed.blocks.all { block -> !block.translatedText.startsWith("V1:") && !block.translatedText.startsWith("V2:") })
    }

    @Test
    fun translatePackagedDocumentKeepsOriginalTextWhenTranslatorOmitsBlock() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val xhtml = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>KeepOriginal</p><p>TranslateMe</p></body></html>"""
        val epubBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zip ->
                zip.putNextEntry(ZipEntry("mimetype"))
                zip.write("application/epub+zip".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("chapter1.xhtml"))
                zip.write(xhtml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            baos.toByteArray()
        }
        val outDir = Files.createTempDirectory("mb-epub-tr-test").toFile()
        try {
            val dest = File(outDir, "out.epub")
            translatePackagedDocument(
                context = app,
                source = LocalDocumentSource(name = "sample.epub", bytes = epubBytes),
                destination = dest,
                translate = { blocks ->
                    blocks.filter { it.text == "TranslateMe" }
                        .map { TranslatedBlockResultDto(it.id, "TranslatedValue") }
                },
            )
            val chapterOut = ZipInputStream(dest.inputStream()).use { zis ->
                generateSequence { zis.nextEntry }.firstOrNull { it.name == "chapter1.xhtml" }?.let {
                    zis.readBytes().toString(Charsets.UTF_8)
                }.orEmpty()
            }
            assertTrue("Expected omitted block to retain original text, got: $chapterOut", chapterOut.contains("KeepOriginal"))
            assertTrue("Expected translated block text, got: $chapterOut", chapterOut.contains("TranslatedValue"))
        } finally {
            outDir.deleteRecursively()
        }
    }
}
