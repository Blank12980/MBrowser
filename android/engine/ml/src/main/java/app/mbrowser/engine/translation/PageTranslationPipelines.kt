package app.mbrowser.engine.translation

import android.graphics.Bitmap
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger


internal object PipelineConsts {
    const val PCT_CACHE_CHECK = 10
    const val PCT_CAPTURING = 22
    const val PCT_HYBRID_OCR = 36
    const val PCT_OFFLINE_OCR = 40
    const val PCT_HYBRID_VLM = 60
    const val PCT_OFFLINE_TRANSLATE = 65
    const val PCT_GEAR2_WAIT = 82
    const val PCT_DONE = 100
    const val VISION_CONCURRENCY = 2
    const val MAX_HYBRID_SLOTS = 16
    const val MIN_HYBRID_SLOTS = 1
    const val MIN_CROP_DIM_PX = 8
    const val HY_MT2_WINDOW_SIZE = 14
    const val BUBBLE_CONTAINMENT_PAD = 0.02f
    const val DUP_TEXT_IOU = 0.55f
    const val DUP_BOX_IOU = 0.68f
    const val VERTICAL_ASPECT_RATIO = 1.5f
    const val VERT_ROW_BUCKETS = 8
    const val EXPRESS_ATLAS_COUNT = 8
    const val EXPRESS_ATLAS_PX = 512
    const val CHAPTER_ATLAS_PX = 768
}


data class CapturedPipelineImage(
    val bytes: ByteArray,
    val imageId: String,
    val sourceUrl: String,
    val version: Int?,
)

data class ImageJobInput(
    val index: Int,
    val imageId: String,
    val imageUrl: String,
    val isSvgOrBg: Boolean,
)

data class DomBlockInput(
    val id: String,
    val text: String,
    val language: String = "",
)

data class PipelineExecutionResult(
    val cachedCount: Int = 0,
    val requested: Boolean = false,
    val failedImageIds: List<String> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val error: String? = null,
)

interface PagePipelineHost {
    val profileId: String
    val tabId: String
    val incognito: Boolean
    val documentId: String
    val documentUrl: String
    val sourceUrl: String
    val targetLanguage: String
    val documentLanguage: String
    val settings: TranslationSettings
    val concurrency: ConcurrencyAndCacheSettings
    val composeImages: Boolean
    val cache: PageTranslationCache
    val models: TranslationModelStore
    val ocrManager: OcrEngineManager
    val translationEngine: TranslationEngine
    val glossaryCache: SeriesGlossaryCache
    val primaryVlm: AtlasVlmEndpoint?
    val fallbackVlm: AtlasVlmEndpoint?
    val llmModelJson: String?

    suspend fun captureImage(imageId: String, imageUrl: String): CapturedPipelineImage?
    suspend fun swapImage(capture: CapturedPipelineImage, dataUrl: String): Boolean
    suspend fun applyOverlays(capture: CapturedPipelineImage, blocks: List<ImageOverlayBlockDto>)
    suspend fun applyDomBatch(results: List<TranslatedBlockResultDto>)
    fun saveLogs(logs: List<AiRequestTelemetryDto>)
    fun onImageStage(
        job: ImageJobInput,
        stage: ImageTranslationStage,
        progress: Int,
        detail: String,
        total: Int,
    )
    fun onImageCompleted(
        fromCache: Boolean = false,
        noText: Boolean = false,
        failed: Boolean = false,
        detail: String = "",
    )
    fun onTextProgress(progress: TranslationBatchProgress)
}

object PageTranslationPipelines {
    suspend fun runOfflineDualGearPage(
        host: PagePipelineHost,
        domBlocks: List<DomBlockInput>,
        images: List<ImageJobInput>,
    ): PipelineExecutionResult = coroutineScope {
        val textScope = host.cache.pageKey(
            host.profileId,
            PipelineHelpers.seriesHost(host.sourceUrl),
            host.sourceUrl,
            host.targetLanguage,
            host.tabId.takeIf { host.incognito },
        )
        if (host.concurrency.maxParallelAiRequests <= 1) {
            if (domBlocks.isNotEmpty()) PipelineDomTranslator.translateDomOffline(host, domBlocks, textScope)
            return@coroutineScope if (images.isNotEmpty()) OfflineDualGearRunner.run(host, images) else PipelineExecutionResult()
        }
        val textTask = async(Dispatchers.IO) {
            if (domBlocks.isNotEmpty()) PipelineDomTranslator.translateDomOffline(host, domBlocks, textScope)
        }
        val imageTask = async(Dispatchers.IO) {
            if (images.isNotEmpty()) OfflineDualGearRunner.run(host, images) else PipelineExecutionResult()
        }
        textTask.await()
        imageTask.await()
    }

    suspend fun runHybridAtlasSomPage(
        host: PagePipelineHost,
        domBlocks: List<DomBlockInput>,
        images: List<ImageJobInput>,
    ): PipelineExecutionResult {
        val vlm = host.primaryVlm
        val llmJson = host.llmModelJson
        if (vlm == null || llmJson == null || host.settings.offlineOnly) {
            return runOfflineDualGearPage(host, domBlocks, images)
        }
        return coroutineScope {
            val textScope = host.cache.pageKey(
                host.profileId,
                PipelineHelpers.seriesHost(host.sourceUrl),
                host.sourceUrl,
                host.targetLanguage,
                host.tabId.takeIf { host.incognito },
            )
            if (host.concurrency.maxParallelAiRequests <= 1) {
                val domLogs = if (domBlocks.isNotEmpty()) {
                    PipelineDomTranslator.translateDomHybrid(host, domBlocks, textScope, llmJson)
                } else emptyList()
                val imgRes = if (images.isNotEmpty()) HybridAtlasSomRunner.run(host, images, vlm) else PipelineExecutionResult()
                return@coroutineScope imgRes.copy(logs = domLogs + imgRes.logs)
            }
            val textTask = async(Dispatchers.IO) {
                if (domBlocks.isNotEmpty()) {
                    PipelineDomTranslator.translateDomHybrid(host, domBlocks, textScope, llmJson)
                } else emptyList()
            }
            val imageTask = async(Dispatchers.IO) {
                if (images.isNotEmpty()) HybridAtlasSomRunner.run(host, images, vlm) else PipelineExecutionResult()
            }
            val domLogs = textTask.await()
            val imgRes = imageTask.await()
            imgRes.copy(logs = domLogs + imgRes.logs)
        }
    }
}

