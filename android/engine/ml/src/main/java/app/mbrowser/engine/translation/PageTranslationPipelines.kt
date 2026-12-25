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

private const val PCT_CACHE_CHECK = 10
private const val PCT_CAPTURING = 22
private const val PCT_HYBRID_OCR = 36
private const val PCT_OFFLINE_OCR = 40
private const val PCT_HYBRID_VLM = 60
private const val PCT_OFFLINE_TRANSLATE = 65
private const val PCT_GEAR2_WAIT = 82
private const val PCT_DONE = 100
private const val VISION_CONCURRENCY = 2
private const val MAX_HYBRID_SLOTS = 16
private const val MIN_HYBRID_SLOTS = 1
private const val MIN_CROP_DIM_PX = 8
private const val HY_MT2_WINDOW_SIZE = 14
private const val BUBBLE_CONTAINMENT_PAD = 0.02f
private const val DUP_TEXT_IOU = 0.55f
private const val DUP_BOX_IOU = 0.68f
private const val VERTICAL_ASPECT_RATIO = 1.5f
private const val VERT_ROW_BUCKETS = 8
private const val EXPRESS_ATLAS_COUNT = 8
private const val EXPRESS_ATLAS_PX = 512
private const val CHAPTER_ATLAS_PX = 768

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

private object PipelineDomTranslator {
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
            maxParallelRequests = host.concurrency.maxParallelAiRequests.coerceIn(MIN_HYBRID_SLOTS, VISION_CONCURRENCY),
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
                dedup.unique, host.targetLanguage, hyMt2, glossary = glossary, windowSize = HY_MT2_WINDOW_SIZE,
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
            val maxWorkers = host.concurrency.maxParallelAiRequests.coerceIn(MIN_HYBRID_SLOTS, MAX_HYBRID_SLOTS)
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

private data class PreparedImageWork(
    val job: ImageJobInput,
    val capture: CapturedPipelineImage,
    val bytesKey: String,
    val urlKey: String?,
    val regions: List<ImageTextRegion>,
    val cleanCanvas: PreparedCleanCanvas?,
    val draftMap: MutableMap<String, String>,
)

private class OfflineRunState(
    val host: PagePipelineHost,
    val imgCache: PageTranslationCache.PageKey,
    val signature: String,
    val total: Int,
    val draftKind: TranslationEngineKind,
    val packId: String,
    val hyMt2: File?,
    val detDir: File?,
    val dbDetDir: File?,
    val recDir: File?,
    val lama: File?,
    val migan: File?,
) {
    val cachedCount = AtomicInteger(0)
    val recognizedCount = AtomicInteger(0)
    val failedIds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val workItems: MutableList<PreparedImageWork> = Collections.synchronizedList(mutableListOf())
    val visionSem = Semaphore(host.concurrency.maxParallelAiRequests.coerceIn(MIN_HYBRID_SLOTS, VISION_CONCURRENCY))
    val translateLock = Mutex()
}

private object OfflineDualGearRunner {
    suspend fun run(host: PagePipelineHost, images: List<ImageJobInput>): PipelineExecutionResult {
        val state = createRunState(host, images.size)
        try {
            processOne(state, images.first())
            if (images.size > 1) {
                coroutineScope {
                    images.drop(1).map { img -> async(Dispatchers.IO) { processOne(state, img) } }.awaitAll()
                }
            }
            if (state.workItems.isNotEmpty() && state.hyMt2 != null && host.settings.dualGearPolish) {
                runGear2ChapterPolish(state)
            }
        } finally {
            state.workItems.forEach { it.cleanCanvas?.close() }
        }
        return PipelineExecutionResult(
            cachedCount = state.cachedCount.get(),
            requested = state.recognizedCount.get() > 0,
            failedImageIds = state.failedIds.distinct(),
        )
    }

    private fun createRunState(host: PagePipelineHost, total: Int): OfflineRunState {
        val imgCache = host.cache.imageScope(
            host.profileId,
            host.targetLanguage,
            host.tabId.takeIf { host.incognito },
            host = "img-off-c-${PipelineHelpers.seriesHost(host.sourceUrl)}",
        )
        val (draftKind, packId) = PipelineHelpers.pickFastLocalEngine(
            host.models, host.settings, host.documentLanguage, host.targetLanguage,
        )
        val hyMt2 = host.models.installedHyMt2ModelFile()
        val detDir = host.models.installedComicDetectorPath()
        val dbDetDir = host.models.installedPath("paddle-v6-det")
        val recDir = PipelineHelpers.resolveRecPackDir(host.models, host.settings, host.documentLanguage)
        val sig = RustBridge.json.encodeToString(
            listOf(
                "offline-c-v1", host.targetLanguage, draftKind.name, packId,
                hyMt2?.name.orEmpty(), host.settings.dualGearPolish.toString(),
                detDir?.name.orEmpty(), recDir?.name.orEmpty(),
                host.settings.retouch.name, host.composeImages.toString(),
            ),
        )
        return OfflineRunState(
            host, imgCache, sig, total, draftKind, packId, hyMt2,
            detDir, dbDetDir, recDir, host.models.installedPath("lama"), host.models.installedMiganPath(),
        )
    }

    private suspend fun processOne(state: OfflineRunState, job: ImageJobInput) = state.visionSem.withPermit {
        currentCoroutineContext().ensureActive()
        val host = state.host
        val urlKey = if (job.imageUrl.startsWith("http", true)) {
            host.cache.urlRenderKey(job.imageUrl, state.signature)
        } else null
        val checkingCacheLabel = mlStr(R.string.ml_pipe_checking_cache, "Checking cache…")
        host.onImageStage(job, ImageTranslationStage.CHECKING_CACHE, PCT_CACHE_CHECK, checkingCacheLabel, state.total)
        if (urlKey != null && PipelineHelpers.tryServeFromCache(host, state.imgCache, job, null, urlKey, state.total)) {
            state.cachedCount.incrementAndGet()
            return@withPermit
        }
        val capture = captureUncachedOffline(state, job) ?: return@withPermit
        val bytesKey = host.cache.renderKey(capture.bytes, state.signature)
        if (PipelineHelpers.tryServeFromCache(host, state.imgCache, job, capture, bytesKey, state.total, urlKey)) {
            state.cachedCount.incrementAndGet()
            return@withPermit
        }
        translateCapturedOffline(state, job, capture, bytesKey, urlKey)
    }

