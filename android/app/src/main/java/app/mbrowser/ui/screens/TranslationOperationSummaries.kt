package app.mbrowser.ui.screens

import app.mbrowser.R
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.viewmodel.MBrowserUiState

internal fun isTranslationOperationActiveForMode(
    operation: TranslationOperationKind,
    mode: TranslationMode?,
    settings: TranslationSettings,
): Boolean {
    if (mode == null || mode == TranslationMode.OFF) return false
    val textEngine = settings.engine(false)
    val imageEngine = settings.engine(true)
    return when (operation) {
        TranslationOperationKind.TEXT_TRANSLATION -> true
        TranslationOperationKind.IMAGE_TEXT_TRANSLATION ->
            mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_OVERLAY_VISION ->
            mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS && imageEngine == TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_REDRAW ->
            mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN && imageEngine == TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_OCR ->
            mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.BACKGROUND_RETOUCH ->
            mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.DECISION_GATE ->
            textEngine == TranslationEngineKind.LEGACY ||
                (mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine == TranslationEngineKind.LEGACY)
    }
}

private fun paddleRecPackLabel(packId: String): String = when (packId) {
    "paddle-v6-tiny-rec" -> appStr(R.string.tr_ocr_pp_tiny, "PP-OCRv6 Tiny · Fast (EN/ZH)")
    "paddle-v6-rec" -> appStr(R.string.tr_ocr_pp_latin, "PaddleOCR v6 · Latin & general")
    "paddle-v5-ko" -> appStr(R.string.tr_ocr_pp_korean, "PaddleOCR v5 · Korean")
    "paddle-v5-cyrillic" -> appStr(R.string.tr_ocr_pp_cyrillic, "PaddleOCR v5 · Cyrillic")
    else -> appStr(R.string.tr_ocr_lang_auto, "Auto by language")
}

internal fun translationOperationSummary(
    operation: TranslationOperationKind,
    state: MBrowserUiState,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    canResolveAi: (AiModelConfig) -> Boolean,
): String {
    val settings = state.translationSettings
    return when (operation) {
        TranslationOperationKind.TEXT_TRANSLATION ->
            summarizeTextTranslation(state, settings, packages, installedIds, canResolveAi)
        TranslationOperationKind.IMAGE_TEXT_TRANSLATION ->
            summarizeImageTextTranslation(state, settings, packages, installedIds, canResolveAi)
        TranslationOperationKind.IMAGE_OVERLAY_VISION -> summarizeFeatureOperation(
            state,
            settings,
            AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
            appStr(R.string.tr_sum_no_vision_llm, "No enabled LLM with Vision"),
            canResolveAi,
        )
        TranslationOperationKind.IMAGE_REDRAW -> summarizeFeatureOperation(
            state,
            settings,
            AiRoutingFeature.IMAGE_GENERATION,
            appStr(R.string.tr_sum_no_photo_gen, "No model (Image gen)"),
            canResolveAi,
        )
        TranslationOperationKind.IMAGE_OCR -> summarizeImageOcrOperation(settings, installedIds)
        TranslationOperationKind.BACKGROUND_RETOUCH -> summarizeRetouchOperation(settings, installedIds)
        TranslationOperationKind.DECISION_GATE -> summarizeDecisionGateOperation(state, settings, canResolveAi)
    }
}

private fun resolveFeatureForSummary(
    state: MBrowserUiState,
    feature: AiRoutingFeature,
    canResolveAi: (AiModelConfig) -> Boolean,
    overrideId: String? = null,
) = resolveFeatureModelConfigs(
    feature = feature,
    models = state.aiModels,
    routing = state.aiFeatureRouting,
    explicitOverrideModelId = overrideId,
    enableFallbackModel = state.concurrencySettings.enableFallbackModel,
    canResolve = canResolveAi,
)

