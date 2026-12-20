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
private data class LocalTranslationBlock(
    val id: String,
    val source: TranslationSourceRef,
    val imageGroup: String?,
    val region: NormalizedRect?,
    val partSizes: List<Long>,
)

private const val MAX_LLM_PARALLEL_REQUESTS = 16
private const val MAX_ML_KIT_PARALLEL_REQUESTS = 3
private const val MAX_LLM_ATTEMPTS = 2
private const val LLM_RETRY_DELAY_MS = 500L
private const val LLM_BATCH_TIMEOUT_MS = 60_000
private const val FIRST_VIEWPORT_BATCH_LIMIT = 6

data class TranslationReply(
    val blocks: List<TranslatedBlockResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val cacheHits: Int = 0,
    val allFromCache: Boolean = false,
)

private data class PreparedTranslationBatch(
    val index: Int,
    val group: List<TranslationPiece>,
    val source: List<TranslationBlock>,
    val normalized: List<TranslationBlock>,
    val cacheKey: String,
    val cached: List<String>?,
)

private class TranslationBatchAccumulator(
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

class TranslationEngine(
    private val cache: PageTranslationCache,
    private val models: TranslationModelStore? = null,
    private val llmBatchExecutor: suspend (String) -> TextTranslationBatchResponseDto = RustBridge::translateBatch,
) {
    suspend fun translate(
        blocks: List<TranslationBlock>,
        target: String,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        scope: PageTranslationCache.PageKey,
        modelJson: String? = null,
        useCache: Boolean = true,
        storeCache: Boolean = useCache,
        maxParallelRequests: Int = 4,
        onBatch: suspend (List<TranslatedBlockResultDto>) -> Unit = {},
        onLogs: (List<AiRequestTelemetryDto>) -> Unit = {},
        onProgress: (TranslationBatchProgress) -> Unit = {},
    ): TranslationReply {
        if (blocks.isEmpty()) return TranslationReply()
        validateInputs(blocks, kind, settings, modelJson)
        val batches = boundedTranslationBatches(
            blocks = blocks,
            configuredLimit = settings.batchItems,
            compactForParallelLlm = kind == TranslationEngineKind.LLM && settings.batchItems <= 0,
        )
        val modelElement = parseModelElement(kind, modelJson)
        val identity = buildCacheIdentity(kind, target, settings, modelElement)
        val preparedBatches = prepareBatches(batches, settings, scope, identity, useCache)
        val accumulator = TranslationBatchAccumulator(batches, preparedBatches.size, blocks.size, onBatch, onProgress)
        for (item in preparedBatches) {
            currentCoroutineContext().ensureActive()
            item.cached?.let { accumulator.commitGroup(item.group, it, fromCache = true) }
        }
        val uncachedBatches = preparedBatches.filter { it.cached == null }
        if (uncachedBatches.isEmpty()) return accumulator.buildReply()

        accumulator.emitInitialProgress()
        val concurrency = resolveConcurrency(kind, maxParallelRequests)
        val semaphore = Semaphore(concurrency)
        val runBatch: suspend (PreparedTranslationBatch) -> Unit = { item ->
            runSingleUncachedBatch(
                item = item,
                target = target,
                kind = kind,
                settings = settings,
                scope = scope,
                modelElement = modelElement,
                storeCache = storeCache,
                semaphore = semaphore,
                accumulator = accumulator,
                onLogs = onLogs,
            )
        }
        if (concurrency <= 1 || uncachedBatches.size == 1) {
            uncachedBatches.forEach { runBatch(it) }
        } else {
            coroutineScope { uncachedBatches.map { item -> async(Dispatchers.IO) { runBatch(item) } }.awaitAll() }
        }
        return accumulator.buildReply()
    }

    private fun validateInputs(
        blocks: List<TranslationBlock>,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        modelJson: String?,
    ) {
        check(blocks.map { it.id }.toSet().size == blocks.size) {
            mlStr(R.string.ml_eng_dup_ids, "Translation blocks contain duplicate IDs")
        }
        check(kind != TranslationEngineKind.LEGACY) {
            mlStr(R.string.ml_eng_pick_engine, "Select a translation core engine")
        }
        if (kind == TranslationEngineKind.LLM) {
            check(!settings.offlineOnly) {
                mlStr(R.string.ml_eng_offline_local_only, "In offline mode, select a local translation engine")
            }
            checkNotNull(modelJson) { mlStr(R.string.ml_eng_add_llm, "Add an LLM under AI Models") }
        }
    }

    private fun parseModelElement(kind: TranslationEngineKind, modelJson: String?): JsonObject? =
        if (kind == TranslationEngineKind.LLM) RustBridge.json.parseToJsonElement(checkNotNull(modelJson)) as JsonObject else null

    private fun buildCacheIdentity(
        kind: TranslationEngineKind,
        target: String,
        settings: TranslationSettings,
        modelElement: JsonObject?,
    ): List<String> {
        val packIdentity = resolvePackIdentity(kind, target, settings)
        fun JsonObject.str(field: String): String = (this[field] as? JsonPrimitive)?.content.orEmpty()
        return computeCacheIdentity(
            kind = kind,
            packIdentity = packIdentity,
            target = target,
            settings = settings,
            modelId = modelElement?.str("id").orEmpty(),
            modelName = modelElement?.str("modelName").orEmpty(),
            baseUrl = modelElement?.str("baseUrl").orEmpty(),
            preferredSubProvider = modelElement?.str("preferredSubProvider").orEmpty(),
        )
    }

    private fun resolvePackIdentity(
        kind: TranslationEngineKind,
        target: String,
        settings: TranslationSettings,
    ): String = when (kind) {
        TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB -> {
            val targetBase = target.substringBefore('-')
            checkNotNull(models).packages.firstOrNull { pack ->
                when (kind) {
                    TranslationEngineKind.NLLB -> pack.runtime == "nllb"
                    TranslationEngineKind.MARIAN ->
                        pack.runtime in setOf("tflite", "marian") && pack.id == settings.modelId && pack.target == targetBase
                    else -> false
                }
            }?.let { "${it.id}@${it.revision}" }.orEmpty()
        }
        TranslationEngineKind.HY_MT2 -> "hy-mt2-1.8b-q4"
        else -> ""
    }

    private suspend fun prepareBatches(
        batches: List<List<TranslationPiece>>,
        settings: TranslationSettings,
        scope: PageTranslationCache.PageKey,
        identity: List<String>,
        useCache: Boolean,
    ): List<PreparedTranslationBatch> = batches.mapIndexed { batchIdx, group ->
        currentCoroutineContext().ensureActive()
        val source = group.map { piece ->
            piece.block.copy(sourceLanguage = settings.sourceLanguage.ifBlank { piece.block.sourceLanguage })
        }
        // Stable result identity across tabs and DOM generations while retaining image grouping.
        val imageIds = mutableMapOf<String, Int>()
        val normalized = source.mapIndexed { index, block ->
            block.copy(
                id = index.toString(),
                imageGroup = block.imageGroup?.let { id -> imageIds.getOrPut(id) { imageIds.size }.toString() },
            )
        }
        val key = RustBridge.json.encodeToString(identity) + RustBridge.json.encodeToString(normalized)
        val cached = if (useCache) {
            cache.lookupBatch(scope, key)?.takeIf { it.size == source.size && it.none(String::isBlank) }
        } else {
            null
        }
        PreparedTranslationBatch(batchIdx, group, source, normalized, key, cached)
    }

    private fun resolveConcurrency(kind: TranslationEngineKind, maxParallelRequests: Int): Int = when (kind) {
        TranslationEngineKind.LLM -> maxParallelRequests.coerceIn(1, MAX_LLM_PARALLEL_REQUESTS)
        TranslationEngineKind.ML_KIT -> maxParallelRequests.coerceIn(1, MAX_ML_KIT_PARALLEL_REQUESTS)
        TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB, TranslationEngineKind.HY_MT2,
        TranslationEngineKind.LEGACY -> 1
    }

    private suspend fun runSingleUncachedBatch(
        item: PreparedTranslationBatch,
        target: String,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        scope: PageTranslationCache.PageKey,
        modelElement: JsonObject?,
        storeCache: Boolean,
        semaphore: Semaphore,
        accumulator: TranslationBatchAccumulator,
        onLogs: (List<AiRequestTelemetryDto>) -> Unit,
    ) {
        semaphore.withPermit {
            currentCoroutineContext().ensureActive()
            accumulator.workerStarted()
            try {
                val rawFresh = executeBatchInference(item, target, kind, settings, modelElement, accumulator, onLogs)
                currentCoroutineContext().ensureActive()
                val fresh = if (kind != TranslationEngineKind.LLM && rawFresh.size == item.source.size) {
                    rawFresh.mapIndexed { idx, txt -> txt.ifBlank { item.source[idx].text } }
                } else {
                    rawFresh
                }
                check(fresh.size == item.source.size && fresh.none(String::isBlank)) {
                    mlStr(R.string.ml_eng_incomplete_batch, "Received incomplete translation batch")
                }
                if (storeCache) cache.storeBatch(scope, item.cacheKey, fresh)
                accumulator.commitGroup(item.group, fresh, fromCache = false)
            } finally {
                accumulator.workerFinished()
            }
        }
    }

    private suspend fun executeBatchInference(
        item: PreparedTranslationBatch,
        target: String,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        modelElement: JsonObject?,
        accumulator: TranslationBatchAccumulator,
        onLogs: (List<AiRequestTelemetryDto>) -> Unit,
    ): List<String> = when (kind) {
        TranslationEngineKind.ML_KIT -> translateMlKitWithFallback(item.source, target)
        TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB -> {
            OfflineMlRuntimePool.withTranslator(checkNotNull(models), kind, settings.modelId, target) { translator ->
                translator.translate(item.source, target, settings.sourceLanguage)
            }
        }
        TranslationEngineKind.HY_MT2 -> {
            val gguf = checkNotNull(models?.installedHyMt2ModelFile()) {
                mlStr(R.string.ml_eng_dl_hymt2, "Download Hy-MT2-1.8B GGUF under Models")
            }
            LocalSlmTranslator.translateWithHyMt2(item.source, target, gguf)
        }
        TranslationEngineKind.LLM ->
            translateLlmBatchWithRetry(item, target, settings, checkNotNull(modelElement), accumulator, onLogs)
        TranslationEngineKind.LEGACY -> error(mlStr(R.string.ml_eng_pick_engine, "Select a translation core engine"))
    }

    private suspend fun translateLlmBatchWithRetry(
        item: PreparedTranslationBatch,
        target: String,
        settings: TranslationSettings,
        modelElement: JsonObject,
        accumulator: TranslationBatchAccumulator,
        onLogs: (List<AiRequestTelemetryDto>) -> Unit,
    ): List<String> {
        var attempt = 0
        var lastError: String? = null
        var translatedTexts: List<String>? = null
        val itemsEl = RustBridge.json.parseToJsonElement(RustBridge.json.encodeToString(item.normalized))
        while (attempt < MAX_LLM_ATTEMPTS && translatedTexts == null) {
            currentCoroutineContext().ensureActive()
            val reqJson = buildJsonObject {
                put("batchId", UUID.randomUUID().toString())
                put("targetLanguage", target)
                put("items", itemsEl)
                put("model", modelElement)
                put("structuredOutput", settings.structuredOutput)
                put("outputTokens", BATCH_OUTPUT_TOKENS)
                put("timeoutMs", LLM_BATCH_TIMEOUT_MS)
            }.toString()
            val response = llmBatchExecutor(reqJson)
            if (response.logs.isNotEmpty()) {
                accumulator.appendLogs(response.logs)
                onLogs(response.logs)
            }
            if (response.error == null) {
                val byId = response.blocks.associateBy { it.id }
                val mapped = item.normalized.map { byId[it.id]?.translatedText.orEmpty() }
                if (mapped.size == item.source.size && mapped.none(String::isBlank)) {
                    translatedTexts = mapped
                } else {
                    lastError = mlStr(R.string.ml_eng_incomplete_batch, "Received incomplete translation batch")
                }
            } else {
                lastError = response.error
            }
            attempt++
            if (translatedTexts == null && attempt < MAX_LLM_ATTEMPTS) delay(LLM_RETRY_DELAY_MS)
        }
        return checkNotNull(translatedTexts) {
            lastError ?: mlStr(R.string.ml_eng_batch_err, "Batch translation error")
        }
    }

    private suspend fun translateMlKitWithFallback(
        source: List<TranslationBlock>,
        target: String,
    ): List<String> = runCatching {
        MlKitTranslation.translate(source, target)
    }.getOrElse { err ->
        if (err is kotlinx.coroutines.CancellationException) throw err
        if (source.size <= 1) {
            // Do not fail a whole comic/page batch on a single unrecognized OCR symbol like "!!!"
            val single = source.singleOrNull()
            if (single != null && single.text.none(Char::isLetter)) listOf(single.text) else throw err
        } else {
            source.map { block ->
                runCatching {
                    MlKitTranslation.translate(listOf(block), target).firstOrNull()?.takeIf { it.isNotBlank() } ?: block.text
                }.getOrElse { singleErr ->
                    if (singleErr is kotlinx.coroutines.CancellationException) throw singleErr
                    if (block.text.none(Char::isLetter)) block.text else throw singleErr
                }
            }
        }
    }

    companion object {
        fun computeCacheIdentity(
            kind: TranslationEngineKind,
            packIdentity: String,
            target: String,
            settings: TranslationSettings,
            model: JSONObject? = null,
        ): List<String> = computeCacheIdentity(
            kind = kind,
            packIdentity = packIdentity,
            target = target,
            settings = settings,
            modelId = model?.optString("id").orEmpty(),
            modelName = model?.optString("modelName").orEmpty(),
            baseUrl = model?.optString("baseUrl").orEmpty(),
            preferredSubProvider = model?.optString("preferredSubProvider").orEmpty(),
        )

        fun computeCacheIdentity(
            kind: TranslationEngineKind,
            packIdentity: String,
            target: String,
            settings: TranslationSettings,
            modelId: String = "",
            modelName: String = "",
            baseUrl: String = "",
            preferredSubProvider: String = "",
        ): List<String> = listOf(
            kind.name,
            packIdentity,
            target,
            settings.sourceLanguage,
            if (kind == TranslationEngineKind.LLM) modelId else "",
            if (kind == TranslationEngineKind.LLM) modelName else "",
            if (kind == TranslationEngineKind.LLM) baseUrl else "",
            if (kind == TranslationEngineKind.LLM) preferredSubProvider else "",
            if (kind == TranslationEngineKind.LLM) settings.structuredOutput.toString() else "false",
            "translation-prompt-1",
        )
    }
}

private const val BATCH_INPUT_BYTES = 7_000
private const val LLM_PARALLEL_BATCH_INPUT_BYTES = 2_400
private const val BATCH_OUTPUT_TOKENS = 4_096
private const val MAX_BLOCKS = 32
private const val LLM_PARALLEL_MAX_BLOCKS = 10

data class TranslationPiece(
    val originalId: String,
    val block: TranslationBlock,
    val partIndex: Int = 0,
)

fun boundedTranslationBatches(
    blocks: List<TranslationBlock>,
    configuredLimit: Int = 0,
    compactForParallelLlm: Boolean = false,
): List<List<TranslationPiece>> {
    val maxBlocks = when {
        configuredLimit > 0 -> configuredLimit.coerceAtMost(MAX_BLOCKS)
        compactForParallelLlm -> LLM_PARALLEL_MAX_BLOCKS
        else -> MAX_BLOCKS
    }
    val budgetBytes = if (compactForParallelLlm && configuredLimit <= 0) {
        LLM_PARALLEL_BATCH_INPUT_BYTES
    } else {
        BATCH_INPUT_BYTES
    }
    val pieces = mutableListOf<TranslationPiece>()
    val pieceCosts = mutableListOf<Long>()
    val model = blocks.map { block ->
        val parts = splitLongBlock(block.text, maxBytes = budgetBytes)
        val sizes = parts.mapIndexed { idx, part ->
            pieces.add(TranslationPiece(block.id, block.copy(text = part), partIndex = idx))
            (part.encodeToByteArray().size.toLong() + 96L).also { pieceCosts.add(it) }
        }
        val defaultKind = if (block.imageGroup == null) TranslationSourceKind.SELECTION else TranslationSourceKind.RASTER
        LocalTranslationBlock(block.id, block.source ?: TranslationSourceRef("local", "window", defaultKind,
            block.imageGroup ?: block.id), block.imageGroup, block.region, sizes)
    }
    val ends = if (RustBridge.isNativeLoaded) {
        RustBridge.planTranslationDocument(RustBridge.json.encodeToString(model), budgetBytes.toLong(), maxBlocks)
    } else {
        partitionWindowFallback(pieceCosts.toLongArray(), budgetBytes.toLong(), maxBlocks)
    }
    val rawBatches = partitionRanges(ends).map { pieces.subList(it.first, it.last + 1) }
    // For parallel LLM mode with many blocks, make the very first viewport batch extra snappy (<= 6 items)
    // so visible text paints in ~1-2s while the remaining parallel batches complete simultaneously!
    if (compactForParallelLlm && rawBatches.size >= 2 && rawBatches[0].size > FIRST_VIEWPORT_BATCH_LIMIT) {
        val first = rawBatches[0]
        return listOf(
            first.subList(0, FIRST_VIEWPORT_BATCH_LIMIT),
            first.subList(FIRST_VIEWPORT_BATCH_LIMIT, first.size),
        ) + rawBatches.drop(1)
    }
    return rawBatches
}

fun translationWindows(costs: LongArray, budget: Long, maxItems: Int): List<IntRange> {
    val ends = if (RustBridge.isNativeLoaded) {
        RustBridge.partitionTranslationWindow(costs, budget, maxItems)
    } else {
        partitionWindowFallback(costs, budget, maxItems)
    }
    return partitionRanges(ends)
}

fun partitionWindowFallback(costs: LongArray, budget: Long, maxItems: Int): IntArray {
    val safeBudget = budget.coerceAtLeast(1L)
    val safeMax = maxItems.coerceAtLeast(1)
    val ends = mutableListOf<Int>()
    var start = 0
    var used = 0L
    for (index in costs.indices) {
        val cost = costs[index].coerceIn(1L, safeBudget)
        if (index > start && (index - start >= safeMax || cost > safeBudget - used)) {
            ends.add(index)
            start = index
            used = 0L
        }
        used += cost
    }
    if (start < costs.size) ends.add(costs.size)
    return ends.toIntArray()
}

private fun partitionRanges(ends: IntArray): List<IntRange> {
    var start = 0
    return ends.map { end ->
        (start until end).also { start = end }
    }
}

private fun splitLongBlock(text: String, maxBytes: Int = BATCH_INPUT_BYTES): List<String> {
    val limit = (maxBytes - 96).coerceAtLeast(512)
    if (text.encodeToByteArray().size <= limit) return listOf(text)
    val lines = java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
    lines.setText(text)
    val pieces = mutableListOf<String>()
    var start = 0
    var previous = 0
    var cost = 0
    var next = lines.next()
    while (next != java.text.BreakIterator.DONE) {
        val added = text.substring(previous, next).encodeToByteArray().size
        if (added > limit) {
            if (previous > start) pieces += text.substring(start, previous).trim()
            appendOversizedSlice(text, previous, next, limit, pieces)
            start = next
            previous = next
            cost = 0
        } else {
            if (cost + added > limit) {
                pieces += text.substring(start, previous).trim()
                start = previous
                cost = 0
            }
            cost += added
            previous = next
        }
        next = lines.next()
    }
    if (start < text.length) pieces += text.substring(start).trim()
    return pieces.filter(String::isNotBlank)
}

private fun appendOversizedSlice(
    text: String,
    from: Int,
    until: Int,
    limit: Int,
    pieces: MutableList<String>,
) {
    var chunkStart = from
    while (chunkStart < until) {
        var chunkEnd = (chunkStart + (limit / 3).coerceAtLeast(128)).coerceAtMost(until)
        while (chunkEnd > chunkStart + 1 && text.substring(chunkStart, chunkEnd).encodeToByteArray().size > limit) {
            chunkEnd -= ((chunkEnd - chunkStart) / 2).coerceAtLeast(1)
        }
        pieces += text.substring(chunkStart, chunkEnd).trim()
        chunkStart = chunkEnd
    }
}
