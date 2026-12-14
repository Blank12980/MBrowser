package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.sts.StsMode
import app.mbrowser.engine.sts.StsOptions
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.MBrowserUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DubbingFormTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun offlineOnlyUsesLocalModelsAndExplicitFileAction() {
        var chosen: StsOptions? = null
        val state = MBrowserUiState(translationSettings = TranslationSettings(offlineOnly = true))
        compose.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DubbingForm(state, file = true, onStart = { opts, _ -> chosen = opts }, onCatalog = {})
                }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithText(ctx.getString(app.mbrowser.engine.ml.R.string.ml_sts_mode_offline)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.dub_keep_original_track)).performScrollTo().performClick()
        assertNull(chosen)
        compose.onNodeWithText(ctx.getString(R.string.dub_translate_file_btn)).performScrollTo().assertIsEnabled().performClick()
        assertEquals(StsMode.OFFLINE, chosen?.mode)
        assertEquals(true, chosen?.keepOriginal)
        assertEquals("dmitri", chosen?.voice)
    }

    @Test
    fun homeWithoutFileCannotStartAnImplicitMediaRequest() {
        compose.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DubbingForm(MBrowserUiState(), file = false, onStart = { _, _ -> error("Unexpected request") }, onCatalog = {})
                }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithText(ctx.getString(R.string.dub_translate_page_btn)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun initialOptionsPreserveSelectionAcrossRetry() {
        var chosen: StsOptions? = null
        val saved = StsOptions(mode = StsMode.HYBRID, source = "ja", target = "en", keepOriginal = true)
        val state = MBrowserUiState(
            aiApiKeys = listOf(AiApiKey("k1", "OpenRouter", "openrouter", "sk-test")),
            aiModels = listOf(
                AiModelConfig("llm1", "google/gemini-2.5-flash", "Gemini", "k1", AiModelRole.LLM),
                AiModelConfig("tts1", "fish-audio/s3-pro:free", "Fish", "k1", AiModelRole.TTS),
            ),
        )
        compose.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DubbingForm(
                        state = state,
                        file = true,
                        onStart = { opts, _ -> chosen = opts },
                        initialOptions = saved,
                        onCatalog = {},
                    )
                }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithText(ctx.getString(app.mbrowser.engine.ml.R.string.ml_sts_mode_hybrid)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.dub_translate_file_btn)).performScrollTo().assertIsEnabled().performClick()
        assertEquals(StsMode.HYBRID, chosen?.mode)
        assertEquals("ja", chosen?.source)
        assertEquals("en", chosen?.target)
        assertEquals(true, chosen?.keepOriginal)
    }

    @Test
    fun transcribeOnlyModeWorksOfflineWithAutoLanguage() {
        var chosen: StsOptions? = null
        val state = MBrowserUiState(translationSettings = TranslationSettings(offlineOnly = true))
        compose.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DubbingForm(
                        state = state,
                        file = true,
                        onStart = { opts, _ -> chosen = opts },
                        initialOptions = StsOptions(mode = StsMode.TRANSCRIBE_ONLY, source = "auto"),
                        onCatalog = {},
                    )
                }
            }
        }
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithText(ctx.getString(app.mbrowser.engine.ml.R.string.ml_sts_mode_transcribe)).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.dub_transcribe_file_btn)).performScrollTo().assertIsEnabled().performClick()
        assertEquals(StsMode.TRANSCRIBE_ONLY, chosen?.mode)
        assertEquals("auto", chosen?.source)
    }

    @Test
    fun speechLeaseBlocksModelDeletionUntilReleased() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val store = TranslationModelStore(ctx)
        val pack = store.packages.first { it.id == "sts-silero" }
        val dir = File(File(File(ctx.filesDir, "translation-models"), pack.id), pack.revision)
        dir.mkdirs()
        try {
            File(dir, ".verified").writeText("")
            pack.files.forEach { File(dir, it.name).writeBytes(ByteArray(it.bytes.toInt())) }
            val lease = store.leaseInstalledPath(pack.id)
            assertTrue(lease != null)
            assertTrue(runCatching { runBlocking { store.delete(pack.id) } }.isFailure)
            lease!!.second()
            store.delete(pack.id)
            assertFalse(store.installed(pack))
        } finally {
            dir.parentFile?.deleteRecursively()
        }
    }
}
