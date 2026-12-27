package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class TranslationSettingsAndCatalogUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun translationSettingsCatalogOcrAndTranslatorSheetsRenderAllModes() = withReadyTestViewModel { _, vm ->
        val baseState = vm.uiState.value
        val store = vm.translation.translationModels
        val packages = store.packages
        val progFlow = MutableStateFlow(
            TranslationProgressState(
                active = true,
                stage = TranslationStage.TRANSLATING,
                startedAtMs = System.currentTimeMillis() - 2000L,
                engineLabel = "Marian",
                imageEngineLabel = "Hybrid",
                totalTextBlocks = 10,
                completedTextBlocks = 4,
                totalTextBatches = 2,
                completedTextBatches = 1,
                totalImages = 3,
                completedImages = 1,
                activeImageWorkers = 1,
                inFlightImageProgressSum = 0.5f,
            ),
        )
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                val c = MBrowserColors
                val scope = rememberCoroutineScope()
                val ocrController = androidx.compose.runtime.remember {
                    OcrDownloadController(scope, vm.ocrManager) { _ -> java.net.Proxy.NO_PROXY }
                }
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> TranslationSettingsScreen(baseState, vm, onBack = { Unit })
                        1 -> LazyColumn {
                            translationMainTabItems(
                                state = baseState,
                                viewModel = vm,
                                settings = baseState.translationSettings,
                                visibleBar = true,
                                installedModelsCount = 0,
                                installedMlKitCount = 0,
                                engines = TranslationEngineKind.entries,
                                sourceLanguageOptions = listOf("auto" to "Auto", "en" to "English"),
                                selectedSourceLabel = "Auto",
                                scope = scope,
                                testingApi = false,
                                apiTestResult = true to "OK",
                                onTestingApiChange = { Unit },
                                onApiTestResult = { Unit },
                                onOpenModelsTab = { Unit },
                            )
                        }
                        2 -> LazyColumn {
                            translationModelCatalogItems(
                                store = store,
                                settings = baseState.translationSettings,
                                installedIds = emptySet(),
                                pendingIds = emptySet(),
                                installedBytes = 0L,
                                installedMlKitLangs = setOf("en", "ru"),
                                transfers = emptyMap(),
                                catalogFilter = ModelCatalogFilter.ALL,
                                onCatalogFilterChange = { Unit },
                                searchQuery = "",
                                onSearchQueryChange = { Unit },
                                filteredPackages = packages.take(12),
                                filteredMlKitCodes = listOf("en", "ru", "ja"),
                                languageLabel = { it.uppercase() },
                                viewModel = vm,
                                c = c,
                                onRequestImportZip = { Unit },
                            )
                        }
                        3 -> LazyColumn {
                            translationVisionOcrItems(
                                settings = baseState.translationSettings.copy(ocr = TranslationOcr.PADDLE),
                                viewModel = vm,
                            )
                        }
                        4 -> OcrSettingsSheet(
                            settings = OcrSettings(),
                            ocrManager = vm.ocrManager,
                            downloadController = ocrController,
                            hasVisionFallback = true,
                            onUpdate = { Unit },
                            onDismiss = { Unit },
                        )
                        5 -> TranslatorProgressBody(baseState, progFlow, "Russian")
                        6 -> TranslatorCustomPipelineSection(
                            state = baseState,
                            viewModel = vm,
                            selectedMode = TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                            onOpenAiModels = { Unit },
                            onOpenModelCatalog = { Unit },
                        )
                        7 -> TranslatorSheetDialog(baseState, vm, onDismiss = { Unit })
                        else -> {
                            val ops = TranslationOperationKind.entries
                            val op = ops[(step - 8).coerceIn(0, ops.lastIndex)]
                            TranslationOperationModelPickerSheet(
                                operation = op,
                                state = baseState,
                                viewModel = vm,
                                packages = packages.take(10),
                                installedIds = emptySet(),
                                onSwitchOperation = { Unit },
                                onDismiss = { Unit },
                                onOpenAiModels = { Unit },
                                onOpenModelCatalog = { Unit },
                                onOpenOcrSettings = { Unit },
                            )
                        }
                    }
                }
            }
        }
        val maxStep = 8 + TranslationOperationKind.entries.lastIndex
        (0..maxStep).forEach { next -> composeRule.advanceStep { step = next } }
        val summary = translatorPrivacySummary(baseState, TranslationPipelineMode.CUSTOM, TranslationMode.MODE_B_TEXT_AND_BLOCKS)
        assertTrue(summary.isNotBlank())
        assertTrue(composeRule.onAllNodesWithText("", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
