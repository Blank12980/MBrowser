package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.translateChunks
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal data class LegacyTranslationContext(
    val tab: BrowserTabState,
    val mode: TranslationMode,
    val documentId: String,
    val documentUrl: String,
    val language: String,
    val cfg: ConcurrencyAndCacheSettings,
    val parallelLimit: Int,
    val page: PageTranslationCache.PageKey,
    val pageBlocks: List<TextBlockInputDto>,
    val images: JSONArray?,
    val totalImagesCount: Int,
    val llm: ResolvedAiModelRuntime?,
    val fallbackLlm: ResolvedAiModelRuntime?,
    val overlayLlm: ResolvedAiModelRuntime?,
    val fallbackOverlayLlm: ResolvedAiModelRuntime?,
    val imgGen: ResolvedAiModelRuntime?,
    val fallbackImg: ResolvedAiModelRuntime?,
    val decision: ResolvedAiModelRuntime?,
)

internal class WebPageLegacyTranslator(
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val visionTranslator: VisionWebImageTranslator,
    private val refreshCacheStats: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher,
    private val elapsedRealtimeMs: () -> Long,
    private val applyWebTranslation: suspend (String, String, String, Map<String, String>, List<TranslatedBlockResultDto>) -> Unit,
    private val updateTranslationProgress: (
        BrowserTabState,
        (app.mbrowser.engine.translation.TranslationProgressState) -> app.mbrowser.engine.translation.TranslationProgressState,
    ) -> Unit,
    private val enablePageImageWatch: (String, JSONArray?, Set<String>) -> Unit,
    private val finishPageTranslation: (BrowserTabState, String?, String?, List<AiRequestTelemetryDto>, TranslationStage) -> Unit,
    private val translateBlocksHook: (String, String, String, List<Pair<String, String>>, Boolean) -> List<Pair<String, String>> =
        { _, _, _, blocks, _ -> blocks },
) {
    private companion object {
        const val FIRST_WAVE_SIZE = 6
        const val WAVE_CHUNK_SIZE = 10
    }

    private class WaveBatchState(
        val documentId: String,
        val documentUrl: String,
        val language: String,
        val primaryJson: String,
        val fallbackJson: String,
        val decisionJson: String,
        val totalWaves: Int,
        val totalPageBlocks: Int,
        val cachedCount: Int,
        val originalById: Map<String, String>,
        val collectedFresh: MutableList<TranslatedBlockResultDto>,
        val collectedTextLogs: MutableList<AiRequestTelemetryDto>,
    ) {
        val doneWaves = AtomicInteger(0)
        val doneMissingBlocks = AtomicInteger(0)
        val activeWaves = AtomicInteger(0)
        @Volatile var skippedByDecision = false
    }

    suspend fun runLegacyTranslation(ctx: LegacyTranslationContext) {
        val preBlocks = translateBlocksHook(
            "pre",
            ctx.language,
            ctx.documentUrl,
            ctx.pageBlocks.map { it.id to it.text },
            ctx.tab.incognito,
        ).map { (id, text) -> TextBlockInputDto(id, text) }
        val lookupStart = elapsedRealtimeMs()
        val plan = pageTranslationCache.lookupText(ctx.page, preBlocks)
        val missing = plan.missing
        val lookupMs = elapsedRealtimeMs() - lookupStart
        val originalById = preBlocks.associate { it.id to it.text }
        if (plan.cached.isNotEmpty()) {
            applyWebTranslation(ctx.tab.id, ctx.documentId, ctx.documentUrl, originalById, plan.cached)
            updateTranslationProgress(ctx.tab) {
                it.copy(
                    completedTextBlocks = plan.cached.size,
                    cachedTextBlocks = plan.cached.size,
                    currentDetail = appStr(
                        R.string.web_tr_applied_cached_blocks,
                        "Applied %1\$d of %2\$d blocks from cache",
                        plan.cached.size,
                        ctx.pageBlocks.size,
                    ),
                )
            }
        }
        val collectedFresh = Collections.synchronizedList(mutableListOf<TranslatedBlockResultDto>())
        val collectedTextLogs = Collections.synchronizedList(mutableListOf<AiRequestTelemetryDto>())
        val (textOutcome, imageResult) = runParallelTextAndImages(
            ctx, plan.cached.size, missing, originalById, collectedFresh, collectedTextLogs,
        )
        val (textErrorInit, skippedByDecision) = textOutcome
        currentCoroutineContext().ensureActive()
        restoreOriginalOnNoOpIfNeeded(ctx, plan, skippedByDecision)
        val fresh = if (skippedByDecision) emptyList() else collectedFresh.distinctBy { it.id }
        if (fresh.isNotEmpty()) pageTranslationCache.storeText(ctx.page, plan, fresh)
        val fallbackErr = collectedTextLogs.firstOrNull { it.feature == "translate_text" && it.errorMessage != null }?.errorMessage
        val textError = if (!skippedByDecision && fresh.size < missing.size) textErrorInit ?: fallbackErr else textErrorInit
        if (ctx.mode != TranslationMode.MODE_A_TEXT_CHUNKS) {
            enablePageImageWatch(ctx.tab.id, ctx.images, imageResult.failedImageIds.toSet())
        }
        val error = imageResult.error ?: if (imageResult.requested) null else textError
        val logs = buildLegacyCombinedLogs(plan.cached.size, plan.cachedNoOp, imageResult, collectedTextLogs, lookupMs)
        val banner = buildLegacyBanner(plan, missing, ctx.totalImagesCount, error, skippedByDecision, imageResult)
        finishPageTranslation(ctx.tab, error, banner, logs, TranslationStage.READY)
        if (fresh.isNotEmpty() || skippedByDecision || imageResult.requested) refreshCacheStats()
    }

    private suspend fun restoreOriginalOnNoOpIfNeeded(
        ctx: LegacyTranslationContext,
        plan: PageTranslationCache.TextPlan,
        skippedByDecision: Boolean,
    ) {
        if (!plan.cachedNoOp && !skippedByDecision) return
        geckoEngine.requestTabCommand("restoreOriginalText", ctx.tab.id) {
            put("documentId", ctx.documentId)
            put("documentUrl", ctx.documentUrl)
        }
        if (skippedByDecision) {
            pageTranslationCache.storeText(ctx.page, plan, emptyList(), needsNoTranslation = true)
        }
    }

    private suspend fun runParallelTextAndImages(
        ctx: LegacyTranslationContext,
        cachedCount: Int,
        missing: List<TextBlockInputDto>,
        originalById: Map<String, String>,
        collectedFresh: MutableList<TranslatedBlockResultDto>,
        collectedTextLogs: MutableList<AiRequestTelemetryDto>,
    ): Pair<Pair<String?, Boolean>, PageImageTranslation> = coroutineScope {
        val runText: suspend () -> Pair<String?, Boolean> = {
            when {
                missing.isEmpty() -> null to false
                ctx.llm == null -> appStr(
                    R.string.web_tr_add_provider_key_llm,
                    "Add a provider, API key, and LLM in AI Models to translate new fragments.",
                ) to false
                else -> runLegacyWaves(ctx, cachedCount, missing, originalById, collectedFresh, collectedTextLogs)
            }
        }
        val runImages: suspend () -> PageImageTranslation = {
            if (ctx.totalImagesCount > 0 && ctx.images != null) {
                val imgModel = if (ctx.mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) ctx.overlayLlm else ctx.imgGen
                val imgFallback = if (ctx.mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) ctx.fallbackOverlayLlm else ctx.fallbackImg
                visionTranslator.translatePageImages(
                    ctx.tab, ctx.documentId, ctx.documentUrl, ctx.mode, ctx.language, ctx.images, ctx.cfg,
                    imgModel, imgFallback, ctx.decision, alreadyQueuedInUi = true,
                )
            } else {
                PageImageTranslation()
            }
        }
        if (ctx.parallelLimit <= 1) {
            runText() to runImages()
        } else {
            val textTask = async(ioDispatcher) { runText() }
            val imageTask = async(ioDispatcher) { runImages() }
            textTask.await() to imageTask.await()
        }
    }

    private fun buildLegacyBanner(
        plan: PageTranslationCache.TextPlan,
        missing: List<TextBlockInputDto>,
        totalImagesCount: Int,
        error: String?,
        skippedByDecision: Boolean,
        imageResult: PageImageTranslation,
    ): String {
        val fullHit = error == null && missing.isEmpty() && !imageResult.requested &&
            (plan.cached.isNotEmpty() || imageResult.cachedCount > 0)
        return when {
            plan.cachedNoOp && totalImagesCount == 0 ->
                appStr(R.string.web_tr_already_in_language_cache, "Page is already in the target language · cached")
            fullHit -> appStr(R.string.web_tr_from_cache_short, "Translated from cache")
            skippedByDecision && totalImagesCount == 0 ->
                appStr(R.string.web_tr_already_in_language, "Page is already in the target language")
            plan.cached.isNotEmpty() ->
                appStr(R.string.web_tr_ready_cached_count, "Translation ready · %1\$d cached", plan.cached.size)
            else -> appStr(R.string.web_tr_ready, "Translation ready")
        }
    }

    private suspend fun runLegacyWaves(
        ctx: LegacyTranslationContext,
        cachedCount: Int,
        missing: List<TextBlockInputDto>,
        originalById: Map<String, String>,
        collectedFresh: MutableList<TranslatedBlockResultDto>,
        collectedTextLogs: MutableList<AiRequestTelemetryDto>,
    ): Pair<String?, Boolean> {
        val waves = if (missing.size > WAVE_CHUNK_SIZE) {
            listOf(missing.subList(0, FIRST_WAVE_SIZE)) + missing.subList(FIRST_WAVE_SIZE, missing.size).chunked(WAVE_CHUNK_SIZE)
        } else {
            listOf(missing)
        }
        val toDto = AiModelsCoordinator::resolvedToDtoJson
        val state = WaveBatchState(
            documentId = ctx.documentId,
            documentUrl = ctx.documentUrl,
            language = ctx.language,
            primaryJson = toDto(ctx.llm ?: error("LLM required")),
            fallbackJson = if (ctx.cfg.enableFallbackModel && ctx.fallbackLlm != null) toDto(ctx.fallbackLlm) else "null",
            decisionJson = ctx.decision?.let(toDto) ?: "null",
            totalWaves = waves.size,
            totalPageBlocks = ctx.pageBlocks.size,
            cachedCount = cachedCount,
            originalById = originalById,
            collectedFresh = collectedFresh,
            collectedTextLogs = collectedTextLogs,
        )
        updateTranslationProgress(ctx.tab) {
            it.copy(
                stage = TranslationStage.TRANSLATING,
                totalTextBatches = waves.size,
                completedTextBatches = 0,
                currentDetail = appStr(
                    R.string.web_tr_running_waves,
                    "Running %1\$d translation batch(es) in parallel…",
                    waves.size,
                ),
            )
        }
        val useDecisionGate = ctx.cfg.enableDecisionModelOptimization && cachedCount == 0
        val remainingWaves = if (useDecisionGate && waves.isNotEmpty()) {
            if (executeWave(ctx.tab, ctx.cfg, ctx.parallelLimit, state, waves.first(), useGate = true)) emptyList() else waves.drop(1)
        } else {
            waves
        }
        if (remainingWaves.isNotEmpty()) {
            val waveSem = Semaphore(ctx.parallelLimit.coerceAtLeast(1))
            coroutineScope {
                remainingWaves.map { wave ->
                    async(ioDispatcher) {
                        waveSem.withPermit { executeWave(ctx.tab, ctx.cfg, ctx.parallelLimit, state, wave, useGate = false) }
                    }
                }.awaitAll()
            }
        }
        return null to state.skippedByDecision
    }

    private suspend fun executeWave(
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        parallelLimit: Int,
        batch: WaveBatchState,
        wave: List<TextBlockInputDto>,
        useGate: Boolean,
    ): Boolean {
        val wNow = batch.activeWaves.incrementAndGet()
        updateTranslationProgress(tab) { cur ->
            val detail = appStr(
                R.string.web_tr_wave_workers,
                "Translating text: batch %1\$d/%2\$d · threads %3\$d",
                batch.doneWaves.get(),
                batch.totalWaves,
                wNow,
            )
            cur.copy(activeTextWorkers = wNow, currentDetail = detail)
        }
        return try {
            val resp = RustBridge.translateChunks(
                buildLegacyChunkPayload(batch, cfg, parallelLimit, wave, useGate),
            )
            currentCoroutineContext().ensureActive()
            batch.collectedTextLogs.addAll(resp.logs)
            if (resp.skippedByDecision) {
                batch.skippedByDecision = true
                true
            } else {
                postProcessAndApplyWaveBlocks(tab, batch, resp.blocks)
                false
            }
        } finally {
            val left = batch.activeWaves.decrementAndGet().coerceAtLeast(0)
            updateTranslationProgress(tab) { cur -> cur.copy(activeTextWorkers = left) }
        }
    }

    private suspend fun postProcessAndApplyWaveBlocks(
        tab: BrowserTabState,
        batch: WaveBatchState,
        blocks: List<app.mbrowser.rust.TranslatedBlockResultDto>,
    ) {
        val rawValid = blocks.filter { it.id in batch.originalById && it.translatedText.isNotBlank() }.distinctBy { it.id }
        val postById = if (rawValid.isNotEmpty()) {
            translateBlocksHook(
                "post",
                batch.language,
                batch.documentUrl,
                rawValid.map { it.id to it.translatedText },
                tab.incognito,
            ).toMap()
        } else {
            emptyMap()
        }
        val valid = rawValid.map { item -> postById[item.id]?.let { item.copy(translatedText = it) } ?: item }
        if (valid.isNotEmpty()) {
            batch.collectedFresh.addAll(valid)
            applyWebTranslation(tab.id, batch.documentId, batch.documentUrl, batch.originalById, valid)
        }
        val nowDoneWaves = batch.doneWaves.incrementAndGet()
        val nowDoneBlocks = batch.cachedCount + batch.doneMissingBlocks.addAndGet(valid.size)
        updateTranslationProgress(tab) { cur ->
            val detail = appStr(
                R.string.web_tr_wave_blocks,
                "Text: batch %1\$d/%2\$d · translated %3\$d/%4\$d",
                nowDoneWaves,
                batch.totalWaves,
                nowDoneBlocks,
                batch.totalPageBlocks,
            )
            cur.copy(
                completedTextBatches = nowDoneWaves,
                completedTextBlocks = nowDoneBlocks.coerceAtMost(batch.totalPageBlocks),
                currentDetail = detail,
            )
        }
    }

    private fun buildLegacyChunkPayload(
        batch: WaveBatchState,
        cfg: ConcurrencyAndCacheSettings,
        parallelLimit: Int,
        wave: List<TextBlockInputDto>,
        useGate: Boolean,
    ): String = """
        {
          "blocks": ${RustBridge.json.encodeToString(wave)},
          "targetLanguage": ${RustBridge.json.encodeToString(batch.language)},
          "primaryModel": ${batch.primaryJson},
          "fallbackModel": ${batch.fallbackJson},
          "decisionModel": ${batch.decisionJson},
          "useDecisionGate": $useGate,
          "minChars": ${cfg.textChunkMinChars},
          "maxChars": ${cfg.textChunkMaxChars},
          "maxParallel": ${parallelLimit.coerceAtLeast(1)},
          "maxRetries": ${cfg.maxRetries}
        }
    """.trimIndent()

    private fun buildLegacyCombinedLogs(
        cachedTextSize: Int,
        cachedNoOp: Boolean,
        imageResult: PageImageTranslation,
        collectedTextLogs: List<AiRequestTelemetryDto>,
        lookupMs: Long,
    ): List<AiRequestTelemetryDto> = buildList {
        if (cachedTextSize > 0 || cachedNoOp || imageResult.cachedCount > 0) {
            add(
                AiRequestTelemetryDto(
                    id = "translation-cache-${UUID.randomUUID()}",
                    timestampMs = System.currentTimeMillis(),
                    feature = "translate_text",
                    provider = appStr(R.string.mbrowser_cache_provider, "MBrowser Cache"),
                    modelName = "",
                    role = AiModelRole.LLM.wire,
                    status = "cached",
                    proxyUsed = "local_cache",
                    responsePreview = appStr(
                        R.string.web_tr_cache_summary,
                        "Text fragments: %1\$d, images: %2\$d",
                        cachedTextSize,
                        imageResult.cachedCount,
                    ),
                    totalDurationMs = lookupMs,
                ),
            )
        }
        addAll(imageResult.logs)
        addAll(collectedTextLogs)
    }
}
