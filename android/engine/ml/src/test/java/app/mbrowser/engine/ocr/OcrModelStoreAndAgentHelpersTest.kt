package app.mbrowser.engine.ocr

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineCommand
import app.mbrowser.engine.agent.OfflineJsonStreamExtractor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OcrModelStoreAndAgentHelpersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var store: OcrModelStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "ocr_models").deleteRecursively()
        store = OcrModelStore(app)
    }

    @After
    fun tearDown() {
        File(app.filesDir, "ocr_models").deleteRecursively()
    }

    @Test
    fun ocrModelStoreValidatesUrlsImportsAndManagesLanguagePacks() = runBlocking {
        assertFalse(store.paddleStatus().ready)
        assertTrue(store.availableTesseractLanguages().any { it.code == "rus" })
        assertTrue(store.validateModelUrl("https://huggingface.co/model.onnx"))
        assertFalse(store.validateModelUrl("http://huggingface.co/model.onnx"))
        assertFalse(store.validateModelUrl("file:///etc/passwd"))

        assertEquals(Proxy.NO_PROXY, OcrModelStore.buildJavaProxy("DIRECT", "127.0.0.1", 1080))
        assertEquals(Proxy.Type.SOCKS, OcrModelStore.buildJavaProxy("SOCKS5", "127.0.0.1", 9050).type())
        assertEquals(Proxy.Type.HTTP, OcrModelStore.buildJavaProxy("HTTP", "127.0.0.1", 8080).type())

        val validModel = tempFolder.newFile("eng.traineddata").apply { writeBytes(ByteArray(12_000) { 1 }) }
        val tinyModel = tempFolder.newFile("tiny.bin").apply { writeBytes(ByteArray(10)) }

        assertTrue(store.importModelFile(Uri.fromFile(validModel), "../escape").isFailure)
        assertTrue(store.importModelFile(Uri.fromFile(tinyModel), "eng").isFailure)

        val importedTess = store.importModelFile(Uri.fromFile(validModel), "eng_traineddata").getOrThrow()
        assertTrue(importedTess.isFile)
        assertEquals(listOf("eng"), store.installedTesseractCodes())
        assertTrue(store.isTesseractReady(listOf("eng", "rus")))
        assertEquals("eng", store.resolveTesseractLanguageSpec(listOf("rus", "eng")))

        store.deleteTesseractLanguage("../bad")
        assertEquals(listOf("eng"), store.installedTesseractCodes())
        store.deleteTesseractLanguage("eng")
        assertTrue(store.installedTesseractCodes().isEmpty())

        val dictFile = tempFolder.newFile("dict.txt").apply { writeBytes(ByteArray(256) { 'a'.code.toByte() }) }
        assertTrue(store.importModelFile(Uri.fromFile(dictFile), "paddle_dict").isSuccess)
        assertTrue(store.paddleStatus().dictInstalled)
        store.clearPaddleModels()
        assertFalse(store.paddleStatus().dictInstalled)
    }

    @Test
    fun offlineJsonStreamExtractorHandlesSplitUtf8AndEscapesAndCommandBounds() {
        val extractor = OfflineJsonStreamExtractor()
        val payload = """{"action":"done","text":"Привет\n\"Мир\"\\ok \u0041"}""".toByteArray(Charsets.UTF_8)
        var lastExtracted: String? = null
        // Feed 2 bytes at a time so Cyrillic UTF-8 multi-byte codepoints split across chunks.
        for (idx in payload.indices step 2) {
            val end = minOf(idx + 2, payload.size)
            lastExtracted = extractor.feed(payload.copyOfRange(idx, end))
        }
        val expectedText = buildString {
            append("Привет")
            append('\n')
            append('"')
            append("Мир")
            append('"')
            append('\\')
            append("ok A")
        }
        assertEquals(expectedText, lastExtracted)

        val askExtractor = OfflineJsonStreamExtractor()
        assertEquals("Confirm?", askExtractor.feed("""{"action":"ask_user","text":"Confirm?"}""".toByteArray()))

        val navExtractor = OfflineJsonStreamExtractor()
        assertNull(navExtractor.feed("""{"action":"navigate","text":"https://example.org"}""".toByteArray()))

        assertNotNull(OfflineCommand("done", text = "ok").validated())
        assertEquals(OfflineAction.CLICK_LINK, OfflineCommand("click_link", id = 1).validated())
        assertNull(OfflineCommand("unknown_action").validated())
        assertNull(OfflineCommand("click_link", id = 0).validated())
        assertNull(OfflineCommand("click_link", id = 101).validated())
        assertNull(OfflineCommand("done", text = "ok", id = 1).validated())
        assertNull(OfflineCommand("navigate", text = "a".repeat(3201)).validated())
        assertNull(OfflineCommand("tabs", text = "extra").validated())
    }
}
