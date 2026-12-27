package app.mbrowser.engine.book

import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.AiToolSpecDto
import app.mbrowser.rust.StageTimingDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URL
import java.util.Locale

internal data class TtsRequestSpec(
    val url: String,
    val headers: Map<String, String>,
    val bodyJson: String,
    val includedVoice: Boolean = false,
)

internal object TtsRequestSpecBuilder {
    private val json = Json { ignoreUnknownKeys = true }

    private const val TTS_PATH_SUFFIX_LEN = 4
    private const val ERR_PREVIEW_LIMIT = 1_200
    private const val ERR_DETAIL_LIMIT = 1_000
    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_NOT_FOUND = 404
    private const val HTTP_UNPROCESSABLE = 422
    private const val FISH_MP3_BITRATE = 128
    private const val APPROX_CHARS_PER_TOKEN = 4
    private const val TELEMETRY_HASH_MASK = 0xFFFF
    private const val TELEMETRY_TEXT_LIMIT = 2_000
    private const val BYTES_PER_KIB = 1024
    private val RETRYABLE_SCHEMA_CODES = setOf(HTTP_BAD_REQUEST, HTTP_UNPROCESSABLE)

    fun isOpenRouterUrl(url: String): Boolean =
        matchesHostSuffix(url, "openrouter.ai")

    fun isDirectFishAudioUrl(url: String): Boolean =
        matchesHostSuffix(url, "fish.audio")