    private suspend fun captureUncachedOffline(state: OfflineRunState, job: ImageJobInput): CapturedPipelineImage? {
        val host = state.host
        val capLabel = mlStr(R.string.ml_pipe_capturing, "Loading image…")
        host.onImageStage(job, ImageTranslationStage.CAPTURING, PCT_CAPTURING, capLabel, state.total)
        val capture = host.captureImage(job.imageId, job.imageUrl)
        if (capture == null) {
            state.failedIds += job.imageId
            val errLabel = mlStr(R.string.ml_pipe_capture_err, "Failed to capture image")
            host.onImageStage(job, ImageTranslationStage.FAILED, 0, errLabel, state.total)
            host.onImageCompleted(failed = true)
        }
        return capture
    }

    private suspend fun translateCapturedOffline(
        state: OfflineRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        bytesKey: String,
        urlKey: String?,
    ) {
        val host = state.host
        val ocrLabel = mlStr(R.string.ml_pipe_offline_ocr, "Sobel + detector + Crop OCR…")
        host.onImageStage(job, ImageTranslationStage.OCR, PCT_OFFLINE_OCR, ocrLabel, state.total)
        val regions = PipelineLocalVision.detectAndOcrImageLocal(
            host, job, capture.bytes, state.detDir, state.dbDetDir, state.recDir,
        )
        when {
            regions == null -> {
                state.failedIds += job.imageId
                val fmtErr = mlStr(R.string.ml_pipe_fmt_unsupported, "Format not supported")
                host.onImageStage(job, ImageTranslationStage.FAILED, 0, fmtErr, state.total)
                host.onImageCompleted(failed = true)
            }
            regions.isEmpty() -> {
                PipelineHelpers.storeEmptyResult(host.cache, state.imgCache, job, bytesKey, urlKey, host.composeImages)
                val noTextLabel = mlStr(R.string.ml_pipe_no_text, "No text found")
                host.onImageStage(job, ImageTranslationStage.NO_TEXT, PCT_DONE, noTextLabel, state.total)
                host.onImageCompleted(noText = true)
            }
            else -> {
                state.recognizedCount.addAndGet(regions.size)
                runDraftAndRetouch(state, job, capture, regions, bytesKey, urlKey)
            }
        }
    }

    private suspend fun runDraftAndRetouch(
        state: OfflineRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        regions: List<ImageTextRegion>,
        bytesKey: String,
        urlKey: String?,
    ) {
        val host = state.host
        val draftCleanLabel = mlStr(R.string.ml_pipe_draft_clean, "Draft translation + cleanup…")
        host.onImageStage(job, ImageTranslationStage.TRANSLATING, PCT_OFFLINE_TRANSLATE, draftCleanLabel, state.total)
        val compose = host.composeImages || job.isSvgOrBg
        val fullBmp = if (compose) decodeOriginalTranslationBitmap(capture.bytes) else null
        var cleanCanvas: PreparedCleanCanvas? = null
        try {
            val (prepCanvas, trMap) = executeParallelDraft(state, fullBmp, regions)
            cleanCanvas = prepCanvas
            val preEncoded = PipelineHelpers.applyRenderedOrOverlay(host, capture, regions, trMap, cleanCanvas, compose)
            val isFinal = state.hyMt2 == null || !host.settings.dualGearPolish
            if (isFinal) {
                PipelineHelpers.persistRenderedCache(
                    host, state.imgCache, regions, trMap, cleanCanvas, bytesKey, urlKey, compose, preEncoded,
                )
                cleanCanvas?.close()
                cleanCanvas = null
                val doneLabel = mlStr(R.string.ml_pipe_done_blocks, "Done (%1\$d blk)", trMap.size)
                val photoDetail = mlStr(R.string.ml_pipe_photo_progress, "Photo %1\$d/%2\$d", job.index + 1, state.total)
                host.onImageStage(job, ImageTranslationStage.DONE, PCT_DONE, doneLabel, state.total)
                host.onImageCompleted(detail = photoDetail)
            } else {
                cleanCanvas?.spillToDisk()
                state.workItems += PreparedImageWork(job, capture, bytesKey, urlKey, regions, cleanCanvas, trMap)
                cleanCanvas = null
                val msg = mlStr(R.string.ml_pipe_draft_polish, "Draft ready · Hy-MT2 polish…")
                host.onImageStage(job, ImageTranslationStage.TRANSLATING, PCT_GEAR2_WAIT, msg, state.total)
            }
        } catch (err: IOException) {
            markDraftFailure(state, job, cleanCanvas, err.message)
        } catch (err: IllegalStateException) {
            markDraftFailure(state, job, cleanCanvas, err.message)
        } finally {
            fullBmp?.recycle()
        }
    }

    private fun markDraftFailure(
        state: OfflineRunState,
        job: ImageJobInput,
        cleanCanvas: PreparedCleanCanvas?,
        message: String?,
    ) {
        cleanCanvas?.close()
        state.failedIds += job.imageId
        val fallbackErr = message ?: mlStr(R.string.ml_pipe_err, "Translation error")
        state.host.onImageStage(job, ImageTranslationStage.FAILED, 0, fallbackErr, state.total)
        state.host.onImageCompleted(failed = true)
    }

    private suspend fun executeParallelDraft(
        state: OfflineRunState,
        fullBmp: Bitmap?,
        regions: List<ImageTextRegion>,
    ): Pair<PreparedCleanCanvas?, MutableMap<String, String>> {
        val host = state.host
        val effectiveRetouch = if (host.settings.retouch == TranslationRetouch.OVERLAY && host.composeImages) {
            TranslationRetouch.AUTO
        } else host.settings.retouch
        val canvas = withContext(Dispatchers.IO) {
            fullBmp?.let { prepareCleanCanvas(it, regions, effectiveRetouch, state.lama, state.migan) }
        }
        val s = host.settings.copy(
            nativeEngine = state.draftKind,
            imageEngine = state.draftKind,
            modelId = state.packId,
            offlineOnly = true,
        )
        val trMap = withContext(Dispatchers.IO) {
            state.translateLock.withLock {
                host.translationEngine.translate(
                    blocks = regions.map { it.block },
                    target = host.targetLanguage,
                    kind = state.draftKind,
                    settings = s,
                    scope = state.imgCache,
                    maxParallelRequests = 1,
                ).blocks.associateTo(LinkedHashMap()) { it.id to it.translatedText }
            }
        }
        return canvas to trMap
    }

