package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.translateChunks
import kotlinx.serialization.encodeToString
import java.io.IOException

internal suspend fun translateNonLegacyQuickSnippetHelper(
    text: String,
    effectiveTarget: String,
    engine: TranslationEngineKind,
    settings: TranslationSettings,
    tab: BrowserTabState,
    useCache: Boolean,
    storeCache: Boolean,
    pageTranslationCache: PageTranslationCache,
    aiModels: AiModelsCoordinator,
    translationEngine: TranslationEngine,
    onLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
): Result<QuickSnippetTranslation> = runQuickTranslationResult {
    val clean = text.trim().takeIf(String::isNotEmpty)
        ?: error(appStr(R.string.tr_empty_fragment, "Empty fragment"))
    val cache = pageTranslationCache.pageKey(
        tab.profileId,
        "translation-selection",
        "selection",
        effectiveTarget,
        tab.id.takeIf { tab.incognito },
    )
    val model = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
    val reply = translationEngine.translate(
        listOf(TranslationBlock("selection", clean)),
        effectiveTarget,
        engine,
        settings,
        cache,
        model?.let(AiModelsCoordinator::resolvedToDtoJson),
        useCache = useCache,
        storeCache = storeCache,
        onLogs = { onLogs(tab, it) },
    )
    QuickSnippetTranslation(
        text = reply.blocks.single().translatedText,
        fromCache = useCache && reply.allFromCache,
    )
}

internal fun translateLegacyQuickSnippetHelper(
    text: String,
    effectiveTarget: String,
    st: MBrowserUiState,
    tab: BrowserTabState,
    aiModels: AiModelsCoordinator,
    onLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
): Result<QuickSnippetTranslation> = runQuickTranslationResult {
    val clean = text.trim()
    check(clean.isNotEmpty()) { appStr(R.string.tr_empty_fragment, "Empty fragment") }
    val (llm, fallback) = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
    val (decision, _) = aiModels.resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
    checkNotNull(llm) { appStr(R.string.point_add_llm_model, "Add an LLM model in AI Models") }
    val cfg = st.concurrencySettings
    val toDto = AiModelsCoordinator::resolvedToDtoJson
    val payload = """
        {
          "blocks": [{"id": "ocr-0", "text": ${RustBridge.json.encodeToString(clean)}}],
          "targetLanguage": ${RustBridge.json.encodeToString(effectiveTarget)},
          "primaryModel": ${toDto(llm)},
          "fallbackModel": ${if (cfg.enableFallbackModel && fallback != null) toDto(fallback) else "null"},
          "decisionModel": ${decision?.let(toDto) ?: "null"},
          "useDecisionGate": ${cfg.enableDecisionModelOptimization},
          "minChars": ${cfg.textChunkMinChars},
          "maxChars": ${cfg.textChunkMaxChars},
          "maxParallel": 1,
          "maxRetries": ${cfg.maxRetries}
        }
    """.trimIndent()
    val resp = RustBridge.translateChunks(payload)
    if (resp.logs.isNotEmpty()) onLogs(tab, resp.logs)
    val translated = resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
        ?: error(appStr(R.string.point_snippet_translate_failed, "Could not translate fragment"))
    QuickSnippetTranslation(text = translated, fromCache = false)
}

private inline fun <T> runQuickTranslationResult(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (error: IOException) {
    Result.failure(error)
} catch (error: IllegalStateException) {
    Result.failure(error)
} catch (error: IllegalArgumentException) {
    Result.failure(error)
}
