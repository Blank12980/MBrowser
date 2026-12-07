package app.mbrowser.engine.book

import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyHttpExecutor
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.AiToolCallRecordDto
import app.mbrowser.rust.AiToolSpecDto
import app.mbrowser.rust.StageTimingDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.Proxy

data class LlmEndpointConfig(
    val providerName: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val preferredSubProvider: String? = null,
    val reasoningEffort: String = "low",
    val proxy: Proxy = Proxy.NO_PROXY,
    val proxyCredentials: HttpProxyCredentials? = null,
    val proxyLabel: String = "direct",
)

data class PreparedMarkupResult(
    val markedText: String,
    val voiceOverride: String?,
    val emotionSummary: String,
    val usedToolCall: Boolean,
    val telemetryLog: AiRequestTelemetryDto,
)

data class PreparedTtsChunkResult(
    val markedText: String,
    val voiceOverride: String?,
    val emotionSummary: String,
    val usedToolCall: Boolean,
    val audioResult: TtsSynthesisResult,
    val telemetryLogs: List<AiRequestTelemetryDto>,
)

/**
 * Coordinates an LLM speech-markup step using a user-attached `*.md` skill and executes
 * `synthesize_tts_chunk` as a real tool call against the configured TTS model.
 */
object BookTtsMarkupClient {
    private val json = Json { ignoreUnknownKeys = true }

    private const val TOOL_NAME = "synthesize_tts_chunk"
    private const val TOOL_DESC =
        "Озвучить подготовленный и размеченный по скиллу фрагмент книги через модель TTS."
    private const val HTTP_OK_START = 200
    private const val HTTP_OK_END = 299
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 90_000
    private const val ERROR_PREVIEW_CHARS = 240
    private const val TELEMETRY_TEXT_LIMIT = 2_000
    private const val MIN_TRUNCATION_CHECK_LEN = 60
    private const val MIN_MARKED_RATIO = 0.35
    private const val BYTES_PER_KIB = 1024
    private const val PROMPT_ID_HASH_MASK = 0xFFFF
    private const val MARKUP_TEMPERATURE = 0.2

    /**
     * Runs only the LLM speech-markup step so callers can cache markup independently of voice
     * and parallelize markup across a batch of chunks before streaming TTS synthesis.
     */
    fun prepareMarkupWithSkill(
        rawText: String,
        previousContext: String,
        skillMarkdown: String,
        llmConfig: LlmEndpointConfig,
    ): Result<PreparedMarkupResult> = runCatching {
        val (userPrompt, parsed, llmElapsed) = requestValidatedMarkup(rawText, previousContext, skillMarkdown, llmConfig)
        val llmLog = buildLlmTelemetry(
            llmConfig = llmConfig,
            userPrompt = userPrompt,
            parsed = parsed,
            elapsedMs = llmElapsed,
            toolResultSummary = "Разметка готова (${parsed.markedText.length} симв.)",
            errorMessage = null,
        )
        PreparedMarkupResult(
            markedText = parsed.markedText,
            voiceOverride = parsed.voiceOverride,
            emotionSummary = parsed.emotionSummary,
            usedToolCall = parsed.usedToolCall,
            telemetryLog = llmLog,
        )
    }

    private fun buildSystemPrompt(skillMarkdown: String): String = buildString {
        appendLine("Ты — профессиональный режиссёр озвучивания аудиокниг.")
        appendLine("Тебе передан СКИЛЛ (правила разметки для целевой TTS-модели) и очередной фрагмент текста книги.")
        appendLine("Обязательные требования:")
        appendLine("1. Строго соблюдай правила, теги и формат из СКИЛЛА.")
        append(
            "2. НИКОГДА не удаляй, не сокращай и не переписывай слова исходного текста — " +
                "сохраняй весь текст дословно, добавляя только разметку/теги согласно скиллу.\n",
        )
        appendLine("3. Всегда вызывай инструмент `$TOOL_NAME` с полным размеченным текстом в параметре `marked_text`.")
        append(
            "4. Если передан контекст предыдущего чанка, используй его только для понимания интонации " +
                "и НЕ включай его в `marked_text`.\n",
        )
        appendLine()
        appendLine("=== СКИЛЛ РАЗМЕТКИ ===")
        append(skillMarkdown.trim())
    }

    private fun buildUserPrompt(cleanRaw: String, previousContext: String): String = buildString {
        if (previousContext.isNotBlank()) {
            appendLine("[КОНТЕКСТ ПРЕДЫДУЩЕГО ЧАНКА — НЕ ОЗВУЧИВАТЬ]")
            appendLine(previousContext.trim())
            appendLine()
        }
        appendLine("[ТЕКСТ ДЛЯ ОЗВУЧКИ]")
        append(cleanRaw)
    }

