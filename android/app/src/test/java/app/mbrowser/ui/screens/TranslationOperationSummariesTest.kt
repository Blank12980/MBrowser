package app.mbrowser.ui.screens

import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelFile
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.viewmodel.MBrowserUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class TranslationOperationSummariesTest {

    private lateinit var prevLocale: Locale

    @Before
    fun setUpLocale() {
        prevLocale = Locale.getDefault()
        AppLocaleManager.resetForTests()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDownLocale() {
        Locale.setDefault(prevLocale)
        AppLocaleManager.resetForTests()
    }

    private val samplePackages = listOf(
        TranslationModelPackage(
            id = "opus-mt-en-ru",
            runtime = "marian",
            source = "en",
            target = "ru",
            repository = "Helsinki-NLP/opus-mt-en-ru",
            revision = "main",
            licenseId = "Apache-2.0",
            files = listOf(TranslationModelFile("model.onnx", "https://example.test/m.onnx", 1024L, "sha")),
        ),
        TranslationModelPackage(
            id = "nllb-200-distilled",
            runtime = "nllb",
            source = "multi",
            target = "multi",
            repository = "facebook/nllb",
            revision = "main",
            licenseId = "CC-BY-NC-4.0",
            files = listOf(TranslationModelFile("model.onnx", "https://example.test/nllb.onnx", 2048L, "sha")),
        ),
    )

    private val llmModel = AiModelConfig(
        id = "m-llm",
        modelId = "gpt-5-mini",
        displayName = "GPT Mini",
        apiKeyId = "k1",
        role = AiModelRole.LLM,
        supportsVision = true,
    )

    private val imageModel = AiModelConfig(
        id = "m-img",
        modelId = "img-gen",
        displayName = "ImgGen",
        apiKeyId = "k1",
        role = AiModelRole.IMAGE_GENERATE,
    )

    private val decisionModel = AiModelConfig(
        id = "m-dec",
        modelId = "gate-mini",
        displayName = "Gate Mini",
        apiKeyId = "k1",
        role = AiModelRole.DECISION,
    )

    @Test
    fun activeFlagsMatchTranslationModesAndEngines() {
        val legacySettings = TranslationSettings()
        assertFalse(isTranslationOperationActiveForMode(TranslationOperationKind.TEXT_TRANSLATION, null, legacySettings))
        assertFalse(isTranslationOperationActiveForMode(TranslationOperationKind.TEXT_TRANSLATION, TranslationMode.OFF, legacySettings))

        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.TEXT_TRANSLATION,
                TranslationMode.MODE_A_TEXT_CHUNKS,
                legacySettings,
            ),
        )
        assertFalse(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.IMAGE_TEXT_TRANSLATION,
                TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                legacySettings,
            ),
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.IMAGE_OVERLAY_VISION,
                TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                legacySettings,
            ),
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.IMAGE_REDRAW,
                TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN,
                legacySettings,
            ),
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.DECISION_GATE,
                TranslationMode.MODE_A_TEXT_CHUNKS,
                legacySettings,
            ),
        )

        val localSettings = TranslationSettings(
            nativeEngine = TranslationEngineKind.MARIAN,
            imageEngine = TranslationEngineKind.ML_KIT,
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.IMAGE_TEXT_TRANSLATION,
                TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                localSettings,
            ),
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.IMAGE_OCR,
                TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                localSettings,
            ),
        )
        assertTrue(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.BACKGROUND_RETOUCH,
                TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN,
                localSettings,
            ),
        )
        assertFalse(
            isTranslationOperationActiveForMode(
                TranslationOperationKind.DECISION_GATE,
                TranslationMode.MODE_B_TEXT_AND_BLOCKS,
                localSettings,
            ),
        )
    }

    @Test
    fun textAndImageTranslationSummariesCoverAllEnginesAndInstallStates() {
        val routedState = MBrowserUiState(
            aiModels = listOf(llmModel, imageModel, decisionModel),
            aiFeatureRouting = mapOf(AiRoutingFeature.TEXT_TRANSLATION.wire to llmModel.id),
            translationSettings = TranslationSettings(nativeEngine = TranslationEngineKind.LLM),
        )
        assertEquals(
            "LLM · batch translation · GPT Mini",
            translationOperationSummary(TranslationOperationKind.TEXT_TRANSLATION, routedState, samplePackages, emptySet()) { true },
        )

        val mlKitState = routedState.copy(translationSettings = TranslationSettings(nativeEngine = TranslationEngineKind.ML_KIT))
        assertEquals(
            "Google ML Kit · offline packs",
            translationOperationSummary(TranslationOperationKind.TEXT_TRANSLATION, mlKitState, samplePackages, emptySet()) { true },
        )

        val marianState = routedState.copy(
            translationSettings = TranslationSettings(nativeEngine = TranslationEngineKind.MARIAN, modelId = "opus-mt-en-ru"),
        )
        assertTrue(
            translationOperationSummary(TranslationOperationKind.TEXT_TRANSLATION, marianState, samplePackages, emptySet()) { true }
                .contains("download required"),
        )
        assertFalse(
            translationOperationSummary(
                TranslationOperationKind.TEXT_TRANSLATION,
                marianState,
                samplePackages,
                setOf("opus-mt-en-ru"),
            ) { true }.contains("download required"),
        )

        val nllbAndHy = routedState.copy(
            translationSettings = TranslationSettings(
                nativeEngine = TranslationEngineKind.NLLB,
                imageEngine = TranslationEngineKind.HY_MT2,
            ),
        )
        assertEquals(
            "NLLB-200 · installed",
            translationOperationSummary(TranslationOperationKind.TEXT_TRANSLATION, nllbAndHy, samplePackages, setOf("nllb-200-distilled")) { true },
        )
        assertEquals(
            "Hy-MT2-1.8B · download required",
            translationOperationSummary(TranslationOperationKind.IMAGE_TEXT_TRANSLATION, nllbAndHy, samplePackages, emptySet()) { true },
        )

        val imageLlm = routedState.copy(
            translationSettings = TranslationSettings(
                imageEngine = TranslationEngineKind.LLM,
                modelId = "opus-mt-en-ru",
            ),
        )
        assertTrue(
            translationOperationSummary(TranslationOperationKind.IMAGE_TEXT_TRANSLATION, imageLlm, samplePackages, emptySet()) { true }
                .endsWith("(same as text)"),
        )
    }

    @Test
    fun ocrRetouchVisionAndDecisionGateSummariesReflectConfiguration() {
        val state = MBrowserUiState(
            aiModels = listOf(llmModel, imageModel, decisionModel),
            aiFeatureRouting = mapOf(
                AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION.wire to llmModel.id,
                AiRoutingFeature.IMAGE_GENERATION.wire to imageModel.id,
            ),
            translationSettings = TranslationSettings(
                ocr = TranslationOcr.PADDLE,
                paddleRecPackageId = "paddle-v5-cyrillic",
                comicDetector = true,
                retouch = TranslationRetouch.LAMA,
            ),
        )
        assertEquals(
            "GPT Mini",
            translationOperationSummary(TranslationOperationKind.IMAGE_OVERLAY_VISION, state, samplePackages, emptySet()) { true },
        )
        assertEquals(
            "ImgGen",
            translationOperationSummary(TranslationOperationKind.IMAGE_REDRAW, state, samplePackages, emptySet()) { true },
        )
        assertEquals(
            "Auto: Gate Mini",
            translationOperationSummary(TranslationOperationKind.DECISION_GATE, state, samplePackages, emptySet()) { true },
        )
        val ocrMissing = translationOperationSummary(TranslationOperationKind.IMAGE_OCR, state, samplePackages, emptySet()) { true }
        assertTrue(ocrMissing.contains("packs missing"))
        assertTrue(ocrMissing.contains("detector missing"))

        val ocrReady = translationOperationSummary(
            TranslationOperationKind.IMAGE_OCR,
            state,
            samplePackages,
            setOf("paddle-v6-det", "paddle-v5-cyrillic", "comic-detector-v4-int8"),
        ) { true }
        assertTrue(ocrReady.contains("comic detector"))

        val vlState = state.copy(
            translationSettings = TranslationSettings(
                ocr = TranslationOcr.PADDLE_VL,
                paddleVlEndpoint = "http://127.0.0.1:8080/vl",
                retouch = TranslationRetouch.MIGAN,
            ),
        )
        assertTrue(
            translationOperationSummary(TranslationOperationKind.IMAGE_OCR, vlState, samplePackages, emptySet()) { true }
                .contains("127.0.0.1:8080/vl"),
        )
        assertEquals(
            "MI-GAN · model ready",
            translationOperationSummary(TranslationOperationKind.BACKGROUND_RETOUCH, vlState, samplePackages, setOf("migan")) { true },
        )
    }
}
