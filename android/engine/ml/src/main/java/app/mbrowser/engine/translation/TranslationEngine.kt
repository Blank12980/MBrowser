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
                val hadBlank = rawFresh.size == item.source.size &&
                    rawFresh.indices.any { rawFresh[it].isBlank() && item.source[it].text.isNotBlank() }
                val fresh = if (kind != TranslationEngineKind.LLM && rawFresh.size == item.source.size) {
                    rawFresh.mapIndexed { idx, txt -> txt.ifBlank { item.source[idx].text } }
                } else {
                    rawFresh
                }
                check(fresh.size == item.source.size && fresh.none(String::isBlank)) {
                    mlStr(R.string.ml_eng_incomplete_batch, "Received incomplete translation batch")
                }
                if (storeCache && !hadBlank) cache.storeBatch(scope, item.cacheKey, fresh)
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

