package app.mbrowser.engine.translation

import app.mbrowser.data.PageTranslationCache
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

enum class TranslationStage(val label: String) {
    QUEUED("Перевод в очереди"),
    EXTRACTING("Читаем содержимое страницы"),
    OCR("Распознаём текст на изображениях"),
    ANALYZING("Упорядочиваем распознанные блоки"),
    TRANSLATING("Переводим текст"),
    COMPOSING("Применяем перевод"),
    WAITING("Ждём содержимое страницы"),
    READY("Перевод готов"),
    FAILED("Ошибка перевода"),
    CANCELLED("Перевод остановлен"),
}

enum class ImageTranslationStage(
    val wire: String,
    val label: String,
    val defaultProgress: Int,
    val stepIndex: Int,
) {
    QUEUED("queued", "В очереди на перевод", 5, 0),
    CHECKING_CACHE("checking_cache", "Проверка кэша", 12, 0),
    CAPTURING("capturing", "Загрузка изображения", 24, 1),
    OCR("ocr", "Распознавание текста (OCR)", 44, 2),
    ANALYZING("analyzing", "Разбор текстовых блоков", 56, 2),
    TRANSLATING("translating", "Перевод текста", 72, 3),
    COMPOSING("composing", "Отрисовка перевода на фото", 88, 4),
    APPLYING("applying", "Применение на странице", 96, 4),
    DONE("done", "Изображение переведено", 100, 5),
    NO_TEXT("no_text", "Текст на изображении не найден", 100, 5),
    FAILED("failed", "Не удалось перевести", 0, -1);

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

internal data class TranslationBatchProgress(
    val totalBatches: Int,
    val completedBatches: Int,
    val totalBlocks: Int,
    val completedBlocks: Int,
    val cachedBlocks: Int,
    val activeWorkers: Int,
)

@Serializable
enum class TranslationPipelineMode(val label: String, val shortLabel: String, val subtitle: String) {
    HYBRID(
        label = "Гибридный (основной)",
        shortLabel = "Гибрид",
        subtitle = "Локальная разметка и очистка + быстрый потоковый ИИ · авто-офлайн при сбое",
    ),
    OFFLINE(
        label = "Офлайн-каскад (на устройстве)",
        shortLabel = "Офлайн",
        subtitle = "Без сети: мгновенный черновик + фоновая полировка Hy-MT2 со словарём серии",
    ),
    CUSTOM(
        label = "Ручная настройка",
        shortLabel = "Свой",
        subtitle = "Отдельный выбор движков, OCR и ретуши для каждой операции",
    ),
}

@Serializable
enum class TranslationEngineKind(val label: String) {
    LEGACY("Действующий режим"),
    ML_KIT("Google ML Kit"),
    MARIAN("MarianMT / OPUS-MT"),
    NLLB("NLLB-200"),
    HY_MT2("Hy-MT2-1.8B · локальная SLM"),
    LLM("LLM · пакетный перевод"),
}

@Serializable
enum class TranslationOcr(val label: String) {
    PADDLE("PaddleOCR"),
    PADDLE_TINY("PP-OCRv6 Tiny · быстрый"),
    TESSERACT("Tesseract"),
    ML_KIT("Google ML Kit OCR"),
    MANGA("Manga OCR"),
    PADDLE_VL("PaddleOCR-VL"),
}

@Serializable
enum class TranslationRetouch(val label: String) {
    AUTO("Авто"),
    OVERLAY("Наложение"),
    FILL("Однотонная заливка"),
    TELEA("OpenCV Telea"),
    NAVIER_STOKES("OpenCV Navier–Stokes"),
    MIGAN("MI-GAN · быстрая нейро-очистка"),
    LAMA("LaMa"),
}

@Serializable
enum class TranslationComposition(val label: String) {
    PAGE_MODE("По режиму страницы"),
    OVERLAY("Слой поверх изображения"),
    BITMAP("Текст внутри изображения"),
}

@Serializable
enum class ComicSoundEffects(val label: String) {
    KEEP_ORIGINAL("Оставлять оригинал"),
    TRANSLATE("Переводить на месте"),
    SUBTITLE("Добавлять подпись"),
}

@Serializable
enum class TranslationContentProfile(val label: String) {
    WEB("Веб"),
    BOOKS("Книги"),
    DOCUMENTS("Документы"),
    COMICS("Манга"),
    MANHWA("Манхва"),
}

@Serializable
data class TranslationSettings(
    val nativeEngine: TranslationEngineKind = TranslationEngineKind.LEGACY,
    val imageEngine: TranslationEngineKind = TranslationEngineKind.LEGACY,
    val sourceLanguage: String = "",
    val modelId: String = "",
    val imageModelId: String = "",
    val imageLlmModelId: String = "",
    val paddleRecPackageId: String = "",
    val offlineOnly: Boolean = false,
    val mlKitWifiOnly: Boolean = true,
    val structuredOutput: Boolean = false,
    val batchItems: Int = 0,
    val ocr: TranslationOcr = TranslationOcr.PADDLE,
    val comicDetector: Boolean = false,
    val comicSoundEffects: ComicSoundEffects = ComicSoundEffects.KEEP_ORIGINAL,
    val retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    val composition: TranslationComposition = TranslationComposition.PAGE_MODE,
    val paddleVlEndpoint: String = "",
    val contentProfile: TranslationContentProfile = TranslationContentProfile.WEB,
    val pipelineMode: TranslationPipelineMode = TranslationPipelineMode.HYBRID,
    val dualGearPolish: Boolean = true,
    val useSeriesGlossary: Boolean = true,
) {
    fun effectivePipelineMode(): TranslationPipelineMode = when {
        offlineOnly && pipelineMode == TranslationPipelineMode.HYBRID -> TranslationPipelineMode.OFFLINE
        else -> pipelineMode
    }

    fun engine(images: Boolean): TranslationEngineKind {
        val selected = if (images) imageEngine else nativeEngine
        if (offlineOnly && (selected == TranslationEngineKind.LEGACY || selected == TranslationEngineKind.LLM)) {
            return if (effectiveMarianModelId(images).isNotBlank()) TranslationEngineKind.MARIAN
            else TranslationEngineKind.ML_KIT
        }
        return selected
    }

    fun effectiveOcr(): TranslationOcr =
        if (offlineOnly && ocr == TranslationOcr.PADDLE_VL) TranslationOcr.PADDLE else ocr

    fun effectiveMarianModelId(images: Boolean): String =
        if (images && imageModelId.isNotBlank()) imageModelId else modelId

    fun effectivePaddleRecPack(): String = paddleRecPackageId.ifBlank {
        when (sourceLanguage.substringBefore('-')) {
            "ko" -> "paddle-v5-ko"
            "ru" -> "paddle-v5-cyrillic"
            else -> if (ocr == TranslationOcr.PADDLE_TINY) "paddle-v6-tiny-rec" else "paddle-v6-rec"
        }
    }

    fun withProfile(profile: TranslationContentProfile): TranslationSettings {
        val common = copy(
            nativeEngine = TranslationEngineKind.ML_KIT,
            imageEngine = TranslationEngineKind.ML_KIT,
            sourceLanguage = "",
            paddleRecPackageId = "",
            ocr = TranslationOcr.PADDLE,
            retouch = TranslationRetouch.AUTO,
            comicDetector = false,
            contentProfile = profile,
        )
        return when (profile) {
            TranslationContentProfile.WEB, TranslationContentProfile.BOOKS -> common
            TranslationContentProfile.DOCUMENTS -> common.copy(retouch = TranslationRetouch.FILL)
            TranslationContentProfile.COMICS -> common.copy(
                sourceLanguage = "ja", ocr = TranslationOcr.MANGA, retouch = TranslationRetouch.FILL, comicDetector = true,
            )
            TranslationContentProfile.MANHWA -> common.copy(sourceLanguage = "ko", retouch = TranslationRetouch.FILL, comicDetector = true)
        }
    }
}

internal fun resolveEffectiveOcrForLanguage(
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
internal data class TranslationBlock(
    val id: String,
    val text: String,
    val sourceLanguage: String = "und",
    val kind: String = "paragraph",
    val imageGroup: String? = null,
    @Transient val source: TranslationSourceRef? = null,
    @Transient val region: NormalizedRect? = null,
)

@Serializable
internal enum class TranslationSourceKind {
    @SerialName("dom") DOM,
    @SerialName("pdf") PDF,
    @SerialName("raster") RASTER,
    @SerialName("epub") EPUB,
    @SerialName("docx") DOCX,
    @SerialName("selection") SELECTION,
}

@Serializable
internal data class TranslationSourceRef(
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

internal data class TranslationReply(
    val blocks: List<TranslatedBlockResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val cacheHits: Int = 0,
)

internal class TranslationEngine(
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
        maxParallelRequests: Int = 4,
        onBatch: suspend (List<TranslatedBlockResultDto>) -> Unit = {},
        onLogs: (List<AiRequestTelemetryDto>) -> Unit = {},
        onProgress: (TranslationBatchProgress) -> Unit = {},
    ): TranslationReply {
        if (blocks.isEmpty()) return TranslationReply()
        check(blocks.map { it.id }.toSet().size == blocks.size) { "Блоки перевода имеют повторяющиеся ID" }
        check(kind != TranslationEngineKind.LEGACY) { "Выберите движок ядра перевода" }
        if (kind == TranslationEngineKind.LLM) {
            check(!settings.offlineOnly) { "В офлайн-режиме выберите локальный движок перевода" }
            checkNotNull(modelJson) { "Добавьте LLM в разделе «Модели ИИ»" }
        }
        val batches = boundedTranslationBatches(
            blocks = blocks,
            configuredLimit = settings.batchItems,
            compactForParallelLlm = kind == TranslationEngineKind.LLM && settings.batchItems <= 0,
        )
        val modelElement = if (kind == TranslationEngineKind.LLM) {
            RustBridge.json.parseToJsonElement(checkNotNull(modelJson)) as JsonObject
        } else null
        val packIdentity = when (kind) {
            TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB -> {
                checkNotNull(models).packages.firstOrNull {
                    when (kind) {
                        TranslationEngineKind.NLLB -> it.runtime == "nllb"
                        TranslationEngineKind.MARIAN -> it.runtime in setOf("tflite", "marian") &&
                            it.id == settings.modelId && it.target == target.substringBefore('-')
                        else -> false
                    }
                }?.let { "${it.id}@${it.revision}" }.orEmpty()
            }
            TranslationEngineKind.HY_MT2 -> "hy-mt2-1.8b-q4"
            else -> ""
        }
        fun JsonObject.str(field: String): String = (this[field] as? JsonPrimitive)?.content.orEmpty()
        val identity = computeCacheIdentity(
            kind = kind,
            packIdentity = packIdentity,
            target = target,
            settings = settings,
            modelId = modelElement?.str("id").orEmpty(),
            modelName = modelElement?.str("modelName").orEmpty(),
            baseUrl = modelElement?.str("baseUrl").orEmpty(),
            preferredSubProvider = modelElement?.str("preferredSubProvider").orEmpty(),
        )

        data class PreparedBatch(
            val index: Int,
            val group: List<TranslationPiece>,
            val source: List<TranslationBlock>,
            val normalized: List<TranslationBlock>,
            val cacheKey: String,
            val cached: List<String>?,
        )

        val preparedBatches = batches.mapIndexed { batchIdx, group ->
            currentCoroutineContext().ensureActive()
            val source = group.map { piece ->
                piece.block.copy(sourceLanguage = settings.sourceLanguage.ifBlank { piece.block.sourceLanguage })
            }
            // Stable result identity across tabs and DOM generations while retaining image grouping.
            val imageIds = mutableMapOf<String, Int>()
            val normalized = source.mapIndexed { index, block ->
                block.copy(id = index.toString(), imageGroup = block.imageGroup?.let { id ->
                    imageIds.getOrPut(id) { imageIds.size }.toString()
                })
            }
            val key = RustBridge.json.encodeToString(identity) + RustBridge.json.encodeToString(normalized)
            val cached = if (useCache) cache.lookupBatch(scope, key)
                ?.takeIf { it.size == source.size && it.none(String::isBlank) } else null
            PreparedBatch(batchIdx, group, source, normalized, key, cached)
        }

        val totalBatches = preparedBatches.size
        val totalBlocks = blocks.size
        val pieceCounts = batches.flatten().groupingBy { it.originalId }.eachCount()
        val remaining = pieceCounts.toMutableMap()
        val partsById = mutableMapOf<String, Array<String?>>()
        val results = mutableListOf<TranslatedBlockResultDto>()
        val logs = mutableListOf<AiRequestTelemetryDto>()
        val stateLock = Mutex()
        val activeWorkers = AtomicInteger(0)
        var completedBatches = 0
        var completedBlocks = 0
        var cachedBlocks = 0
        var hits = 0

        suspend fun commitTranslatedGroup(
            group: List<TranslationPiece>,
            translated: List<String>,
            fromCache: Boolean,
        ) {
            var newlyCompleted: List<TranslatedBlockResultDto> = emptyList()
            var progressSnapshot: TranslationBatchProgress? = null
            stateLock.withLock {
                if (fromCache) hits++
                newlyCompleted = buildList {
                    group.zip(translated).forEach { (piece, text) ->
                        val id = piece.originalId
                        val totalParts = pieceCounts.getValue(id)
                        val arr = partsById.getOrPut(id) { arrayOfNulls(totalParts) }
                        arr[piece.partIndex.coerceIn(0, totalParts - 1)] = text
                        val left = remaining.getValue(id) - 1
                        remaining[id] = left
                        if (left == 0) {
                            val stitched = arr.filterNotNull().joinToString(" ").trim()
                            add(TranslatedBlockResultDto(id, stitched))
                            partsById.remove(id)
                        }
                    }
                }
                results += newlyCompleted
                completedBatches++
                completedBlocks += newlyCompleted.size
                if (fromCache) cachedBlocks += newlyCompleted.size
                progressSnapshot = TranslationBatchProgress(
                    totalBatches = totalBatches,
                    completedBatches = completedBatches,
                    totalBlocks = totalBlocks,
                    completedBlocks = completedBlocks,
                    cachedBlocks = cachedBlocks,
                    activeWorkers = activeWorkers.get(),
                )
            }
            if (newlyCompleted.isNotEmpty()) onBatch(newlyCompleted)
            progressSnapshot?.let(onProgress)
        }

        // Pass 1: flush every cached batch immediately BEFORE waiting on any network/model call!
        val cachedBatches = preparedBatches.filter { it.cached != null }
        val uncachedBatches = preparedBatches.filter { it.cached == null }
        for (item in cachedBatches) {
            currentCoroutineContext().ensureActive()
            commitTranslatedGroup(item.group, checkNotNull(item.cached), fromCache = true)
        }

        if (uncachedBatches.isEmpty()) {
            return TranslationReply(results, logs, hits)
        }

        // Emit initial progress before dispatching network/ML work
        onProgress(
            TranslationBatchProgress(
                totalBatches = totalBatches,
                completedBatches = completedBatches,
                totalBlocks = totalBlocks,
                completedBlocks = completedBlocks,
                cachedBlocks = cachedBlocks,
                activeWorkers = 0,
            )
        )

        val concurrency = when (kind) {
            TranslationEngineKind.LLM -> maxParallelRequests.coerceIn(1, 16)
            TranslationEngineKind.ML_KIT -> maxParallelRequests.coerceIn(1, 3)
            TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB, TranslationEngineKind.HY_MT2 -> 1
            TranslationEngineKind.LEGACY -> 1
        }
        val semaphore = Semaphore(concurrency)

        suspend fun runSingleUncachedBatch(item: PreparedBatch) {
            semaphore.withPermit {
                currentCoroutineContext().ensureActive()
                val workersNow = activeWorkers.incrementAndGet()
                stateLock.withLock {
                    onProgress(
                        TranslationBatchProgress(
                            totalBatches = totalBatches,
                            completedBatches = completedBatches,
                            totalBlocks = totalBlocks,
                            completedBlocks = completedBlocks,
                            cachedBlocks = cachedBlocks,
                            activeWorkers = workersNow,
                        )
                    )
                }
                try {
                    val rawFresh = when (kind) {
                        TranslationEngineKind.ML_KIT -> translateMlKitWithFallback(item.source, target)
                        TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB -> {
                            OfflineMlRuntimePool.withTranslator(checkNotNull(models), kind, settings.modelId, target) { translator ->
                                translator.translate(item.source, target, settings.sourceLanguage)
                            }
                        }
                        TranslationEngineKind.HY_MT2 -> {
                            val gguf = checkNotNull(models?.installedHyMt2ModelFile()) {
                                "Скачайте Hy-MT2-1.8B GGUF в разделе «Модели»"
                            }
                            LocalSlmTranslator.translateWithHyMt2(item.source, target, gguf)
                        }
                        TranslationEngineKind.LLM -> {
                            var attempt = 0
                            var lastError: String? = null
                            var translatedTexts: List<String>? = null
                            val itemsEl = RustBridge.json.parseToJsonElement(RustBridge.json.encodeToString(item.normalized))
                            while (attempt < 2 && translatedTexts == null) {
                                currentCoroutineContext().ensureActive()
                                val reqJson = buildJsonObject {
                                    put("batchId", UUID.randomUUID().toString())
                                    put("targetLanguage", target)
                                    put("items", itemsEl)
                                    put("model", checkNotNull(modelElement))
                                    put("structuredOutput", settings.structuredOutput)
                                    put("outputTokens", BATCH_OUTPUT_TOKENS)
                                    put("timeoutMs", 60_000)
                                }.toString()
                                val response = llmBatchExecutor(reqJson)
                                if (response.logs.isNotEmpty()) {
                                    stateLock.withLock { logs += response.logs }
                                    onLogs(response.logs)
                                }
                                if (response.error == null) {
                                    val byId = response.blocks.associateBy { it.id }
                                    val mapped = item.normalized.map { byId[it.id]?.translatedText.orEmpty() }
                                    if (mapped.size == item.source.size && mapped.none(String::isBlank)) {
                                        translatedTexts = mapped
                                    } else {
                                        lastError = "Получен неполный батч перевода"
                                    }
                                } else {
                                    lastError = response.error
                                }
                                attempt++
                                if (translatedTexts == null && attempt < 2) {
                                    delay(500L)
                                }
                            }
                            checkNotNull(translatedTexts) { lastError ?: "Ошибка перевода батча" }
                        }
                        TranslationEngineKind.LEGACY -> error("Выберите движок ядра перевода")
                    }
                    currentCoroutineContext().ensureActive()
                    val fresh = if (kind != TranslationEngineKind.LLM && rawFresh.size == item.source.size) {
                        rawFresh.mapIndexed { idx, txt -> txt.ifBlank { item.source[idx].text } }
                    } else {
                        rawFresh
                    }
                    check(fresh.size == item.source.size && fresh.none(String::isBlank)) { "Получен неполный батч перевода" }
                    if (useCache) cache.storeBatch(scope, item.cacheKey, fresh)
                    commitTranslatedGroup(item.group, fresh, fromCache = false)
                } finally {
                    val leftWorkers = activeWorkers.decrementAndGet().coerceAtLeast(0)
                    stateLock.withLock {
                        onProgress(
                            TranslationBatchProgress(
                                totalBatches = totalBatches,
                                completedBatches = completedBatches,
                                totalBlocks = totalBlocks,
                                completedBlocks = completedBlocks,
                                cachedBlocks = cachedBlocks,
                                activeWorkers = leftWorkers,
                            )
                        )
                    }
                }
            }
        }

        if (concurrency <= 1 || uncachedBatches.size == 1) {
            for (item in uncachedBatches) {
                runSingleUncachedBatch(item)
            }
        } else {
            coroutineScope {
                uncachedBatches.map { item ->
                    async(Dispatchers.IO) { runSingleUncachedBatch(item) }
                }.awaitAll()
            }
        }
        return TranslationReply(results, logs, hits)
    }

    private suspend fun translateMlKitWithFallback(
        source: List<TranslationBlock>,
        target: String,
    ): List<String> = try {
        MlKitTranslation.translate(source, target)
    } catch (err: Exception) {
        if (err is kotlinx.coroutines.CancellationException) throw err
        if (source.size <= 1) {
            // Do not fail a whole comic/page batch on a single unrecognized OCR symbol like "!!!"
            val single = source.singleOrNull()
            if (single != null && single.text.none(Char::isLetter)) listOf(single.text) else throw err
        } else {
            source.map { block ->
                try {
                    MlKitTranslation.translate(listOf(block), target).firstOrNull()?.takeIf { it.isNotBlank() } ?: block.text
                } catch (singleErr: Exception) {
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

internal data class TranslationPiece(
    val originalId: String,
    val block: TranslationBlock,
    val partIndex: Int = 0,
)

internal fun boundedTranslationBatches(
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
    if (compactForParallelLlm && rawBatches.size >= 2 && rawBatches[0].size > 6) {
        val first = rawBatches[0]
        return listOf(first.subList(0, 6), first.subList(6, first.size)) + rawBatches.drop(1)
    }
    return rawBatches
}

internal fun translationWindows(costs: LongArray, budget: Long, maxItems: Int): List<IntRange> {
    val ends = if (RustBridge.isNativeLoaded) {
        RustBridge.partitionTranslationWindow(costs, budget, maxItems)
    } else {
        partitionWindowFallback(costs, budget, maxItems)
    }
    return partitionRanges(ends)
}

internal fun partitionWindowFallback(costs: LongArray, budget: Long, maxItems: Int): IntArray {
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
    while (true) {
        val next = lines.next()
        if (next == java.text.BreakIterator.DONE) break
        val added = text.substring(previous, next).encodeToByteArray().size
        if (added > limit) {
            if (previous > start) {
                pieces += text.substring(start, previous).trim()
                start = previous
                cost = 0
            }
            var chunkStart = previous
            while (chunkStart < next) {
                var chunkEnd = (chunkStart + (limit / 3).coerceAtLeast(128)).coerceAtMost(next)
                while (chunkEnd > chunkStart + 1 && text.substring(chunkStart, chunkEnd).encodeToByteArray().size > limit) {
                    chunkEnd -= ((chunkEnd - chunkStart) / 2).coerceAtLeast(1)
                }
                pieces += text.substring(chunkStart, chunkEnd).trim()
                chunkStart = chunkEnd
            }
            start = next
            previous = next
            cost = 0
            continue
        }
        if (cost + added > limit) {
            pieces += text.substring(start, previous).trim()
            start = previous
            cost = 0
        }
        cost += added
        previous = next
    }
    if (start < text.length) pieces += text.substring(start).trim()
    return pieces.filter(String::isNotBlank)
}
