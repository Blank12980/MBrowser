package app.mbrowser.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.mbrowser.R
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.CleanLinkPreviewState
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class TranslationAndPointDialogsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pointImageLinkTextAndAudioDialogsRenderAndToggle() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        var step by mutableIntStateOf(0)
        val imgCtx = PointImageContextState(
            imageId = "img-1",
            imageUrl = "https://example.org/pic.png",
            targetLanguage = "ru",
        )
        val baseState = vm.uiState.value
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                when (step) {
                    0 -> PointImageDialog(contextState = imgCtx, viewModel = vm)
                    1 -> PointLinkDialog(
                        contextState = PointLinkContextState(url = "https://example.org/article", title = "Article"),
                        viewModel = vm,
                        state = baseState,
                    )
                    2 -> CleanLinkPreviewDialog(
                        preview = CleanLinkPreviewState(
                            originalUrl = "https://example.org/?utm_source=x",
                            cleanUrl = "https://example.org/",
                            removedParams = listOf("utm_source"),
                        ),
                        viewModel = vm,
                    )
                    3 -> PointTextDialog(
                        textState = PointTextTranslationState(
                            originalText = "Hello world",
                            translatedText = "Привет мир",
                            showingTranslated = true,
                        ),
                        viewModel = vm,
                    )
                    else -> AudioTranscriptDialog(
                        audioState = AudioTranscriptState(
                            audioUrl = "https://example.org/a.mp3",
                            title = "Audio Clip",
                            transcript = "Spoken words",
                        ),
                        viewModel = vm,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("https://example.org/pic.png").assertIsDisplayed()

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText("https://example.org/article").assertExists()

        composeRule.advanceStep { step = 2 }
        composeRule.onNodeWithText("https://example.org/").assertExists()

        composeRule.advanceStep { step = 3 }
        composeRule.onNodeWithText("Привет мир").assertExists()

        composeRule.advanceStep { step = 4 }
        composeRule.onNodeWithText("Spoken words").assertExists()
        assertTrue(app.getString(R.string.common_image).isNotBlank())
    }

    @Test
    fun translatorSheetAndOperationPickerRender() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        var dismissed = false
        var step by mutableIntStateOf(0)
        val baseState = vm.uiState.value
        composeRule.setContent {
            MBrowserTheme(preference = if (step == 0) ThemePreference.LIGHT else ThemePreference.DARK) {
                if (step == 0) {
                    TranslatorSheetDialog(
                        state = baseState,
                        viewModel = vm,
                        onDismiss = { dismissed = true },
                    )
                } else {
                    TranslationOperationModelPickerSheet(
                        operation = TranslationOperationKind.TEXT_TRANSLATION,
                        state = baseState,
                        viewModel = vm,
                        packages = emptyList(),
                        installedIds = emptySet(),
                        onSwitchOperation = {},
                        onDismiss = { dismissed = true },
                        onOpenAiModels = {},
                        onOpenModelCatalog = {},
                        onOpenOcrSettings = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(app.getString(R.string.tr_sheet_title)).assertIsDisplayed()
        assertTrue(!dismissed)

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText(app.getString(TranslationOperationKind.TEXT_TRANSLATION.titleRes)).assertExists()
    }
}