    fun prepareAndSynthesizeWithSkill(
        rawText: String,
        previousContext: String,
        skillMarkdown: String,
        llmConfig: LlmEndpointConfig,
        ttsConfig: TtsEndpointConfig,
    ): Result<PreparedTtsChunkResult> = runCatching {
        val (userPrompt, parsed, llmElapsed) = requestValidatedMarkup(rawText, previousContext, skillMarkdown, llmConfig)
        val ttsAttempt = TtsSynthesisClient.synthesize(
            text = parsed.markedText,
            config = ttsConfig,
            voiceOverride = parsed.voiceOverride,
            featureTag = "book_tts",
        )
        val ttsResult = ttsAttempt.getOrElse { err ->
            val logs = buildList {
                add(
                    buildLlmTelemetry(
                        llmConfig = llmConfig,
                        userPrompt = userPrompt,
                        parsed = parsed,
                        elapsedMs = llmElapsed,
                        toolResultSummary = "Ошибка TTS: ${err.message}",
                        errorMessage = err.message,
                    )
                )
                if (err is TtsSynthesisException) add(err.telemetryLog)
            }
            throw TtsMarkupException(err.message ?: "Ошибка озвучки", logs, err)
        }

        val llmLog = buildLlmTelemetry(
            llmConfig = llmConfig,
            userPrompt = userPrompt,
            parsed = parsed,
            elapsedMs = llmElapsed,
            toolResultSummary = "Синтезировано ${ttsResult.audioBytes.size / BYTES_PER_KIB} КБ (${ttsResult.fileExtension})",
            errorMessage = null,
        )

        PreparedTtsChunkResult(
            markedText = parsed.markedText,
            voiceOverride = parsed.voiceOverride,
            emotionSummary = parsed.emotionSummary,
            usedToolCall = parsed.usedToolCall,
            audioResult = ttsResult,
            telemetryLogs = listOf(llmLog, ttsResult.telemetryLog),
        )
    }

    private fun requestValidatedMarkup(
        rawText: String,
        previousContext: String,
        skillMarkdown: String,
        llmConfig: LlmEndpointConfig,
    ): Triple<String, ParsedLlmOutcome, Long> {
        val cleanRaw = rawText.trim()
        check(cleanRaw.isNotEmpty()) { "Пустой фрагмент для разметки" }
        check(skillMarkdown.isNotBlank()) { "Скилл разметки пуст" }
        check(llmConfig.baseUrl.isNotBlank() && llmConfig.apiKey.isNotBlank()) {
            "Не настроена текстовая модель (LLM) для разметки"
        }

        val llmStarted = System.currentTimeMillis()
        val systemPrompt = buildSystemPrompt(skillMarkdown)
        val userPrompt = buildUserPrompt(cleanRaw, previousContext)
        val rawResponse = runCatching {
            executeCompletionWithToolFallback(llmConfig, systemPrompt, userPrompt)
        }.getOrElse { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            val llmElapsed = (System.currentTimeMillis() - llmStarted).coerceAtLeast(1L)
            val errMsg = err.message ?: "Ошибка LLM разметки"
            val failedLog = buildLlmTelemetry(
                llmConfig = llmConfig,
                userPrompt = userPrompt,
                parsed = ParsedLlmOutcome(cleanRaw, null, "Ошибка разметки", false, "{}", "", 0, 0, 0, 0),
                elapsedMs = llmElapsed,
                toolResultSummary = "",
                errorMessage = errMsg,
            )
            throw TtsMarkupException(errMsg, listOf(failedLog), err)
        }
        val parsed = parseToolCallResponse(rawResponse, cleanRaw)
        val llmElapsed = (System.currentTimeMillis() - llmStarted).coerceAtLeast(1L)
        return Triple(userPrompt, parsed, llmElapsed)
    }

    private fun executeCompletionWithToolFallback(
        llmConfig: LlmEndpointConfig,
        systemPrompt: String,
        userPrompt: String,
    ): String {
        val primary = runCatching {
            executeChatCompletion(llmConfig, systemPrompt, userPrompt, forceToolChoice = true)
        }
        return primary.getOrElse { err ->
            val msg = err.message.orEmpty()
            if ("tool_choice" in msg || "400" in msg || "422" in msg) {
                executeChatCompletion(llmConfig, systemPrompt, userPrompt, forceToolChoice = false)
            } else {
                throw err
            }
        }
    }

