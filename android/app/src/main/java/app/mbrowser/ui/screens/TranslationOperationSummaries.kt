package app.mbrowser.ui.screens

import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.resolveFeatureModelConfigs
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
    "paddle-v6-tiny-rec" -> "PP-OCRv6 Tiny · Быстрый (EN/ZH)"
    "paddle-v6-rec" -> "PaddleOCR v6 · Латиница и общие"
    "paddle-v5-ko" -> "PaddleOCR v5 · Корейский"
    "paddle-v5-cyrillic" -> "PaddleOCR v5 · Кириллица"
    else -> "Авто по языку"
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
            "Нет включённой LLM с Vision",
            canResolveAi,
        )
        TranslationOperationKind.IMAGE_REDRAW -> summarizeFeatureOperation(
            state,
            settings,
            AiRoutingFeature.IMAGE_GENERATION,
            "Нет модели (Генерация фото)",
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
    if (packId.isBlank()) return "модель не выбрана"
    val pack = packages.firstOrNull { it.id == packId } ?: return packId
    return if (pack.id in installedIds) pack.displayTitle else "${pack.displayTitle} (требуется загрузка)"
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
        val modelName = res.primary?.displayName ?: "не задана"
        val prefix = if (res.usingExplicitRoute || res.primary == null) "" else "Авто: "
        "${engine.label} · $prefix$modelName"
    }
    TranslationEngineKind.ML_KIT -> "Google ML Kit · офлайн-пакеты"
    TranslationEngineKind.MARIAN ->
        "MarianMT · ${formatMarianPackLabel(settings.effectiveMarianModelId(false), packages, installedIds)}"
    TranslationEngineKind.NLLB ->
        if (packages.any { it.runtime == "nllb" && it.id in installedIds }) {
            "NLLB-200 · установлен"
        } else "NLLB-200 · требуется загрузка"
    TranslationEngineKind.HY_MT2 ->
        if ("hy-mt2-1.8b-q4" in installedIds) "Hy-MT2-1.8B · установлен" else "Hy-MT2-1.8B · требуется загрузка"
}

private fun summarizeImageTextTranslation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    canResolveAi: (AiModelConfig) -> Boolean,
): String = when (settings.engine(true)) {
    TranslationEngineKind.LEGACY -> "Действующий режим · Vision / перерисовка ИИ"
    TranslationEngineKind.ML_KIT -> "Google ML Kit · офлайн-пакеты"
    TranslationEngineKind.MARIAN -> {
        val id = settings.effectiveMarianModelId(true)
        val suffix = if (settings.imageModelId.isBlank() && id.isNotBlank()) " (как текст)" else ""
        "MarianMT · ${formatMarianPackLabel(id, packages, installedIds)}$suffix"
    }
    TranslationEngineKind.NLLB ->
        if (packages.any { it.runtime == "nllb" && it.id in installedIds }) {
            "NLLB-200 · установлен"
        } else "NLLB-200 · требуется загрузка"
    TranslationEngineKind.HY_MT2 ->
        if ("hy-mt2-1.8b-q4" in installedIds) "Hy-MT2-1.8B · установлен" else "Hy-MT2-1.8B · требуется загрузка"
    TranslationEngineKind.LLM -> {
        val overrideId = settings.imageLlmModelId.takeIf(String::isNotBlank)
        val res = resolveFeatureForSummary(state, AiRoutingFeature.TEXT_TRANSLATION, canResolveAi, overrideId)
        val modelName = res.primary?.displayName ?: "не задана"
        val suffix = if (overrideId == null && res.primary != null) " (как текст)" else ""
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
    if (settings.engine(true) != TranslationEngineKind.LEGACY) return "Не используется с локальным движком"
    val res = resolveFeatureForSummary(state, feature, canResolveAi)
    val primary = res.primary
    return when {
        primary == null -> missingLabel
        res.usingExplicitRoute -> primary.displayName
        else -> "Авто: ${primary.displayName}"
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
            if ("paddle-v6-det" !in installedIds || recId !in installedIds) append(" · пакеты не скачаны")
        }
        TranslationOcr.PADDLE_TINY -> {
            append(" · PP-OCRv6 Tiny")
            if ("paddle-v6-tiny-rec" !in installedIds) append(" · пакет не скачан")
        }
        TranslationOcr.MANGA -> {
            append(" (японский)")
            if ("manga-ocr" !in installedIds) append(" · требуется загрузка")
        }
        TranslationOcr.PADDLE_VL ->
            append(if (settings.paddleVlEndpoint.isNotBlank()) " · ${settings.paddleVlEndpoint}" else " · адрес не задан")
        TranslationOcr.TESSERACT, TranslationOcr.ML_KIT -> Unit
    }
    if (settings.comicDetector && activeOcr != TranslationOcr.PADDLE_VL) {
        val hasDet = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
        append(if (hasDet) " · детектор комиксов" else " · детектор не скачан")
    }
}

private fun summarizeRetouchOperation(settings: TranslationSettings, installedIds: Set<String>): String = when (settings.retouch) {
    TranslationRetouch.LAMA -> if ("lama" in installedIds) "LaMa · модель готова" else "LaMa · требуется загрузка"
    TranslationRetouch.MIGAN -> if ("migan" in installedIds) "MI-GAN · модель готова" else "MI-GAN · требуется загрузка"
    else -> settings.retouch.label
}

private fun summarizeDecisionGateOperation(
    state: MBrowserUiState,
    settings: TranslationSettings,
    canResolveAi: (AiModelConfig) -> Boolean,
): String {
    val usesLegacy = settings.engine(false) == TranslationEngineKind.LEGACY ||
        settings.engine(true) == TranslationEngineKind.LEGACY
    if (!usesLegacy) return "Не используется в локальном режиме"
    val res = resolveFeatureForSummary(state, AiRoutingFeature.DECISION_GATE, canResolveAi)
    val primary = res.primary
    return when {
        primary == null -> "Быстрая эвристика (без модели)"
        res.usingExplicitRoute -> primary.displayName
        else -> "Авто: ${primary.displayName}"
    }
}
