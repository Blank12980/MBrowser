package app.mbrowser.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.mbrowser.R
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.ThemePreference
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.StageTimingDto
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class AiScreensCoverageUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun modelEditSheetRendersLlmAndTtsConfigurations() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        val prov = AiProvider("p1", "OpenAI", "https://api.openai.com/v1")
        val key = AiApiKey("k1", "Main", "p1", "sk-test")
        val ttsModel = AiModelConfig("m1", "fish/s1", "Voice", "k1", AiModelRole.TTS)
        val state = vm.uiState.value.copy(
            aiProviders = listOf(prov),
            aiApiKeys = listOf(key),
            aiModels = listOf(ttsModel),
        )
        var dismissed = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                ModelEditSheet(
                    state = state,
                    editingModel = ttsModel,
                    pendingSelectedVoiceForModel = null,
                    onConsumePendingVoice = {},
                    viewModel = vm,
                    onAddVoiceForModel = {},
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onNodeWithText(app.getString(R.string.ai_model_config_title)).assertIsDisplayed()
        assertTrue(!dismissed)
    }

    @Test
    fun aiRequestDetailAgentMessagesAndLogImageViewerRender() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        var step by mutableIntStateOf(0)
        val log = AiRequestTelemetryDto(
            id = "log-1",
            timestampMs = 1_700_000_000_000L,
            feature = "translate",
            provider = "OpenAI",
            modelName = "gpt-4o-mini",
            role = "llm",
            status = "ok",
            proxyUsed = "direct",
            promptTextBlocks = listOf("Hello"),
            responsePreview = "Привет",
            inputTokens = 120,
            outputTokens = 80,
            totalTokens = 200,
            costUsd = 0.00012,
            ttftMs = 120,
            tokensPerSec = 55.0,
            stageTimings = listOf(StageTimingDto("request", 100L)),
        )
        val baseState = vm.uiState.value
        val populated = baseState.copy(
            aiLogs = listOf(log),
            selectedAiLogId = "log-1",
        )
        val missingState = baseState.copy(selectedAiLogId = "missing")
        val imgRef = PromptImageRefDto(label = "sample.png", dataUrl = "data:image/png;base64,AA==", compressedKb = 1.0)

        composeRule.setContent {
            MBrowserTheme(preference = if (step == 1) ThemePreference.DARK else ThemePreference.LIGHT) {
                when (step) {
                    0 -> AiRequestDetailScreen(
                        state = populated,
                        viewModel = vm,
                        onBack = {},
                        onOpenLogOptions = {},
                    )
                    1 -> AiRequestDetailScreen(
                        state = missingState,
                        viewModel = vm,
                        onBack = {},
                        onOpenLogOptions = {},
                    )
                    2 -> AgentMessagesPane(
                        state = baseState,
                        viewModel = vm,
                        hostDomain = "example.org",
                        offlineAgentSelected = true,
                        expandedPatchId = null,
                        onTogglePatch = {},
                        onPendingPatch = {},
                        onPreviewImage = {},
                        onPickAvatar = {},
                        onNewChat = {},
                    )
                    else -> LogImagePreviewItem(imgRef = imgRef, onInspect = {}, onDownload = {})
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("gpt-4o-mini").assertIsDisplayed()

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText(app.getString(R.string.stat_no_entries)).assertExists()

        composeRule.advanceStep { step = 2 }
        composeRule.onNodeWithText(app.getString(R.string.screen_tabs)).assertExists().performClick()

        composeRule.advanceStep { step = 3 }
        composeRule.onNodeWithText("sample.png").assertExists()
    }
}
