package app.mbrowser.engine.ocr

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.OcrSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class OcrEngineManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parseYamlCharacterDictHandlesQuotedPlainAndStopsAtNextKey() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val manager = OcrEngineManager(ctx)
        val yml = File(tmp.root, "inference.yml").apply {
            writeText(
                """
                Global:
                  use_gpu: false
                PostProcess:
                  character_dict:
                    - a
                    - 'b'
                    - "c"
                    - я
                OtherSection:
                  key: value
                """.trimIndent(),
            )
        }
        assertEquals(listOf("a", "b", "c", "я"), manager.parseYamlCharacterDict(yml))
        val emptyYml = File(tmp.root, "empty.yml").apply { writeText("Global:\n  x: 1\n") }
        assertTrue(manager.parseYamlCharacterDict(emptyYml).isEmpty())
    }

    @Test
    fun resolvedEngineAndAvailabilitySummaryRespectPreferenceAndClearCache() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val manager = OcrEngineManager(ctx)

        assertEquals(OcrEngineKind.TESSERACT_5, manager.resolvedEngine(OcrSettings(preferredEngine = "TESSERACT_5")))
        assertEquals(OcrEngineKind.PADDLE_OCR, manager.resolvedEngine(OcrSettings(preferredEngine = "PADDLE_OCR")))
        assertEquals(OcrEngineKind.XIAOMI_OCR_0, manager.resolvedEngine(OcrSettings(preferredEngine = "AUTO")))

        val summaryNoVision = manager.availabilitySummary(OcrSettings(preferredEngine = "AUTO"), hasVisionFallback = false)
        assertTrue(summaryNoVision.isNotBlank())
        val summaryVision = manager.availabilitySummary(OcrSettings(preferredEngine = "AUTO"), hasVisionFallback = true)
        assertTrue(summaryVision.isNotBlank())
        manager.clearCache()
    }
}
