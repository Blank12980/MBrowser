package app.mbrowser.rust

import kotlinx.serialization.Serializable

@Serializable
data class AdBlockDecisionDto(
    val blocked: Boolean = false,
    val engine: String = "none",
    val matchedRule: String? = null,
)

@Serializable
data class CosmeticResourcesDto(
    val css: String = "",
    val injectedScript: String = "",
    val generichide: Boolean = false,
    val siteSelectors: List<String> = emptyList(),
)

@Serializable
data class ParsedProxyConfigDto(
    val protocol: String = "direct",
    val host: String = "",
    val port: Int = 0,
    val username: String? = null,
    val password: String? = null,
    val proxyDns: Boolean = false,
)

@Serializable
data class ResolvedProxyRouteDto(
    val proxyUri: String? = null,
    val reason: String = "direct",
    val isolateAllSubresources: Boolean = false,
    val parsed: ParsedProxyConfigDto? = null,
    val blocked: Boolean = false,
)

@Serializable
data class ProxyTestResultDto(
    val reachable: Boolean = false,
    val latencyMs: Long = 0,
    val error: String? = null,
)

@Serializable
data class CleanUrlResultDto(
    val cleanUrl: String = "",
    val removedParams: List<String> = emptyList(),
)

@Serializable
data class CompressedImageResultDto(
    val dataBase64: String = "",
    val mimeType: String = "image/webp",
    val width: Int = 0,
    val height: Int = 0,
    val originalBytes: Long = 0,
    val compressedBytes: Long = 0,
)

@Serializable
data class SiteStorageUsageDto(
    val host: String = "",
    val cacheBytes: Long = 0,
    val entryCount: Int = 0,
)

@Serializable
data class CacheStatsDto(
    val totalBytes: Long = 0,
    val entryCount: Int = 0,
    val sites: List<SiteStorageUsageDto> = emptyList(),
    val kinds: Map<String, Long> = emptyMap(),
)

@Serializable
data class ModelBenchmarkDto(
    val provider: String = "OpenAI-Compatible",
    val mmluPro: Double? = null,
    val arenaElo: Double? = null,
    val liveBench: Double? = null,
    val mmmuVision: Double? = null,
    val genEval: Double? = null,
    val werPercent: Double? = null,
    val mosScore: Double? = null,
    val contextWindow: String = "128k",
    val inputCostPer1m: Double = 0.5,
    val outputCostPer1m: Double = 1.5,
    val cachedCostPer1m: Double = 0.125,
    val medianTtftMs: Long = 400,
    val medianTps: Double = 110.0,
    val source: String = "Auto Benchmark",
)

