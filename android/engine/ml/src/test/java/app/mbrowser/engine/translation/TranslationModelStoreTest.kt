package app.mbrowser.engine.translation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.engine.ml.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranslationModelStoreTest {
    @Test
    fun modelPackageCategoriesTransferProgressAndCatalogInspectionWork() {
        assertTrue(ModelPackageCategory.entries.all { it.label.isNotBlank() && it.labelRes != 0 })
        assertTrue(ModelTransferPhase.entries.all { it.label.isNotBlank() && it.labelRes != 0 })

        val progIndet = ModelTransferProgress("p", "Pack", ModelTransferPhase.CONNECTING, indeterminate = true)
        assertNull(progIndet.fraction)
        assertNull(progIndet.percent)

        val progHalf = ModelTransferProgress(
            packageId = "p",
            label = "Pack",
            phase = ModelTransferPhase.DOWNLOADING,
            downloadedBytes = 50L,
            totalBytes = 100L,
        )
        assertEquals(0.5f, progHalf.fraction!!, 0.001f)
        assertEquals(50, progHalf.percent)

        val progOver = progHalf.copy(downloadedBytes = 200L)
        assertEquals(1f, progOver.fraction!!, 0.001f)
        assertEquals(100, progOver.percent)

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val store = TranslationModelStore(ctx)
        assertNotNull(ctx.getString(R.string.ml_cat_translation))

        val knownIds = listOf(
            "sts-sensevoice", "sts-dmitri", "sts-irina", "sts-silero", "offline-agent-qwen35",
            "manga-ocr", "comic-detector", "comic-detector-v4-int8", "paddle-v6-det",
            "paddle-v6-rec", "paddle-v6-tiny-rec", "paddle-v5-ko", "paddle-v5-cyrillic",
            "lama", "migan", "hy-mt2-1.8b-q4", "local-llm-llama32-1b", "local-llm-gemma3-1b",
            "local-llm-qwen3-1.7b", "local-llm-qwen35-2b", "local-llm-phi4-mini", "local-llm-qwen3-4b",
        )
        for (id in knownIds) {
            val pack = TranslationModelPackage(id, "ocr", "en", "ru", "repo/$id", "v1", "apache-2.0", emptyList())
            assertTrue(pack.displayTitle.isNotBlank())
            assertTrue(pack.subtitle.isNotBlank())
            assertFalse(store.installed(pack))
            assertFalse(store.hasPendingDownload(pack))
            assertFalse(store.hasOlderVersion(pack))
        }

        val synthetic = listOf(
            TranslationModelPackage("t1", "tflite", "en", "ru", "repo/t1", "v1", "apache-2.0", emptyList()),
            TranslationModelPackage("m1", "marian", "ja", "en", "repo/m1", "v1", "cc-by-nc-4.0", emptyList()),
            TranslationModelPackage("n1", "nllb", "", "", "repo/n1", "v1", "mit", emptyList()),
            TranslationModelPackage("u1", "custom", "", "", "repo/u1", "v1", "", emptyList()),
            TranslationModelPackage("u2", "slm_gguf", "", "", "repo/u2", "v1", "bsd-3-clause", emptyList()),
            TranslationModelPackage("s1", "speech", "", "", "repo/s1", "v1", "mit", emptyList()),
            TranslationModelPackage("d1", "detector", "", "", "repo/d1", "v1", "mit", emptyList()),
            TranslationModelPackage("i1", "inpaint", "", "", "repo/i1", "v1", "mit", emptyList()),
            TranslationModelPackage("o1", "offline_agent", "", "", "repo/o1", "v1", "mit", emptyList()),
            TranslationModelPackage("l1", "local_llm", "", "", "repo/l1", "v1", "mit", emptyList()),
        )
        assertEquals(ModelPackageCategory.TRANSLATION, synthetic[0].category)
        assertEquals("Apache 2.0", synthetic[0].licenseLabel)
        assertEquals("CC BY-NC 4.0", synthetic[1].licenseLabel)
        assertEquals("MIT", synthetic[2].licenseLabel)
        assertTrue(synthetic[2].label.contains("NLLB"))
        assertTrue(synthetic[2].subtitle.isNotBlank())
        assertTrue(synthetic[3].licenseLabel.isNotBlank())
        assertEquals("BSD-3-CLAUSE", synthetic[4].licenseLabel)
        assertEquals(ModelPackageCategory.TRANSLATION, synthetic[4].category)
        assertEquals(ModelPackageCategory.SPEECH, synthetic[5].category)
        assertEquals(ModelPackageCategory.DETECTION, synthetic[6].category)
        assertEquals(ModelPackageCategory.INPAINT, synthetic[7].category)
        assertEquals(ModelPackageCategory.OFFLINE_AGENT, synthetic[8].category)
        assertEquals(ModelPackageCategory.LOCAL_LLM, synthetic[9].category)
        assertTrue(synthetic.all { it.label.isNotBlank() && it.displayTitle.isNotBlank() && it.subtitle.isNotBlank() })
        assertEquals(0L, synthetic[0].bytes)
    }
}
