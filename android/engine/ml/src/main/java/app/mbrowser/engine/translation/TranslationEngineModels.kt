package app.mbrowser.engine.translation

import androidx.annotation.StringRes
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger


enum class TranslationStage(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    QUEUED(R.string.ml_stage_queued, "Translation queued"),
    EXTRACTING(R.string.ml_stage_extracting, "Reading page content"),
    OCR(R.string.ml_stage_ocr, "Recognizing text in images"),
    ANALYZING(R.string.ml_stage_analyzing, "Ordering recognized blocks"),
    TRANSLATING(R.string.ml_stage_translating, "Translating text"),
    COMPOSING(R.string.ml_stage_composing, "Applying translation"),
    WAITING(R.string.ml_stage_waiting, "Waiting for page content"),
    READY(R.string.ml_stage_ready, "Translation ready"),
    FAILED(R.string.ml_stage_failed, "Translation failed"),
    CANCELLED(R.string.ml_stage_cancelled, "Translation stopped");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

enum class ImageTranslationStage(
    val wire: String,
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
    val defaultProgress: Int,
    val stepIndex: Int,
) {
    QUEUED("queued", R.string.ml_img_stage_queued, "Queued for translation", 5, 0),
    CHECKING_CACHE("checking_cache", R.string.ml_img_stage_cache, "Checking cache", 12, 0),
    CAPTURING("capturing", R.string.ml_img_stage_capturing, "Loading image", 24, 1),
    OCR("ocr", R.string.ml_img_stage_ocr, "Recognizing text (OCR)", 44, 2),
    ANALYZING("analyzing", R.string.ml_img_stage_analyzing, "Analyzing text blocks", 56, 2),
    TRANSLATING("translating", R.string.ml_img_stage_translating, "Translating text", 72, 3),
    COMPOSING("composing", R.string.ml_img_stage_composing, "Rendering translated image", 88, 4),
    APPLYING("applying", R.string.ml_img_stage_applying, "Applying on page", 96, 4),
    DONE("done", R.string.ml_img_stage_done, "Image translated", 100, 5),
    NO_TEXT("no_text", R.string.ml_img_stage_no_text, "No text found in image", 100, 5),
    FAILED("failed", R.string.ml_img_stage_failed, "Translation failed", 0, -1);

    val label: String
        get() = mlStr(labelRes, fallbackLabel)

    val isInFlight: Boolean
        get() = this != DONE && this != NO_TEXT && this != FAILED
}

data class ImageTranslationStatus(
    val imageId: String,
    val imageUrl: String = "",
    val stage: ImageTranslationStage,
    val progress: Int = stage.defaultProgress,
    val detail: String = "",
    val queuePosition: Int = 0,
    val queueTotal: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class TranslationProgressState(
    val active: Boolean = false,
    val stage: TranslationStage = TranslationStage.QUEUED,
    val startedAtMs: Long = 0L,
    val engineLabel: String = "",
    val imageEngineLabel: String = "",
    val totalTextBlocks: Int = 0,
    val completedTextBlocks: Int = 0,
    val cachedTextBlocks: Int = 0,
    val totalTextBatches: Int = 0,
    val completedTextBatches: Int = 0,
    val activeTextWorkers: Int = 0,
    val totalImages: Int = 0,
    val completedImages: Int = 0,
    val cachedImages: Int = 0,
    val noTextImages: Int = 0,
    val failedImages: Int = 0,
    val activeImageWorkers: Int = 0,
    val inFlightImageProgressSum: Float = 0f,
    val currentDetail: String = "",
) {
    val processedImages: Int
        get() = (completedImages + noTextImages + failedImages).coerceAtMost(totalImages)

    val queuedImages: Int
        get() = (totalImages - processedImages - activeImageWorkers).coerceAtLeast(0)

    val textFraction: Float?
        get() = if (totalTextBlocks > 0) (completedTextBlocks.toFloat() / totalTextBlocks.toFloat()).coerceIn(0f, 1f) else null

    val imageFraction: Float?
        get() = if (totalImages > 0) {
            ((processedImages.toFloat() + inFlightImageProgressSum.coerceAtLeast(0f)) / totalImages.toFloat()).coerceIn(0f, 1f)
        } else null

    val overallFraction: Float?
        get() {
            if (stage == TranslationStage.READY) return 1f
            val hasText = totalTextBlocks > 0
            val hasImages = totalImages > 0
            if (!hasText && !hasImages) return null
            val textWeight = if (hasText) (totalTextBatches.coerceAtLeast(1) * 1.0f) else 0f
            val imageWeight = if (hasImages) (totalImages * 1.5f) else 0f
            val totalWeight = textWeight + imageWeight
            if (totalWeight <= 0f) return null
            val textPart = (textFraction ?: 0f) * textWeight
            val imgPart = (imageFraction ?: 0f) * imageWeight
            return ((textPart + imgPart) / totalWeight).coerceIn(0f, 1f)
        }

    val percent: Int
        get() = ((overallFraction ?: 0f) * 100f).toInt().coerceIn(0, 100)
}

data class TranslationBatchProgress(
    val totalBatches: Int,
    val completedBatches: Int,
    val totalBlocks: Int,
    val completedBlocks: Int,
    val cachedBlocks: Int,
    val activeWorkers: Int,
)

fun resolveEffectiveOcrForLanguage(
    settings: TranslationSettings,
    sourceLanguage: String,
    hasPaddle: Boolean = true,
): TranslationOcr {
    val base = settings.effectiveOcr()
    if (base != TranslationOcr.MANGA) return base
    val lang = sourceLanguage.trim().lowercase(java.util.Locale.ROOT).substringBefore('-')
    val isNonJapanese = lang.isNotBlank() && lang != "und" && lang != "ja" && lang != "jpn"
    return if (isNonJapanese) {
        if (hasPaddle) TranslationOcr.PADDLE else TranslationOcr.ML_KIT
    } else {
        base
    }
}

@Serializable
data class TranslationBlock(
    val id: String,
    val text: String,
    val sourceLanguage: String = "und",
    val kind: String = "paragraph",
    val imageGroup: String? = null,
    @Transient val source: TranslationSourceRef? = null,
    @Transient val region: NormalizedRect? = null,
)

@Serializable
enum class TranslationSourceKind {
    @SerialName("dom") DOM,
    @SerialName("pdf") PDF,
    @SerialName("raster") RASTER,
    @SerialName("epub") EPUB,
    @SerialName("docx") DOCX,
    @SerialName("selection") SELECTION,
}

@Serializable
data class TranslationSourceRef(
    val documentId: String,
    val pageId: String,
    val kind: TranslationSourceKind,
    val locator: String,
)

@Serializable
internal data class LocalTranslationBlock(
    val id: String,
    val source: TranslationSourceRef,
    val imageGroup: String?,
    val region: NormalizedRect?,
    val partSizes: List<Long>,
)

internal const val MAX_LLM_PARALLEL_REQUESTS = 16
internal const val MAX_ML_KIT_PARALLEL_REQUESTS = 3
internal const val MAX_LLM_ATTEMPTS = 2
internal const val LLM_RETRY_DELAY_MS = 500L
internal const val LLM_BATCH_TIMEOUT_MS = 60_000
internal const val FIRST_VIEWPORT_BATCH_LIMIT = 6

data class TranslationReply(
    val blocks: List<TranslatedBlockResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val cacheHits: Int = 0,
    val allFromCache: Boolean = false,
)

internal data class PreparedTranslationBatch(
    val index: Int,
    val group: List<TranslationPiece>,
    val source: List<TranslationBlock>,
    val normalized: List<TranslationBlock>,
    val cacheKey: String,
    val cached: List<String>?,
)

internal class TranslationBatchAccumulator(
    batches: List<List<TranslationPiece>>,
    private val totalBatches: Int,
    private val totalBlocks: Int,
    private val onBatch: suspend (List<TranslatedBlockResultDto>) -> Unit,
    private val onProgress: (TranslationBatchProgress) -> Unit,
) {
    private val pieceCounts = batches.flatten().groupingBy { it.originalId }.eachCount()
    private val remaining = pieceCounts.toMutableMap()
    private val partsById = mutableMapOf<String, Array<String?>>()
    private val stateLock = Mutex()
    private val results = mutableListOf<TranslatedBlockResultDto>()
    private val logs = mutableListOf<AiRequestTelemetryDto>()
    private val activeWorkers = AtomicInteger(0)
    private var completedBatches = 0
    private var completedBlocks = 0
    private var cachedBlocks = 0
    private var hits = 0

    suspend fun appendLogs(entries: List<AiRequestTelemetryDto>) {
        if (entries.isEmpty()) return
        stateLock.withLock { logs += entries }
    }

    suspend fun workerStarted() = emitWorkerProgress(activeWorkers.incrementAndGet())

    suspend fun workerFinished() = emitWorkerProgress(activeWorkers.decrementAndGet().coerceAtLeast(0))

    suspend fun emitInitialProgress() {
        onProgress(snapshotProgress(workers = 0))
    }

    suspend fun commitGroup(
        group: List<TranslationPiece>,
        translated: List<String>,
        fromCache: Boolean,
    ) {
        var newlyCompleted: List<TranslatedBlockResultDto> = emptyList()
        var progressSnapshot: TranslationBatchProgress? = null
        stateLock.withLock {
            if (fromCache) hits++
            newlyCompleted = collectCompletedBlocks(group, translated)
            results += newlyCompleted
            completedBatches++
            completedBlocks += newlyCompleted.size
            if (fromCache) cachedBlocks += newlyCompleted.size
            progressSnapshot = snapshotProgress(workers = activeWorkers.get())
        }
        if (newlyCompleted.isNotEmpty()) onBatch(newlyCompleted)
        progressSnapshot?.let(onProgress)
    }

    fun buildReply(): TranslationReply = TranslationReply(
        blocks = results,
        logs = logs,
        cacheHits = hits,
        allFromCache = hits > 0 && hits == totalBatches,
    )

    private fun collectCompletedBlocks(
        group: List<TranslationPiece>,
        translated: List<String>,
    ): List<TranslatedBlockResultDto> = buildList {
        group.zip(translated).forEach { (piece, text) ->
            val id = piece.originalId
            val totalParts = pieceCounts.getValue(id)
            val arr = partsById.getOrPut(id) { arrayOfNulls(totalParts) }
            arr[piece.partIndex.coerceIn(0, totalParts - 1)] = text
            val left = remaining.getValue(id) - 1
            remaining[id] = left
            if (left == 0) {
                add(TranslatedBlockResultDto(id, arr.filterNotNull().joinToString(" ").trim()))
                partsById.remove(id)
            }
        }
    }

    private suspend fun emitWorkerProgress(workersNow: Int) {
        val snapshot = stateLock.withLock { snapshotProgress(workers = workersNow) }
        onProgress(snapshot)
    }

    private fun snapshotProgress(workers: Int): TranslationBatchProgress = TranslationBatchProgress(
        totalBatches = totalBatches,
        completedBatches = completedBatches,
        totalBlocks = totalBlocks,
        completedBlocks = completedBlocks,
        cachedBlocks = cachedBlocks,
        activeWorkers = workers,
    )
}