@Serializable
data class NativeBookmarkDto(
    val id: String,
    val title: String,
    val url: String,
    val folder: String,
    val tags: List<String> = emptyList(),
    val note: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class StageTimingDto(
    val stage: String,
    val durationMs: Long,
)

@Serializable
data class AiToolSpecDto(
    val name: String,
    val description: String,
)

@Serializable
data class AiToolCallRecordDto(
    val name: String,
    val description: String,
    val argumentsJson: String = "{}",
    val resultSummary: String = "",
)

@Serializable
data class PromptImageRefDto(
    val label: String,
    val dataUrl: String,
    val compressedKb: Double = 0.0,
)

@Serializable
data class AiRequestTelemetryDto(
    val id: String,
    val timestampMs: Long,
    val feature: String,
    val provider: String,
    val modelName: String,
    val role: String,
    val status: String,
    val proxyUsed: String,
    val promptTextBlocks: List<String> = emptyList(),
    val promptImages: List<PromptImageRefDto> = emptyList(),
    val providedTools: List<AiToolSpecDto> = emptyList(),
    val reasoningBlock: String = "",
    val calledTools: List<AiToolCallRecordDto> = emptyList(),
    val responsePreview: String = "",
    val responseImages: List<PromptImageRefDto> = emptyList(),
    val inputTokens: Int = 0,
    val cachedTokens: Int = 0,
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
    val costUsd: Double = 0.0,
    val decisionSavingsUsd: Double = 0.0,
    val ttftMs: Long = 0,
    val tokensPerSec: Double = 0.0,
    val totalDurationMs: Long = 0,
    val stageTimings: List<StageTimingDto> = emptyList(),
    val errorMessage: String? = null,
    val redacted: Boolean = false,
)

val PRIVATE_AI_PAYLOAD: String
    get() = trRust("withheld for security", "не сохранено в рамках безопасности")

/** Сколько base64-символов изображений журнал ИИ держит в памяти и в state.json (около 6 МБ картинок). */
const val AI_LOG_IMAGE_BUDGET_CHARS = 8_000_000

/**
 * Журнал идёт от новых записей к старым. Картинки свежих записей сохраняются, пока укладываются в
 * [budgetChars]; у более старых очищается только [PromptImageRefDto.dataUrl], подпись и размер остаются.
 * Без этого 250 записей с изображениями раздувают память и перезаписываемый целиком state.json.
 */
fun List<AiRequestTelemetryDto>.withinImageBudget(
    budgetChars: Int = AI_LOG_IMAGE_BUDGET_CHARS,
): List<AiRequestTelemetryDto> {
    var remaining = budgetChars.toLong()
    var trimmed = false
    fun fit(images: List<PromptImageRefDto>): List<PromptImageRefDto> = images.map { image ->
        val size = image.dataUrl.length
        when {
            size == 0 -> image
            size <= remaining -> image.also { remaining -= size }
            else -> image.copy(dataUrl = "").also { trimmed = true }
        }
    }
    val result = map { log ->
        if (log.promptImages.isEmpty() && log.responseImages.isEmpty()) log
        else log.copy(promptImages = fit(log.promptImages), responseImages = fit(log.responseImages))
    }
    return if (trimmed) result else this
}

private val PROXY_USERINFO_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/@\s]+)@""")

fun List<AiRequestTelemetryDto>.withoutPrivatePayload(incognito: Boolean): List<AiRequestTelemetryDto> {
    if (!incognito) return this
    return map { log ->
        log.copy(
            proxyUsed = log.proxyUsed.replace(PROXY_USERINFO_REGEX) { "${it.groupValues[1]}" },
            promptTextBlocks = listOf(PRIVATE_AI_PAYLOAD),
            promptImages = emptyList(),
            providedTools = emptyList(),
            reasoningBlock = "",
            calledTools = emptyList(),
            responsePreview = PRIVATE_AI_PAYLOAD,
            responseImages = emptyList(),
            errorMessage = log.errorMessage?.let { PRIVATE_AI_PAYLOAD },
            redacted = true,
        )
    }
}

@Serializable
data class TextBlockInputDto(
    val id: String,
    val text: String,
)

@Serializable
data class ComicPageDto(val index: Int, val name: String)

@Serializable
data class ComicPagesDto(val pages: List<ComicPageDto> = emptyList(), val error: String? = null)

@Serializable
data class TranslatedBlockResultDto(
    val id: String,
    val translatedText: String,
)

@Serializable
data class TextTranslationBatchResponseDto(
    val blocks: List<TranslatedBlockResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val skippedByDecision: Boolean = false,
    val error: String? = null,
)

@Serializable
data class ImageOverlayBlockDto(
    val id: String,
    val xPct: Double,
    val yPct: Double,
    val wPct: Double,
    val hPct: Double,
    val originalText: String = "",
    val translatedText: String = "",
    val bgColor: String = "rgba(26,26,25,0.88)",
    val textColor: String = "#FBFBFA",
)

@Serializable
data class ImageOverlayItemResultDto(
    val imageId: String,
    val blocks: List<ImageOverlayBlockDto> = emptyList(),
    val cacheable: Boolean = false,
)

@Serializable
data class ImageOverlayBatchResponseDto(
    val results: List<ImageOverlayItemResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
)

@Serializable
data class ImageRedrawItemResultDto(
    val imageId: String,
    val dataUrl: String,
    val originalBytes: Long = 0,
    val compressedBytes: Long = 0,
    val fromCache: Boolean = false,
)

@Serializable
data class ImageRedrawBatchResponseDto(
    val results: List<ImageRedrawItemResultDto> = emptyList(),
    val logs: List<AiRequestTelemetryDto> = emptyList(),
)

@Serializable
data class AsrResponseDto(
    val transcript: String = "",
    val logs: List<AiRequestTelemetryDto> = emptyList(),
)

@Serializable
data class TtsResponseDto(
    val audioBase64: String = "",
    val mimeType: String = "audio/mpeg",
    val logs: List<AiRequestTelemetryDto> = emptyList(),
)

@Serializable
data class AgentSourceItemDto(
    val title: String,
    val url: String,
)

@Serializable
data class AgentToolEventDto(
    val kind: String = "tool",
    val id: String = "",
    val name: String = "",
    val state: String = "",
    val text: String = "",
)

@androidx.annotation.Keep
fun interface AgentEventCallback {
    @androidx.annotation.Keep
    fun invokeEvent(event: String): String?
}

@Serializable
data class AgentTurnResponseDto(
    val answerText: String = "",
    val decisionSummary: String = "",
    val sources: List<AgentSourceItemDto> = emptyList(),
    val domPatchCss: String? = null,
    val domPatchBanner: String? = null,
    val domOpsJson: String? = null,
    val domPatchJs: String? = null,
    val generatedImageDataUrl: String? = null,
    val logs: List<AiRequestTelemetryDto> = emptyList(),
    val reasoningTokens: Long? = null,
    val reasoningText: String = "",
    val toolEvents: List<AgentToolEventDto> = emptyList(),
    val error: String? = null,
)

@Volatile
internal var rustUiLangTag: String = "en"

@Volatile
internal var rustUiLangSetter: ((String) -> Unit)? = null

/**
 * Updates UI language for native Rust core without forcing synchronous library loading.
 */
fun setRustUiLanguage(lang: String) {
    rustUiLangTag = lang
    rustUiLangSetter?.invoke(lang)
}

private fun isRussianRustUi(): Boolean = rustUiLangTag.trim().lowercase().startsWith("ru")

internal fun trRust(en: String, ru: String): String = if (isRussianRustUi()) ru else en

