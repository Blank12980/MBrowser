package app.mbrowser.engine.translation

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.llm.LocalLlmStore
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import com.sun.net.httpserver.HttpServer
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class MlStoreAdaptersAndComicCoverageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildValidGguf(arch: String = "qwen2"): ByteArray {
        val out = ByteArrayOutputStream()
        fun u32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun u64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun str(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            u64(b.size.toLong())
            out.write(b)
        }
        out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
        u32(3)
        u64(1L)
        u64(4L)
        str("general.architecture"); u32(8); str(arch)
        str("$arch.context_length"); u32(4); u32(4096)
        str("tokenizer.chat_template"); u32(8); str("{system}{user}")
        str("general.name"); u32(8); str("Test $arch")
        out.write(ByteArray(20 * 1024))
        return out.toByteArray()
    }

    @Test
    fun translationModelPackageCoversAllKnownIdsLanguagesLicensesAndProgress() {
        val knownIds = listOf(
            "sts-sensevoice", "sts-dmitri", "sts-irina", "sts-silero", "offline-agent-qwen35",
            "manga-ocr", "comic-detector", "comic-detector-v4-int8", "paddle-v6-det",
            "paddle-v6-rec", "paddle-v6-tiny-rec", "paddle-v5-ko", "paddle-v5-cyrillic",
            "lama", "migan", "hy-mt2-1.8b-q4", "local-llm-llama32-1b", "local-llm-gemma3-1b",
            "local-llm-qwen3-1.7b", "local-llm-qwen35-2b", "local-llm-phi4-mini", "local-llm-qwen3-4b",
        )
        val runtimes = listOf("speech", "ocr", "detector", "inpaint", "offline_agent", "local_llm", "slm_gguf", "marian")
        knownIds.forEachIndexed { idx, id ->
            val pack = TranslationModelPackage(
                id = id,
                runtime = runtimes[idx % runtimes.size],
                source = "en",
                target = "ru",
                repository = "repo/$id",
                revision = "rev1",
                licenseId = "apache-2.0",
                files = listOf(TranslationModelFile("a.bin", "https://example.com/a.bin", 1024L, "0".repeat(64))),
            )
            assertTrue(pack.displayTitle.isNotBlank())
            assertTrue(pack.subtitle.isNotBlank())
            assertTrue(pack.label.isNotBlank())
            assertEquals("Apache 2.0", pack.licenseLabel)
            assertEquals(1024L, pack.bytes)
            assertNotNull(pack.category)
        }
        val langs = listOf("ru", "en", "fr", "de", "it", "nl", "ko", "ja", "zh", "ar", "ca", "es", "el", "tr", "gl", "eu", "uk", "pl")
        langs.forEach { code ->
            val marian = TranslationModelPackage("marian-$code-ru", "marian", code, "ru", "r", "1", "cc-by-nc-4.0", emptyList())
            val tflite = TranslationModelPackage("tf-$code-ru", "tflite", code, "ru", "r", "1", "mit", emptyList())
            assertTrue(marian.displayTitle.contains("MarianMT"))
            assertTrue(marian.subtitle.isNotBlank())
            assertEquals("CC BY-NC 4.0", marian.licenseLabel)
            assertTrue(tflite.label.startsWith("OPUS-MT Tiny"))
            assertTrue(tflite.displayTitle.startsWith("OPUS-MT Tiny"))
            assertTrue(tflite.subtitle.isNotBlank())
            assertEquals("MIT", tflite.licenseLabel)
        }
        val nllb = TranslationModelPackage("nllb-x", "nllb", "en", "ru", "repo", "1", "", emptyList())
        val other = TranslationModelPackage("other-x", "custom", "en", "ru", "repo", "1", "gpl-3.0", emptyList())
        assertTrue(nllb.label.contains("NLLB"))
        assertTrue(nllb.displayTitle.contains("NLLB"))
        assertTrue(nllb.subtitle.isNotBlank())
        assertTrue(nllb.licenseLabel.isNotBlank())
        assertEquals("other-x", other.displayTitle)
        assertEquals("repo", other.subtitle)
        assertEquals("GPL-3.0", other.licenseLabel)

        ModelPackageCategory.entries.forEach { assertTrue(it.label.isNotBlank()) }
        ModelTransferPhase.entries.forEach { assertTrue(it.label.isNotBlank()) }
        val p = ModelTransferProgress("id", "lbl", ModelTransferPhase.DOWNLOADING, downloadedBytes = 50, totalBytes = 200)
        assertEquals(25, p.percent)
        assertNull(p.copy(indeterminate = true).fraction)
        assertNull(p.copy(totalBytes = 0L).percent)
    }

    @Test
    fun localLlmStoreHandlesUriImportQuarantineSanitizeAndUrlValidation() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val models = TranslationModelStore(ctx)
        val store = LocalLlmStore(ctx, models)
        val registryFile = File(ctx.filesDir, "local_llms/registry.json").apply {
            parentFile?.mkdirs()
            writeText("{corrupt json")
        }
        store.deleteCustomModel("missing-id")
        assertFalse(registryFile.exists())

        val uri = Uri.parse("content://app.mbrowser.test/model.gguf")
        Shadows.shadowOf(ctx.contentResolver).registerInputStream(uri, ByteArrayInputStream(buildValidGguf("llama")))
        val progressSeen = mutableListOf<Pair<Long, Long>>()
        val revBefore = store.revision.value
        val entry = store.importFromUri(uri, customDisplayName = "  DemoModel.gguf ") { got, tot ->
            progressSeen += got to tot
        }
        assertEquals("DemoModel", entry.displayName)
        assertTrue(store.revision.value > revBefore)
        assertTrue(progressSeen.isNotEmpty())
        assertTrue(File(entry.localPath).isFile)
        store.deleteCustomModel(entry.id)
        assertFalse(File(entry.localPath).exists())

        val sanitized = store.sanitizeConfig(
            LocalLlmConfig(
                ctxSize = 100,
                threads = 99,
                maxTokens = 99999,
                temperature = Float.NaN,
                topP = Float.POSITIVE_INFINITY,
                repeatPenalty = 5.0f,
                systemPrompt = "s".repeat(5000),
                chatTemplateOverride = "t".repeat(9000),
            ),
        )
        assertEquals(512, sanitized.ctxSize)
        assertEquals(16, sanitized.threads)
        assertEquals(384, sanitized.maxTokens)
        assertEquals(0.7f, sanitized.temperature, 0.001f)
        assertEquals(0.9f, sanitized.topP, 0.001f)
        assertEquals(1.5f, sanitized.repeatPenalty, 0.001f)
        assertEquals(4000, sanitized.systemPrompt.length)
        assertEquals(8192, sanitized.chatTemplateOverride.length)

        assertEquals("1.1.1.1", store.validatePublicHttpsUrl("https://1.1.1.1/m.gguf").host)
        assertTrue(store.isNonPublicAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(store.isNonPublicAddress(InetAddress.getByName("192.168.1.5")))
        assertFalse(store.isNonPublicAddress(InetAddress.getByName("1.1.1.1")))
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 8080))
        assertEquals("example.invalid", store.validatePublicHttpsUrl("https://example.invalid/m.gguf", proxy).host)
        assertTrue(runCatching { store.validatePublicHttpsUrl("http://1.1.1.1/m.gguf") }.isFailure)
        assertTrue(runCatching { store.validatePublicHttpsUrl("https://user@1.1.1.1/m.gguf") }.isFailure)
        assertTrue(runCatching { store.validatePublicHttpsUrl("https://localhost/m.gguf") }.isFailure)
        assertTrue(runCatching { store.validatePublicHttpsUrl("https://10.0.0.1/m.gguf") }.isFailure)
        assertTrue(
            runCatching {
                store.downloadFromHttpsUrl("https://1.1.1.1/m.gguf", expectedSha256 = "bad")
            }.isFailure,
        )
    }

    @Test
    fun modelDownloadsAndServiceLifecycleEmitProgressAndNotifications() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val revBefore = ModelDownloads.revision.value
        ModelDownloads.catalogChanged()
        assertTrue(ModelDownloads.revision.value > revBefore)

        val notifier = ModelDownloads.notifierFactory(ctx)
        assertNotNull(notifier.modelsNotification(emptyList()))
        val activeOne = ModelTransferProgress("m1", "Model 1", ModelTransferPhase.DOWNLOADING, 40, 100)
        val activeTwo = ModelTransferProgress("m2", "Model 2", ModelTransferPhase.CONNECTING, indeterminate = true)
        assertNotNull(notifier.modelsNotification(listOf(activeOne)))
        assertNotNull(notifier.modelsNotification(listOf(activeOne, activeTwo)))
        notifier.updateModels(listOf(activeOne))

        val controller = Robolectric.buildService(ModelDownloadService::class.java).create()
        val service = controller.get()
        assertNull(service.onBind(null))
        assertEquals(
            android.app.Service.START_NOT_STICKY,
            service.onStartCommand(Intent(ctx, ModelDownloadService::class.java), 0, 1),
        )
        service.onTimeout(1, 0)
        controller.destroy()

        val msgs = mutableListOf<String>()
        val collector = launch { msgs += ModelDownloads.messages.first() }
        ModelDownloads.start(ctx, activeOne) { emit ->
            emit(activeOne.copy(downloadedBytes = 80))
        }
        ModelDownloads.start(ctx, activeOne) { _ ->
            throw IllegalStateException("duplicate should be ignored")
        }
        ShadowLooper.idleMainLooper()
        ModelDownloads.pause("m1")
        ModelDownloads.pauseAll()
        collector.cancel()
    }

    @Test
    fun comicLayoutGroupsBubblesMarksSfxAndComputesBubbleArea() {
        val bubble = NormalizedRect(0.1f, 0.1f, 0.6f, 0.6f)
        val emptyBubble = NormalizedRect(0.7f, 0.1f, 0.95f, 0.4f)
        val d1 = NormalizedRect(0.2f, 0.2f, 0.4f, 0.3f)
        val d2 = NormalizedRect(0.22f, 0.35f, 0.45f, 0.45f)
        val free1 = NormalizedRect(0.1f, 0.7f, 0.3f, 0.85f)
        val freeDup = NormalizedRect(0.105f, 0.705f, 0.295f, 0.845f)
        val detections = listOf(
            ComicDetection(bubble, ComicDetectionKind.BUBBLE, 0.95f),
            ComicDetection(emptyBubble, ComicDetectionKind.BUBBLE, 0.9f),
            ComicDetection(d1, ComicDetectionKind.DIALOGUE, 0.9f),
            ComicDetection(d2, ComicDetectionKind.DIALOGUE, 0.88f),
            ComicDetection(free1, ComicDetectionKind.FREE_TEXT, 0.8f),
            ComicDetection(freeDup, ComicDetectionKind.FREE_TEXT, 0.75f),
        )
        val areas = comicRecognitionAreas(detections)
        assertEquals(3, areas.size)

        val laidOut = attachComicLayout(
            listOf(
                OcrLine("Bottom", d2, emptyList(), confidence = 0.8f),
                OcrLine("Top", d1, emptyList(), confidence = 0.9f),
                OcrLine("BOOM", free1, emptyList(), confidence = 0.7f),
                OcrLine("Not sfx!", free1, emptyList(), confidence = 0.7f),
            ),
            detections,
        )
        val merged = laidOut.first { it.speechBubble != null }
        assertEquals("Top Bottom", merged.text)
        assertTrue(laidOut.first { it.text == "BOOM" }.soundEffect)
        assertFalse(laidOut.first { it.text == "Not sfx!" }.soundEffect)

        val bmp = Bitmap.createBitmap(100, 80, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        for (x in 0 until 100) {
            bmp.setPixel(x, 0, Color.BLACK)
            bmp.setPixel(x, 79, Color.BLACK)
        }
        val inner = bubbleTextArea(bmp, NormalizedRect(0f, 0f, 1f, 1f), NormalizedRect(0.4f, 0.4f, 0.6f, 0.6f))
        assertNotNull(inner)
        assertNull(bubbleTextArea(bmp, NormalizedRect(0f, 0f, 1f, 1f), NormalizedRect(0.01f, 0.01f, 0.02f, 0.02f)))
    }

    @Test
    fun paddleVlOcrAndAdaptersValidateAndParseResponses() = runTest {
        val statusCode = intArrayOf(200)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/layout-parsing") { exchange ->
            val resp = """
                {
                  "result": {
                    "layoutParsingResults": [{
                      "prunedResult": {
                        "parsing_res_list": [
                          {"block_label": "text", "block_content": "Valid line", "block_bbox": [10, 20, 90, 60]},
                          {"block_label": "image", "block_content": "Skip me", "block_bbox": [0, 0, 50, 50]},
                          {"block_label": "text", "block_content": "   ", "block_bbox": [0, 0, 50, 50]},
                          {"block_label": "text", "block_content": "Zero", "block_bbox": [10, 10, 10, 10]}
                        ]
                      }
                    }]
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(statusCode[0], resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            val lines = paddleVlOcr(bmp, "http://127.0.0.1:${server.address.port}", Proxy.NO_PROXY)
            assertEquals(1, lines.size)
            assertEquals("Valid line", lines[0].text)

            statusCode[0] = 500
            assertTrue(runCatching { paddleVlOcr(bmp, "http://127.0.0.1:${server.address.port}/layout-parsing", Proxy.NO_PROXY) }.isFailure)
            assertTrue(runCatching { paddleVlOcr(bmp, "   ", Proxy.NO_PROXY) }.isFailure)
            assertTrue(runCatching { paddleVlOcr(bmp, "ftp://127.0.0.1/x", Proxy.NO_PROXY) }.isFailure)
            assertTrue(runCatching { mlKitOcr(bmp, "ru") }.isFailure)
            assertTrue(mangaOcr(bmp, emptyList(), tmp.root).isEmpty())
            val cropped = cropImage(bmp, NormalizedRect(0.1f, 0.2f, 0.5f, 0.6f))
            assertTrue(cropped.width > 0 && cropped.height > 0)
            assertEquals(0, imagePixelBounds(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), NormalizedRect(0f, 0f, 1f, 1f)).left)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun translationRetouchingCoversAllModesOnLightDarkAndTexturedBitmaps() = runTest {
        val light = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            for (x in 12..24) setPixel(x, 10, Color.BLACK)
        }
        val dark = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLACK)
            for (x in 12..24) setPixel(x, 10, Color.WHITE)
        }
        val textured = Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val c = if (x % 2 == 0) 210 else 175
                    setPixel(x, y, Color.rgb(c, c, c))
                }
            }
            for (y in 70..130) {
                for (x in 70..130) setPixel(x, y, Color.BLACK)
            }
        }
        val fakeDir = tmp.newFolder("fake-inpaint")
        assertNull(TranslationRetouching(TranslationRetouch.OVERLAY, fakeDir).restore(light))
        assertNull(TranslationRetouching(TranslationRetouch.FILL, fakeDir).restore(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)))
        assertNull(TranslationRetouching(TranslationRetouch.FILL, fakeDir).restore(Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }))

        assertNotNull(TranslationRetouching(TranslationRetouch.FILL, fakeDir).restore(light))
        assertNotNull(TranslationRetouching(TranslationRetouch.FILL, fakeDir).restore(dark))
        assertNull(TranslationRetouching(TranslationRetouch.FILL, fakeDir).restore(textured))

        listOf(
            TranslationRetouch.AUTO,
            TranslationRetouch.TELEA,
            TranslationRetouch.NAVIER_STOKES,
            TranslationRetouch.MIGAN,
            TranslationRetouch.LAMA,
        ).forEach { mode ->
            val restoredLight = TranslationRetouching(mode, fakeDir, fakeDir).restore(light)
            assertNotNull("mode=$mode light", restoredLight)
            val restoredTex = TranslationRetouching(mode, fakeDir, fakeDir).restore(textured)
            assertNotNull("mode=$mode textured", restoredTex)
        }
    }

    @Test
    fun pdfTranslationPoolSlmAndTranslationEngineHelpersWorkCleanly() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val layer = PdfPageTextLayer(
            pageIndex = 0,
            lines = listOf(
                OcrLine("Hello PDF", NormalizedRect(0.1f, 0.2f, 0.5f, 0.3f), emptyList()),
                OcrLine("   ", NormalizedRect(0.1f, 0.4f, 0.5f, 0.5f), emptyList()),
            ),
            plainText = "Hello PDF",
            hasRaster = false,
            rotation = 0,
        )
        val regions = layer.nativeTranslationRegions("doc-1")
        assertEquals(1, regions.size)
        val pageTr = PdfPageTranslation(regions, emptyList(), mapOf(regions[0].block.id to "Привет"))
        assertEquals(1, pageTr.all.size)

        val lockedPdf = File(tmp.root, "locked.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            val perms = AccessPermission().apply { setCanModify(false) }
            doc.protect(StandardProtectionPolicy("owner", "user", perms))
            doc.save(lockedPdf)
        }
        val lockedSrc = app.mbrowser.engine.LocalDocumentSource(name = "locked.pdf", path = lockedPdf.absolutePath)
        val lockedOut = File(tmp.root, "locked-out.pdf")
        assertTrue(
            runCatching {
                exportTranslatedPdf(ctx, lockedSrc, "user", lockedOut, raster = false) { _, _ ->
                    PdfPageTranslation(emptyList(), emptyList(), emptyMap())
                }
            }.isFailure,
        )

        val missingDir = tmp.newFolder("empty-migan")
        assertFalse(OfflineMlRuntimePool.isDirectoryInUse(missingDir))
        assertFalse(OfflineMlRuntimePool.isFileInUse(File(missingDir, "x.gguf")))
        assertNull(OfflineMlRuntimePool.activeLocalLlmPath)
        OfflineMlRuntimePool.evictAll()
        OfflineMlRuntimePool.tryEvictIdle()
        OfflineMlRuntimePool.evictHeavyOnMemoryPressure()
        OfflineMlRuntimePool.clearLocalSlm()
        OfflineMlRuntimePool.clearLocalSlmMemory()
        assertTrue(runCatching { OfflineMlRuntimePool.withMigan(missingDir) { it } }.isFailure)

        assertEquals(
            mapOf(0 to "One", 1 to "Two"),
            parseNumberedSlmOutput(listOf("[0] One", "[1] Two", "[9] Bad", "plain").joinToString("\n"), 2),
        )
        assertTrue(LocalSlmTranslator.translateWithHyMt2(emptyList(), "ru", File(tmp.root, "x.gguf")).isEmpty())
        assertTrue(LocalSlmTranslator.polishWithHyMt2(emptyList(), "ru", File(tmp.root, "x.gguf")).texts.isEmpty())

        TranslationStage.entries.forEach { assertTrue(it.label.isNotBlank()) }
        ImageTranslationStage.entries.forEach {
            assertTrue(it.label.isNotBlank())
            it.isInFlight
        }
        val progress = TranslationProgressState(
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
        assertEquals(2, progress.processedImages)
        assertEquals(1, progress.queuedImages)
        assertTrue(progress.percent in 1..99)
        assertEquals(1f, progress.copy(stage = TranslationStage.READY).overallFraction)
        assertEquals(
            TranslationOcr.PADDLE,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "en-US", hasPaddle = true),
        )
        assertEquals(
            TranslationOcr.ML_KIT,
            resolveEffectiveOcrForLanguage(TranslationSettings(ocr = TranslationOcr.MANGA), "ko", hasPaddle = false),
        )
        val cacheId = TranslationEngine.computeCacheIdentity(TranslationEngineKind.LLM, "p", "ru", TranslationSettings())
        assertTrue(cacheId.contains("LLM"))
        val batches = boundedTranslationBatches(
            List(12) { TranslationBlock("b$it", "Sample sentence $it") },
            compactForParallelLlm = true,
        )
        assertTrue(batches.size >= 2)
        assertEquals(3, translationWindows(longArrayOf(40, 40, 40), 50, 5).size)
    }
}
