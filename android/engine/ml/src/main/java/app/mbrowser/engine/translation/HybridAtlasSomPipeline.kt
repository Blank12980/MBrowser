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


internal data class HybridImageItem(
    val job: ImageJobInput,
    val capture: CapturedPipelineImage,
    val bytesKey: String,
    val urlKey: String?,
    val regions: List<ImageTextRegion>,
    val cropIds: Set<String>,
    val prepDeferred: Deferred<PreparedCleanCanvas?>,
)

internal class HybridRunState(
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
    val visionSem = Semaphore(
        host.concurrency.maxParallelAiRequests
            .coerceIn(PipelineConsts.MIN_HYBRID_SLOTS, PipelineConsts.VISION_CONCURRENCY),
    )
    val uncachedJobs: MutableList<ImageJobInput> = Collections.synchronizedList(mutableListOf())
    val prepList: MutableList<Deferred<PreparedCleanCanvas?>> = Collections.synchronizedList(mutableListOf())
    val preparedCanvases: MutableList<PreparedCleanCanvas> = Collections.synchronizedList(mutableListOf())
    private var canvasesReleased = false

    fun registerPreparedCanvas(canvas: PreparedCleanCanvas): Boolean {
        var closedLate = false
        synchronized(preparedCanvases) {
            if (canvasesReleased) {
                closedLate = true
            } else {
                preparedCanvases += canvas
            }
        }
        if (closedLate) runCatching { canvas.close() }
        return !closedLate
    }

    fun removePreparedCanvas(canvas: PreparedCleanCanvas?) {
        if (canvas == null) return
        synchronized(preparedCanvases) {
            preparedCanvases.remove(canvas)
        }
    }

    fun releaseUnusedCanvases() {
        prepList.forEach { it.cancel() }
        synchronized(preparedCanvases) {
            canvasesReleased = true
            preparedCanvases.forEach { runCatching { it.close() } }
            preparedCanvases.clear()
        }
        synchronized(crops) {
            crops.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        }
    }
}

internal object HybridAtlasSomRunner {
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
        host.onImageStage(job, ImageTranslationStage.CHECKING_CACHE, PipelineConsts.PCT_CACHE_CHECK, checkCacheLabel, state.total)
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

    private suspend fun prepareHybridItem(
        state: HybridRunState,
        job: ImageJobInput,
        capture: CapturedPipelineImage,
        bytesKey: String,
        urlKey: String?,
    ) {
        val host = state.host
        val hybridOcrLabel = mlStr(R.string.ml_pipe_hybrid_ocr, "Sobel + bubble detector…")
        host.onImageStage(job, ImageTranslationStage.OCR, PipelineConsts.PCT_HYBRID_OCR, hybridOcrLabel, state.total)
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
                host.onImageStage(job, ImageTranslationStage.NO_TEXT, PipelineConsts.PCT_DONE, noTextLabel, state.total)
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
        val createdCrops = mutableListOf<AtlasCrop>()
        var fullBmpHandedOff = false
        try {
            for ((rect, parentBubble, isSfx, hint) in extracted) {
                val cropRect = imagePixelBounds(fullBmp, rect)
                if (cropRect.width() < PipelineConsts.MIN_CROP_DIM_PX || cropRect.height() < PipelineConsts.MIN_CROP_DIM_PX) continue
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
                createdCrops += AtlasCrop(cid, job.imageId, regionId, patchBmp, isSfx, hint)
            }
            if (imgRegions.isEmpty()) {
                PipelineHelpers.storeEmptyResult(host.cache, state.imgCache, job, bytesKey, urlKey, host.composeImages)
                val noTextLabel = mlStr(R.string.ml_pipe_img_no_text, "No text detected")
                host.onImageStage(job, ImageTranslationStage.NO_TEXT, PipelineConsts.PCT_DONE, noTextLabel, state.total)
                host.onImageCompleted(noText = true)
                return@coroutineScope
            }
            state.crops.addAll(createdCrops)
            createdCrops.clear()
            fullBmpHandedOff = true
            scheduleCanvasPreparation(state, job, capture, bytesKey, urlKey, imgRegions, imgCropIds, fullBmp)
        } finally {
            createdCrops.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            if (!fullBmpHandedOff && !fullBmp.isRecycled) fullBmp.recycle()
        }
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
                    val canvas = prepareCleanCanvas(fullBmp, imgRegions, effRetouch, state.lama, state.migan, host.incognito)
                    if (state.registerPreparedCanvas(canvas)) canvas else null
                } else null
            } finally {
                if (!fullBmp.isRecycled) fullBmp.recycle()
            }
        }
        state.prepList += prepDeferred
        val item = HybridImageItem(job, capture, bytesKey, urlKey, imgRegions, imgCropIds, prepDeferred)
        state.items += item
        state.finalizeLocks[job.imageId] = Mutex()
        imgCropIds.forEach { state.cropToItem[it] = item }
        val vlmStageLabel = mlStr(R.string.ml_pipe_hybrid_vlm, "SoM atlas + streaming VLM…")
        host.onImageStage(job, ImageTranslationStage.TRANSLATING, PipelineConsts.PCT_HYBRID_VLM, vlmStageLabel, state.total)
    }

    private suspend fun streamAtlasesAndFinalize(
        state: HybridRunState,
        images: List<ImageJobInput>,
    ): PipelineExecutionResult = coroutineScope {
        val host = state.host
        val atlases = try {
            buildSomAtlases(
                state.crops,
                PipelineConsts.EXPRESS_ATLAS_COUNT,
                PipelineConsts.EXPRESS_ATLAS_PX,
                PipelineConsts.CHAPTER_ATLAS_PX,
            )
        } finally {
            state.crops.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        }
        val slotLimit = host.concurrency.maxParallelAiRequests.coerceIn(PipelineConsts.MIN_HYBRID_SLOTS, PipelineConsts.MAX_HYBRID_SLOTS)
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

internal object HybridFinalizeHelper {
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
        state.removePreparedCanvas(canvas)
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
                host.onImageStage(item.job, ImageTranslationStage.DONE, PipelineConsts.PCT_DONE, msg, state.total)
                host.onImageCompleted(detail = photoDetail)
            }
        } finally {
            canvas?.close()
        }
    }
}

