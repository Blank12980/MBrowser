package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ImageJobInput
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.PageTranslationPipelines
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.ImageOverlayItemResultDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.translateImageBlocks
import app.mbrowser.rust.translateImageRedraw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Translates webpage images for Vision-LLM / Image-Gen modes and coordinates dispatch
 * to [PageTranslationPipelines] (Hybrid/Offline) or [OcrWebImageTranslator] (Custom OCR).
 */
internal class VisionWebImageTranslator(
    private val state: UiStateHolder,
    private val aiResolver: AiRuntimeResolverPort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val captureHelper: WebImageCaptureHelper,
    private val ocrTranslator: OcrWebImageTranslator,
    private val updateProgress: (BrowserTabState, Boolean, (TranslationProgressState) -> TranslationProgressState) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private data class LegacyImageDesc(val index: Int, val id: String, val src: String, val alt: String)

    private data class VisionBatchContext(
        val tab: BrowserTabState,
        val documentId: String,
        val documentUrl: String,
        val mode: TranslationMode,
        val language: String,
        val cfg: ConcurrencyAndCacheSettings,
        val model: ResolvedAiModelRuntime?,
        val fallback: ResolvedAiModelRuntime?,
        val decision: ResolvedAiModelRuntime?,
        val overlay: Boolean,
        val scope: PageTranslationCache.PageKey,
        val totalDescriptors: Int,
        val captureSem: Semaphore,
        val netSem: Semaphore,
        val allLogs: MutableList<AiRequestTelemetryDto>,
        val failedIds: MutableList<String>,
        val cachedCount: AtomicInteger,
        val requestedAny: AtomicBoolean,
        val anyTranslated: AtomicBoolean,
        val firstError: AtomicReference<String?>,
        val inFlightOverlayByKey: ConcurrentHashMap<String, Deferred<List<ImageOverlayBlockDto>?>>,
        val inFlightRedrawByKey: ConcurrentHashMap<String, Deferred<String?>>,
    )

    suspend fun translatePageImages(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        mode: TranslationMode,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        alreadyQueuedInUi: Boolean = false,
    ): PageImageTranslation {
        val settings = state.value.translationSettings
        val pipelineMode = settings.effectivePipelineMode()
        if (pipelineMode != TranslationPipelineMode.CUSTOM) {
            return runPipelineImageTranslation(tab, documentId, documentUrl, language, images, cfg, settings, pipelineMode)
        }
        if (settings.engine(true) != TranslationEngineKind.LEGACY) {
            val compose = when (settings.composition) {
                TranslationComposition.OVERLAY -> false
                TranslationComposition.BITMAP -> true
                TranslationComposition.PAGE_MODE -> mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
            }
            return ocrTranslator.translatePageImagesWithOcr(
                tab, documentId, documentUrl, language, images, cfg, settings, compose, alreadyQueuedInUi,
            )
        }
        return runLegacyVisionOrRedraw(
            tab, documentId, documentUrl, mode, language, images, cfg, model, fallback, decision, alreadyQueuedInUi,
        )
    }

    private suspend fun runPipelineImageTranslation(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        settings: app.mbrowser.engine.translation.TranslationSettings,
        pipelineMode: TranslationPipelineMode,
    ): PageImageTranslation {
        val composeImgs = settings.composition != TranslationComposition.OVERLAY
        val (llmRt, fbRt) = aiResolver.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION, state.value)
        val jobs = (0 until minOf(images.length(), MAX_IMAGES_PER_PAGE)).mapNotNull { i ->
            val item = images.optJSONObject(i)
            val id = item?.optString("id")?.takeIf(String::isNotBlank)
            val src = item?.optString("src")?.takeIf(String::isNotBlank)
            if (item == null || id == null || src == null) {
                null
            } else {
                ImageJobInput(i, id, src, item.optString("kind") in setOf("svg", "background"))
            }
        }
        if (jobs.isEmpty()) return PageImageTranslation()
        val pageSrcUrl = if (tab.isOffline) tab.offlineSourceUrl ?: tab.url else documentUrl
        val pipeHost = ocrTranslator.buildPagePipelineHost(
            tab = tab,
            documentId = documentId,
            documentUrl = documentUrl,
            sourceUrl = pageSrcUrl,
            language = language,
            documentLanguage = settings.sourceLanguage.ifBlank { "und" },
            settings = settings,
            cfg = cfg,
            composeImages = composeImgs,
            sourceMap = emptyMap(),
            llm = llmRt,
            fallbackLlm = fbRt,
        )
        val res = if (pipelineMode == TranslationPipelineMode.HYBRID) {
            PageTranslationPipelines.runHybridAtlasSomPage(pipeHost, emptyList(), jobs)
        } else {
            PageTranslationPipelines.runOfflineDualGearPage(pipeHost, emptyList(), jobs)
        }
        return PageImageTranslation(
            cachedCount = res.cachedCount,
            requested = res.requested,
            failedImageIds = res.failedImageIds,
            logs = res.logs,
            error = res.error,
        )
    }

    private suspend fun runLegacyVisionOrRedraw(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        mode: TranslationMode,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        alreadyQueuedInUi: Boolean,
    ): PageImageTranslation {
        val rawDescriptors = buildList {
            for (i in 0 until minOf(images.length(), MAX_IMAGES_PER_PAGE)) {
                val img = images.optJSONObject(i) ?: continue
                val id = img.optString("id")
                val src = img.optString("src")
                if (id.isNotBlank() && src.isNotBlank()) add(LegacyImageDesc(i, id, src, img.optString("alt")))
            }
        }
        if (rawDescriptors.isEmpty()) return PageImageTranslation()
        emitQueuedLegacyStatuses(tab, documentId, documentUrl, rawDescriptors, alreadyQueuedInUi)
        val parallelLimit = cfg.maxParallelAiRequests.coerceIn(1, MAX_PARALLEL_AI)
        val inFlightCap = if (parallelLimit <= 1) 1 else parallelLimit.coerceIn(MIN_INFLIGHT, MAX_PARALLEL_AI)
        val inFlightSem = Semaphore(inFlightCap)
        val ctx = buildVisionBatchContext(
            tab, documentId, documentUrl, mode, language, cfg, model, fallback, decision, rawDescriptors.size, parallelLimit,
        )
        coroutineScope {
            rawDescriptors.map { desc ->
                async(ioDispatcher) { inFlightSem.withPermit { processLegacyImage(ctx, desc, this@coroutineScope) } }
            }.awaitAll()
        }
        val resolvedError = ctx.firstError.get() ?: captureHelper.resultFirstError(ctx.allLogs)
            ?: if (!ctx.anyTranslated.get() && ctx.failedIds.size == rawDescriptors.size) {
                appStr(R.string.vision_no_page_images, "Browser did not receive images from page.")
            } else null
        return PageImageTranslation(
            logs = ctx.allLogs.toList(),
            cachedCount = ctx.cachedCount.get(),
            requested = ctx.requestedAny.get(),
            error = if (ctx.anyTranslated.get()) null else resolvedError,
            failedImageIds = ctx.failedIds.distinct(),
        )
    }

    private fun emitQueuedLegacyStatuses(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        rawDescriptors: List<LegacyImageDesc>,
        alreadyQueuedInUi: Boolean,
    ) {
        if (alreadyQueuedInUi) return
        captureHelper.emitImageStatuses(
            tab, documentId, documentUrl,
            rawDescriptors.mapIndexed { idx, desc ->
                ImageTranslationStatus(
                    imageId = desc.id,
                    imageUrl = desc.src,
                    stage = ImageTranslationStage.QUEUED,
                    progress = ImageTranslationStage.QUEUED.defaultProgress,
                    detail = appStr(R.string.tr_queued_of, "Queued: %1\$d of %2\$d", idx + 1, rawDescriptors.size),
                    queuePosition = idx + 1,
                    queueTotal = rawDescriptors.size,
                )
            },
        )
    }

    private fun buildVisionBatchContext(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        mode: TranslationMode,
        language: String,
        cfg: ConcurrencyAndCacheSettings,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        totalDescriptors: Int,
        parallelLimit: Int,
    ): VisionBatchContext = VisionBatchContext(
        tab = tab,
        documentId = documentId,
        documentUrl = documentUrl,
        mode = mode,
        language = language,
        cfg = cfg,
        model = model,
        fallback = fallback,
        decision = decision,
        overlay = mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS,
        scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito }),
        totalDescriptors = totalDescriptors,
        captureSem = Semaphore(MAX_CAPTURE_WORKERS),
        netSem = Semaphore(parallelLimit),
        allLogs = Collections.synchronizedList(mutableListOf()),
        failedIds = Collections.synchronizedList(mutableListOf()),
        cachedCount = AtomicInteger(0),
        requestedAny = AtomicBoolean(false),
        anyTranslated = AtomicBoolean(false),
        firstError = AtomicReference(null),
        inFlightOverlayByKey = ConcurrentHashMap(),
        inFlightRedrawByKey = ConcurrentHashMap(),
    )

    private suspend fun processLegacyImage(
        ctx: VisionBatchContext,
        desc: LegacyImageDesc,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ) {
        currentCoroutineContext().ensureActive()
        runCatching { executeLegacyImageStep(ctx, desc, workerScope) }.onFailure { err ->
            if (err is CancellationException) throw err
            ctx.failedIds.add(desc.id)
            reportStage(
                ctx,
                desc,
                ImageTranslationStage.FAILED,
                0,
                err.message ?: appStr(R.string.tr_translation_error, "Translation error"),
            )
            recordDone(ctx, failed = true)
        }
    }

    private suspend fun executeLegacyImageStep(
        ctx: VisionBatchContext,
        desc: LegacyImageDesc,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ) {
        reportStage(ctx, desc, ImageTranslationStage.CAPTURING, CAPTURE_PCT, appStr(R.string.tr_loading_image, "Loading image…"))
        val fetched = ctx.captureSem.withPermit {
            captureHelper.captureImage(desc.id, desc.src, ctx.tab, ctx.documentId, ctx.documentUrl)
        }
        if (fetched == null) {
            failLegacyImage(ctx, desc, appStr(R.string.tr_fetch_image_failed, "Could not load image"), recordFirstError = false)
            return
        }
        val key = pageTranslationCache.imageKey(ctx.mode, fetched.bytes, desc.alt, ctx.cfg.maxImageDimensionPx, ctx.cfg.webpQuality)
        reportStage(ctx, desc, ImageTranslationStage.CHECKING_CACHE, CHECK_CACHE_PCT, appStr(R.string.tr_checking_cache, "Checking cache…"))
        if (handleCacheHit(ctx, desc, fetched, key)) return

        val model = ctx.model
        val encoded = if (model != null) {
            withContext(computeDispatcher) { captureHelper.prepareModelInput(fetched, ctx.cfg.maxImageDimensionPx) }
        } else null
        when {
            model == null -> failLegacyImage(
                ctx,
                desc,
                if (ctx.overlay) {
                    appStr(R.string.vision_add_vlm_model, "Add an image-capable LLM in AI Models.")
                } else {
                    appStr(R.string.point_add_image_gen_model, "Add an Image Generate model in AI Models.")
                },
                recordFirstError = true,
            )
            encoded == null -> failLegacyImage(
                ctx,
                desc,
                appStr(R.string.point_source_format_unsupported, "Source image format is not supported for translation."),
                recordFirstError = true,
            )
            else -> {
                ctx.requestedAny.set(true)
                val input = PageImageInput(desc.id, key, desc.alt, encoded.first, encoded.second)
                if (ctx.overlay) translateOverlayImage(ctx, desc, model, input, key, workerScope)
                else redrawImage(ctx, desc, fetched, model, input, key, workerScope)
            }
        }
    }

    private fun failLegacyImage(
        ctx: VisionBatchContext,
        desc: LegacyImageDesc,
        message: String,
        recordFirstError: Boolean,
    ) {
        if (recordFirstError) ctx.firstError.compareAndSet(null, message)
        ctx.failedIds.add(desc.id)
        reportStage(ctx, desc, ImageTranslationStage.FAILED, 0, message)
        recordDone(ctx, failed = true)
    }

    private suspend fun handleCacheHit(ctx: VisionBatchContext, desc: LegacyImageDesc, fetched: CapturedImage, key: String): Boolean {
        if (ctx.overlay) return handleOverlayCacheHit(ctx, desc, key)
        val cachedRedraw = pageTranslationCache.lookupRedraw(ctx.scope, key) ?: return false
        ctx.cachedCount.incrementAndGet()
        reportStage(
            ctx,
            desc,
            ImageTranslationStage.APPLYING,
            CACHE_APPLY_PCT,
            appStr(R.string.tr_applying_cached_translation, "Applying cached translation…"),
        )
        val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = SWAP_TIMEOUT_MS) {
            fetched.message(this, true)
            put("dataUrl", cachedRedraw)
        }
        if (swapped?.optBoolean("ok") == true) {
            ctx.anyTranslated.set(true)
            reportStage(ctx, desc, ImageTranslationStage.DONE, FULL_PCT, appStr(R.string.tr_translated_from_cache, "Translated from cache"))
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", desc.index + 1, ctx.totalDescriptors),
            )
        } else {
            ctx.failedIds.add(desc.id)
            reportStage(ctx, desc, ImageTranslationStage.FAILED, 0, appStr(R.string.vision_replace_image_failed, "Could not replace image"))
            recordDone(ctx, failed = true)
        }
        return true
    }

    private suspend fun handleOverlayCacheHit(ctx: VisionBatchContext, desc: LegacyImageDesc, key: String): Boolean {
        val cachedBlocks = pageTranslationCache.lookupOverlay(ctx.scope, key) ?: return false
        ctx.cachedCount.incrementAndGet()
        if (cachedBlocks.isNotEmpty()) {
            reportStage(
                ctx,
                desc,
                ImageTranslationStage.APPLYING,
                CACHE_APPLY_PCT,
                appStr(R.string.tr_applying_cached_translation, "Applying cached translation…"),
            )
            applyOverlays(ctx, desc.id, cachedBlocks)
            ctx.anyTranslated.set(true)
            reportStage(
                ctx,
                desc,
                ImageTranslationStage.DONE,
                FULL_PCT,
                appStr(R.string.tr_cached_blocks_count, "Translated from cache (%1\$d blocks)", cachedBlocks.size),
            )
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", desc.index + 1, ctx.totalDescriptors),
            )
        } else {
            ctx.anyTranslated.set(true)
            reportStage(ctx, desc, ImageTranslationStage.NO_TEXT, FULL_PCT, appStr(R.string.tr_no_text_cached, "No text found (cache)"))
            recordDone(ctx, fromCache = true, noText = true)
        }
        return true
    }

    private suspend fun translateOverlayImage(
        ctx: VisionBatchContext,
        desc: LegacyImageDesc,
        model: ResolvedAiModelRuntime,
        input: PageImageInput,
        key: String,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ) {
        val modelName = model.model.displayName
        reportStage(
            ctx,
            desc,
            ImageTranslationStage.TRANSLATING,
            OVERLAY_TRANSLATE_PCT,
            appStr(R.string.vision_recognizing_translating, "Recognizing & translating (%1\$s)…", modelName),
        )
        val blocks = fetchInFlightOverlayBlocks(ctx, model, input, key, workerScope)
        when {
            blocks == null -> {
                ctx.failedIds.add(desc.id)
                val err = ctx.firstError.get() ?: appStr(R.string.vision_model_no_translation, "Model returned no translation")
                reportStage(ctx, desc, ImageTranslationStage.FAILED, 0, err)
                recordDone(ctx, failed = true)
            }
            blocks.isEmpty() -> {
                ctx.anyTranslated.set(true)
                val noTextMsg = appStr(R.string.tr_no_text_on_image, "No text found on image")
                reportStage(ctx, desc, ImageTranslationStage.NO_TEXT, FULL_PCT, noTextMsg)
                recordDone(ctx, noText = true)
            }
            else -> {
                val applyingMsg = appStr(R.string.point_applying_page_translation, "Applying translation on page…")
                reportStage(ctx, desc, ImageTranslationStage.APPLYING, APPLY_PCT, applyingMsg)
                applyOverlays(ctx, desc.id, blocks)
                ctx.anyTranslated.set(true)
                val doneMsg = appStr(R.string.tr_image_translated_blocks, "Image translated (%1\$d blocks)", blocks.size)
                reportStage(ctx, desc, ImageTranslationStage.DONE, FULL_PCT, doneMsg)
                val detailMsg = appStr(
                    R.string.tr_photo_translated_count,
                    "Translated photo %1\$d/%2\$d",
                    desc.index + 1,
                    ctx.totalDescriptors,
                )
                recordDone(ctx, detail = detailMsg)
            }
        }
    }

    private suspend fun fetchInFlightOverlayBlocks(
        ctx: VisionBatchContext,
        model: ResolvedAiModelRuntime,
        input: PageImageInput,
        key: String,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ): List<ImageOverlayBlockDto>? = ctx.inFlightOverlayByKey.computeIfAbsent(key) {
        workerScope.async(ioDispatcher) {
            ctx.netSem.withPermit {
                val toDto = AiModelsCoordinator::resolvedToDtoJson
                val payload = captureHelper.imageBatchPayload(listOf(input), ctx.scope.host, ctx.language, ctx.fallback, ctx.cfg)
                    .put("visionModel", JSONObject(toDto(model)))
                    .put("decisionModel", ctx.decision?.let { JSONObject(toDto(it)) } ?: JSONObject.NULL)
                    .put("useDecisionGate", false)
                val result = RustBridge.translateImageBlocks(payload.toString())
                ctx.allLogs.addAll(result.logs)
                val item = result.results.firstOrNull()
                if (item != null && item.cacheable) {
                    pageTranslationCache.storeOverlay(ctx.scope, key, item.blocks)
                    item.blocks
                } else {
                    captureHelper.resultFirstError(result.logs)?.let { ctx.firstError.compareAndSet(null, it) }
                    null
                }
            }
        }
    }.await()

    private suspend fun redrawImage(
        ctx: VisionBatchContext,
        desc: LegacyImageDesc,
        fetched: CapturedImage,
        model: ResolvedAiModelRuntime,
        input: PageImageInput,
        key: String,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ) {
        val modelName = model.model.displayName
        reportStage(
            ctx,
            desc,
            ImageTranslationStage.COMPOSING,
            REDRAW_COMPOSE_PCT,
            appStr(R.string.point_translating_rendering_model, "Translating & rendering (%1\$s)…", modelName),
        )
        val dataUrl = fetchInFlightRedrawUrl(ctx, model, input, key, workerScope) ?: run {
            ctx.failedIds.add(desc.id)
            reportStage(
                ctx,
                desc,
                ImageTranslationStage.FAILED,
                0,
                ctx.firstError.get() ?: appStr(R.string.point_model_no_image, "Model did not return an image."),
            )
            recordDone(ctx, failed = true)
            return
        }
        reportStage(ctx, desc, ImageTranslationStage.APPLYING, APPLY_PCT, appStr(R.string.point_applying_image, "Applying image on page…"))
        val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = SWAP_TIMEOUT_MS) {
            fetched.message(this, true)
            put("dataUrl", dataUrl)
        }
        if (swapped?.optBoolean("ok") == true) {
            ctx.anyTranslated.set(true)
            reportStage(ctx, desc, ImageTranslationStage.DONE, FULL_PCT, appStr(R.string.point_image_translated, "Image translated"))
            recordDone(
                ctx,
                detail = appStr(R.string.tr_photo_translated_count, "Translated photo %1\$d/%2\$d", desc.index + 1, ctx.totalDescriptors),
            )
        } else {
            ctx.failedIds.add(desc.id)
            reportStage(
                ctx,
                desc,
                ImageTranslationStage.FAILED,
                0,
                appStr(R.string.vision_apply_translation_failed, "Could not apply translation"),
            )
            recordDone(ctx, failed = true)
        }
    }

    private suspend fun fetchInFlightRedrawUrl(
        ctx: VisionBatchContext,
        model: ResolvedAiModelRuntime,
        input: PageImageInput,
        key: String,
        workerScope: kotlinx.coroutines.CoroutineScope,
    ): String? = ctx.inFlightRedrawByKey.computeIfAbsent(key) {
        workerScope.async(ioDispatcher) {
            ctx.netSem.withPermit {
                val result = RustBridge.translateImageRedraw(
                    captureHelper.redrawPayload(listOf(input), ctx.scope.host, ctx.language, model, ctx.fallback, ctx.cfg).toString(),
                )
                ctx.allLogs.addAll(result.logs)
                val item = result.results.firstOrNull()?.takeIf { it.dataUrl.startsWith("data:image/") }
                if (item != null) {
                    pageTranslationCache.storeRedraw(ctx.scope, key, item.dataUrl)
                    item.dataUrl
                } else {
                    captureHelper.resultFirstError(result.logs)?.let { ctx.firstError.compareAndSet(null, it) }
                    null
                }
            }
        }
    }.await()

    private suspend fun applyOverlays(ctx: VisionBatchContext, imageId: String, blocks: List<ImageOverlayBlockDto>) {
        geckoEngine.requestTabCommand("applyImageOverlays", ctx.tab.id, timeoutMs = OVERLAY_TIMEOUT_MS) {
            put("documentId", ctx.documentId)
            put("documentUrl", ctx.documentUrl)
            put("results", JSONArray(RustBridge.json.encodeToString(listOf(ImageOverlayItemResultDto(imageId, blocks)))))
        }
    }

    private fun reportStage(ctx: VisionBatchContext, desc: LegacyImageDesc, stage: ImageTranslationStage, progress: Int, detail: String) {
        captureHelper.emitImageStatuses(
            ctx.tab, ctx.documentId, ctx.documentUrl,
            listOf(ImageTranslationStatus(desc.id, desc.src, stage, progress, detail, desc.index + 1, ctx.totalDescriptors)),
        )
    }

    private fun recordDone(
        ctx: VisionBatchContext,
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
        const val MAX_PARALLEL_AI = 10
        const val MIN_INFLIGHT = 3
        const val MAX_CAPTURE_WORKERS = 4
        const val CAPTURE_PCT = 22
        const val CHECK_CACHE_PCT = 32
        const val OVERLAY_TRANSLATE_PCT = 65
        const val REDRAW_COMPOSE_PCT = 68
        const val CACHE_APPLY_PCT = 94
        const val APPLY_PCT = 95
        const val FULL_PCT = 100
        const val OVERLAY_TIMEOUT_MS = 4500L
        const val SWAP_TIMEOUT_MS = 6000L
    }
}