    private fun executeChatCompletion(
        llmConfig: LlmEndpointConfig,
        systemPrompt: String,
        userPrompt: String,
        forceToolChoice: Boolean,
    ): String {
        val cleanBase = llmConfig.baseUrl.trim().trimEnd('/')
        val url = if (cleanBase.endsWith("/chat/completions", true)) cleanBase else "$cleanBase/chat/completions"
        val payload = buildChatCompletionPayload(llmConfig, systemPrompt, userPrompt, forceToolChoice)
        val resp = ProxyHttpExecutor.post(
            url = url,
            headers = mapOf(
                "Content-Type" to "application/json",
                "Authorization" to "Bearer ${llmConfig.apiKey.trim()}",
            ),
            bodyBytes = payload.toByteArray(Charsets.UTF_8),
            proxy = llmConfig.proxy,
            proxyCredentials = llmConfig.proxyCredentials,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
        )
        val body = resp.bodyBytes.toString(Charsets.UTF_8)
        check(resp.statusCode in HTTP_OK_START..HTTP_OK_END) {
            "LLM HTTP ${resp.statusCode}: ${body.take(ERROR_PREVIEW_CHARS)}"
        }
        return body
    }

    private fun buildChatCompletionPayload(
        llmConfig: LlmEndpointConfig,
        systemPrompt: String,
        userPrompt: String,
        forceToolChoice: Boolean,
    ): String {
        val toolDef = buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", TOOL_NAME)
                put("description", TOOL_DESC)
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("marked_text", buildJsonObject {
                            put("type", "string")
                            put("description", "Полный текст фрагмента книги с расставленными тегами и разметкой согласно скиллу.")
                        })
                        put("voice_id", buildJsonObject {
                            put("type", "string")
                            put("description", "Опциональный ID голоса/спикера, если скилл предписывает выбор голоса.")
                        })
                        put("emotion_summary", buildJsonObject {
                            put("type", "string")
                            put("description", "Краткое описание выбранной интонации и тегов на русском (2–5 слов).")
                        })
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("marked_text")) })
                })
            })
        }
        return buildJsonObject {
            put("model", llmConfig.modelId)
            put("temperature", MARKUP_TEMPERATURE)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            })
            put("tools", buildJsonArray { add(toolDef) })
            if (forceToolChoice) {
                put("tool_choice", buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject { put("name", TOOL_NAME) })
                })
            } else {
                put("tool_choice", "auto")
            }
            val sub = llmConfig.preferredSubProvider?.trim()?.takeIf { it.isNotEmpty() }
            if (sub != null) {
                put("provider", buildJsonObject {
                    put("order", buildJsonArray { add(JsonPrimitive(sub)) })
                })
            }
            val effort = llmConfig.reasoningEffort.trim()
            if (effort.isNotEmpty() && effort != "auto" && effort != "none") {
                put("reasoning", buildJsonObject { put("effort", effort) })
            }
        }.toString()
    }

    private data class ParsedLlmOutcome(
        val markedText: String,
        val voiceOverride: String?,
        val emotionSummary: String,
        val usedToolCall: Boolean,
        val rawArgumentsJson: String,
        val reasoning: String,
        val inputTokens: Int,
        val cachedTokens: Int,
        val outputTokens: Int,
        val totalTokens: Int,
    )

    private fun parseToolCallResponse(rawJson: String, fallbackRawText: String): ParsedLlmOutcome {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return ParsedLlmOutcome(fallbackRawText, null, "Без разметки", false, "{}", "", 0, 0, 0, 0)

        val usage = root["usage"] as? JsonObject
        val inputTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val outputTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0
        val totalTokens = usage?.get("total_tokens")?.jsonPrimitive?.intOrNull ?: (inputTokens + outputTokens)
        val cachedTokens = (usage?.get("prompt_tokens_details") as? JsonObject)
            ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0

        val message = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
        val reasoning = message?.get("reasoning_content")?.jsonPrimitive?.contentOrNull
            ?: message?.get("reasoning")?.jsonPrimitive?.contentOrNull
            ?: ""

        val matchingCall = findMarkupToolCall(message?.get("tool_calls") as? JsonArray)
        val parsed = if (matchingCall != null) {
            parseToolCallPayload(matchingCall, fallbackRawText)
        } else {
            // Fallback when model replied with plain content instead of tool_calls
            val textContent = extractMessageContent(message)
                .removePrefix("```markdown").removePrefix("```").removeSuffix("```").trim()
            val safeMarked = sanitizeMarkedText(textContent, fallbackRawText)
            val summary = if (safeMarked != fallbackRawText) "Текстовый фоллбэк разметки" else "Исходный текст"
            ToolCallPayload(safeMarked, null, summary, usedToolCall = false, rawArgumentsJson = "{}")
        }
        return ParsedLlmOutcome(
            markedText = parsed.markedText,
            voiceOverride = parsed.voiceOverride,
            emotionSummary = parsed.emotionSummary,
            usedToolCall = parsed.usedToolCall,
            rawArgumentsJson = parsed.rawArgumentsJson,
            reasoning = reasoning,
            inputTokens = inputTokens,
            cachedTokens = cachedTokens,
            outputTokens = outputTokens,
            totalTokens = totalTokens,
        )
    }

    private data class ToolCallPayload(
        val markedText: String,
        val voiceOverride: String?,
        val emotionSummary: String,
        val usedToolCall: Boolean,
        val rawArgumentsJson: String,
    )

    private fun findMarkupToolCall(toolCalls: JsonArray?): JsonObject? =
        toolCalls
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { call ->
                (call["function"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull == TOOL_NAME
            }
            ?: toolCalls?.firstOrNull() as? JsonObject

    private fun parseToolCallPayload(matchingCall: JsonObject, fallbackRawText: String): ToolCallPayload {
        val fn = matchingCall["function"] as? JsonObject
        val argsStr = fn?.get("arguments")?.jsonPrimitive?.contentOrNull.orEmpty()
        val argsObj = runCatching { json.parseToJsonElement(argsStr).jsonObject }.getOrNull()
        val candidate = argsObj?.get("marked_text")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val voice = argsObj?.get("voice_id")?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { candidateVoice ->
                candidateVoice.isNotEmpty() &&
                    candidateVoice.lowercase() !in setOf("default", "none", "null", "auto", "unknown", "n/a", "-")
            }
        val summary = argsObj?.get("emotion_summary")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { "Разметка по скиллу" }
        return ToolCallPayload(
            markedText = sanitizeMarkedText(candidate, fallbackRawText),
            voiceOverride = voice,
            emotionSummary = summary,
            usedToolCall = true,
            rawArgumentsJson = argsStr.ifBlank { "{}" },
        )
    }

    private fun sanitizeMarkedText(candidate: String, fallbackRawText: String): String {
        if (candidate.isBlank()) return fallbackRawText
        // Guard against hallucinated truncation: if LLM dropped >65% of text, keep raw text
        if (fallbackRawText.length >= MIN_TRUNCATION_CHECK_LEN &&
            candidate.length < (fallbackRawText.length * MIN_MARKED_RATIO).toInt()
        ) {
            return fallbackRawText
        }
        return candidate
    }

    private fun extractMessageContent(message: JsonObject?): String {
        val content = message?.get("content") ?: return ""
        return when (content) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.mapNotNull { el ->
                (el as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
            }.joinToString("")
            else -> ""
        }
    }

    private fun buildLlmTelemetry(
        llmConfig: LlmEndpointConfig,
        userPrompt: String,
        parsed: ParsedLlmOutcome,
        elapsedMs: Long,
        toolResultSummary: String,
        errorMessage: String?,
    ): AiRequestTelemetryDto {
        val called = if (parsed.usedToolCall) {
            listOf(
                AiToolCallRecordDto(
                    name = TOOL_NAME,
                    description = TOOL_DESC,
                    argumentsJson = parsed.rawArgumentsJson.take(TELEMETRY_TEXT_LIMIT),
                    resultSummary = toolResultSummary,
                )
            )
        } else {
            emptyList()
        }

        return AiRequestTelemetryDto(
            id = "tts-markup-${System.currentTimeMillis()}-${(userPrompt.hashCode() and PROMPT_ID_HASH_MASK)}",
            timestampMs = System.currentTimeMillis(),
            feature = "book_tts_markup",
            provider = llmConfig.providerName.ifBlank { "LLM" },
            modelName = llmConfig.modelId,
            role = "llm",
            status = if (errorMessage == null) "success" else "error",
            proxyUsed = llmConfig.proxyLabel,
            promptTextBlocks = listOf(userPrompt.take(TELEMETRY_TEXT_LIMIT)),
            providedTools = listOf(AiToolSpecDto(TOOL_NAME, TOOL_DESC)),
            reasoningBlock = parsed.reasoning.take(TELEMETRY_TEXT_LIMIT),
            calledTools = called,
            responsePreview = parsed.markedText.take(TELEMETRY_TEXT_LIMIT),
            inputTokens = parsed.inputTokens,
            cachedTokens = parsed.cachedTokens,
            outputTokens = parsed.outputTokens,
            totalTokens = parsed.totalTokens,
            ttftMs = elapsedMs,
            totalDurationMs = elapsedMs,
            stageTimings = listOf(StageTimingDto("LLM Speech Markup", elapsedMs)),
            errorMessage = errorMessage,
        )
    }
}

class TtsMarkupException(
    override val message: String,
    val telemetryLogs: List<AiRequestTelemetryDto>,
    cause: Throwable? = null,
) : Exception(message, cause)