    private fun isOpenAiHost(url: String): Boolean {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        val host = runCatching { URL(trimmed).host.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host == "openai.com" || host.endsWith(".openai.com")
    }

    private fun matchesHostSuffix(url: String, domain: String): Boolean {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return false
        val host = runCatching { URL(trimmed).host.lowercase(Locale.ROOT) }.getOrNull()
        return if (!host.isNullOrBlank()) host == domain || host.endsWith(".$domain") else domain in trimmed
    }

    private fun shouldDefaultOpenAiVoice(cleanBase: String, modelId: String): Boolean {
        if (isOpenAiHost(cleanBase)) return true
        val m = modelId.trim().lowercase(Locale.ROOT)
        return m.isEmpty() ||
            m.startsWith("openai/") ||
            m.startsWith("tts-") ||
            m.startsWith("gpt-4o-mini-tts")
    }

    fun resolveOpenAiSpeechUrl(cleanBase: String): String {
        val lower = cleanBase.lowercase(Locale.ROOT)
        return when {
            lower.endsWith("/audio/speech") -> cleanBase
            lower.endsWith("/audio") -> "$cleanBase/speech"
            lower.endsWith("/tts") -> "${cleanBase.dropLast(TTS_PATH_SUFFIX_LEN)}/audio/speech"
            isOpenRouterUrl(cleanBase) && "/api/v1" !in lower -> {
                val root = cleanBase.removeSuffix("/api").removeSuffix("/API").trimEnd('/')
                "$root/api/v1/audio/speech"
            }
            else -> "$cleanBase/audio/speech"
        }
    }

    fun errorMentionsField(errBody: String, field: String): Boolean {
        val normalized = errBody.replace("\\\"", "\"").lowercase(Locale.ROOT)
        val target = field.lowercase(Locale.ROOT)
        return "\"$target\"" in normalized || "'$target'" in normalized
    }

    fun formatHttpError(statusCode: Int, errBody: String): String {
        val trimmed = errBody.trim()
        val parsedSummary = summarizeZodError(trimmed)
        if (!parsedSummary.isNullOrBlank()) {
            return "TTS HTTP $statusCode: $parsedSummary"
        }
        return "TTS HTTP $statusCode: ${trimmed.take(ERR_PREVIEW_LIMIT)}"
    }

    private fun summarizeZodError(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
        val errObj = root["error"] as? JsonObject ?: return null
        val errName = errObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val errMsg = errObj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (errMsg.isEmpty()) return null
        if (!errName.equals("ZodError", ignoreCase = true) && !errMsg.startsWith("[")) {
            return if (errName.isNotBlank()) "$errName: ${errMsg.take(ERR_DETAIL_LIMIT)}" else errMsg.take(ERR_DETAIL_LIMIT)
        }
        val issues = runCatching { json.parseToJsonElement(errMsg) as? JsonArray }.getOrNull() ?: return null
        val parts = issues.mapNotNull(::formatZodIssue)
        if (parts.isEmpty()) return null
        val prefix = if (errName.isNotBlank()) "$errName — " else ""
        return (prefix + parts.joinToString("; ")).take(ERR_PREVIEW_LIMIT)
    }

    private fun formatZodIssue(element: kotlinx.serialization.json.JsonElement): String? {
        val issue = element as? JsonObject ?: return null
        val path = (issue["path"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.joinToString(".")
            ?.takeIf { it.isNotBlank() }
        val code = issue["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val unionMsg = if (code == "invalid_union") extractFirstUnionErrorMessage(issue) else null
        val msg = unionMsg
            ?: issue["message"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: extractFirstUnionErrorMessage(issue)
            ?: code.takeIf { it.isNotBlank() }
            ?: return null
        return if (path != null) "`$path`: $msg" else msg
    }

    private fun extractFirstUnionErrorMessage(issue: JsonObject): String? {
        val branches = issue["errors"] as? JsonArray ?: return null
        val messages = branches.mapNotNull { branch ->
            val first = (branch as? JsonArray)?.firstOrNull() as? JsonObject
            first?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
        }.distinct()
        return messages.takeIf { it.isNotEmpty() }?.joinToString(" / ")
    }

    fun resolveFirstRetrySpec(
        usedFormat: String,
        firstStatus: Int,
        firstErrBody: String,
        spec: TtsRequestSpec,
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        cleanText: String,
        audioExt: String,
        isAutoFormat: Boolean,
        isOpenRouter: Boolean,
        firstWasFishMissingInput: Boolean,
    ): Pair<TtsRequestSpec, String>? {
        val defaultVoice = if (isOpenRouter) "default" else "alloy"
        return when {
            isFishExtraModelError(usedFormat, firstStatus, firstErrBody) -> buildRequestSpec(
                format = "fish_audio",
                cleanBase = cleanBase,
                config = config,
                effectiveVoice = effectiveVoice,
                text = cleanText,
                audioExt = audioExt,
                includeFishBodyModel = false,
            ) to usedFormat
            shouldSwitchFishToOpenAi(usedFormat, firstStatus, firstErrBody, isAutoFormat, isOpenRouter, firstWasFishMissingInput) ->
                buildRequestSpec("openai", cleanBase, config, effectiveVoice, cleanText, audioExt) to "openai"
            isOpenAiMissingVoice(usedFormat, firstStatus, firstErrBody, spec, effectiveVoice) ->
                buildRequestSpec("openai", cleanBase, config, defaultVoice, cleanText, audioExt) to usedFormat
            shouldSwitchOpenAiToFish(usedFormat, firstStatus, firstErrBody, isAutoFormat, isOpenRouter) ->
                buildRequestSpec("fish_audio", cleanBase, config, effectiveVoice, cleanText, audioExt, includeFishBodyModel = true) to
                    "fish_audio"
            else -> null
        }
    }

    private fun isFishExtraModelError(usedFormat: String, status: Int, errBody: String): Boolean {
        if (usedFormat != "fish_audio" || status !in RETRYABLE_SCHEMA_CODES) return false
        if (!errorMentionsField(errBody, "model")) return false
        val normalized = errBody.replace("\\\"", "\"").lowercase(Locale.ROOT)
        return "extra_forbidden" in normalized || "unrecognized_key" in normalized || "additional propert" in normalized
    }

    private fun shouldSwitchFishToOpenAi(
        usedFormat: String,
        status: Int,
        errBody: String,
        isAutoFormat: Boolean,
        isOpenRouter: Boolean,
        firstWasFishMissingInput: Boolean,
    ): Boolean {
        if (firstWasFishMissingInput) return true
        val eligible = isAutoFormat && usedFormat == "fish_audio" && !isOpenRouter
        return eligible && (status == HTTP_NOT_FOUND || (status in RETRYABLE_SCHEMA_CODES && errorMentionsField(errBody, "voice")))
    }

    private fun isOpenAiMissingVoice(
        usedFormat: String,
        status: Int,
        errBody: String,
        spec: TtsRequestSpec,
        effectiveVoice: String,
    ): Boolean = usedFormat == "openai" &&
        !spec.includedVoice &&
        effectiveVoice.isBlank() &&
        status in RETRYABLE_SCHEMA_CODES &&
        errorMentionsField(errBody, "voice")

    private fun shouldSwitchOpenAiToFish(
        usedFormat: String,
        status: Int,
        errBody: String,
        isAutoFormat: Boolean,
        isOpenRouter: Boolean,
    ): Boolean {
        if (!isAutoFormat || usedFormat != "openai" || isOpenRouter) return false
        val schemaTextOnly = status in RETRYABLE_SCHEMA_CODES &&
            errorMentionsField(errBody, "text") &&
            !errorMentionsField(errBody, "input")
        return status == HTTP_NOT_FOUND || schemaTextOnly
    }

    fun resolveSecondRetrySpec(
        usedFormat: String,
        firstWasFishMissingInput: Boolean,
        firstUrl: String,
        secondStatus: Int,
        secondErrBody: String,
        spec: TtsRequestSpec,
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        cleanText: String,
        audioExt: String,
        isOpenRouter: Boolean,
    ): TtsRequestSpec? {
        val openAiNeedsVoice = usedFormat == "openai" && !spec.includedVoice && effectiveVoice.isBlank()
        val retryOpenAiDefaultVoice = openAiNeedsVoice &&
            secondStatus in RETRYABLE_SCHEMA_CODES &&
            errorMentionsField(secondErrBody, "voice")
        return when {
            firstWasFishMissingInput && secondStatus == HTTP_NOT_FOUND && spec.url != firstUrl ->
                spec.copy(url = firstUrl)
            retryOpenAiDefaultVoice -> buildRequestSpec(
                format = "openai",
                cleanBase = cleanBase,
                config = config,
                effectiveVoice = if (isOpenRouter) "default" else "alloy",
                text = cleanText,
                audioExt = audioExt,
                urlOverride = spec.url,
            )
            else -> null
        }
    }

    fun isRetryableSchemaCode(statusCode: Int): Boolean = statusCode in RETRYABLE_SCHEMA_CODES

    fun buildRequestSpec(
        format: String,
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        text: String,
        audioExt: String,
        includeFishBodyModel: Boolean = true,
        urlOverride: String? = null,
    ): TtsRequestSpec = when (format) {
        "fish_audio" -> buildFishAudioSpec(
            cleanBase, config, effectiveVoice, text, audioExt, includeFishBodyModel, urlOverride,
        )
        "elevenlabs" -> buildElevenLabsSpec(cleanBase, config, effectiveVoice, text, urlOverride)
        else -> buildOpenAiSpec(cleanBase, config, effectiveVoice, text, audioExt, urlOverride)
    }

    private fun buildFishAudioSpec(
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        text: String,
        audioExt: String,
        includeFishBodyModel: Boolean,
        urlOverride: String?,
    ): TtsRequestSpec {
        val effectiveModel = config.modelId.trim().ifBlank { "s1" }
        val url = urlOverride ?: when {
            cleanBase.endsWith("/v1/tts", true) -> cleanBase
            cleanBase.endsWith("/v1", true) -> "$cleanBase/tts"
            else -> "$cleanBase/v1/tts"
        }
        val headers = buildMap {
            if (config.apiKey.isNotBlank()) put("Authorization", "Bearer ${config.apiKey.trim()}")
            put("Content-Type", "application/json")
            put("model", effectiveModel)
            putAll(config.extraHeaders)
        }
        val body = buildJsonObject {
            if (includeFishBodyModel) put("model", effectiveModel)
            put("text", text)
            put("format", audioExt)
            if (audioExt == "mp3") put("mp3_bitrate", FISH_MP3_BITRATE)
            put("normalize", true)
            put("latency", "normal")
            if (effectiveVoice.isNotBlank()) put("reference_id", effectiveVoice)
        }.toString()
        return TtsRequestSpec(url, headers, body, includedVoice = effectiveVoice.isNotBlank())
    }

    private fun buildElevenLabsSpec(
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        text: String,
        urlOverride: String?,
    ): TtsRequestSpec {
        val voice = effectiveVoice.ifBlank { "21m00Tcm4TlvDq8ikWAM" }
        val base = cleanBase.removeSuffix("/v1").removeSuffix("/V1")
        val url = urlOverride ?: "$base/v1/text-to-speech/$voice"
        val headers = buildMap {
            if (config.apiKey.isNotBlank()) put("xi-api-key", config.apiKey.trim())
            put("Content-Type", "application/json")
            put("Accept", "audio/mpeg")
            putAll(config.extraHeaders)
        }
        val body = buildJsonObject {
            put("text", text)
            put("model_id", config.modelId.trim().ifBlank { "eleven_multilingual_v2" })
        }.toString()
        return TtsRequestSpec(url, headers, body, includedVoice = true)
    }

    private fun buildOpenAiSpec(
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        text: String,
        audioExt: String,
        urlOverride: String?,
    ): TtsRequestSpec {
        val url = urlOverride ?: resolveOpenAiSpeechUrl(cleanBase)
        val headers = buildMap {
            if (config.apiKey.isNotBlank()) put("Authorization", "Bearer ${config.apiKey.trim()}")
            put("Content-Type", "application/json")
            putAll(config.extraHeaders)
        }
        val resolvedVoice = effectiveVoice.ifBlank {
            if (shouldDefaultOpenAiVoice(cleanBase, config.modelId)) "alloy" else ""
        }
        val body = buildJsonObject {
            put("model", config.modelId.trim().ifBlank { "tts-1" })
            put("input", text)
            if (resolvedVoice.isNotBlank()) put("voice", resolvedVoice)
            put("response_format", audioExt)
        }.toString()
        return TtsRequestSpec(url, headers, body, includedVoice = resolvedVoice.isNotBlank())
    }

    fun buildTelemetry(
        featureTag: String,
        config: TtsEndpointConfig,
        usedFormat: String,
        endpointUrl: String,
        effectiveVoice: String,
        text: String,
        ttftMs: Long,
        elapsedMs: Long,
        audioBytesCount: Int,
        errorMessage: String?,
    ): AiRequestTelemetryDto {
        val approxTokens = (text.length / APPROX_CHARS_PER_TOKEN).coerceAtLeast(1)
        val sanitizedUrl = endpointUrl.substringBefore('?')
        val voiceMeta = if (effectiveVoice.isNotBlank()) " · voice=$effectiveVoice" else ""
        val requestMetaLine = "POST $sanitizedUrl · format=$usedFormat · model=${config.modelId.ifBlank { "s1" }}$voiceMeta"
        return AiRequestTelemetryDto(
            id = "tts-${System.currentTimeMillis()}-${text.hashCode() and TELEMETRY_HASH_MASK}",
            timestampMs = System.currentTimeMillis(),
            feature = featureTag,
            provider = config.providerName.ifBlank { usedFormat },
            modelName = config.modelId.ifBlank { "s1" },
            role = "tts",
            status = if (errorMessage == null) "success" else "error",
            proxyUsed = config.proxyLabel,
            promptTextBlocks = listOf(requestMetaLine, text.take(TELEMETRY_TEXT_LIMIT)),
            providedTools = listOf(
                AiToolSpecDto(
                    "synthesize_tts",
                    docStr(R.string.doc_tts_tool_label, "Audio synthesis for book fragment"),
                ),
            ),
            responsePreview = if (errorMessage == null) {
                docStr(
                    R.string.doc_tts_synth_preview,
                    "Synthesized %1\$d KB audio (TTFT %2\$d ms)",
                    audioBytesCount / BYTES_PER_KIB,
                    ttftMs,
                )
            } else {
                errorMessage
            },
            inputTokens = approxTokens,
            totalTokens = approxTokens,
            ttftMs = ttftMs,
            totalDurationMs = elapsedMs,
            stageTimings = listOf(
                StageTimingDto("TTS First Byte (TTFT)", ttftMs),
                StageTimingDto("TTS Stream Complete", elapsedMs),
            ),
            errorMessage = errorMessage,
        )
    }
}
