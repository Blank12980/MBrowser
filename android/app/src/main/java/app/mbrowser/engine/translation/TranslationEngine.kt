package app.mbrowser.engine.translation

import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import java.util.UUID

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

@Serializable
enum class TranslationEngineKind(val label: String) {
    LEGACY("Действующий режим"),
    ML_KIT("Google ML Kit"),
    MARIAN("MarianMT / OPUS-MT"),
    NLLB("NLLB-200"),
    LLM("LLM · пакетный перевод"),
}

@Serializable
enum class TranslationOcr(val label: String) {
    PADDLE("PaddleOCR"),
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
) {
    fun engine(images: Boolean): TranslationEngineKind {
        val selected = if (images) imageEngine else nativeEngine
        return if (offlineOnly && selected == TranslationEngineKind.LEGACY) TranslationEngineKind.ML_KIT else selected
    }

    fun withProfile(profile: TranslationContentProfile): TranslationSettings {
        val common = copy(
            nativeEngine = TranslationEngineKind.ML_KIT,
            imageEngine = TranslationEngineKind.ML_KIT,
            sourceLanguage = "",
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
    private val models: TranslationModelStore,
) {
    suspend fun translate(
        blocks: List<TranslationBlock>,
        target: String,
        kind: TranslationEngineKind,
        settings: TranslationSettings,
        scope: PageTranslationCache.PageKey,
        modelJson: String? = null,
        useCache: Boolean = true,
        onBatch: suspend (List<TranslatedBlockResultDto>) -> Unit = {},
        onLogs: (List<AiRequestTelemetryDto>) -> Unit = {},
    ): TranslationReply {
        if (blocks.isEmpty()) return TranslationReply()
        check(blocks.map { it.id }.toSet().size == blocks.size) { "Блоки перевода имеют повторяющиеся ID" }
        check(kind != TranslationEngineKind.LEGACY) { "Выберите движок ядра перевода" }
        if (kind == TranslationEngineKind.LLM) {
            check(!settings.offlineOnly) { "В офлайн-режиме выберите локальный движок перевода" }
            checkNotNull(modelJson) { "Добавьте LLM в разделе «Модели ИИ»" }
        }
        val batches = boundedTranslationBatches(blocks, settings.batchItems)
        val local = if (kind == TranslationEngineKind.MARIAN || kind == TranslationEngineKind.NLLB) {
            models.installedTranslator(kind, settings.modelId, target)
        } else null
        val model = modelJson?.let(::JSONObject)
        val identity = listOf(kind.name, local?.cacheIdentity.orEmpty(), target, settings.sourceLanguage,
            model?.optString("id").orEmpty(), model?.optString("modelName").orEmpty(),
            model?.optString("baseUrl").orEmpty(), model?.optString("preferredSubProvider").orEmpty(),
            settings.structuredOutput.toString(), "translation-prompt-1")
        val results = mutableListOf<TranslatedBlockResultDto>()
        val logs = mutableListOf<AiRequestTelemetryDto>()
        val remaining = batches.flatten().groupingBy { it.originalId }.eachCount().toMutableMap()
        val partsById = mutableMapOf<String, MutableList<String>>()
        var hits = 0
        try {
            for (group in batches) {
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
                val translated = if (cached != null) {
                    hits++
                    cached
                } else {
                    val fresh = when (kind) {
                        TranslationEngineKind.ML_KIT -> MlKitTranslation.translate(source, target)
                        TranslationEngineKind.MARIAN, TranslationEngineKind.NLLB -> checkNotNull(local).translate(source, target)
                        TranslationEngineKind.LLM -> {
                            val response = RustBridge.translateBatch(JSONObject()
                                .put("batchId", UUID.randomUUID().toString())
                                .put("targetLanguage", target)
                                .put("items", org.json.JSONArray(RustBridge.json.encodeToString(normalized)))
                                .put("model", checkNotNull(model))
                                .put("structuredOutput", settings.structuredOutput)
                                .put("outputTokens", BATCH_OUTPUT_TOKENS)
                                .put("timeoutMs", 60_000)
                                .toString())
                            logs += response.logs
                            onLogs(response.logs)
                            check(response.error == null) { response.error.orEmpty() }
                            val byId = response.blocks.associateBy { it.id }
                            normalized.map { byId[it.id]?.translatedText.orEmpty() }
                        }
                        TranslationEngineKind.LEGACY -> error("Выберите движок ядра перевода")
                    }
                    currentCoroutineContext().ensureActive()
                    check(fresh.size == source.size && fresh.none(String::isBlank)) { "Получен неполный батч перевода" }
                    if (useCache) cache.storeBatch(scope, key, fresh)
                    fresh
                }
                val completed = buildList {
                    group.zip(translated).forEach { (piece, text) ->
                        val id = piece.originalId
                        val parts = partsById.getOrPut(id) { mutableListOf() }
                        parts += text
                        val left = remaining.getValue(id) - 1
                        remaining[id] = left
                        if (left == 0) {
                            add(TranslatedBlockResultDto(id, parts.joinToString(" ")))
                            partsById.remove(id)
                        }
                    }
                }
                results += completed
                if (completed.isNotEmpty()) onBatch(completed)
            }
        } finally {
            local?.close()
        }
        return TranslationReply(results, logs, hits)
    }
}

private const val BATCH_INPUT_BYTES = 7_000
private const val BATCH_OUTPUT_TOKENS = 4_096
private const val MAX_BLOCKS = 32

internal data class TranslationPiece(val originalId: String, val block: TranslationBlock)

internal fun boundedTranslationBatches(
    blocks: List<TranslationBlock>,
    configuredLimit: Int = 0,
): List<List<TranslationPiece>> {
    val maxBlocks = if (configuredLimit > 0) configuredLimit.coerceAtMost(MAX_BLOCKS) else MAX_BLOCKS
    val pieces = mutableListOf<TranslationPiece>()
    val model = blocks.map { block ->
        val parts = splitLongBlock(block.text)
        parts.forEach { pieces.add(TranslationPiece(block.id, block.copy(text = it))) }
        val defaultKind = if (block.imageGroup == null) TranslationSourceKind.SELECTION else TranslationSourceKind.RASTER
        LocalTranslationBlock(block.id, block.source ?: TranslationSourceRef("local", "window", defaultKind,
            block.imageGroup ?: block.id), block.imageGroup, block.region, parts.map { it.encodeToByteArray().size.toLong() + 96L })
    }
    val ends = RustBridge.planTranslationDocument(RustBridge.json.encodeToString(model), BATCH_INPUT_BYTES.toLong(), maxBlocks)
    return partitionRanges(ends).map { pieces.subList(it.first, it.last + 1) }
}

internal fun translationWindows(costs: LongArray, budget: Long, maxItems: Int): List<IntRange> =
    partitionRanges(RustBridge.partitionTranslationWindow(costs, budget, maxItems))

private fun partitionRanges(ends: IntArray): List<IntRange> {
    var start = 0
    return ends.map { end ->
        (start until end).also { start = end }
    }
}

private fun splitLongBlock(text: String): List<String> {
    if (text.encodeToByteArray().size <= BATCH_INPUT_BYTES - 96) return listOf(text)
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
        check(added <= BATCH_INPUT_BYTES - 96) { "В документе найден слишком длинный непрерывный фрагмент" }
        if (cost + added > BATCH_INPUT_BYTES - 96) {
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