private fun formatMarianPackLabel(
    packId: String,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
): String {
    if (packId.isBlank()) return appStr(R.string.tr_sum_none_selected, "no model selected")
    val pack = packages.firstOrNull { it.id == packId } ?: return packId
    return if (pack.id in installedIds) {
        pack.displayTitle
    } else {
        appStr(R.string.tr_sum_pack_needed, "%1\$s (download required)", pack.displayTitle)
    }
}

private fun summarizeTextTranslation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    canResolveAi: (AiModelConfig) -> Boolean,
): String = when (val engine = settings.engine(false)) {
    TranslationEngineKind.LEGACY, TranslationEngineKind.LLM -> {
        val res = resolveFeatureForSummary(state, AiRoutingFeature.TEXT_TRANSLATION, canResolveAi)
        val modelName = res.primary?.displayName ?: appStr(R.string.tr_sum_unset, "not set")
        val value = if (res.usingExplicitRoute || res.primary == null) {
            modelName
        } else {
            appStr(R.string.tr_sum_auto_prefix, "Auto: %1\$s", modelName)
        }
        "${engine.label} · $value"
    }
    TranslationEngineKind.ML_KIT -> appStr(R.string.tr_sum_mlkit, "Google ML Kit · offline packs")
    TranslationEngineKind.MARIAN ->
        "MarianMT · ${formatMarianPackLabel(settings.effectiveMarianModelId(false), packages, installedIds)}"
    TranslationEngineKind.NLLB ->
        if (packages.any { it.runtime == "nllb" && it.id in installedIds }) {
            appStr(R.string.tr_sum_nllb_ok, "NLLB-200 · installed")
        } else {
            appStr(R.string.tr_sum_nllb_needed, "NLLB-200 · download required")
        }
    TranslationEngineKind.HY_MT2 ->
        if ("hy-mt2-1.8b-q4" in installedIds) {
            appStr(R.string.tr_sum_hymt_ok, "Hy-MT2-1.8B · installed")
        } else {
            appStr(R.string.tr_sum_hymt_needed, "Hy-MT2-1.8B · download required")
        }
}

private fun summarizeImageTextTranslation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    canResolveAi: (AiModelConfig) -> Boolean,
): String = when (settings.engine(true)) {
    TranslationEngineKind.LEGACY -> appStr(R.string.tr_sum_ai_active, "Active mode · Vision / AI redraw")
    TranslationEngineKind.ML_KIT -> appStr(R.string.tr_sum_mlkit, "Google ML Kit · offline packs")
    TranslationEngineKind.MARIAN -> {
        val id = settings.effectiveMarianModelId(true)
        val suffix = if (settings.imageModelId.isBlank() && id.isNotBlank()) {
            appStr(R.string.tr_sum_same_as_text, " (same as text)")
        } else {
            ""
        }
        "MarianMT · ${formatMarianPackLabel(id, packages, installedIds)}$suffix"
    }
    TranslationEngineKind.NLLB ->
        if (packages.any { it.runtime == "nllb" && it.id in installedIds }) {
            appStr(R.string.tr_sum_nllb_ok, "NLLB-200 · installed")
        } else {
            appStr(R.string.tr_sum_nllb_needed, "NLLB-200 · download required")
        }
    TranslationEngineKind.HY_MT2 ->
        if ("hy-mt2-1.8b-q4" in installedIds) {
            appStr(R.string.tr_sum_hymt_ok, "Hy-MT2-1.8B · installed")
        } else {
            appStr(R.string.tr_sum_hymt_needed, "Hy-MT2-1.8B · download required")
        }
    TranslationEngineKind.LLM -> {
        val overrideId = settings.imageLlmModelId.takeIf(String::isNotBlank)
        val res = resolveFeatureForSummary(state, AiRoutingFeature.TEXT_TRANSLATION, canResolveAi, overrideId)
        val modelName = res.primary?.displayName ?: appStr(R.string.tr_sum_unset, "not set")
        val suffix = if (overrideId == null && res.primary != null) {
            appStr(R.string.tr_sum_same_as_text, " (same as text)")
        } else {
            ""
        }
        "LLM · $modelName$suffix"
    }
}

