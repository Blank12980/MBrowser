package app.mbrowser.viewmodel

import android.net.Uri
import android.os.SystemClock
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
import app.mbrowser.engine.translation.ImageJobInput
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.PageTranslationPipelines
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationReply
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationSourceKind
import app.mbrowser.engine.translation.TranslationSourceRef
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TranslatedBlockResultDto
import app.mbrowser.rust.withinImageBudget
import app.mbrowser.rust.withoutPrivatePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Coordinates 3-mode webpage translation, dynamic scroll text/image discovery,
 * and toggle-original DOM commands.
 */
class WebPageTranslationCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val aiModels: AiModelsCoordinator,
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val translationModels: TranslationModelStore,
    private val translationEngine: TranslationEngine,
    internal val captureHelper: WebImageCaptureHelper,
    private val ocrTranslator: OcrWebImageTranslator,
    private val visionTranslator: VisionWebImageTranslator,
    private val translationResult: suspend (suspend () -> Unit) -> Result<Unit>,
    private val saveTranslationLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
    private val markTranslationActivity: () -> Unit,
    private val refreshCacheStats: () -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var activeTranslationJob: Job? = null

    private val legacyTranslator = WebPageLegacyTranslator(
        geckoEngine = geckoEngine,
        pageTranslationCache = pageTranslationCache,
        visionTranslator = visionTranslator,
        refreshCacheStats = refreshCacheStats,
        ioDispatcher = ioDispatcher,
        elapsedRealtimeMs = elapsedRealtimeMs,
        applyWebTranslation = ::applyWebTranslation,
        updateTranslationProgress = { tab, transform -> updateTranslationProgress(tab, allowWhenIdle = false, transform = transform) },
        enablePageImageWatch = ::enablePageImageWatch,
        finishPageTranslation = { tab, err, banner, logs, stage -> finishPageTranslation(tab, err, banner, logs, stage) },
    )

    private val discoveryTranslator = WebPageDiscoveryTranslator(
        state = state,
        logger = logger,
        aiModels = aiModels,
        geckoEngine = geckoEngine,
        pageTranslationCache = pageTranslationCache,
        translationEngine = translationEngine,
        captureHelper = captureHelper,
        ocrTranslator = ocrTranslator,
        visionTranslator = visionTranslator,
        translationResult = translationResult,
        saveTranslationLogs = saveTranslationLogs,
        scope = scope,
        ioDispatcher = ioDispatcher,
        elapsedRealtimeMs = elapsedRealtimeMs,
        applyWebTranslation = ::applyWebTranslation,
        updateTranslationProgress = ::updateTranslationProgress,
    )

    internal fun hasActiveJobs(): Boolean = activeTranslationJob != null || discoveryTranslator.hasActiveJob()

    internal fun clearDiscoveryOutcomes() = discoveryTranslator.clearDiscoveryOutcomes()

    internal fun trimDiscoveryOutcomesIfNeeded() = discoveryTranslator.trimDiscoveryOutcomesIfNeeded()

    fun abortTranslation() {
        markTranslationActivity()
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        val pending = discoveryTranslator.cancelAll()
        val currentState = state.value
        val tab = currentState.activeTab
        if (tab.translationMode != TranslationMode.OFF) {
            geckoEngine.sendTabCommand("watchTextTranslation", tab.id) { put("enabled", false) }
            geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tab.id) { put("enabled", false) }
        }
        val inFlightIds = currentState.imageTranslationStatuses.values.filter { it.stage.isInFlight }.map { it.imageId }
        if (inFlightIds.isNotEmpty()) {
            geckoEngine.sendTabCommand("updateImageTranslationBadges", tab.id) {
                put("updates", JSONArray(inFlightIds.map { JSONObject().put("imageId", it).put("stage", "clear") }))
            }
        }
        state.update { WebPageTranslationHelpers.applyAbortedTranslationUiState(it, pending.isNotEmpty()) }
    }

    fun toggleActiveTabTranslationOriginal() {
        val tab = state.value.activeTab
        val showOriginal = !tab.translationShowingOriginal
        if (showOriginal && state.value.isTranslating) abortTranslation()
        scope.launch {
            val result = geckoEngine.requestTabCommand(
                if (showOriginal) "restoreOriginalText" else "showTranslatedText",
                tab.id,
            )
            if (state.value.activeTabId != tab.id || state.value.activeTab.url != tab.url) return@launch
            if (result?.optBoolean("ok") == true) {
                val settings = state.value.translationSettings
                val watchText = settings.effectivePipelineMode() != TranslationPipelineMode.CUSTOM ||
                    settings.engine(false) != TranslationEngineKind.LEGACY
                if (watchText) {
                    geckoEngine.sendTabCommand("watchTextTranslation", tab.id) { put("enabled", !showOriginal) }
                }
                val hasImages = tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS ||
                    tab.translationMode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
                if (hasImages) {
                    geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tab.id) {
                        put("enabled", !showOriginal)
                        put("visibleOnly", false)
                    }
                }
                state.update { st ->
                    st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(translationShowingOriginal = showOriginal) else it })
                }
            } else {
                state.update {
                    it.copy(
                        statusBanner = appStr(
                            R.string.web_tr_unavailable_version,
                            "Translation unavailable for this version of the page",
                        ),
                    )
                }
            }
        }
    }

    fun runPageTranslation(mode: TranslationMode, targetLanguage: String) {
        val tab = state.value.activeTab
        if (mode == TranslationMode.OFF) {
            disablePageTranslation(tab.id)
            return
        }
        val language = targetLanguage.trim().lowercase(Locale.ROOT)
        val (llm, fallbackLlm) = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val (overlayLlm, fallbackOverlayLlm) = aiModels.resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
        val (decision, _) = aiModels.resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        val (imgGen, fallbackImg) = aiModels.resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        val stNow = state.value
        val cfg = stNow.concurrencySettings
        val settings = stNow.translationSettings
        val pipelineMode = settings.effectivePipelineMode()
        val textEngine = settings.engine(false)
        val imageEngine = settings.engine(true)
        val parallelLimit = if (pipelineMode == TranslationPipelineMode.HYBRID) {
            cfg.maxParallelAiRequests.coerceIn(HYBRID_PARALLEL_MIN, HYBRID_PARALLEL_MAX)
        } else {
            cfg.maxParallelAiRequests.coerceIn(1, LEGACY_PARALLEL_MAX)
        }

        abortTranslation()
        markTranslationStarted(tab.id, mode, language, settings, pipelineMode, textEngine, imageEngine, llm, overlayLlm, imgGen)

        activeTranslationJob = scope.launch(ioDispatcher) {
            runCatching {
                executePageTranslationJob(
                    tab, mode, language, settings, pipelineMode, textEngine, imageEngine, cfg, parallelLimit,
                    stNow.readingList.firstOrNull { it.id == tab.offlineEntryId }?.url,
                    llm, fallbackLlm, overlayLlm, fallbackOverlayLlm, decision, imgGen, fallbackImg,
                )
            }.onFailure { failure ->
                when (failure) {
                    is CancellationException -> throw failure
                    is OutOfMemoryError -> {
                        OfflineMlRuntimePool.evictHeavyOnMemoryPressure()
                        finishPageTranslation(
                            tab,
                            error = appStr(
                                R.string.web_tr_oom_retry_less,
                                "Not enough memory for translation. Try translating fewer elements.",
                            ),
                        )
                    }
                    else -> {
                        ensureActive()
                        val customEngine = textEngine != TranslationEngineKind.LEGACY || imageEngine != TranslationEngineKind.LEGACY
                        val detail = if (customEngine) failure.message else null
                        finishPageTranslation(
                            tab,
                            error = detail ?: appStr(
                                R.string.web_tr_process_failed,
                                "Could not process translation. Please try again.",
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun disablePageTranslation(tabId: String) {
        abortTranslation()
        geckoEngine.sendTabCommand("restoreOriginalText", tabId = tabId) { put("clearBadges", true) }
        state.update { st ->
            st.copy(
                translationError = null,
                translationProgress = TranslationProgressState(),
                imageTranslationStatuses = emptyMap(),
                tabs = st.tabs.map {
                    if (it.id == tabId) it.copy(translationMode = TranslationMode.OFF, translationShowingOriginal = false) else it
                },
            )
        }
    }

    private fun markTranslationStarted(
        tabId: String,
        mode: TranslationMode,
        language: String,
        settings: TranslationSettings,
        pipelineMode: TranslationPipelineMode,
        textEngine: TranslationEngineKind,
        imageEngine: TranslationEngineKind,
        llm: ResolvedAiModelRuntime?,
        overlayLlm: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
    ) {
        val textEngineLabel = WebPageTranslationHelpers.resolveTextEngineLabel(
            pipelineMode = pipelineMode,
            settings = settings,
            textEngine = textEngine,
            llm = llm,
            hasHyMt2 = translationModels.installedHyMt2ModelFile() != null,
        )
        val imageEngineLabel = WebPageTranslationHelpers.resolveImageEngineLabel(
            mode = mode,
            pipelineMode = pipelineMode,
            settings = settings,
            imageEngine = imageEngine,
            overlayLlm = overlayLlm,
            imgGen = imgGen,
        )
        state.update { st ->
            st.copy(
                isTranslating = true,
                translationStage = TranslationStage.QUEUED,
                translationError = null,
                translationProgress = TranslationProgressState(
                    active = true,
                    stage = TranslationStage.EXTRACTING,
                    startedAtMs = elapsedRealtimeMs(),
                    engineLabel = textEngineLabel,
                    imageEngineLabel = imageEngineLabel,
                    currentDetail = appStr(R.string.web_tr_scanning_page, "Scanning text and images on page…"),
                ),
                imageTranslationStatuses = emptyMap(),
                tabs = st.tabs.map {
                    if (it.id == tabId) {
                        WebPageTranslationHelpers.updateTabTranslationFlags(it, mode, language, textEngine, imageEngine)
                    } else {
                        it
                    }
                },
            )
        }
    }

    private suspend fun executePageTranslationJob(
        tab: BrowserTabState,
        mode: TranslationMode,
        language: String,
        settings: TranslationSettings,
        pipelineMode: TranslationPipelineMode,
        textEngine: TranslationEngineKind,
        imageEngine: TranslationEngineKind,
        cfg: ConcurrencyAndCacheSettings,
        parallelLimit: Int,
        offlineSource: String?,
        llm: ResolvedAiModelRuntime?,
        fallbackLlm: ResolvedAiModelRuntime?,
        overlayLlm: ResolvedAiModelRuntime?,
        fallbackOverlayLlm: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
        fallbackImg: ResolvedAiModelRuntime?,
    ) {
        setPageTranslationStage(tab, TranslationStage.EXTRACTING)
        val extracted = geckoEngine.requestTabCommand(
            command = "extractTextBlocks",
            tabId = tab.id,
            timeoutMs = if (tab.isOffline) OFFLINE_EXTRACT_TIMEOUT_MS else ONLINE_EXTRACT_TIMEOUT_MS,
        ) {
            put("includeImages", mode != TranslationMode.MODE_A_TEXT_CHUNKS)
            put("visibleImagesOnly", false)
            put("includeFrames", textEngine != TranslationEngineKind.LEGACY)
            put("visibleTextOnly", textEngine != TranslationEngineKind.LEGACY)
        }
        val documentId = extracted?.optString("documentId").orEmpty()
        val documentUrl = extracted?.optString("url").orEmpty()
        if (documentId.isBlank() || documentUrl.isBlank()) {
            finishPageTranslation(
                tab,
                error = appStr(
                    R.string.web_tr_tab_loading_or_unsupported,
                    "Tab is still loading or does not support translation. Please try again.",
                ),
            )
            return
        }
        val blocksJson = extracted?.optJSONArray("blocks")
        val blockLanguages = mutableMapOf<String, String>()
        val pageBlocks = WebPageTranslationHelpers.parseExtractedPageBlocks(blocksJson, blockLanguages)
        val images = extracted?.optJSONArray("images")
        val totalImagesCount =
            if (mode != TranslationMode.MODE_A_TEXT_CHUNKS && images != null) minOf(images.length(), MAX_PAGE_IMAGES) else 0
        if (pageBlocks.isEmpty() && totalImagesCount == 0) {
            handleEmptyExtraction(tab, mode, textEngine, images)
            return
        }

        registerInitialImageQueue(tab, documentId, documentUrl, images, totalImagesCount)
        reportInitialExtractionCounts(tab, pageBlocks.size, totalImagesCount)

        val sourceUrl = if (tab.isOffline) offlineSource ?: tab.url else documentUrl
        val host = Uri.parse(sourceUrl).host.orEmpty().lowercase(Locale.ROOT).ifBlank { "offline" }
        val page = pageTranslationCache.pageKey(tab.profileId, host, sourceUrl, language, tab.id.takeIf { tab.incognito })
        val documentLanguage = extracted?.optString("language").orEmpty().ifBlank { "und" }

        when {
            pipelineMode != TranslationPipelineMode.CUSTOM -> runUnifiedPipeline(
                tab, mode, documentId, documentUrl, sourceUrl, language, documentLanguage, settings, pipelineMode, cfg,
                pageBlocks, blockLanguages, blocksJson, images, totalImagesCount, llm, fallbackLlm,
            )
            textEngine != TranslationEngineKind.LEGACY -> runCustomNonLegacyTranslation(
                tab, mode, documentId, documentUrl, language, documentLanguage, settings, cfg, parallelLimit, page,
                pageBlocks, blockLanguages, blocksJson, images, totalImagesCount,
                llm, overlayLlm, fallbackOverlayLlm, imgGen, fallbackImg, decision,
            )
            else -> legacyTranslator.runLegacyTranslation(
                LegacyTranslationContext(
                    tab, mode, documentId, documentUrl, language, cfg, parallelLimit, page,
                    pageBlocks, images, totalImagesCount, llm, fallbackLlm, overlayLlm, fallbackOverlayLlm, imgGen, fallbackImg, decision,
                ),
            )
        }
    }

    private fun reportInitialExtractionCounts(tab: BrowserTabState, blocksCount: Int, imagesCount: Int) {
        updateTranslationProgress(tab) {
            it.copy(
                stage = if (blocksCount > 0) TranslationStage.TRANSLATING else TranslationStage.OCR,
                totalTextBlocks = blocksCount,
                totalImages = imagesCount,
                currentDetail = buildString {
                    if (blocksCount > 0) append(appStr(R.string.web_tr_text_blocks_count, "Text blocks: %1\$d", blocksCount))
                    if (blocksCount > 0 && imagesCount > 0) append(" · ")
                    if (imagesCount > 0) append(appStr(R.string.web_tr_images_count, "Images: %1\$d", imagesCount))
                },
            )
        }
    }

    private fun handleEmptyExtraction(tab: BrowserTabState, mode: TranslationMode, textEngine: TranslationEngineKind, images: JSONArray?) {
        val settings = state.value.translationSettings
        val watchText = settings.effectivePipelineMode() != TranslationPipelineMode.CUSTOM ||
            textEngine != TranslationEngineKind.LEGACY
        val watchImages = mode != TranslationMode.MODE_A_TEXT_CHUNKS
        if (watchText || watchImages) {
            finishPageTranslation(
                tab,
                banner = appStr(R.string.web_tr_waiting_content, "Translation active · waiting for page content"),
                stage = TranslationStage.WAITING,
            )
            if (watchText) {
                geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
                    put("enabled", true)
                    put("initial", JSONArray())
                }
            }
            if (watchImages) enablePageImageWatch(tab.id, images)
        } else {
            finishPageTranslation(
                tab,
                error = appStr(R.string.web_tr_no_content_found, "No translatable content found on page."),
            )
        }
    }

    private fun registerInitialImageQueue(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        images: JSONArray?,
        totalImagesCount: Int,
    ) {
        if (totalImagesCount <= 0 || images == null) {
            captureHelper.emitImageStatuses(tab, documentId, documentUrl, emptyList(), clearAll = true)
            return
        }
        val initialStatuses = WebPageTranslationHelpers.buildInitialImageStatuses(images, totalImagesCount)
        captureHelper.emitImageStatuses(tab, documentId, documentUrl, initialStatuses, clearAll = true)
    }

    private suspend fun runUnifiedPipeline(
        tab: BrowserTabState,
        mode: TranslationMode,
        documentId: String,
        documentUrl: String,
        sourceUrl: String,
        language: String,
        documentLanguage: String,
        settings: TranslationSettings,
        pipelineMode: TranslationPipelineMode,
        cfg: ConcurrencyAndCacheSettings,
        pageBlocks: List<TextBlockInputDto>,
        blockLanguages: Map<String, String>,
        blocksJson: JSONArray?,
        images: JSONArray?,
        totalImagesCount: Int,
        llm: ResolvedAiModelRuntime?,
        fallbackLlm: ResolvedAiModelRuntime?,
    ) {
        val pipeRes = WebPageTranslationHelpers.executeUnifiedPipeline(
            ocrTranslator, geckoEngine, tab, mode, documentId, documentUrl, sourceUrl, language, documentLanguage,
            settings, pipelineMode, cfg, pageBlocks, blockLanguages, blocksJson, images, totalImagesCount, llm, fallbackLlm,
        )
        if (mode != TranslationMode.MODE_A_TEXT_CHUNKS) enablePageImageWatch(tab.id, images, pipeRes.failedImageIds.toSet())
        val banner = when {
            pipeRes.cachedCount > 0 && !pipeRes.requested -> appStr(R.string.web_tr_from_cache_short, "Translated from cache")
            pipeRes.cachedCount > 0 -> appStr(R.string.web_tr_ready_partial_cache, "Translation ready (partially cached)")
            else -> appStr(R.string.web_tr_ready, "Translation ready")
        }
        finishPageTranslation(tab, pipeRes.error, banner, pipeRes.logs)
        refreshCacheStats()
    }

    private suspend fun runCustomNonLegacyTranslation(
        tab: BrowserTabState,
        mode: TranslationMode,
        documentId: String,
        documentUrl: String,
        language: String,
        documentLanguage: String,
        settings: TranslationSettings,
        cfg: ConcurrencyAndCacheSettings,
        parallelLimit: Int,
        page: PageTranslationCache.PageKey,
        pageBlocks: List<TextBlockInputDto>,
        blockLanguages: Map<String, String>,
        blocksJson: JSONArray?,
        images: JSONArray?,
        totalImagesCount: Int,
        llm: ResolvedAiModelRuntime?,
        overlayLlm: ResolvedAiModelRuntime?,
        fallbackOverlayLlm: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
        fallbackImg: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
    ) {
        val textEngine = settings.engine(false)
        val sourceMap = pageBlocks.associate { it.id to it.text }
        val (result, imageResult) = coroutineScope {
            val runText: suspend () -> TranslationReply = {
                if (pageBlocks.isEmpty()) TranslationReply()
                else WebPageTranslationHelpers.translateCustomDomBlocks(
                    translationEngine, geckoEngine, tab, documentId, documentUrl, language, documentLanguage,
                    settings, parallelLimit, page, pageBlocks, blockLanguages, blocksJson, textEngine, llm, sourceMap,
                    ::applyWebTranslation, saveTranslationLogs, { t, tr -> updateTranslationProgress(t, false, tr) },
                )
            }
            val runImages: suspend () -> PageImageTranslation = {
                if (totalImagesCount > 0 && images != null) {
                    val imgModel = if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen
                    val imgFallback = if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg
                    visionTranslator.translatePageImages(
                        tab, documentId, documentUrl, mode, language, images, cfg,
                        imgModel, imgFallback, decision, alreadyQueuedInUi = true,
                    )
                } else {
                    PageImageTranslation()
                }
            }
            if (parallelLimit <= 1) {
                runText() to runImages()
            } else {
                val textTask = async(ioDispatcher) { runText() }
                val imageTask = async(ioDispatcher) { runImages() }
                textTask.await() to imageTask.await()
            }
        }
        currentCoroutineContext().ensureActive()
        if (mode != TranslationMode.MODE_A_TEXT_CHUNKS) enablePageImageWatch(tab.id, images, imageResult.failedImageIds.toSet())
        val noLogs = result.logs.isEmpty() && imageResult.logs.isEmpty()
        val hasCache = result.cacheHits > 0 || imageResult.cachedCount > 0
        val banner = when {
            hasCache && !imageResult.requested && noLogs -> appStr(R.string.web_tr_from_cache_short, "Translated from cache")
            hasCache -> appStr(R.string.web_tr_ready_partial_cache, "Translation ready (partially cached)")
            else -> appStr(R.string.web_tr_ready, "Translation ready")
        }
        finishPageTranslation(tab, imageResult.error, banner, imageResult.logs)
        refreshCacheStats()
    }

    private fun enablePageImageWatch(tabId: String, images: JSONArray?, failedImageIds: Set<String> = emptySet()) {
        geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tabId) {
            put("enabled", true)
            put("visibleOnly", false)
            put("initialImages", WebPageTranslationHelpers.buildWatchImagesArray(images, failedImageIds, MAX_PAGE_IMAGES))
        }
    }

    internal suspend fun applyWebTranslation(
        tabId: String,
        documentId: String,
        documentUrl: String,
        source: Map<String, String>,
        batch: List<TranslatedBlockResultDto>,
    ) {
        currentCoroutineContext().ensureActive()
        val items = JSONArray(
            batch.map {
                JSONObject().put("id", it.id).put("sourceText", source.getValue(it.id)).put("translatedText", it.translatedText)
            },
        )
        geckoEngine.requestTabCommand("applyTextTranslations", tabId, timeoutMs = APPLY_DOM_TIMEOUT_MS) {
            put("documentId", documentId)
            put("documentUrl", documentUrl)
            put("items", items)
        }
    }

    internal fun handleDiscoveredTranslationText(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        items: List<JSONObject>,
    ): Job? = discoveryTranslator.handleDiscoveredTranslationText(tabId, documentId, documentUrl, reportId, items)

    internal fun handleDiscoveredTranslationImages(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        images: List<JSONObject>,
    ): Job? = discoveryTranslator.handleDiscoveredTranslationImages(tabId, documentId, documentUrl, reportId, images)

    internal fun acknowledgeTranslationDiscovery(
        tabId: String,
        documentId: String,
        documentUrl: String,
        reportId: String,
        job: Job?,
    ) = discoveryTranslator.acknowledgeTranslationDiscovery(tabId, documentId, documentUrl, reportId, job)

    private fun finishPageTranslation(
        tab: BrowserTabState,
        error: String? = null,
        banner: String? = null,
        logs: List<AiRequestTelemetryDto> = emptyList(),
        stage: TranslationStage = TranslationStage.READY,
    ) {
        markTranslationActivity()
        state.update { WebPageTranslationHelpers.applyFinishedTranslationUiState(it, tab, error, banner, logs, stage) }
        if (logs.isNotEmpty() && state.value.activeProfileId == tab.profileId) persistence.persistActiveProfile()
    }

    private suspend fun setPageTranslationStage(tab: BrowserTabState, stage: TranslationStage) {
        currentCoroutineContext().ensureActive()
        state.update { st ->
            if (st.isTranslating && st.activeTabId == tab.id && st.activeProfileId == tab.profileId) {
                st.copy(translationStage = stage, translationProgress = st.translationProgress.copy(stage = stage))
            } else {
                st
            }
        }
    }

    internal fun updateTranslationProgress(
        tab: BrowserTabState,
        allowWhenIdle: Boolean = false,
        transform: (TranslationProgressState) -> TranslationProgressState,
    ) {
        state.update { st ->
            if (st.activeTabId != tab.id || st.activeProfileId != tab.profileId) return@update st
            if (!allowWhenIdle && !st.isTranslating && !st.translationProgress.active) return@update st
            val next = transform(st.translationProgress)
            st.copy(translationStage = next.stage, translationProgress = next)
        }
    }

    private companion object {
        const val HYBRID_PARALLEL_MIN = 1
        const val HYBRID_PARALLEL_MAX = 16
        const val LEGACY_PARALLEL_MAX = 10
        const val OFFLINE_EXTRACT_TIMEOUT_MS = 15_000L
        const val ONLINE_EXTRACT_TIMEOUT_MS = 8_000L
        const val MAX_PAGE_IMAGES = 150
        const val APPLY_DOM_TIMEOUT_MS = 4500L
    }
}