internal object PipelineDomTranslator {
    suspend fun translateDomOffline(
        host: PagePipelineHost,
        domBlocks: List<DomBlockInput>,
        scope: PageTranslationCache.PageKey,
    ) {
        val dedup = dedupDomBlocks(toBlocks(host, domBlocks))
        if (dedup.unique.isEmpty()) return
        val (draftKind, packId) = PipelineHelpers.pickFastLocalEngine(
            host.models, host.settings, host.documentLanguage, host.targetLanguage,
        )
        val draftSettings = host.settings.copy(nativeEngine = draftKind, modelId = packId, offlineOnly = true)
        val reply = host.translationEngine.translate(
            blocks = dedup.unique,
            target = host.targetLanguage,
            kind = draftKind,
            settings = draftSettings,
            scope = scope,
            maxParallelRequests = host.concurrency.maxParallelAiRequests
                .coerceIn(PipelineConsts.MIN_HYBRID_SLOTS, PipelineConsts.VISION_CONCURRENCY),
            onBatch = { batch -> emitFanoutDom(host, dedup.fanout, batch) },
            onProgress = host::onTextProgress,
        )
        val hyMt2 = host.models.installedHyMt2ModelFile()
        if (hyMt2 != null && host.settings.dualGearPolish) {
            polishDomWithHyMt2(host, dedup, hyMt2)
        } else if (reply.blocks.isNotEmpty()) {
            emitFanoutDom(host, dedup.fanout, reply.blocks)
        }
    }

    private suspend fun polishDomWithHyMt2(
        host: PagePipelineHost,
        dedup: DomDedupResult,
        hyMt2: File,
    ) {
        val glossary = if (host.settings.useSeriesGlossary) {
            host.glossaryCache.load(host.sourceUrl, host.incognito)
        } else emptyMap()
        val polished = runCatching {
            LocalSlmTranslator.translateWithHyMt2(
                dedup.unique, host.targetLanguage, hyMt2, glossary = glossary,
                windowSize = PipelineConsts.HY_MT2_WINDOW_SIZE, incognito = host.incognito,
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return
        val out = dedup.unique.zip(polished).map { (b, tr) -> TranslatedBlockResultDto(b.id, tr) }
        emitFanoutDom(host, dedup.fanout, out)
        PipelineHelpers.learnGlossaryTerms(host, dedup.unique.map { it.text }, polished)
    }

    suspend fun translateDomHybrid(
        host: PagePipelineHost,
        domBlocks: List<DomBlockInput>,
        scope: PageTranslationCache.PageKey,
        llmJson: String,
    ): List<AiRequestTelemetryDto> {
        val dedup = dedupDomBlocks(toBlocks(host, domBlocks))
        var resultLogs = emptyList<AiRequestTelemetryDto>()
        if (dedup.unique.isNotEmpty()) {
            val maxWorkers = host.concurrency.maxParallelAiRequests
                .coerceIn(PipelineConsts.MIN_HYBRID_SLOTS, PipelineConsts.MAX_HYBRID_SLOTS)
            val reply = runCatching {
                host.translationEngine.translate(
                    blocks = dedup.unique,
                    target = host.targetLanguage,
                    kind = TranslationEngineKind.LLM,
                    settings = host.settings,
                    scope = scope,
                    modelJson = llmJson,
                    maxParallelRequests = maxWorkers,
                    onBatch = { batch -> emitFanoutDom(host, dedup.fanout, batch) },
                    onLogs = host::saveLogs,
                    onProgress = host::onTextProgress,
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                translateDomOffline(host, domBlocks, scope)
            }.getOrNull()
            if (reply != null) {
                if (reply.blocks.isNotEmpty()) {
                    val trMap = reply.blocks.associate { it.id to it.translatedText }
                    PipelineHelpers.learnGlossaryTerms(
                        host,
                        dedup.unique.map { it.text },
                        dedup.unique.map { trMap[it.id].orEmpty() },
                    )
                }
                resultLogs = reply.logs
            }
        }
        return resultLogs
    }

    private fun toBlocks(host: PagePipelineHost, domBlocks: List<DomBlockInput>): List<TranslationBlock> =
        domBlocks.map {
            TranslationBlock(
                id = it.id,
                text = it.text,
                sourceLanguage = it.language.ifBlank { host.documentLanguage },
                source = TranslationSourceRef(host.documentId, host.documentId, TranslationSourceKind.DOM, it.id),
            )
        }

    private suspend fun emitFanoutDom(
        host: PagePipelineHost,
        fanout: Map<String, List<String>>,
        batch: List<TranslatedBlockResultDto>,
    ) {
        val expanded = buildList {
            for (item in batch) {
                val targets = fanout[item.id] ?: listOf(item.id)
                targets.forEach { tid -> add(TranslatedBlockResultDto(tid, item.translatedText)) }
            }
        }
        if (expanded.isNotEmpty()) host.applyDomBatch(expanded)
    }
}

