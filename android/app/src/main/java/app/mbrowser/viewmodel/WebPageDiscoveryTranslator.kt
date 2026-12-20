package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.DomBlockInput
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.PageTranslationPipelines
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationSourceKind
import app.mbrowser.engine.translation.TranslationSourceRef
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal class WebPageDiscoveryTranslator(
    private val state: UiStateHolder,
    private val logger: AppEventLogger,
    private val aiModels: AiModelsCoordinator,
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val translationEngine: TranslationEngine,
    private val captureHelper: WebImageCaptureHelper,
    private val ocrTranslator: OcrWebImageTranslator,
    private val visionTranslator: VisionWebImageTranslator,
    private val translationResult: suspend (suspend () -> Unit) -> Result<Unit>,
    private val saveTranslationLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val elapsedRealtimeMs: () -> Long,
    private val applyWebTranslation: suspend (String, String, String, Map<String, String>, List<TranslatedBlockResultDto>) -> Unit,
    private val updateTranslationProgress: (BrowserTabState, Boolean, (TranslationProgressState) -> TranslationProgressState) -> Unit,
    private val sendTabCommand: (String, String, JSONObject.() -> Unit) -> Unit = geckoEngine::sendTabCommand,
) {
    private data class DiscoveryAckOutcome(
        val failedImageIds: List<String> = emptyList(),
        val failedBlockIds: List<String> = emptyList(),
        val skipped: Boolean = false,
    )

    private companion object {
        const val MAX_DISCOVERY_ACK_CACHE = 64
        const val MAX_DISCOVERED_PARALLEL = 8
    }

    private var discoveredTranslationJob: Job? = null
    private val discoveredTranslationTasks = mutableSetOf<Job>()
    private val discoveryAckOutcomes = ConcurrentHashMap<String, DiscoveryAckOutcome>()

    fun hasActiveJob(): Boolean = discoveredTranslationJob != null

    fun clearDiscoveryOutcomes() = discoveryAckOutcomes.clear()

    fun trimDiscoveryOutcomesIfNeeded() {
        if (discoveryAckOutcomes.size > MAX_DISCOVERY_ACK_CACHE) discoveryAckOutcomes.clear()
    }

    fun cancelAll(): List<Job> {
        val pending = synchronized(discoveredTranslationTasks) {
            discoveredTranslationJob = null
            discoveredTranslationTasks.toList().also { discoveredTranslationTasks.clear() }
        }
        pending.forEach(Job::cancel)
        return pending
    }

    fun handleDiscoveredTranslationText(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        items: List<JSONObject>,
    ): Job? {
        val st = state.value
        val tab = st.activeTab
        val settings = st.translationSettings
        val pipelineMode = settings.effectivePipelineMode()
        val rawKind = settings.engine(false)
        val allBlockIds = items.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }
        val shouldSkip = tab.id != tabId || tab.translationShowingOriginal || tab.translationMode == TranslationMode.OFF
        val legacyCustom = pipelineMode == TranslationPipelineMode.CUSTOM && rawKind == TranslationEngineKind.LEGACY
        if (shouldSkip || legacyCustom) {
            recordSkippedTextDiscovery(reportId, allBlockIds)
            if (tab.id != tabId && reportId.isNotBlank()) {
                sendTabCommand("watchTextTranslation", tabId) { put("enabled", false) }
            }
            return null
        }
        val domInputs = items.mapNotNull { obj ->
            val id = obj.optString("id")
            val text = obj.optString("text")
            if (id.isBlank() || text.isBlank()) null else DomBlockInput(id, text, obj.optString("language").ifBlank { "und" })
        }
        val pageUrl = tab.offlineSourceUrl ?: documentUrl
        val (llmRt, fallbackRt) = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val sourceMap = domInputs.associate { it.id to it.text }
        return when {
            domInputs.isEmpty() -> null
            pipelineMode != TranslationPipelineMode.CUSTOM -> queueDiscoveredTranslation(
                tab = tab,
                onSkipped = { recordSkippedTextDiscovery(reportId, allBlockIds) },
                onFailure = { recordFailedTextDiscovery(reportId, allBlockIds) },
            ) {
                val host = ocrTranslator.buildPagePipelineHost(
                    tab, documentId, documentUrl, pageUrl, tab.targetLanguage,
                    settings.sourceLanguage.ifBlank { "und" },
                    settings, state.value.concurrencySettings, false, sourceMap, llmRt, fallbackRt,
                )
                if (pipelineMode == TranslationPipelineMode.HYBRID) {
                    PageTranslationPipelines.runHybridAtlasSomPage(host, domInputs, emptyList())
                } else {
                    PageTranslationPipelines.runOfflineDualGearPage(host, domInputs, emptyList())
                }
            }
            else -> queueDiscoveredCustomText(
                tab, documentId, documentUrl, pageUrl, domInputs, sourceMap, rawKind, settings, llmRt,
                reportId = reportId, allBlockIds = allBlockIds,
            )
        }
    }

    private fun queueDiscoveredCustomText(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        pageUrl: String,
        domInputs: List<DomBlockInput>,
        sourceMap: Map<String, String>,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        llmRt: ResolvedAiModelRuntime?,
        reportId: String = "",
        allBlockIds: List<String> = emptyList(),
    ): Job {
        val blocks = domInputs.map {
            TranslationBlock(
                it.id,
                it.text,
                it.language,
                source = TranslationSourceRef(documentId, documentId, TranslationSourceKind.DOM, it.id),
            )
        }
        val page = pageTranslationCache.pageKey(
            tab.profileId,
            Uri.parse(pageUrl).host.orEmpty().ifBlank { "offline" },
            pageUrl,
            tab.targetLanguage,
            tab.id.takeIf { tab.incognito },
        )
        return queueDiscoveredTranslation(
            tab = tab,
            onSkipped = { recordSkippedTextDiscovery(reportId, allBlockIds) },
            onFailure = { recordFailedTextDiscovery(reportId, allBlockIds) },
        ) {
            val parallelLimit = state.value.concurrencySettings.maxParallelAiRequests.coerceIn(1, MAX_DISCOVERED_PARALLEL)
            translationEngine.translate(
                blocks = blocks,
                target = tab.targetLanguage,
                kind = kind,
                settings = settings,
                scope = page,
                modelJson = llmRt?.let(AiModelsCoordinator::resolvedToDtoJson),
                maxParallelRequests = parallelLimit,
                onBatch = { batch -> applyWebTranslation(tab.id, documentId, documentUrl, sourceMap, batch) },
                onLogs = { saveTranslationLogs(tab, it) },
            )
        }
    }

    fun handleDiscoveredTranslationImages(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        images: List<JSONObject>,
    ): Job? {
        val st = state.value
        val tab = st.tabs.firstOrNull { it.id == tabId }
        val supportsImgs = tab != null &&
            (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS ||
                tab.translationMode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN)
        if (!supportsImgs || tab == null) return null
        val allIds = images.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }
        if (tab.translationShowingOriginal || st.activeTabId != tabId) {
            recordSkippedDiscovery(reportId, allIds)
            return null
        }
        emitDiscoveredImageStatuses(tab, documentId, documentUrl, images)
        return launchDiscoveredImageTranslation(tab, documentId, documentUrl, reportId, images, allIds, st.concurrencySettings)
    }

    private fun recordSkippedDiscovery(reportId: String, allIds: List<String>) {
        if (reportId.isNotBlank() && allIds.isNotEmpty()) {
            discoveryAckOutcomes[reportId] = DiscoveryAckOutcome(allIds, skipped = true)
        }
    }

    private fun recordSkippedTextDiscovery(reportId: String, allBlockIds: List<String>) {
        if (reportId.isNotBlank() && allBlockIds.isNotEmpty()) {
            discoveryAckOutcomes[reportId] = DiscoveryAckOutcome(failedBlockIds = allBlockIds, skipped = true)
        }
    }

    private fun recordFailedTextDiscovery(reportId: String, allBlockIds: List<String>) {
        if (reportId.isNotBlank() && allBlockIds.isNotEmpty()) {
            discoveryAckOutcomes[reportId] = DiscoveryAckOutcome(failedBlockIds = allBlockIds, skipped = false)
        }
    }

    private fun launchDiscoveredImageTranslation(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        reportId: String,
        images: List<JSONObject>,
        allIds: List<String>,
        cfg: ConcurrencyAndCacheSettings,
    ): Job {
        val (overlayLlm, fallbackOverlayLlm) = aiModels.resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
        val (imgGen, fallbackImg) = aiModels.resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        val (decision, _) = aiModels.resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        val arr = JSONArray(images)
        return queueDiscoveredTranslation(
            tab = tab,
            onSkipped = { recordSkippedDiscovery(reportId, allIds) },
            onFailure = {
                if (reportId.isNotBlank() && allIds.isNotEmpty()) {
                    discoveryAckOutcomes[reportId] = DiscoveryAckOutcome(allIds, skipped = false)
                }
            },
        ) {
            val nowState = state.value
            if (nowState.activeTabId != tab.id || nowState.activeTab.translationShowingOriginal) {
                recordSkippedDiscovery(reportId, allIds)
                return@queueDiscoveredTranslation
            }
            val model = if (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen
            val fallback = if (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg
            val result = visionTranslator.translatePageImages(
                tab, documentId, documentUrl, tab.translationMode, tab.targetLanguage.ifBlank { "ru" }, arr, cfg,
                model, fallback, decision, alreadyQueuedInUi = true,
            )
            if (reportId.isNotBlank() && result.failedImageIds.isNotEmpty()) {
                discoveryAckOutcomes[reportId] = DiscoveryAckOutcome(result.failedImageIds, skipped = false)
            }
            saveTranslationLogs(tab, result.logs)
            if (!state.value.isTranslating) {
                updateTranslationProgress(tab, true) { cur ->
                    val stillWorking = cur.activeImageWorkers > 0 || cur.queuedImages > 0
                    cur.copy(
                        active = stillWorking,
                        stage = if (stillWorking) cur.stage else TranslationStage.READY,
                        currentDetail = if (stillWorking) cur.currentDetail else appStr(R.string.web_tr_ready, "Translation ready"),
                    )
                }
            }
        }
    }

    private fun emitDiscoveredImageStatuses(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        images: List<JSONObject>,
    ) {
        val discoveredStatuses = images.mapIndexedNotNull { idx, item ->
            val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapIndexedNotNull null
            ImageTranslationStatus(
                imageId = id,
                imageUrl = item.optString("src"),
                stage = ImageTranslationStage.QUEUED,
                progress = ImageTranslationStage.QUEUED.defaultProgress,
                detail = appStr(
                    R.string.web_tr_queued_scrolled,
                    "Queued (loaded on scroll: %1\$d of %2\$d)",
                    idx + 1,
                    images.size,
                ),
                queuePosition = idx + 1,
                queueTotal = images.size,
            )
        }
        if (discoveredStatuses.isEmpty()) return
        captureHelper.emitImageStatuses(tab, documentId, documentUrl, discoveredStatuses, clearAll = false)
        updateTranslationProgress(tab, true) { cur ->
            val baseTotal = if (cur.active) cur.totalImages else cur.processedImages
            cur.copy(
                active = true,
                stage = TranslationStage.OCR,
                startedAtMs = if (cur.startedAtMs > 0L && cur.active) cur.startedAtMs else elapsedRealtimeMs(),
                totalImages = baseTotal + discoveredStatuses.size,
                currentDetail = appStr(
                    R.string.web_tr_new_images_found,
                    "New images found (%1\$d) — translating…",
                    discoveredStatuses.size,
                ),
            )
        }
    }

    fun acknowledgeTranslationDiscovery(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        job: Job?,
    ) {
        if (reportId.isBlank()) return
        fun sendAck() {
            val outcome = discoveryAckOutcomes.remove(reportId)
            val failedImageIds = outcome?.failedImageIds.orEmpty()
            val failedBlockIds = outcome?.failedBlockIds.orEmpty()
            sendTabCommand("ackTranslationDiscovery", tabId) {
                put("documentId", documentId)
                put("documentUrl", documentUrl)
                put("reportId", reportId)
                if (outcome?.skipped == true) put("skipped", true)
                if (failedImageIds.isNotEmpty()) put("failedImageIds", JSONArray(failedImageIds))
                if (failedBlockIds.isNotEmpty()) put("failedBlockIds", JSONArray(failedBlockIds))
            }
        }
        if (job == null) sendAck() else job.invokeOnCompletion { if (it !is CancellationException) sendAck() }
    }

    private fun queueDiscoveredTranslation(
        tab: BrowserTabState,
        onSkipped: () -> Unit = {},
        onFailure: () -> Unit = {},
        action: suspend () -> Unit,
    ): Job {
        val job = synchronized(discoveredTranslationTasks) {
            val prior = discoveredTranslationJob
            scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                prior?.join()
                val current = state.value
                if (current.activeTabId != tab.id || current.activeTab.translationShowingOriginal) {
                    onSkipped()
                    return@launch
                }
                translationResult(action).onFailure { failure ->
                    onFailure()
                    if (state.value.activeTabId == tab.id) {
                        logger.notifyStatus(failure.message ?: appStr(R.string.web_tr_resume_failed, "Could not resume translation"))
                    }
                }
            }.also {
                discoveredTranslationJob = it
                discoveredTranslationTasks.add(it)
            }
        }
        job.invokeOnCompletion {
            synchronized(discoveredTranslationTasks) {
                discoveredTranslationTasks.remove(job)
                if (discoveredTranslationJob === job) discoveredTranslationJob = null
            }
        }
        job.start()
        return job
    }
}
