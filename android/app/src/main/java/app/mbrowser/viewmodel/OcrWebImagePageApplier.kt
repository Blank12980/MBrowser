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


internal object OcrWebImageConsts {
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

internal data class OcrImageJob(
    val index: Int,
    val imageId: String,
    val imageUrl: String,
    val isSvgOrBg: Boolean,
)

internal data class OcrBatchContext(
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

internal class OcrWebImagePageApplier(
    private val geckoEngine: MBrowserGeckoEngine,
    private val pageTranslationCache: PageTranslationCache,
    private val captureHelper: WebImageCaptureHelper,
    private val updateProgress: (BrowserTabState, Boolean, (TranslationProgressState) -> TranslationProgressState) -> Unit,
) {
    suspend fun applyCachedResult(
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
                OcrWebImageConsts.CACHE_APPLY_PCT,
                appStr(R.string.tr_applying_cached_overlays, "Applying cached overlays…"),
            )
            sendOverlays(ctx, capture?.imageId ?: job.imageId, capture?.sourceUrl ?: job.imageUrl, capture?.version, cachedOverlay)
            reportStage(
                ctx,
                job,
                ImageTranslationStage.DONE,
                OcrWebImageConsts.FULL_PCT,
                appStr(R.string.tr_cached_blocks_count, "Translated from cache (%1\$d blocks)", cachedOverlay.size),
            )
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", job.index + 1, ctx.totalJobs),
            )
        } else {
            reportStage(
                ctx,
                job,
                ImageTranslationStage.NO_TEXT,
                OcrWebImageConsts.FULL_PCT,
                appStr(R.string.tr_no_text_cached, "No text found (cache)"),
            )
            recordDone(ctx, fromCache = true, noText = true)
        }
        ctx.cached.incrementAndGet()
        ctx.processedAny.set(true)
        return true
    }

    suspend fun applyCachedRedraw(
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
            OcrWebImageConsts.CACHE_APPLY_PCT,
            appStr(R.string.tr_applying_cached_translation, "Applying cached translation…"),
        )
        val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = OcrWebImageConsts.SWAP_TIMEOUT_MS) {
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
            reportStage(
                ctx,
                job,
                ImageTranslationStage.DONE,
                OcrWebImageConsts.FULL_PCT,
                appStr(R.string.tr_translated_from_cache, "Translated from cache"),
            )
            recordDone(
                ctx,
                fromCache = true,
                detail = appStr(R.string.tr_photo_from_cache, "Photo %1\$d/%2\$d: cached", job.index + 1, ctx.totalJobs),
            )
            return true
        }
        return false
    }

    suspend fun composeAndSwap(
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
            OcrWebImageConsts.COMPOSE_PCT,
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
                OcrWebImageConsts.APPLY_PCT,
                appStr(R.string.tr_updating_page_image, "Updating image on page…"),
            )
            val swapped = geckoEngine.requestTabCommand("swapImageSrc", ctx.tab.id, timeoutMs = OcrWebImageConsts.SWAP_LONG_TIMEOUT_MS) {
                capture.message(this, showTranslated = true)
                put("dataUrl", dataUrl)
            }
            if (swapped?.optBoolean("ok") == true) {
                ctx.processedAny.set(true)
                reportStage(
                    ctx,
                    job,
                    ImageTranslationStage.DONE,
                    OcrWebImageConsts.FULL_PCT,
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

    suspend fun applyOverlays(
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
            OcrWebImageConsts.OVERLAY_APPLY_PCT,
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
            OcrWebImageConsts.FULL_PCT,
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
        geckoEngine.requestTabCommand("applyImageOverlays", ctx.tab.id, timeoutMs = OcrWebImageConsts.OVERLAY_TIMEOUT_MS) {
            put("documentId", ctx.documentId)
            put("documentUrl", ctx.documentUrl)
            put("results", arr)
        }
    }

    fun reportStage(ctx: OcrBatchContext, job: OcrImageJob, stage: ImageTranslationStage, progress: Int, detail: String) {
        captureHelper.emitImageStatuses(
            ctx.tab, ctx.documentId, ctx.documentUrl,
            listOf(ImageTranslationStatus(job.imageId, job.imageUrl, stage, progress, detail, job.index + 1, ctx.totalJobs)),
        )
    }

    fun recordDone(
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
}
