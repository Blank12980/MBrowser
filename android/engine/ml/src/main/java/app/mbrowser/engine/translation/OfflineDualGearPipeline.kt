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


internal data class PreparedImageWork(
    val job: ImageJobInput,
    val capture: CapturedPipelineImage,
    val bytesKey: String,
    val urlKey: String?,
    val regions: List<ImageTextRegion>,
    val cleanCanvas: PreparedCleanCanvas?,
    val draftMap: MutableMap<String, String>,
)

internal class OfflineRunState(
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
    val visionSem = Semaphore(
        host.concurrency.maxParallelAiRequests
            .coerceIn(PipelineConsts.MIN_HYBRID_SLOTS, PipelineConsts.VISION_CONCURRENCY),
    )
    val translateLock = Mutex()
}

internal object OfflineDualGearRunner {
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
        host.onImageStage(job, ImageTranslationStage.CHECKING_CACHE, PipelineConsts.PCT_CACHE_CHECK, checkingCacheLabel, state.total)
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
        host.onImageStage(job, ImageTranslationStage.CAPTURING, PipelineConsts.PCT_CAPTURING, capLabel, state.total)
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
        host.onImageStage(job, ImageTranslationStage.OCR, PipelineConsts.PCT_OFFLINE_OCR, ocrLabel, state.total)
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
                host.onImageStage(job, ImageTranslationStage.NO_TEXT, PipelineConsts.PCT_DONE, noTextLabel, state.total)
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
        host.onImageStage(job, ImageTranslationStage.TRANSLATING, PipelineConsts.PCT_OFFLINE_TRANSLATE, draftCleanLabel, state.total)
        val compose = host.composeImages || job.isSvgOrBg
        val fullBmp = if (compose) decodeOriginalTranslationBitmap(capture.bytes) else null
        var cleanCanvas: PreparedCleanCanvas? = null
        var handedOff = false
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
                host.onImageStage(job, ImageTranslationStage.DONE, PipelineConsts.PCT_DONE, doneLabel, state.total)
                host.onImageCompleted(detail = photoDetail)
            } else {
                cleanCanvas?.spillToDisk()
                state.workItems += PreparedImageWork(job, capture, bytesKey, urlKey, regions, cleanCanvas, trMap)
                handedOff = true
                cleanCanvas = null
                val msg = mlStr(R.string.ml_pipe_draft_polish, "Draft ready · Hy-MT2 polish…")
                host.onImageStage(job, ImageTranslationStage.TRANSLATING, PipelineConsts.PCT_GEAR2_WAIT, msg, state.total)
            }
        } catch (err: IOException) {
            markDraftFailure(state, job, cleanCanvas, err.message)
            cleanCanvas = null
        } catch (err: IllegalStateException) {
            markDraftFailure(state, job, cleanCanvas, err.message)
            cleanCanvas = null
        } finally {
            if (!handedOff) cleanCanvas?.close()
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
            fullBmp?.let { prepareCleanCanvas(it, regions, effectiveRetouch, state.lama, state.migan, host.incognito) }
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
                chapterBlocks, host.targetLanguage, hyMt2, glossary = glossary,
                windowSize = PipelineConsts.HY_MT2_WINDOW_SIZE, incognito = host.incognito,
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
            host.onImageStage(w.job, ImageTranslationStage.DONE, PipelineConsts.PCT_DONE, msg, state.total)
            host.onImageCompleted(detail = photoDetail)
        }
    }
}