    private suspend fun runGear2ChapterPolish(state: OfflineRunState) {
        val host = state.host
        val hyMt2 = state.hyMt2 ?: return
        val glossary = if (host.settings.useSeriesGlossary) {
            host.glossaryCache.load(host.sourceUrl, host.incognito)
        } else emptyMap()
        val chapterBlocks = state.workItems.flatMap { w -> w.regions.map { it.block } }
        val polished = runCatching {
            LocalSlmTranslator.translateWithHyMt2(
                chapterBlocks, host.targetLanguage, hyMt2, glossary = glossary, windowSize = HY_MT2_WINDOW_SIZE,
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        if (polished != null) {
            val g2Map = chapterBlocks.zip(polished).associate { (b, tr) -> b.id to tr }
            PipelineHelpers.learnGlossaryTerms(host, chapterBlocks.map { it.text }, polished)
            state.workItems.forEach { work ->
                work.regions.forEach { reg -> g2Map[reg.block.id]?.let { work.draftMap[reg.block.id] = it } }
            }
        }
        for (w in state.workItems) {
            currentCoroutineContext().ensureActive()
            val compose = host.composeImages || w.job.isSvgOrBg
            val preEncoded = PipelineHelpers.applyRenderedOrOverlay(
                host, w.capture, w.regions, w.draftMap, w.cleanCanvas, compose,
            )
            PipelineHelpers.persistRenderedCache(
                host, state.imgCache, w.regions, w.draftMap, w.cleanCanvas, w.bytesKey, w.urlKey, compose, preEncoded,
            )
            val msg = mlStr(R.string.ml_pipe_offline_cascade_done, "Offline cascade ready (%1\$d blk)", w.draftMap.size)
            val photoDetail = mlStr(R.string.ml_pipe_photo_progress, "Photo %1\$d/%2\$d", w.job.index + 1, state.total)
            host.onImageStage(w.job, ImageTranslationStage.DONE, PCT_DONE, msg, state.total)
            host.onImageCompleted(detail = photoDetail)
        }
    }
}

private data class HybridImageItem(
    val job: ImageJobInput,
    val capture: CapturedPipelineImage,
    val bytesKey: String,
    val urlKey: String?,
    val regions: List<ImageTextRegion>,
    val cropIds: Set<String>,
    val prepDeferred: Deferred<PreparedCleanCanvas?>,
)

private class HybridRunState(
    val host: PagePipelineHost,
    val imgCache: PageTranslationCache.PageKey,
    val signature: String,
    val total: Int,
    val primaryVlm: AtlasVlmEndpoint,
    val detDir: File?,
    val dbDetDir: File?,
    val recDir: File?,
    val lama: File?,
    val migan: File?,
) {
    val cachedCount = AtomicInteger(0)
    val failedIds: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val items: MutableList<HybridImageItem> = Collections.synchronizedList(mutableListOf())
    val crops: MutableList<AtlasCrop> = Collections.synchronizedList(mutableListOf())
    val cropCounter = AtomicInteger(0)
    val cropToItem = ConcurrentHashMap<String, HybridImageItem>()
    val finalizeLocks = ConcurrentHashMap<String, Mutex>()
    val finalizedIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val cropTranslations = ConcurrentHashMap<String, String>()
    val logs: MutableList<AiRequestTelemetryDto> = Collections.synchronizedList(mutableListOf())
    val visionSem = Semaphore(host.concurrency.maxParallelAiRequests.coerceIn(MIN_HYBRID_SLOTS, VISION_CONCURRENCY))
    val uncachedJobs: MutableList<ImageJobInput> = Collections.synchronizedList(mutableListOf())
    val prepList: MutableList<Deferred<PreparedCleanCanvas?>> = Collections.synchronizedList(mutableListOf())
    val preparedCanvases: MutableList<PreparedCleanCanvas> = Collections.synchronizedList(mutableListOf())

    fun releaseUnusedCanvases() {
        prepList.forEach { it.cancel() }
        synchronized(preparedCanvases) {
            preparedCanvases.forEach { runCatching { it.close() } }
            preparedCanvases.clear()
        }
    }
}

private object HybridAtlasSomRunner {
    suspend fun run(
        host: PagePipelineHost,
        images: List<ImageJobInput>,
        primaryVlm: AtlasVlmEndpoint,
    ): PipelineExecutionResult = coroutineScope {
        val state = createHybridState(host, images.size, primaryVlm)
        var succeeded = false
        try {
            inspectAllImages(state, images)
            if (state.crops.isEmpty()) {
                succeeded = true
                return@coroutineScope PipelineExecutionResult(
                    cachedCount = state.cachedCount.get(),
                    requested = false,
                    failedImageIds = state.failedIds.distinct(),
                )
            }
            val result = streamAtlasesAndFinalize(state, images)
            succeeded = true
            result
        } finally {
            if (!succeeded) state.releaseUnusedCanvases()
        }
    }

    private fun createHybridState(
        host: PagePipelineHost,
        total: Int,
        primaryVlm: AtlasVlmEndpoint,
    ): HybridRunState {
        val imgCache = host.cache.imageScope(
            host.profileId,
            host.targetLanguage,
            host.tabId.takeIf { host.incognito },
            host = "img-hyb-d-${PipelineHelpers.seriesHost(host.sourceUrl)}",
        )
        val detDir = host.models.installedComicDetectorPath()
        val dbDetDir = host.models.installedPath("paddle-v6-det")
        val recDir = PipelineHelpers.resolveRecPackDir(host.models, host.settings, host.documentLanguage)
        val sig = RustBridge.json.encodeToString(
            listOf(
                "hybrid-d-v1", host.targetLanguage, primaryVlm.modelName,
                detDir?.name.orEmpty(), recDir?.name.orEmpty(),
                host.settings.retouch.name, host.composeImages.toString(),
            ),
        )
        return HybridRunState(
            host, imgCache, sig, total, primaryVlm,
            detDir, dbDetDir, recDir, host.models.installedPath("lama"), host.models.installedMiganPath(),
        )
    }

    private suspend fun inspectAllImages(state: HybridRunState, images: List<ImageJobInput>) = coroutineScope {
        inspectOne(state, images.first())
        if (images.size > 1) {
            images.drop(1).map { img -> async(Dispatchers.IO) { inspectOne(state, img) } }.awaitAll()
        }
    }

    private suspend fun inspectOne(state: HybridRunState, job: ImageJobInput) = state.visionSem.withPermit {
        currentCoroutineContext().ensureActive()
        val host = state.host
        val urlKey = if (job.imageUrl.startsWith("http", true)) {
            host.cache.urlRenderKey(job.imageUrl, state.signature)
        } else null
        val checkCacheLabel = mlStr(R.string.ml_pipe_checking_cache, "Checking cache…")
        host.onImageStage(job, ImageTranslationStage.CHECKING_CACHE, PCT_CACHE_CHECK, checkCacheLabel, state.total)
        if (urlKey != null && PipelineHelpers.tryServeFromCache(host, state.imgCache, job, null, urlKey, state.total)) {
            state.cachedCount.incrementAndGet()
            return@withPermit
        }
        val capture = captureForHybrid(state, job) ?: return@withPermit
        val bytesKey = host.cache.renderKey(capture.bytes, state.signature)
        if (PipelineHelpers.tryServeFromCache(host, state.imgCache, job, capture, bytesKey, state.total, urlKey)) {
            state.cachedCount.incrementAndGet()
            return@withPermit
        }
        state.uncachedJobs += job
        prepareHybridItem(state, job, capture, bytesKey, urlKey)
    }

    private suspend fun captureForHybrid(state: HybridRunState, job: ImageJobInput): CapturedPipelineImage? {
        val host = state.host
        val capLabel = mlStr(R.string.ml_pipe_capturing, "Loading image…")
        host.onImageStage(job, ImageTranslationStage.CAPTURING, PCT_CAPTURING, capLabel, state.total)
        val capture = host.captureImage(job.imageId, job.imageUrl)
        if (capture == null) {
            state.failedIds += job.imageId
            val errLabel = mlStr(R.string.ml_pipe_capture_err, "Failed to capture image")
            host.onImageStage(job, ImageTranslationStage.FAILED, 0, errLabel, state.total)
            host.onImageCompleted(failed = true)
        }
        return capture
    }

    private suspend fun prepareHybridItem(
        state: HybridRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        bytesKey: String,
        urlKey: String?,
    ) {
        val host = state.host
        val hybridOcrLabel = mlStr(R.string.ml_pipe_hybrid_ocr, "Sobel + bubble detector…")
        host.onImageStage(job, ImageTranslationStage.OCR, PCT_HYBRID_OCR, hybridOcrLabel, state.total)
        val extracted = PipelineLocalVision.extractHybridCropsForImage(
            host, capture, state.detDir, state.dbDetDir, state.recDir,
        )
        if (extracted == null) {
            state.failedIds += job.imageId
            val unsupportedLabel = mlStr(R.string.ml_pipe_img_fmt_unsupported, "Unsupported image format")
            host.onImageStage(job, ImageTranslationStage.FAILED, 0, unsupportedLabel, state.total)
            host.onImageCompleted(failed = true)
            return
        }
        val fullBmp = if (extracted.isNotEmpty()) decodeOriginalTranslationBitmap(capture.bytes) else null
        if (extracted.isEmpty() || fullBmp == null) {
            if (extracted.isNotEmpty()) {
                state.failedIds += job.imageId
                val decErr = mlStr(R.string.ml_pipe_img_decode_err, "Image decode failed")
                host.onImageStage(job, ImageTranslationStage.FAILED, 0, decErr, state.total)
                host.onImageCompleted(failed = true)
            } else {
                PipelineHelpers.storeEmptyResult(host.cache, state.imgCache, job, bytesKey, urlKey, host.composeImages)
                val noTextLabel = mlStr(R.string.ml_pipe_img_no_text, "No text detected")
                host.onImageStage(job, ImageTranslationStage.NO_TEXT, PCT_DONE, noTextLabel, state.total)
                host.onImageCompleted(noText = true)
            }
            return
        }
        buildCropsAndSchedulePrep(state, job, capture, bytesKey, urlKey, extracted, fullBmp)
    }

    private suspend fun buildCropsAndSchedulePrep(
        state: HybridRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        bytesKey: String,
        urlKey: String?,
        extracted: List<HybridCropCandidate>,
        fullBmp: Bitmap,
    ) = coroutineScope {
        val host = state.host
        val imgCropIds = LinkedHashSet<String>(extracted.size)
        val imgRegions = ArrayList<ImageTextRegion>(extracted.size)
        for ((rect, parentBubble, isSfx, hint) in extracted) {
            val cropRect = imagePixelBounds(fullBmp, rect)
            if (cropRect.width() < MIN_CROP_DIM_PX || cropRect.height() < MIN_CROP_DIM_PX) continue
            val cid = state.cropCounter.incrementAndGet().toString()
            val regionId = "crop:$cid"
            val patchBmp = Bitmap.createBitmap(
                fullBmp, cropRect.left, cropRect.top, cropRect.width(), cropRect.height(),
            )
            val blk = TranslationBlock(
                id = regionId,
                text = hint.ifBlank { "[#$cid]" },
                sourceLanguage = host.documentLanguage.ifBlank { "und" },
                kind = if (isSfx) "sfx" else "dialogue",
                imageGroup = "web:${job.imageId}",
            )
            imgRegions += ImageTextRegion(blk, rect, parentBubble, subtitle = false)
                .atSource(host.documentId, host.documentId, job.imageId)
            imgCropIds += cid
            state.crops += AtlasCrop(cid, job.imageId, regionId, patchBmp, isSfx, hint)
        }
        if (imgRegions.isEmpty()) {
            fullBmp.recycle()
            PipelineHelpers.storeEmptyResult(host.cache, state.imgCache, job, bytesKey, urlKey, host.composeImages)
            val noTextLabel = mlStr(R.string.ml_pipe_img_no_text, "No text detected")
            host.onImageStage(job, ImageTranslationStage.NO_TEXT, PCT_DONE, noTextLabel, state.total)
            host.onImageCompleted(noText = true)
            return@coroutineScope
        }
        scheduleCanvasPreparation(state, job, capture, bytesKey, urlKey, imgRegions, imgCropIds, fullBmp)
    }

    private fun kotlinx.coroutines.CoroutineScope.scheduleCanvasPreparation(
        state: HybridRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        bytesKey: String,
        urlKey: String?,
        imgRegions: List<ImageTextRegion>,
        imgCropIds: Set<String>,
        fullBmp: Bitmap,
    ) {
        val host = state.host
        val effRetouch = if (host.settings.retouch == TranslationRetouch.OVERLAY && host.composeImages) {
            TranslationRetouch.AUTO
        } else host.settings.retouch
        val prepDeferred = async(Dispatchers.IO) {
            try {
                if (host.composeImages || job.isSvgOrBg) {
                    prepareCleanCanvas(fullBmp, imgRegions, effRetouch, state.lama, state.migan)
                        ?.also { state.preparedCanvases += it }
                } else null
            } finally {
                fullBmp.recycle()
            }
        }
        state.prepList += prepDeferred
        val item = HybridImageItem(job, capture, bytesKey, urlKey, imgRegions, imgCropIds, prepDeferred)
        state.items += item
        state.finalizeLocks[job.imageId] = Mutex()
        imgCropIds.forEach { state.cropToItem[it] = item }
        val vlmStageLabel = mlStr(R.string.ml_pipe_hybrid_vlm, "SoM atlas + streaming VLM…")
        host.onImageStage(job, ImageTranslationStage.TRANSLATING, PCT_HYBRID_VLM, vlmStageLabel, state.total)
    }

    private suspend fun streamAtlasesAndFinalize(
        state: HybridRunState,
        images: List<ImageJobInput>,
    ): PipelineExecutionResult = coroutineScope {
        val host = state.host
        val atlases = try {
            buildSomAtlases(state.crops, EXPRESS_ATLAS_COUNT, EXPRESS_ATLAS_PX, CHAPTER_ATLAS_PX)
        } finally {
            state.crops.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        }
        val slotLimit = host.concurrency.maxParallelAiRequests.coerceIn(MIN_HYBRID_SLOTS, MAX_HYBRID_SLOTS)
        val mux = PrioritySlotMultiplexer(slotLimit)
        val glossary = if (host.settings.useSeriesGlossary) {
            host.glossaryCache.load(host.sourceUrl, host.incognito)
        } else emptyMap()
        val ocrHints = state.crops.associate { it.cropId to it.ocrHint }.filterValues(String::isNotBlank)

        atlases.map { atlas ->
            async(Dispatchers.IO) {
                streamSingleAtlas(state, mux, atlas, glossary, ocrHints)
            }
        }.awaitAll()

        if (state.cropTranslations.isEmpty()) {
            state.releaseUnusedCanvases()
            val fallbackJobs = synchronized(state.uncachedJobs) { state.uncachedJobs.toList() }.ifEmpty { images }
            val fallbackRes = OfflineDualGearRunner.run(host, fallbackJobs)
            return@coroutineScope fallbackRes.copy(
                cachedCount = state.cachedCount.get() + fallbackRes.cachedCount,
                logs = state.logs + fallbackRes.logs,
            )
        }
        learnGlossaryFromVlm(state, ocrHints)
            val finalizeLoop = state.items
            for (itItem in finalizeLoop) {
                HybridFinalizeHelper.finalizeItem(state, itItem)
            }
        PipelineExecutionResult(
            cachedCount = state.cachedCount.get(),
            requested = state.logs.isNotEmpty(),
            failedImageIds = state.failedIds.distinct(),
            logs = state.logs,
        )
    }

    private suspend fun streamSingleAtlas(
        state: HybridRunState,
        mux: PrioritySlotMultiplexer,
        atlas: SpriteAtlas,
        glossary: Map<String, String>,
        ocrHints: Map<String, String>,
    ) {
        val host = state.host
        val prio = if (atlas.isExpress) StreamPriority.P0_EXPRESS else StreamPriority.P1_CHAPTER
        mux.withSlot(prio) {
            val res = streamAtlasSomVlm(
                atlasId = atlas.atlasId,
                atlasDataUrl = atlas.dataUrl,
                cropIds = atlas.cropIds,
                targetLanguage = host.targetLanguage,
                primary = state.primaryVlm,
                fallback = host.fallbackVlm,
                glossary = glossary,
                ocrHints = ocrHints,
                onLine = { cid, text ->
                    state.cropTranslations[cid] = text
                    val owner = state.cropToItem[cid]
                    if (owner != null && owner.cropIds.all { state.cropTranslations.containsKey(it) }) {
                        HybridFinalizeHelper.finalizeItem(state, owner)
                    }
                },
            )
            state.logs += res.logs
            host.saveLogs(res.logs)
            res.translations.forEach { (k, v) -> state.cropTranslations.putIfAbsent(k, v) }
        }
    }

    private fun learnGlossaryFromVlm(state: HybridRunState, ocrHints: Map<String, String>) {
        if (!state.host.settings.useSeriesGlossary || ocrHints.isEmpty()) return
        val keys = state.cropTranslations.keys.filter { ocrHints.containsKey(it) }
        val srcList = keys.mapNotNull { ocrHints[it] }
        val trList = keys.mapNotNull { state.cropTranslations[it] }
        PipelineHelpers.learnGlossaryTerms(state.host, srcList, trList)
    }
}

private object HybridFinalizeHelper {
    suspend fun finalizeItem(state: HybridRunState, item: HybridImageItem) {
        val lock = state.finalizeLocks[item.job.imageId]
        if (lock != null && item.job.imageId !in state.finalizedIds) {
            lock.withLock {
                if (state.finalizedIds.add(item.job.imageId)) {
                    try {
                        writeFinalItemOutput(state, item)
                    } catch (ce: CancellationException) {
                        state.finalizedIds.remove(item.job.imageId)
                        throw ce
                    }
                }
            }
        }
    }

    private suspend fun writeFinalItemOutput(state: HybridRunState, item: HybridImageItem) {
        val host = state.host
        val trMap = item.cropIds.mapNotNull { cid ->
            state.cropTranslations[cid]?.let { "crop:$cid" to it }
        }.toMap()
        val canvas = item.prepDeferred.await()
        state.preparedCanvases.remove(canvas)
        try {
            if (trMap.isEmpty()) {
                state.failedIds += item.job.imageId
                val msg = mlStr(R.string.ml_pipe_vlm_no_result, "No translation received from VLM")
                host.onImageStage(item.job, ImageTranslationStage.FAILED, 0, msg, state.total)
                host.onImageCompleted(failed = true)
            } else {
                val compose = host.composeImages || item.job.isSvgOrBg
                val enc = PipelineHelpers.applyRenderedOrOverlay(
                    host, item.capture, item.regions, trMap, canvas, compose,
                )
                PipelineHelpers.persistRenderedCache(
                    host, state.imgCache, item.regions, trMap, canvas, item.bytesKey, item.urlKey, compose, enc,
                )
                val msg = mlStr(R.string.ml_pipe_hybrid_done, "Hybrid ready (%1\$d blk)", trMap.size)
                val photoDetail = mlStr(R.string.ml_pipe_photo_progress, "Photo %1\$d/%2\$d", item.job.index + 1, state.total)
                host.onImageStage(item.job, ImageTranslationStage.DONE, PCT_DONE, msg, state.total)
                host.onImageCompleted(detail = photoDetail)
            }
        } finally {
            canvas?.close()
        }
    }
}

private data class HybridCropCandidate(
    val rect: NormalizedRect,
    val parentBubble: NormalizedRect?,
    val isSfx: Boolean,
    val hint: String,
)

private object PipelineLocalVision {
    suspend fun detectAndOcrImageLocal(
        host: PagePipelineHost,
        job: ImageJobInput,
        bytes: ByteArray,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<ImageTextRegion>? {
        val bitmap = decodeOcrBitmap(bytes, host.concurrency.maxImageDimensionPx) ?: return null
        try {
            val allLines = scanSlicesForOcrLines(host, bitmap, detDir, dbDetDir, recDir)
            val srcLang = host.settings.sourceLanguage.ifBlank { host.documentLanguage }.ifBlank { "und" }
            val ordered = sortAndBuildRegions(allLines, "web:${job.imageId}", srcLang, bitmap.width, bitmap.height)
            return ordered.withSoundEffects(host.settings.comicSoundEffects)
                .map { it.atSource(host.documentId, host.documentId, job.imageId) }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun scanSlicesForOcrLines(
        host: PagePipelineHost,
        bitmap: Bitmap,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<OcrLine> {
        val slices = computeGutterSlices(bitmap)
        val allLines = mutableListOf<OcrLine>()
        for (slice in slices) {
            currentCoroutineContext().ensureActive()
            val tile = if (slices.size == 1) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, 0, slice.yStart, bitmap.width, slice.height)
            }
            try {
                if (!tileHasTextEnergy(tile)) continue
                val dets = detDir?.let { detectComicRegions(tile, it) }.orEmpty()
                val tileLines = runLocalOcrForTile(host, tile, dets, dbDetDir, recDir)
                val laidOut = if (dets.isEmpty()) tileLines else attachComicLayout(tileLines, dets)
                laidOut.filter { it.text.isNotBlank() }.forEach { line ->
                    allLines += line.copy(
                        bounds = mapTileRectToFull(line.bounds, slice, bitmap.height),
                        speechBubble = line.speechBubble?.let { mapTileRectToFull(it, slice, bitmap.height) },
                    )
                }
            } finally {
                if (tile !== bitmap) tile.recycle()
            }
        }
        return allLines
    }

    private suspend fun runLocalOcrForTile(
        host: PagePipelineHost,
        tile: Bitmap,
        detections: List<ComicDetection>,
        dbDetDir: File?,
        recDir: File?,
    ): List<OcrLine> {
        val mangaDir = host.models.installedPath("manga-ocr")
        val lang = host.settings.sourceLanguage.ifBlank { host.documentLanguage }.lowercase(Locale.ROOT)
        val useManga = host.settings.effectiveOcr() == TranslationOcr.MANGA && lang.startsWith("ja") && mangaDir != null
        val mangaBoxes = if (useManga) resolveMangaBoxes(host, tile, detections, dbDetDir) else emptyList()
        val canUseCrops = !useManga && recDir != null && detections.isNotEmpty()
        val cropBoxes = if (canUseCrops) comicRecognitionAreas(detections) else emptyList()

        return when {
            mangaBoxes.isNotEmpty() -> mangaOcr(tile, mangaBoxes, mangaDir!!)
            cropBoxes.isNotEmpty() -> {
                host.ocrManager.recognizeTranslationPaddleCrops(tile, cropBoxes, recDir!!, dbDetDir)
                    .getOrNull() ?: mlKitFallback(tile, lang)
            }
            dbDetDir != null && recDir != null -> {
                host.ocrManager.recognizeTranslationPaddle(tile, dbDetDir, recDir)
                    .getOrNull()?.lines ?: mlKitFallback(tile, lang)
            }
            else -> mlKitFallback(tile, lang)
        }
    }

    private fun resolveMangaBoxes(
        host: PagePipelineHost,
        tile: Bitmap,
        detections: List<ComicDetection>,
        dbDetDir: File?,
    ): List<NormalizedRect> = when {
        detections.isNotEmpty() -> comicRecognitionAreas(detections)
        dbDetDir != null -> host.ocrManager.paddle.detectTranslationRegions(tile, dbDetDir)
        else -> emptyList()
    }

    private suspend fun mlKitFallback(tile: Bitmap, lang: String): List<OcrLine> =
        runCatching { mlKitOcr(tile, lang.ifBlank { "en" }) }.getOrDefault(emptyList())

    suspend fun extractHybridCropsForImage(
        host: PagePipelineHost,
        capture: CapturedPipelineImage,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<HybridCropCandidate>? {
        val bitmap = decodeOcrBitmap(capture.bytes, host.concurrency.maxImageDimensionPx) ?: return null
        try {
            val slices = computeGutterSlices(bitmap)
            val candidates = mutableListOf<HybridCropCandidate>()
            for (slice in slices) {
                currentCoroutineContext().ensureActive()
                val tile = if (slices.size == 1) {
                    bitmap
                } else {
                    Bitmap.createBitmap(bitmap, 0, slice.yStart, bitmap.width, slice.height)
                }
                try {
                    if (tileHasTextEnergy(tile)) {
                        candidates += extractSliceHybridCrops(
                            host, tile, slice, bitmap.height, detDir, dbDetDir, recDir,
                        )
                    }
                } finally {
                    if (tile !== bitmap) tile.recycle()
                }
            }
            return candidates
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun extractSliceHybridCrops(
        host: PagePipelineHost,
        tile: Bitmap,
        slice: GutterSlice,
        fullHeight: Int,
        detDir: File?,
        dbDetDir: File?,
        recDir: File?,
    ): List<HybridCropCandidate> {
        val dets = detDir?.let { detectComicRegions(tile, it) }.orEmpty()
        val rawBoxes = selectHybridBoxCandidates(dets, tile, dbDetDir, host.ocrManager.paddle).ifEmpty {
            mlKitFallback(tile, host.documentLanguage.ifBlank { "en" }).map { it.bounds to false }
        }
        val keepSfxOrig = host.settings.comicSoundEffects == ComicSoundEffects.KEEP_ORIGINAL
        val filtered = rawBoxes.filterNot { (_, isSfx) -> isSfx && keepSfxOrig }
        val hints = if (filtered.isNotEmpty() && recDir != null && dets.isNotEmpty()) {
            val rects = filtered.map { it.first }
            host.ocrManager.recognizeTranslationPaddleCrops(tile, rects, recDir, dbDetDir).getOrDefault(emptyList())
        } else emptyList()

        return filtered.map { (rect, isSfx) ->
            val fullRect = mapTileRectToFull(rect, slice, fullHeight)
            val bubble = dets.firstOrNull { det ->
                det.kind == ComicDetectionKind.BUBBLE &&
                    det.bounds.contains(rect.centerX, rect.centerY, BUBBLE_CONTAINMENT_PAD)
            }?.let { mapTileRectToFull(it.bounds, slice, fullHeight) }
            HybridCropCandidate(fullRect, bubble, isSfx, collectOcrHintText(rect, hints))
        }
    }

    private fun sortAndBuildRegions(
        lines: List<OcrLine>,
        group: String,
        sourceLang: String,
        width: Int,
        height: Int,
    ): List<ImageTextRegion> {
        val deduped = dedupOcrLines(lines)
        val verticalCount = deduped.count { line ->
            line.bounds.height * height > line.bounds.width * width * VERTICAL_ASPECT_RATIO
        }
        val vertical = sourceLang.startsWith("ja") && verticalCount > deduped.size / 2
        val ordered = if (vertical) {
            deduped.sortedWith(
                compareBy<OcrLine> { ((it.speechBubble ?: it.bounds).top * VERT_ROW_BUCKETS).toInt() }
                    .thenByDescending { (it.speechBubble ?: it.bounds).right },
            )
        } else {
            deduped.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        }
        return ordered.mapIndexed { idx, line ->
            ImageTextRegion(
                block = TranslationBlock(
                    id = "$group:$idx",
                    text = line.text,
                    sourceLanguage = sourceLang,
                    kind = if (line.soundEffect) "sfx" else "dialogue",
                    imageGroup = group,
                ),
                bounds = line.bounds,
                speechBubble = line.speechBubble,
                angle = 0f,
            )
        }
    }

    private fun dedupOcrLines(lines: List<OcrLine>): List<OcrLine> {
        val deduped = mutableListOf<OcrLine>()
        for (line in lines) {
            val dupIdx = deduped.indexOfFirst { prior ->
                val iou = intersectionFraction(prior.bounds, line.bounds)
                (prior.text == line.text && iou > DUP_TEXT_IOU) || iou > DUP_BOX_IOU
            }
            if (dupIdx == -1) {
                deduped += line
            } else {
                val existing = deduped[dupIdx]
                val better = (existing.speechBubble == null && line.speechBubble != null) ||
                    line.confidence > existing.confidence
                if (better) deduped[dupIdx] = line
            }
        }
        return deduped
    }
}

private object PipelineHelpers {
    fun learnGlossaryTerms(host: PagePipelineHost, sources: List<String>, translated: List<String>) {
        if (!host.settings.useSeriesGlossary || sources.isEmpty()) return
        val learned = host.glossaryCache.extractProperNouns(sources, translated)
        if (learned.isNotEmpty()) host.glossaryCache.update(host.sourceUrl, learned, host.incognito)
    }

    suspend fun applyRenderedOrOverlay(
        host: PagePipelineHost,
        capture: CapturedPipelineImage,
        regions: List<ImageTextRegion>,
        translations: Map<String, String>,
        canvas: PreparedCleanCanvas?,
        composeBitmap: Boolean,
    ): String? {
        if (composeBitmap && canvas != null) {
            val rendered = typesetOntoCleanCanvas(canvas, regions, translations)
            val dataUrl = try { encodeWebTranslationBitmap(rendered) } finally { rendered.recycle() }
            if (dataUrl != null && host.swapImage(capture, dataUrl)) return dataUrl
        }
        val overlays = regions.mapNotNull { r -> translations[r.block.id]?.let(r::overlay) }
        if (overlays.isNotEmpty()) host.applyOverlays(capture, overlays)
        return null
    }

    fun persistRenderedCache(
        host: PagePipelineHost,
        scope: PageTranslationCache.PageKey,
        regions: List<ImageTextRegion>,
        translations: Map<String, String>,
        canvas: PreparedCleanCanvas?,
        bytesKey: String,
        urlKey: String?,
        composeBitmap: Boolean,
        preEncodedDataUrl: String? = null,
    ) {
        if (composeBitmap && canvas != null) {
            val dataUrl = preEncodedDataUrl ?: run {
                val rendered = typesetOntoCleanCanvas(canvas, regions, translations)
                try { encodeWebTranslationBitmap(rendered) } finally { rendered.recycle() }
            }
            if (dataUrl != null) {
                host.cache.storeRedraw(scope, bytesKey, dataUrl)
                if (urlKey != null) host.cache.storeRedraw(scope, urlKey, dataUrl)
                return
            }
        }
        val overlays = regions.mapNotNull { r -> translations[r.block.id]?.let(r::overlay) }
        if (overlays.isNotEmpty()) {
            host.cache.storeOverlay(scope, bytesKey, overlays)
            if (urlKey != null) host.cache.storeOverlay(scope, urlKey, overlays)
        }
    }

    suspend fun tryServeFromCache(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage?,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String? = null,
    ): Boolean {
        val effCapture = capture ?: CapturedPipelineImage(ByteArray(0), job.imageId, job.imageUrl, null)
        return if (host.composeImages || job.isSvgOrBg) {
            serveCachedRedraw(host, imgCache, job, effCapture, cacheKey, total, secondaryUrlKey)
        } else {
            serveCachedOverlay(host, imgCache, job, effCapture, cacheKey, total, secondaryUrlKey)
        }
    }

    private suspend fun serveCachedRedraw(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String?,
    ): Boolean {
        val redraw = host.cache.lookupRedraw(imgCache, cacheKey)
        var served = false
        if (redraw != null) {
            if (secondaryUrlKey != null) host.cache.storeRedraw(imgCache, secondaryUrlKey, redraw)
            served = host.swapImage(capture, redraw)
            if (served) {
                val cachedLabel = mlStr(R.string.ml_pipe_from_cache, "Translated from cache")
                val cachedDetail = mlStr(R.string.ml_pipe_photo_cached, "Photo %1\$d/%2\$d: cached", job.index + 1, total)
                host.onImageStage(job, ImageTranslationStage.DONE, PCT_DONE, cachedLabel, total)
                host.onImageCompleted(fromCache = true, detail = cachedDetail)
            }
        }
        return served
    }

    private suspend fun serveCachedOverlay(
        host: PagePipelineHost,
        imgCache: PageTranslationCache.PageKey,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        cacheKey: String,
        total: Int,
        secondaryUrlKey: String?,
    ): Boolean {
        val overlays = host.cache.lookupOverlay(imgCache, cacheKey) ?: return false
        if (secondaryUrlKey != null) host.cache.storeOverlay(imgCache, secondaryUrlKey, overlays)
        if (overlays.isEmpty()) {
            val noTextCached = mlStr(R.string.ml_pipe_no_text_cached, "No text found (cached)")
            host.onImageStage(job, ImageTranslationStage.NO_TEXT, PCT_DONE, noTextCached, total)
            host.onImageCompleted(fromCache = true, noText = true)
        } else {
            host.applyOverlays(capture, overlays)
            val cachedLabel = mlStr(R.string.ml_pipe_from_cache, "Translated from cache")
            val cachedDetail = mlStr(R.string.ml_pipe_photo_cached, "Photo %1\$d/%2\$d: cached", job.index + 1, total)
            host.onImageStage(job, ImageTranslationStage.DONE, PCT_DONE, cachedLabel, total)
            host.onImageCompleted(fromCache = true, detail = cachedDetail)
        }
        return true
    }

    fun storeEmptyResult(
        cache: PageTranslationCache,
        scope: PageTranslationCache.PageKey,
        job: ImageJobInput,
        bytesKey: String,
        urlKey: String?,
        composeBitmap: Boolean,
    ) {
        if (!composeBitmap && !job.isSvgOrBg) {
            cache.storeOverlay(scope, bytesKey, emptyList())
            if (urlKey != null) cache.storeOverlay(scope, urlKey, emptyList())
        }
    }

    fun pickFastLocalEngine(
        models: TranslationModelStore,
        settings: TranslationSettings,
        docLang: String,
        targetLang: String,
    ): Pair<TranslationEngineKind, String> {
        val tgt = targetLang.substringBefore('-').lowercase(Locale.ROOT)
        val explicitId = settings.effectiveMarianModelId(images = false)
        val explicitPack = if (explicitId.isNotBlank()) {
            models.packages.firstOrNull { it.id == explicitId && it.target == tgt && models.installed(it) }
        } else null
        val src = settings.sourceLanguage.ifBlank { docLang }.substringBefore('-').lowercase(Locale.ROOT)
        val langMatch = if (explicitPack == null && src.isNotBlank() && src != "und") {
            models.packages.firstOrNull {
                it.runtime in setOf("marian", "tflite") && it.source == src && it.target == tgt && models.installed(it)
            }
        } else null
        val chosen = explicitPack ?: langMatch
        return if (chosen != null) TranslationEngineKind.MARIAN to chosen.id else TranslationEngineKind.ML_KIT to ""
    }

    fun resolveRecPackDir(
        models: TranslationModelStore,
        settings: TranslationSettings,
        docLang: String,
    ): File? {
        val explicit = settings.paddleRecPackageId
        if (explicit.isNotBlank()) models.installedPath(explicit)?.let { return it }
        val lang = settings.sourceLanguage.ifBlank { docLang }.substringBefore('-').lowercase(Locale.ROOT)
        val order = when (lang) {
            "ko" -> listOf("paddle-v5-ko", "paddle-v6-rec", "paddle-v6-tiny-rec")
            "ru" -> listOf("paddle-v5-cyrillic", "paddle-v6-rec")
            else -> listOf("paddle-v6-tiny-rec", "paddle-v6-rec")
        }
        return order.firstNotNullOfOrNull { models.installedPath(it) }
    }

    fun seriesHost(url: String): String =
        runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("").ifBlank { "offline" }
}
