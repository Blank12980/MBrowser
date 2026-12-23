package app.mbrowser.viewmodel

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.translation.CapturedPipelineImage
import app.mbrowser.engine.translation.ImageJobInput
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.PagePipelineHost
import app.mbrowser.engine.translation.SeriesGlossaryCache
import app.mbrowser.engine.translation.TranslationBatchProgress
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.composeTranslationImage
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.engine.translation.decodeOriginalTranslationBitmap
import app.mbrowser.engine.translation.encodeWebTranslationBitmap
import app.mbrowser.engine.translation.resolveEffectiveOcrForLanguage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Translates webpage images via local/hybrid OCR pipelines (Paddle/Manga/MLKit/VL + Marian/MLKit/LLM)
 * and builds [PagePipelineHost] bindings for hybrid/offline cascaded page translation.
 */
internal class OcrWebImageTranslator(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val aiModels: AiModelsCoordinator,
    private val geckoEngine: MBrowserGeckoEngine,
    private val ocrManager: OcrEngineManager,
    private val models: TranslationModelStore,
    private val translationEngine: TranslationEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val seriesGlossaryCache: SeriesGlossaryCache,
    private val captureHelper: WebImageCaptureHelper,
    private val saveLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
    private val applyWebTranslation: suspend (String, String, String, Map<String, String>, List<TranslatedBlockResultDto>) -> Unit,
    private val updateProgress: (BrowserTabState, Boolean, (TranslationProgressState) -> TranslationProgressState) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class OcrImageJob(
        val index: Int,
        val imageId: String,
        val imageUrl: String,
        val isSvgOrBg: Boolean,
    )

    private data class OcrBatchContext(
        val tab: BrowserTabState,
        val documentId: String,
        val documentUrl: String,
        val language: String,
        val settings: TranslationSettings,
        val effectiveSettings: TranslationSettings,
        val effectiveOcr: TranslationOcr,
        val kind: TranslationEngineKind,
        val llm: ResolvedAiModelRuntime?,
        val lama: File?,
        val migan: File?,
        val cache: PageTranslationCache.PageKey,
        val pipelineSig: String,
        val cfg: ConcurrencyAndCacheSettings,
        val composeImages: Boolean,
        val offlineCapture: Boolean,
        val totalJobs: Int,
        val parallelNet: Int,
        val captureSem: Semaphore,
        val ocrSem: Semaphore,
        val translateSem: Semaphore,
        val composeSem: Semaphore,
        val recognized: AtomicInteger,
        val cached: AtomicInteger,
        val processedAny: AtomicBoolean,
        val failedIds: MutableList<String>,
        val firstFatalError: AtomicReference<Throwable?>,
    )

    fun buildPagePipelineHost(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        sourceUrl: String,
        language: String,
        documentLanguage: String,
        settings: TranslationSettings,
        cfg: ConcurrencyAndCacheSettings,
        composeImages: Boolean,
        sourceMap: Map<String, String>,
        llm: ResolvedAiModelRuntime?,
        fallbackLlm: ResolvedAiModelRuntime?,
    ): PagePipelineHost = object : PagePipelineHost {
        override val profileId = tab.profileId
        override val tabId = tab.id
        override val incognito = tab.incognito
        override val documentId = documentId
        override val documentUrl = documentUrl
        override val sourceUrl = sourceUrl
        override val targetLanguage = language
        override val documentLanguage = documentLanguage
        override val settings = settings
        override val concurrency = cfg
        override val composeImages = composeImages
        override val cache = pageTranslationCache
        override val models = this@OcrWebImageTranslator.models
        override val ocrManager = this@OcrWebImageTranslator.ocrManager
        override val translationEngine = this@OcrWebImageTranslator.translationEngine
        override val glossaryCache = seriesGlossaryCache
        override val primaryVlm = captureHelper.toAtlasEndpoint(llm)
        override val fallbackVlm = captureHelper.toAtlasEndpoint(fallbackLlm)
        override val llmModelJson = llm?.let(AiModelsCoordinator::resolvedToDtoJson)

        override suspend fun captureImage(imageId: String, imageUrl: String): CapturedPipelineImage? {
            val captured = captureHelper.captureImage(
                imageId = imageId,
                imageUrl = imageUrl,
                tab = tab,
                documentId = documentId,
                documentUrl = documentUrl,
                offlineOnly = settings.offlineOnly || tab.isOffline,
            ) ?: return null
            return CapturedPipelineImage(captured.bytes, captured.imageId, captured.sourceUrl, captured.version)
        }

        override suspend fun swapImage(capture: CapturedPipelineImage, dataUrl: String): Boolean {
            val swapped = geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = SWAP_LONG_TIMEOUT_MS) {
                put("imageId", capture.imageId)
                put("imageUrl", capture.sourceUrl)
                put("documentId", documentId)
                put("documentUrl", documentUrl)
                capture.version?.let { put("imageVersion", it) }
                put("showTranslated", true)
                put("dataUrl", dataUrl)
            }
            return swapped?.optBoolean("ok") == true
        }

        override suspend fun applyOverlays(capture: CapturedPipelineImage, blocks: List<ImageOverlayBlockDto>) {
            val arr = JSONArray().put(
                JSONObject()
                    .put("imageId", capture.imageId)
                    .put("imageUrl", capture.sourceUrl)
                    .put("imageVersion", capture.version)
                    .put("blocks", JSONArray(RustBridge.json.encodeToString(blocks))),
            )
            geckoEngine.requestTabCommand("applyImageOverlays", tab.id, timeoutMs = OVERLAY_TIMEOUT_MS) {
                put("documentId", documentId)
                put("documentUrl", documentUrl)
                put("results", arr)
            }
        }

        override suspend fun applyDomBatch(results: List<TranslatedBlockResultDto>) {
            applyWebTranslation(tab.id, documentId, documentUrl, sourceMap, results)
        }

        override fun saveLogs(logs: List<AiRequestTelemetryDto>) = saveLogs(tab, logs)

        override fun onImageStage(job: ImageJobInput, stage: ImageTranslationStage, progress: Int, detail: String, total: Int) {
            captureHelper.emitImageStatuses(
                tab, documentId, documentUrl,
                listOf(ImageTranslationStatus(job.imageId, job.imageUrl, stage, progress, detail, job.index + 1, total)),
            )
        }

        override fun onImageCompleted(fromCache: Boolean, noText: Boolean, failed: Boolean, detail: String) {
            updateProgress(tab, true) { cur ->
                cur.copy(
                    completedImages = cur.completedImages + if (!noText && !failed) 1 else 0,
                    cachedImages = cur.cachedImages + if (fromCache) 1 else 0,
                    noTextImages = cur.noTextImages + if (noText) 1 else 0,
                    failedImages = cur.failedImages + if (failed) 1 else 0,
                    currentDetail = detail.ifBlank { cur.currentDetail },
                )
            }
        }

        override fun onTextProgress(progress: TranslationBatchProgress) {
            updateProgress(tab, false) { cur ->
                cur.copy(
                    totalTextBatches = progress.totalBatches,
                    completedTextBatches = progress.completedBatches,
                    completedTextBlocks = progress.completedBlocks,
                    cachedTextBlocks = progress.cachedBlocks,
                    activeTextWorkers = progress.activeWorkers,
                    currentDetail = appStr(
                        R.string.tr_text_blocks_progress,
                        "Text: %1\$d/%2\$d",
                        progress.completedBlocks,
                        progress.totalBlocks,
                    ),
                )
            }
        }
    }

    suspend fun translatePageImagesWithOcr(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        settings: TranslationSettings,
        composeImages: Boolean,
        alreadyQueuedInUi: Boolean = false,
    ): PageImageTranslation {
        val jobs = parseOcrJobs(images)
        if (jobs.isEmpty()) return PageImageTranslation()
        if (!alreadyQueuedInUi) {
            captureHelper.emitImageStatuses(
                tab, documentId, documentUrl,
                jobs.mapIndexed { idx, job ->
                    ImageTranslationStatus(
                        imageId = job.imageId,
                        imageUrl = job.imageUrl,
                        stage = ImageTranslationStage.QUEUED,
                        progress = ImageTranslationStage.QUEUED.defaultProgress,
                        detail = appStr(R.string.tr_queued_of, "Queued: %1\$d of %2\$d", idx + 1, jobs.size),
                        queuePosition = idx + 1,
                        queueTotal = jobs.size,
                    )
                },
            )
        }
        val ctx = createBatchContext(tab, documentId, documentUrl, language, cfg, settings, composeImages, jobs.size)
        val inFlightCap = when {
            ctx.parallelNet <= 1 -> 1
            isLowMemoryDevice() -> LOW_MEM_INFLIGHT
            else -> ctx.parallelNet.coerceIn(MIN_NET_INFLIGHT, MAX_NET_INFLIGHT)
        }
        val inFlightSem = Semaphore(inFlightCap)
        coroutineScope {
            jobs.map { job ->
                async(ioDispatcher) { inFlightSem.withPermit { processSingleOcrJob(ctx, job) } }
            }.awaitAll()
        }
        if (!ctx.processedAny.get()) ctx.firstFatalError.get()?.let { throw it }
        return PageImageTranslation(
            cachedCount = ctx.cached.get(),
            requested = ctx.recognized.get() > 0 && ctx.cached.get() < ctx.recognized.get(),
            failedImageIds = ctx.failedIds.distinct(),
        )
    }

    private fun parseOcrJobs(images: JSONArray): List<OcrImageJob> =
        (0 until minOf(images.length(), MAX_IMAGES_PER_PAGE)).mapNotNull { index ->
            val item = images.optJSONObject(index)
            val imageId = item?.optString("id")?.takeIf(String::isNotBlank)
            val imageUrl = item?.optString("src")?.takeIf(String::isNotBlank)
            if (item == null || imageId == null || imageUrl == null) {
                null
            } else {
                OcrImageJob(index, imageId, imageUrl, item.optString("kind") in setOf("svg", "background"))
            }
        }

    private fun isLowMemoryDevice(): Boolean {
        val memory = ActivityManager.MemoryInfo().also {
            appContext.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }
        val heap = Runtime.getRuntime()
        val free = minOf(heap.maxMemory() - heap.totalMemory() + heap.freeMemory(), memory.availMem.takeIf { it > 0 } ?: Long.MAX_VALUE)
        return memory.lowMemory || free < LOW_MEM_THRESHOLD_BYTES
    }

    private fun createBatchContext(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        language: String,
        cfg: ConcurrencyAndCacheSettings,
        settings: TranslationSettings,
        composeImages: Boolean,
        totalJobs: Int,
    ): OcrBatchContext {
        val kind = settings.engine(true)
        val effectiveSettings = settings.copy(modelId = settings.effectiveMarianModelId(images = true))
        val effectiveOcr = resolveBatchOcrEngine(settings, effectiveSettings, kind, language)
        val lama = models.installedPath("lama")
        val rawPageUrl = if (tab.isOffline) tab.offlineSourceUrl ?: tab.url else documentUrl
        val pageHost = Uri.parse(rawPageUrl).host.orEmpty().lowercase(Locale.ROOT).ifBlank { "offline" }
        val parallelNet = cfg.maxParallelAiRequests.coerceIn(1, MAX_PARALLEL_NET)
        val sig = buildBatchPipelineSig(
            language, kind, effectiveSettings, effectiveOcr, settings, composeImages, lama?.name.orEmpty(),
        )
        val ocrConcurrency =
            if (effectiveOcr == TranslationOcr.PADDLE_VL || effectiveOcr == TranslationOcr.ML_KIT) MAX_OCR_WORKERS else 1
        val translateConcurrency = when (kind) {
            TranslationEngineKind.LLM -> parallelNet
            TranslationEngineKind.ML_KIT -> MAX_MLKIT_WORKERS
            else -> 1
        }
        return OcrBatchContext(
            tab = tab,
            documentId = documentId,
            documentUrl = documentUrl,
            language = language,
            settings = settings,
            effectiveSettings = effectiveSettings,
            effectiveOcr = effectiveOcr,
            kind = kind,
            llm = aiModels.resolveImageTextLlm(settings),
            lama = lama,
            migan = models.installedMiganPath(),
            cache = pageTranslationCache.imageScope(
                tab.profileId, language, tab.id.takeIf { tab.incognito }, host = "img-tr-$pageHost",
            ),
            pipelineSig = sig,
            cfg = cfg,
            composeImages = composeImages,
            offlineCapture = settings.offlineOnly || tab.isOffline,
            totalJobs = totalJobs,
            parallelNet = parallelNet,
            captureSem = Semaphore(MAX_CAPTURE_CONCURRENCY),
            ocrSem = Semaphore(ocrConcurrency),
            translateSem = Semaphore(translateConcurrency),
            composeSem = Semaphore(if (isLowMemoryDevice()) 1 else 2),
            recognized = AtomicInteger(0),
            cached = AtomicInteger(0),
            processedAny = AtomicBoolean(false),
            failedIds = Collections.synchronizedList(mutableListOf()),
            firstFatalError = AtomicReference(null),
        )
    }

    private fun resolveBatchOcrEngine(
        settings: TranslationSettings,
        effectiveSettings: TranslationSettings,
        kind: TranslationEngineKind,
        language: String,
    ): TranslationOcr {
        val effectivePackSource = if (kind == TranslationEngineKind.MARIAN) {
            models.packages.firstOrNull {
                it.id == effectiveSettings.modelId && it.target == language.substringBefore('-')
            }?.source.orEmpty()
        } else ""
        return resolveEffectiveOcrForLanguage(
            settings = settings,
            sourceLanguage = settings.sourceLanguage.ifBlank { effectivePackSource },
            hasPaddle = models.installedPath("paddle-v6-det") != null || ocrManager.store.paddleStatus().ready,
        )
    }

    private fun buildBatchPipelineSig(
        language: String,
        kind: TranslationEngineKind,
        effectiveSettings: TranslationSettings,
        effectiveOcr: TranslationOcr,
        settings: TranslationSettings,
        composeImages: Boolean,
        lamaName: String,
    ): String = RustBridge.json.encodeToString(
        listOf(
            "comic-render-v2", language, kind.name, effectiveSettings.modelId, effectiveOcr.name,
            settings.comicDetector.toString(), settings.comicSoundEffects.name, settings.retouch.name,
            composeImages.toString(), lamaName,
        ),
    )

    private suspend fun processSingleOcrJob(ctx: OcrBatchContext, job: OcrImageJob) {
        currentCoroutineContext().ensureActive()
        check(state.value.activeProfileId == ctx.tab.profileId) {
            appStr(R.string.tr_profile_changed, "Profile changed")
        }
        runCatching { executeOcrJobBody(ctx, job) }.onFailure { err ->
            when (err) {
                is CancellationException -> throw err
                is OutOfMemoryError -> {
                    OfflineMlRuntimePool.evictHeavyOnMemoryPressure()
                    markOcrJobFailed(ctx, job, appStr(R.string.tr_out_of_memory, "Not enough memory"))
                }
                else -> {
                    ctx.firstFatalError.compareAndSet(null, err)
                    markOcrJobFailed(ctx, job, err.message ?: appStr(R.string.tr_translation_error, "Translation error"))
                }
            }
        }
    }

    private fun markOcrJobFailed(ctx: OcrBatchContext, job: OcrImageJob, message: String) {
        ctx.failedIds.add(job.imageId)
        reportStage(ctx, job, ImageTranslationStage.FAILED, 0, message)
        recordDone(ctx, failed = true)
    }

    private suspend fun executeOcrJobBody(ctx: OcrBatchContext, job: OcrImageJob) {
        val isHttpUrl = job.imageUrl.startsWith("http://", true) || job.imageUrl.startsWith("https://", true)
        val urlKey = if (isHttpUrl) pageTranslationCache.urlRenderKey(job.imageUrl, ctx.pipelineSig) else null
        reportStage(
            ctx,
            job,
            ImageTranslationStage.CHECKING_CACHE,
            CHECK_CACHE_PCT,
            appStr(R.string.tr_checking_cache, "Checking cache…"),
        )
        if (urlKey != null && applyCachedResult(ctx, job, urlKey, null)) return

        val capture = captureOcrJobImage(ctx, job) ?: return
        val bytesKey = pageTranslationCache.renderKey(capture.bytes, ctx.pipelineSig)
        if (!applyCachedResult(ctx, job, bytesKey, capture, mirrorKey = urlKey)) {
            val found = recognizeOcrJobRegions(ctx, job, capture)
            if (found != null) {
                if (found.isEmpty()) finishNoTextOcrJob(ctx, job, bytesKey, urlKey)
                else translateAndApplyOcrRegions(ctx, job, capture, found, bytesKey, urlKey)
            }
        }
    }

    private suspend fun captureOcrJobImage(ctx: OcrBatchContext, job: OcrImageJob): CapturedImage? {
        reportStage(
            ctx,
            job,
            ImageTranslationStage.CAPTURING,
            CAPTURE_PCT,
            appStr(R.string.tr_loading_image, "Loading image…"),
        )
        val capture = ctx.captureSem.withPermit {
            captureHelper.captureImage(job.imageId, job.imageUrl, ctx.tab, ctx.documentId, ctx.documentUrl, ctx.offlineCapture)
        }
        if (capture == null) {
            markOcrJobFailed(ctx, job, appStr(R.string.tr_fetch_image_failed, "Could not load image"))
        }
        return capture
    }

    private suspend fun recognizeOcrJobRegions(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        capture: CapturedImage,
    ): List<app.mbrowser.engine.translation.ImageTextRegion>? {
        reportStage(
            ctx,
            job,
            ImageTranslationStage.OCR,
            OCR_PCT,
            appStr(R.string.tr_recognizing_text_engine, "Recognizing text (%1\$s)…", ctx.effectiveOcr.label),
        )
        val found = ctx.ocrSem.withPermit {
            currentCoroutineContext().ensureActive()
            val bitmap = decodeOcrBitmap(capture.bytes, ctx.cfg.maxImageDimensionPx) ?: return@withPermit null
            try {
                val eff = ctx.effectiveSettings.copy(ocr = ctx.effectiveOcr)
                captureHelper.recognizeTranslationBitmap(bitmap, "web:${job.imageId}", ctx.tab, eff)
            } finally {
                bitmap.recycle()
            }
        }
        if (found == null) {
            markOcrJobFailed(ctx, job, appStr(R.string.tr_image_format_unsupported, "Image format not supported"))
        }
        return found
    }

    private fun finishNoTextOcrJob(ctx: OcrBatchContext, job: OcrImageJob, bytesKey: String, urlKey: String?) {
        if (!ctx.composeImages && !job.isSvgOrBg) {
            pageTranslationCache.storeOverlay(ctx.cache, bytesKey, emptyList())
            if (urlKey != null) pageTranslationCache.storeOverlay(ctx.cache, urlKey, emptyList())
        }
        ctx.processedAny.set(true)
        reportStage(
            ctx,
            job,
            ImageTranslationStage.NO_TEXT,
            FULL_PCT,
            appStr(R.string.tr_no_text_on_image, "No text found on image"),
        )
        recordDone(ctx, noText = true)
    }

    private suspend fun translateAndApplyOcrRegions(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        capture: CapturedImage,
        found: List<app.mbrowser.engine.translation.ImageTextRegion>,
        bytesKey: String,
        urlKey: String?,
    ) {
        val regions = found.map { it.atSource(ctx.documentId, ctx.documentId, job.imageId) }
        ctx.recognized.addAndGet(regions.size)
        val label = appStr(
            R.string.tr_translating_regions,
            "Translating %1\$d text blocks (%2\$s)…",
            regions.size,
            ctx.kind.label,
        )
        reportStage(ctx, job, ImageTranslationStage.TRANSLATING, TRANSLATE_PCT, label)
        val reply = ctx.translateSem.withPermit {
            translationEngine.translate(
                blocks = regions.map { it.block },
                target = ctx.language,
                kind = ctx.kind,
                settings = ctx.effectiveSettings,
                scope = ctx.cache,
                modelJson = ctx.llm?.let(AiModelsCoordinator::resolvedToDtoJson),
                maxParallelRequests = ctx.parallelNet,
                onLogs = { saveLogs(ctx.tab, it) },
            )
        }
        if (reply.cacheHits > 0) ctx.cached.addAndGet(reply.cacheHits)
        val translatedMap = reply.blocks.associate { it.id to it.translatedText }
        val overlayBlocks = regions.mapNotNull { item -> translatedMap[item.block.id]?.let(item::overlay) }
        if (overlayBlocks.isEmpty()) {
            ctx.processedAny.set(true)
            reportStage(
                ctx,
                job,
                ImageTranslationStage.NO_TEXT,
                FULL_PCT,
                appStr(R.string.tr_no_translatable_text, "No translatable text"),
            )
            recordDone(ctx, noText = true)
            return
        }
        val composeFailed = (ctx.composeImages || job.isSvgOrBg) &&
            composeAndSwap(ctx, job, capture, regions, translatedMap, overlayBlocks, bytesKey, urlKey)
        if (!composeFailed) {
            applyOverlays(ctx, job, capture.imageId, capture.sourceUrl, capture.version, overlayBlocks, bytesKey, urlKey)
        }
    }

    private suspend fun applyCachedResult(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        key: String,
        capture: CapturedImage?,
        mirrorKey: String? = null,
    ): Boolean {
        if (ctx.composeImages || job.isSvgOrBg) {
            return applyCachedRedraw(ctx, job, key, capture, mirrorKey)
        }
        val cachedOverlay = pageTranslationCache.lookupOverlay(ctx.cache, key) ?: return false
        if (mirrorKey != null) pageTranslationCache.storeOverlay(ctx.cache, mirrorKey, cachedOverlay)
        if (cachedOverlay.isNotEmpty()) {
            reportStage(
                ctx,
                job,
                ImageTranslationStage.APPLYING,
                CACHE_APPLY_PCT,
                appStr(R.string.tr_applying_cached_overlays, "Applying cached overlays…"),
            )
            sendOverlays(ctx, capture?.imageId ?: job.imageId, capture?.sourceUrl ?: job.imageUrl, capture?.version, cachedOverlay)
            reportStage(
                ctx,
                job,
                ImageTranslationStage.DONE,
                FULL_PCT,
                appStr(R.string.tr_cached_blocks_count, "Translated from cache (%1\$d blocks)", cachedOverlay.size),
            )
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", job.index + 1, ctx.totalJobs),
            )
        } else {
            reportStage(ctx, job, ImageTranslationStage.NO_TEXT, FULL_PCT, appStr(R.string.tr_no_text_cached, "No text found (cache)"))
            recordDone(ctx, fromCache = true, noText = true)
        }
        ctx.cached.incrementAndGet()
        ctx.processedAny.set(true)
        return true
    }

    private suspend fun applyCachedRedraw(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        key: String,
        capture: CapturedImage?,
        mirrorKey: String?,
    ): Boolean {
        val cachedRedraw = pageTranslationCache.lookupRedraw(ctx.cache, key) ?: return false
        if (mirrorKey != null) pageTranslationCache.storeRedraw(ctx.cache, mirrorKey, cachedRedraw)
        reportStage(
            ctx,
            job,
            ImageTranslationStage.APPLYING,
            CACHE_APPLY_PCT,
            appStr(R.string.tr_applying_cached_translation, "Applying cached translation…"),
        )
        val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = SWAP_TIMEOUT_MS) {
            if (capture != null) capture.message(this, true)
            else {
                put("imageId", job.imageId).put("imageUrl", job.imageUrl)
                put("documentId", ctx.documentId).put("documentUrl", ctx.documentUrl).put("showTranslated", true)
            }
            put("dataUrl", cachedRedraw)
        }
        if (swapped?.optBoolean("ok") == true) {
            ctx.cached.incrementAndGet()
            ctx.processedAny.set(true)
            reportStage(ctx, job, ImageTranslationStage.DONE, FULL_PCT, appStr(R.string.tr_translated_from_cache, "Translated from cache"))
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", job.index + 1, ctx.totalJobs),
            )
            return true
        }
        return false
    }

    private suspend fun composeAndSwap(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        capture: CapturedImage,
        regions: List<app.mbrowser.engine.translation.ImageTextRegion>,
        translatedMap: Map<String, String>,
        overlayBlocks: List<ImageOverlayBlockDto>,
        bytesKey: String,
        urlKey: String?,
    ): Boolean {
        reportStage(
            ctx,
            job,
            ImageTranslationStage.COMPOSING,
            COMPOSE_PCT,
            appStr(R.string.tr_rendering_on_image, "Rendering translation onto image…"),
        )
        val dataUrl = pageTranslationCache.lookupRedraw(ctx.cache, bytesKey) ?: ctx.composeSem.withPermit {
            decodeOriginalTranslationBitmap(capture.bytes)?.let { bitmap ->
                val rendered = try {
                    composeTranslationImage(bitmap, regions, translatedMap, ctx.settings.retouch, ctx.lama, migan = ctx.migan)
                } finally {
                    bitmap.recycle()
                }
                try { encodeWebTranslationBitmap(rendered) } finally { rendered.recycle() }
            }?.also { encoded ->
                currentCoroutineContext().ensureActive()
                pageTranslationCache.storeRedraw(ctx.cache, bytesKey, encoded)
                if (urlKey != null) pageTranslationCache.storeRedraw(ctx.cache, urlKey, encoded)
            }
        }
        if (dataUrl != null) {
            currentCoroutineContext().ensureActive()
            reportStage(
                ctx,
                job,
                ImageTranslationStage.APPLYING,
                APPLY_PCT,
                appStr(R.string.tr_updating_page_image, "Updating image on page…"),
            )
            val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = SWAP_LONG_TIMEOUT_MS) {
                capture.message(this, showTranslated = true)
                put("dataUrl", dataUrl)
            }
            if (swapped?.optBoolean("ok") == true) {
                ctx.processedAny.set(true)
                reportStage(
                    ctx,
                    job,
                    ImageTranslationStage.DONE,
                    FULL_PCT,
                    appStr(R.string.tr_image_translated_blocks, "Image translated (%1\$d blocks)", overlayBlocks.size),
                )
                recordDone(
                    ctx,
                    detail = appStr(R.string.tr_photo_translated_count, "Translated photo %1\$d/%2\$d", job.index + 1, ctx.totalJobs),
                )
                return true
            }
        }
        return false
    }

    private suspend fun applyOverlays(
        ctx: OcrBatchContext,
        job: OcrImageJob,
        imageId: String,
        sourceUrl: String,
        version: Int?,
        overlayBlocks: List<ImageOverlayBlockDto>,
        bytesKey: String,
        urlKey: String?,
    ) {
        reportStage(
            ctx,
            job,
            ImageTranslationStage.APPLYING,
            OVERLAY_APPLY_PCT,
            appStr(R.string.tr_applying_translation_overlays, "Applying translation overlays…"),
        )
        pageTranslationCache.storeOverlay(ctx.cache, bytesKey, overlayBlocks)
        if (urlKey != null) pageTranslationCache.storeOverlay(ctx.cache, urlKey, overlayBlocks)
        sendOverlays(ctx, imageId, sourceUrl, version, overlayBlocks)
        ctx.processedAny.set(true)
        reportStage(
            ctx,
            job,
            ImageTranslationStage.DONE,
            FULL_PCT,
            appStr(R.string.tr_image_translated_blocks, "Image translated (%1\$d blocks)", overlayBlocks.size),
        )
        recordDone(
            ctx,
            detail = appStr(R.string.tr_photo_translated_count, "Translated photo %1\$d/%2\$d", job.index + 1, ctx.totalJobs),
        )
    }

    private suspend fun sendOverlays(
        ctx: OcrBatchContext,
        imageId: String,
        sourceUrl: String,
        version: Int?,
        blocks: List<ImageOverlayBlockDto>,
    ) {
        val arr = JSONArray().put(
            JSONObject()
                .put("imageId", imageId)
                .put("imageUrl", sourceUrl)
                .put("imageVersion", version)
                .put("blocks", JSONArray(RustBridge.json.encodeToString(blocks))),
        )
        geckoEngine.requestTabCommand("applyImageOverlays", ctx.tab.id, timeoutMs = OVERLAY_TIMEOUT_MS) {
            put("documentId", ctx.documentId)
            put("documentUrl", ctx.documentUrl)
            put("results", arr)
        }
    }

    private fun reportStage(ctx: OcrBatchContext, job: OcrImageJob, stage: ImageTranslationStage, progress: Int, detail: String) {
        captureHelper.emitImageStatuses(
            ctx.tab, ctx.documentId, ctx.documentUrl,
            listOf(ImageTranslationStatus(job.imageId, job.imageUrl, stage, progress, detail, job.index + 1, ctx.totalJobs)),
        )
    }

    private fun recordDone(
        ctx: OcrBatchContext,
        fromCache: Boolean = false,
        noText: Boolean = false,
        failed: Boolean = false,
        detail: String = "",
    ) {
        updateProgress(ctx.tab, true) { cur ->
            cur.copy(
                completedImages = cur.completedImages + if (!noText && !failed) 1 else 0,
                cachedImages = cur.cachedImages + if (fromCache) 1 else 0,
                noTextImages = cur.noTextImages + if (noText) 1 else 0,
                failedImages = cur.failedImages + if (failed) 1 else 0,
                currentDetail = detail.ifBlank { cur.currentDetail },
            )
        }
    }

    private companion object {
        const val MAX_IMAGES_PER_PAGE = 150
        const val LOW_MEM_THRESHOLD_BYTES = 64L * 1024 * 1024
        const val LOW_MEM_INFLIGHT = 2
        const val MIN_NET_INFLIGHT = 3
        const val MAX_NET_INFLIGHT = 6
        const val MAX_PARALLEL_NET = 8
        const val MAX_CAPTURE_CONCURRENCY = 4
        const val MAX_OCR_WORKERS = 3
        const val MAX_MLKIT_WORKERS = 3
        const val CHECK_CACHE_PCT = 12
        const val CAPTURE_PCT = 24
        const val OCR_PCT = 44
        const val TRANSLATE_PCT = 68
        const val COMPOSE_PCT = 86
        const val CACHE_APPLY_PCT = 94
        const val OVERLAY_APPLY_PCT = 95
        const val APPLY_PCT = 96
        const val FULL_PCT = 100
        const val OVERLAY_TIMEOUT_MS = 4500L
        const val SWAP_TIMEOUT_MS = 6000L
        const val SWAP_LONG_TIMEOUT_MS = 8000L
    }
}
