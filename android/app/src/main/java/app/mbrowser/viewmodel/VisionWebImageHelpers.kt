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

internal data class LegacyImageDesc(val index: Int, val id: String, val src: String, val alt: String)

internal data class VisionBatchContext(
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


internal object VisionWebImageConsts {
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

internal class VisionWebImageHelpers(
    private val captureHelper: WebImageCaptureHelper,
    private val updateProgress: (BrowserTabState, Boolean, (TranslationProgressState) -> TranslationProgressState) -> Unit,
) {
    fun emitQueuedLegacyStatuses(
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


    fun reportStage(ctx: VisionBatchContext, desc: LegacyImageDesc, stage: ImageTranslationStage, progress: Int, detail: String) {
        captureHelper.emitImageStatuses(
            ctx.tab, ctx.documentId, ctx.documentUrl,
            listOf(ImageTranslationStatus(desc.id, desc.src, stage, progress, detail, desc.index + 1, ctx.totalDescriptors)),
        )
    }

    fun recordDone(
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
}
