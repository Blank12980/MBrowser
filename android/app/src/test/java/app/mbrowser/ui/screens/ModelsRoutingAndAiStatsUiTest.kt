package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.LocalLlmSource
import app.mbrowser.data.TtsVoice
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class ModelsRoutingAndAiStatsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun modelsRoutingVoicesLocalAndAiStatsScreensRenderAllSections() = withReadyTestViewModel { _, vm ->
        val provider = AiProvider(id = "prov-1", name = "Demo Provider", baseUrl = "https://api.example.com/v1")
        val apiKey = AiApiKey(id = "key-1", providerId = "prov-1", label = "Primary Key")
        val llmModel = AiModelConfig(
            id = "m-llm",
            modelId = "gpt-demo",
            displayName = "Demo LLM",
            apiKeyId = "key-1",
            role = AiModelRole.LLM,
        )
        val ttsModel = AiModelConfig(
            id = "m-tts",
            modelId = "tts-demo",
            displayName = "Demo TTS",
            apiKeyId = "key-1",
            role = AiModelRole.TTS,
        )
        val voice = TtsVoice(id = "v-1", name = "Alloy", voiceId = "alloy", supportedModelIds = listOf("m-tts"))
        val localEntry = LocalLlmEntry(
            id = "loc-1",
            displayName = "Local Qwen Test",
            fileName = "qwen.gguf",
            localPath = "/tmp/qwen.gguf",
            sizeBytes = 512_000_000L,
            sha256 = "0".repeat(64),
            source = LocalLlmSource.IMPORTED,
        )
        val logs = listOf(
            AiRequestTelemetryDto(
                id = "t-1",
                timestampMs = System.currentTimeMillis(),
                feature = "agent",
                provider = "Demo Provider",
                modelName = "gpt-demo",
                role = "LLM",
                status = "ok",
                proxyUsed = "direct",
                inputTokens = 120,
                outputTokens = 80,
                totalTokens = 200,
                costUsd = 0.002,
                totalDurationMs = 450L,
            ),
        )
        val baseState = vm.uiState.value.copy(
            aiProviders = listOf(provider),
            aiApiKeys = listOf(apiKey),
            aiModels = listOf(llmModel, ttsModel),
            ttsVoices = listOf(voice),
            aiLogs = logs,
        )
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                val c = MBrowserColors
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> ModelsScreen(baseState, vm, onBack = { Unit })
                        1 -> LazyColumn {
                            routingTabItems(baseState, vm, c, onSwitchToModels = { Unit }, onEditRoute = { Unit })
                        }
                        2 -> RoutingFeaturePickerSheet(
                            feature = AiRoutingFeature.TEXT_TRANSLATION,
                            state = baseState,
                            viewModel = vm,
                            onDismiss = { Unit },
                            onOpenModelsTab = { Unit },
                        )
                        3 -> OfflineAgentModelCard(baseState, vm)
                        4 -> LazyColumn {
                            voicesTabItems(baseState, vm, c, onEditVoice = { Unit })
                        }
                        5 -> VoiceEditSheet(
                            state = baseState,
                            editingVoice = voice,
                            voicePreselectedModelId = "m-tts",
                            activeEditingModelId = "m-tts",
                            viewModel = vm,
                            onLinkVoiceToModel = { _, _ -> Unit },
                            onDismiss = { Unit },
                        )
                        6 -> LazyColumn {
                            localModelsTabItems(baseState, vm, c, onConfigureEntry = { Unit }, onOpenImportSheet = { Unit })
                        }
                        7 -> LocalModelConfigSheet(localEntry, vm, onDismiss = { Unit })
                        8 -> LocalModelImportSheet(vm, onDismiss = { Unit })
                        9 -> ProviderEditSheet(baseState, provider, vm, onDismiss = { Unit })
                        10 -> ApiKeyEditSheet(baseState, apiKey, vm, onDismiss = { Unit })
                        11 -> AiStatsScreen(baseState, vm, onBack = { Unit }, onOpenLogOptions = { Unit })
                        12 -> LazyColumn {
                            aiStatsSummaryItems(logs, c, onOpenLogs = { Unit })
                        }
                        13 -> AiLogOptionsSheet(baseState, vm, onDismiss = { Unit })
                    }
                }
            }
        }
        (0..13).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(buildVoiceOptionLabels(listOf(voice)).containsKey("v-1"))
        assertEquals("••••••••", maskApiKeyForDisplay("short"))
        assertTrue(maskApiKeyForDisplay("sk-1234567890abcdef").endsWith("cdef"))
        assertTrue(composeRule.onAllNodesWithText("", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
