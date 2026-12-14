package app.mbrowser.viewmodel

import android.content.Context
import app.mbrowser.R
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
import app.mbrowser.engine.translation.PageTranslationPipelines
import app.mbrowser.engine.translation.PipelineExecutionResult
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationReply
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationSourceKind
import app.mbrowser.engine.translation.TranslationSourceRef
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal object WebPageTranslationHelpers {
    suspend fun executeUnifiedPipeline(
        ocrTranslator: OcrWebImageTranslator,
        geckoEngine: MBrowserGeckoEngine,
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
    ): PipelineExecutionResult {
        val sourceMap = pageBlocks.associate { it.id to it.text }
        val domInputs = pageBlocks.map { blk ->
            DomBlockInput(blk.id, blk.text, blockLanguages[blk.id] ?: documentLanguage)
        }
        val imageInputs = buildUnifiedImageInputs(mode, images, totalImagesCount)
        val composeImgs = when (settings.composition) {
            TranslationComposition.OVERLAY -> false
            TranslationComposition.BITMAP -> true
            TranslationComposition.PAGE_MODE -> mode != TranslationMode.MODE_A_TEXT_CHUNKS
        }
        val pipeHost = ocrTranslator.buildPagePipelineHost(
            tab, documentId, documentUrl, sourceUrl, language, documentLanguage,
            settings, cfg, composeImgs, sourceMap, llm, fallbackLlm,
        )
        val pipeRes = if (pipelineMode == TranslationPipelineMode.HYBRID) {
            PageTranslationPipelines.runHybridAtlasSomPage(pipeHost, domInputs, imageInputs)
        } else {
            PageTranslationPipelines.runOfflineDualGearPage(pipeHost, domInputs, imageInputs)
        }
        currentCoroutineContext().ensureActive()
        geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
            put("enabled", true)
            put("initial", blocksJson ?: JSONArray())
        }
        return pipeRes
    }

    suspend fun translateCustomDomBlocks(
        translationEngine: TranslationEngine,
        geckoEngine: MBrowserGeckoEngine,
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        language: String,
        documentLanguage: String,
        settings: TranslationSettings,
        parallelLimit: Int,
        page: PageTranslationCache.PageKey,
        pageBlocks: List<TextBlockInputDto>,
        blockLanguages: Map<String, String>,
        blocksJson: JSONArray?,
        textEngine: TranslationEngineKind,
        llm: ResolvedAiModelRuntime?,
        sourceMap: Map<String, String>,
        applyWebTranslation: suspend (String, String, String, Map<String, String>, List<TranslatedBlockResultDto>) -> Unit,
        saveTranslationLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
        updateProgress: (
            BrowserTabState,
            (app.mbrowser.engine.translation.TranslationProgressState) -> app.mbrowser.engine.translation.TranslationProgressState,
        ) -> Unit,
    ): TranslationReply {
        val reply = translationEngine.translate(
            blocks = pageBlocks.map {
                val lang = blockLanguages[it.id] ?: documentLanguage
                TranslationBlock(
                    it.id, it.text, lang,
                    source = TranslationSourceRef(documentId, documentId, TranslationSourceKind.DOM, it.id),
                )
            },
            target = language,
            kind = textEngine,
            settings = settings,
            scope = page,
            modelJson = llm?.let(AiModelsCoordinator::resolvedToDtoJson),
            maxParallelRequests = parallelLimit,
            onBatch = { batch -> applyWebTranslation(tab.id, documentId, documentUrl, sourceMap, batch) },
            onLogs = { saveTranslationLogs(tab, it) },
            onProgress = { bp ->
                updateProgress(tab) { cur ->
                    val nextStage = if (cur.activeImageWorkers > 0 && bp.completedBatches >= bp.totalBatches) {
                        TranslationStage.OCR
                    } else {
                        TranslationStage.TRANSLATING
                    }
                    val workerSuffix = if (bp.activeWorkers > 1) {
                        appStr(R.string.web_tr_parallel_workers, " · %1\$d parallel", bp.activeWorkers)
                    } else {
                        ""
                    }
                    val batchText = appStr(
                        R.string.web_tr_batch_progress,
                        "Text: batch %1\$d/%2\$d (%3\$d/%4\$d)",
                        bp.completedBatches,
                        bp.totalBatches,
                        bp.completedBlocks,
                        bp.totalBlocks,
                    )
                    cur.copy(
                        stage = nextStage,
                        totalTextBatches = bp.totalBatches,
                        completedTextBatches = bp.completedBatches,
                        completedTextBlocks = bp.completedBlocks,
                        cachedTextBlocks = bp.cachedBlocks,
                        activeTextWorkers = bp.activeWorkers,
                        currentDetail = "$batchText$workerSuffix",
                    )
                }
            },
        )
        geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
            put("enabled", true)
            put("initial", blocksJson ?: JSONArray())
        }
        return reply
    }
    fun resolveTextEngineLabel(
        pipelineMode: TranslationPipelineMode,
        settings: TranslationSettings,
        textEngine: TranslationEngineKind,
        llm: ResolvedAiModelRuntime?,
        hasHyMt2: Boolean,
    ): String = when (pipelineMode) {
        TranslationPipelineMode.HYBRID -> llm?.model?.displayName?.let {
            appStr(R.string.web_tr_hybrid_model, "Hybrid · %1\$s", it)
        } ?: appStr(R.string.web_tr_hybrid_auto_offline, "Hybrid · auto-offline")
        TranslationPipelineMode.OFFLINE ->
            if (hasHyMt2 && settings.dualGearPolish) {
                appStr(R.string.web_tr_offline_cascade_2, "Offline cascade · 2-stage")
            } else {
                appStr(R.string.web_tr_offline_cascade, "Offline cascade")
            }
        TranslationPipelineMode.CUSTOM -> when (textEngine) {
            TranslationEngineKind.LLM -> "LLM · ${
                llm?.model?.displayName
                    ?: appStr(R.string.web_tr_batch_translate_fallback, "batch translate")
            }"
            TranslationEngineKind.LEGACY -> llm?.model?.displayName?.let { "LLM · $it" } ?: textEngine.label
            else -> textEngine.label
        }
    }

    fun resolveImageEngineLabel(
        mode: TranslationMode,
        pipelineMode: TranslationPipelineMode,
        settings: TranslationSettings,
        imageEngine: TranslationEngineKind,
        overlayLlm: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
    ): String {
        if (mode == TranslationMode.MODE_A_TEXT_CHUNKS) return ""
        return when (pipelineMode) {
            TranslationPipelineMode.HYBRID -> appStr(R.string.web_tr_hybrid_img_label, "SoM Atlas + MI-GAN/Telea")
            TranslationPipelineMode.OFFLINE -> appStr(R.string.web_tr_offline_img_label, "Detector + Crop OCR + Cascade")
            TranslationPipelineMode.CUSTOM -> when (imageEngine) {
                TranslationEngineKind.LEGACY -> if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) {
                    "Vision · ${overlayLlm?.model?.displayName ?: "LLM"}"
                } else {
                    appStr(R.string.web_tr_rendering_model, "Rendering · %1\$s", imgGen?.model?.displayName ?: "Image Gen")
                }
                TranslationEngineKind.LLM -> "${settings.effectiveOcr().label} + LLM"
                else -> "${settings.effectiveOcr().label} + ${imageEngine.label}"
            }
        }
    }

    fun parseExtractedPageBlocks(
        blocksJson: JSONArray?,
        blockLanguages: MutableMap<String, String>,
    ): List<TextBlockInputDto> = buildList {
        val count = blocksJson?.length() ?: 0
        for (i in 0 until count) {
            val obj = blocksJson?.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            val text = obj.optString("text").trim()
            if (id.isNotBlank() && text.isNotEmpty()) {
                add(TextBlockInputDto(id, text))
                obj.optString("language").takeIf(String::isNotBlank)?.let { blockLanguages[id] = it }
            }
        }
    }

    fun buildInitialImageStatuses(
        images: JSONArray,
        totalImagesCount: Int,
    ): List<ImageTranslationStatus> = (0 until totalImagesCount).mapNotNull { i ->
        val item = images.optJSONObject(i)
        val id = item?.optString("id")?.takeIf(String::isNotBlank)
        if (item == null || id == null) {
            null
        } else {
            ImageTranslationStatus(
                imageId = id,
                imageUrl = item.optString("src"),
                stage = ImageTranslationStage.QUEUED,
                progress = ImageTranslationStage.QUEUED.defaultProgress,
                detail = appStr(R.string.tr_queued_of, "Queued: %1\$d of %2\$d", i + 1, totalImagesCount),
                queuePosition = i + 1,
                queueTotal = totalImagesCount,
            )
        }
    }

    fun buildUnifiedImageInputs(
        mode: TranslationMode,
        images: JSONArray?,
        totalImagesCount: Int,
    ): List<ImageJobInput> {
        if (mode == TranslationMode.MODE_A_TEXT_CHUNKS || images == null) return emptyList()
        return (0 until totalImagesCount).mapNotNull { i ->
            val item = images.optJSONObject(i)
            val id = item?.optString("id")?.takeIf(String::isNotBlank)
            val src = item?.optString("src")?.takeIf(String::isNotBlank)
            if (item == null || id == null || src == null) {
                null
            } else {
                ImageJobInput(i, id, src, item.optString("kind") in setOf("svg", "background"))
            }
        }
    }

    fun buildWatchImagesArray(
        images: JSONArray?,
        failedImageIds: Set<String>,
        maxPageImages: Int,
    ): JSONArray = JSONArray().apply {
        val processedLimit = minOf(images?.length() ?: 0, maxPageImages)
        for (i in 0 until processedLimit) {
            val item = images?.optJSONObject(i) ?: continue
            val id = item.optString("id")
            val src = item.optString("src")
            if (id.isNotBlank() && src.isNotBlank() && id !in failedImageIds) {
                put(JSONObject().put("id", id).put("src", src))
            }
        }
    }

    fun updateTabTranslationFlags(
        tab: BrowserTabState,
        mode: TranslationMode,
        language: String,
        textEngine: TranslationEngineKind,
        imageEngine: TranslationEngineKind,
    ): BrowserTabState = tab.copy(
        translationMode = mode,
        targetLanguage = language,
        translationShowingOriginal = false,
        translationUsesGoogle = textEngine == TranslationEngineKind.ML_KIT ||
            (mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine == TranslationEngineKind.ML_KIT),
    )

    fun applyFinishedTranslationUiState(
        st: MBrowserUiState,
        tab: BrowserTabState,
        error: String?,
        banner: String?,
        logs: List<AiRequestTelemetryDto>,
        stage: TranslationStage,
    ): MBrowserUiState {
        if (st.activeProfileId != tab.profileId || st.activeTabId != tab.id) return st
        val nextStage = if (error == null) stage else TranslationStage.FAILED
        val cleanedStatuses =
            if (error != null) st.imageTranslationStatuses.filterValues { !it.stage.isInFlight } else st.imageTranslationStatuses
        return AiModelsCoordinator.appendLogsToState(st, logs, tab.incognito).copy(
            isTranslating = false,
            translationStage = nextStage,
            translationError = error,
            translationResultVersion = if (error == null) st.translationResultVersion + 1 else st.translationResultVersion,
            translationProgress = st.translationProgress.copy(
                active = false,
                stage = nextStage,
                activeTextWorkers = 0,
                activeImageWorkers = 0,
                inFlightImageProgressSum = 0f,
                currentDetail = error ?: banner ?: nextStage.label,
            ),
            imageTranslationStatuses = cleanedStatuses,
            statusBanner = error?.let { appStr(R.string.web_tr_error_prefixed, "Translation error: %1\$s", it) } ?: banner,
        )
    }

    fun applyAbortedTranslationUiState(
        st: MBrowserUiState,
        hasPending: Boolean,
    ): MBrowserUiState {
        val stopped = st.isTranslating || st.translationStage == TranslationStage.WAITING || hasPending
        val nextStage = if (stopped) TranslationStage.CANCELLED else st.translationStage
        return st.copy(
            isTranslating = false,
            translationError = null,
            translationStage = nextStage,
            translationProgress = st.translationProgress.copy(
                active = false,
                stage = nextStage ?: st.translationProgress.stage,
                activeTextWorkers = 0,
                activeImageWorkers = 0,
                inFlightImageProgressSum = 0f,
            ),
            imageTranslationStatuses = st.imageTranslationStatuses.filterValues { !it.stage.isInFlight },
        )
    }
}
