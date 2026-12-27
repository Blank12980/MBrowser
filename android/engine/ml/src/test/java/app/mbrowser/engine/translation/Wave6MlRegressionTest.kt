package app.mbrowser.engine.translation

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.llm.LocalLlmStore
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave6MlRegressionTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun incognitoCleanCanvasDoesNotSpillAndCleanupSweepsStaleFiles() {
        val dir = temp.newFolder("clean_spill")
        val stale = File(dir, "mb_clean_12345.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val keep = File(dir, "other.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val removed = PreparedCleanCanvas.cleanupStaleSpillFiles(dir)
        assertEquals(1, removed)
        assertFalse(stale.exists())
        assertTrue(keep.exists())

        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        PreparedCleanCanvas(bmp, emptyMap(), incognito = true).use { canvas ->
            canvas.spillToDisk()
            assertFalse(canvas.cleanBitmap.isRecycled)
        }
        assertTrue(bmp.isRecycled)
    }

    @Test
    fun xiaomiOcrRejectsRemoteHttpAndAllowsHttpsAndLoopback() {
        val engine = XiaomiOcrEngine()
        assertTrue(runCatching { engine.validateEndpointUrl("http://api.example.com/v1") }.isFailure)
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            engine.validateEndpointUrl("https://api.example.com/v1"),
        )
        assertEquals(
            "http://127.0.0.1:8000/v1/chat/completions",
            engine.validateEndpointUrl("http://127.0.0.1:8000/v1"),
        )
        assertEquals(
            "http://localhost:11434/v1/chat/completions",
            engine.validateEndpointUrl("http://localhost:11434/v1"),
        )
    }

    @Test
    fun packagedXmlDetectsUtf32LeAndAllowsEpub2XhtmlDoctypeSafely() {
        val utf32Entity = "<!DOCTYPE html [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><html/>"
            .toByteArray(Charset.forName("UTF-32LE"))
        val decoded = decodeXmlForSafetyScan(utf32Entity)
        assertTrue(decoded.contains("<!ENTITY"))
        assertTrue(runCatching { parsePackagedXml(utf32Entity) }.isFailure)

        val epub2 = """<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
            |<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello</p></body></html>
        """.trimMargin().toByteArray(Charsets.UTF_8)
        val doc = parsePackagedXml(epub2)
        assertEquals("html", doc.documentElement.localName)
    }

    @Test
    fun localLlmStoreSanitizesContextRelativeMaxTokensNaNFloatsAndPromptCaps() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = LocalLlmStore(app, TranslationModelStore(app))
        val cfg = store.sanitizeConfig(
            LocalLlmConfig(
                ctxSize = 512,
                maxTokens = 2048,
                temperature = Float.NaN,
                topP = Float.POSITIVE_INFINITY,
                repeatPenalty = Float.NEGATIVE_INFINITY,
                systemPrompt = "s".repeat(10_000),
                chatTemplateOverride = "t".repeat(12_000),
            ),
        )
        assertEquals(512, cfg.ctxSize)
        assertEquals(384, cfg.maxTokens)
        assertTrue(cfg.temperature.isFinite())
        assertTrue(cfg.topP.isFinite())
        assertTrue(cfg.repeatPenalty.isFinite())
        assertEquals(4_000, cfg.systemPrompt.length)
        assertEquals(8_192, cfg.chatTemplateOverride.length)
    }

    @Test
    fun mlKitDownloadRespectsOfflineAndProxyGuards() = runBlocking {
        val offlineErr = runCatching {
            MlKitTranslation.download("ru", offlineOnly = true)
        }.exceptionOrNull()
        assertTrue(offlineErr is IllegalStateException)

        val proxyErr = runCatching {
            MlKitTranslation.download("ru", blockNetworkDownloads = true)
        }.exceptionOrNull()
        assertTrue(proxyErr is IOException)
    }

    @Test
    fun ocrYamlDictParserHandlesSingleQuoteEntrySafely() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val recDir = temp.newFolder("rec_yaml")
        File(recDir, "inference.yml").writeText(
            """
            |PostProcess:
            |  character_dict:
            |  - '
            |  - 'a'
            |  - "b"
            """.trimMargin(),
            Charsets.UTF_8,
        )
        val manager = OcrEngineManager(app)
        val dict = manager.parseYamlCharacterDict(File(recDir, "inference.yml"))
        assertEquals(listOf("'", "a", "b"), dict)
    }

    @Test
    fun modelDownloadsPauseAllDoesNotEmitMessageWhenEmpty() = runBlocking {
        ModelDownloads.pauseAll()
        val msg = withTimeoutOrNull(100L) { ModelDownloads.messages.first() }
        assertEquals(null, msg)
    }
}