private fun summarizeFeatureOperation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    feature: AiRoutingFeature,
    missingLabel: String,
    canResolveAi: (AiModelConfig) -> Boolean,
): String {
    if (settings.engine(true) != TranslationEngineKind.LEGACY) {
        return appStr(R.string.tr_sum_unused_local, "Not used with local engine")
    }
    val res = resolveFeatureForSummary(state, feature, canResolveAi)
    val primary = res.primary
    return when {
        primary == null -> missingLabel
        res.usingExplicitRoute -> primary.displayName
        else -> appStr(R.string.tr_sum_auto_prefix, "Auto: %1\$s", primary.displayName)
    }
}

private fun summarizeImageOcrOperation(settings: TranslationSettings, installedIds: Set<String>): String = buildString {
    val activeOcr = settings.effectiveOcr()
    append(activeOcr.label)
    when (activeOcr) {
        TranslationOcr.PADDLE -> {
            val recId = settings.effectivePaddleRecPack()
            append(" · ")
            append(paddleRecPackLabel(settings.paddleRecPackageId))
            if ("paddle-v6-det" !in installedIds || recId !in installedIds) {
                append(appStr(R.string.tr_sum_packs_missing, " · packs missing"))
            }
        }
        TranslationOcr.PADDLE_TINY -> {
            append(" · PP-OCRv6 Tiny")
            if ("paddle-v6-tiny-rec" !in installedIds) {
                append(appStr(R.string.tr_sum_pack_missing, " · pack missing"))
            }
        }
        TranslationOcr.MANGA -> {
            append(appStr(R.string.tr_sum_japanese_suffix, " (Japanese)"))
            if ("manga-ocr" !in installedIds) {
                append(appStr(R.string.tr_sum_needed_suffix, " · download required"))
            }
        }
        TranslationOcr.PADDLE_VL ->
            append(
                if (settings.paddleVlEndpoint.isNotBlank()) " · ${settings.paddleVlEndpoint}"
                else appStr(R.string.tr_sum_url_unset, " · URL not set"),
            )
        TranslationOcr.TESSERACT, TranslationOcr.ML_KIT -> Unit
    }
    if (settings.comicDetector && activeOcr != TranslationOcr.PADDLE_VL) {
        val hasDet = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
        append(
            if (hasDet) appStr(R.string.tr_sum_detector_ready, " · comic detector")
            else appStr(R.string.tr_sum_detector_missing, " · detector missing"),
        )
    }
}

private fun summarizeRetouchOperation(settings: TranslationSettings, installedIds: Set<String>): String = when (settings.retouch) {
    TranslationRetouch.LAMA -> appStr(
        if ("lama" in installedIds) R.string.tr_sum_lama_ready else R.string.tr_sum_lama_needed,
        if ("lama" in installedIds) "LaMa · model ready" else "LaMa · download required",
    )
    TranslationRetouch.MIGAN -> appStr(
        if ("migan" in installedIds) R.string.tr_sum_migan_ready else R.string.tr_sum_migan_needed,
        if ("migan" in installedIds) "MI-GAN · model ready" else "MI-GAN · download required",
    )
    else -> settings.retouch.label
}

private fun summarizeDecisionGateOperation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    canResolveAi: (AiModelConfig) -> Boolean,
): String {
    val usesLegacy = settings.engine(false) == TranslationEngineKind.LEGACY ||
        settings.engine(true) == TranslationEngineKind.LEGACY
    if (!usesLegacy) return appStr(R.string.tr_sum_unused_offline, "Not used in local mode")
    val res = resolveFeatureForSummary(state, AiRoutingFeature.DECISION_GATE, canResolveAi)
    val primary = res.primary
    return when {
        primary == null -> appStr(R.string.tr_sum_fast_heuristic, "Fast heuristic (no model)")
        res.usingExplicitRoute -> primary.displayName
        else -> appStr(R.string.tr_sum_auto_prefix, "Auto: %1\$s", primary.displayName)
    }
}
