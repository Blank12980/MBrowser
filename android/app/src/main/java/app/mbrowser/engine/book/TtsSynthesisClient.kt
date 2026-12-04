package app.mbrowser.engine.book

import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyHttpExecutor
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
import java.io.ByteArrayOutputStream
import java.net.Proxy
import java.net.URL
import java.util.Locale

internal data class TtsEndpointConfig(
    val providerName: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val apiFormat: String = "auto", // "auto" | "fish_audio" | "openai" | "elevenlabs"
    val voiceId: String = "",
    val audioFormat: String = "mp3",
    val proxy: Proxy = Proxy.NO_PROXY,
    val proxyCredentials: HttpProxyCredentials? = null,
    val proxyLabel: String = "direct",
)

data class TtsSynthesisResult(
    val audioBytes: ByteArray,
    val mimeType: String,
    val fileExtension: String,
    val telemetryLog: AiRequestTelemetryDto,
)

/**
 * Pure-Kotlin HTTP client supporting Fish Audio (`/v1/tts`), OpenAI-compatible (`/audio/speech`),
 * and ElevenLabs (`/v1/text-to-speech/{voice_id}`) synthesis endpoints with proxy auth and telemetry.
 */
internal object TtsSynthesisClient {
    private val json = Json { ignoreUnknownKeys = true }

    internal fun isOpenRouterUrl(url: String): Boolean {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return false
        val host = runCatching { URL(trimmed).host.lowercase(Locale.ROOT) }.getOrNull()
        return if (!host.isNullOrBlank()) {
            host == "openrouter.ai" || host.endsWith(".openrouter.ai")
        } else {
            "openrouter.ai" in trimmed
        }
    }

    private fun isDirectFishAudioUrl(url: String): Boolean {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return false
        val host = runCatching { URL(trimmed).host.lowercase(Locale.ROOT) }.getOrNull()
        return if (!host.isNullOrBlank()) {
            host == "fish.audio" || host.endsWith(".fish.audio")
        } else {
            "fish.audio" in trimmed
        }
    }

    private fun isOpenAiHost(url: String): Boolean {
        val trimmed = url.trim().lowercase(Locale.ROOT)
        val host = runCatching { URL(trimmed).host.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host == "openai.com" || host.endsWith(".openai.com")
    }

    private fun shouldDefaultOpenAiVoice(cleanBase: String, modelId: String): Boolean {
        if (isOpenAiHost(cleanBase)) return true
        val m = modelId.trim().lowercase(Locale.ROOT)
        return m.isEmpty() ||
            m.startsWith("openai/") ||
            m.startsWith("tts-") ||
            m.startsWith("gpt-4o-mini-tts")
    }

    internal fun resolveOpenAiSpeechUrl(cleanBase: String): String {
        val lower = cleanBase.lowercase(Locale.ROOT)
        return when {
            lower.endsWith("/audio/speech") -> cleanBase
            lower.endsWith("/audio") -> "$cleanBase/speech"
            lower.endsWith("/tts") -> "${cleanBase.dropLast(4)}/audio/speech"
            isOpenRouterUrl(cleanBase) && "/api/v1" !in lower -> {
                val root = cleanBase.removeSuffix("/api").removeSuffix("/API").trimEnd('/')
                "$root/api/v1/audio/speech"
            }
            else -> "$cleanBase/audio/speech"
        }
    }

    internal fun errorMentionsField(errBody: String, field: String): Boolean {
        val normalized = errBody.replace("\\\"", "\"").lowercase(Locale.ROOT)
        val target = field.lowercase(Locale.ROOT)
        return "\"$target\"" in normalized || "'$target'" in normalized
    }

    internal fun formatHttpError(statusCode: Int, errBody: String): String {
        val trimmed = errBody.trim()
        val parsedSummary = summarizeZodError(trimmed)
        if (!parsedSummary.isNullOrBlank()) {
            return "TTS HTTP $statusCode: $parsedSummary"
        }
        return "TTS HTTP $statusCode: ${trimmed.take(1_200)}"
    }

    private fun summarizeZodError(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
        val errObj = root["error"] as? JsonObject ?: return null
        val errName = errObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val errMsg = errObj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (errMsg.isEmpty()) return null
        if (!errName.equals("ZodError", ignoreCase = true) && !errMsg.startsWith("[")) {
            return if (errName.isNotBlank()) "$errName: ${errMsg.take(1_000)}" else errMsg.take(1_000)
        }
        val issues = runCatching { json.parseToJsonElement(errMsg) as? JsonArray }.getOrNull() ?: return null
        val parts = issues.mapNotNull { el ->
            val issue = el as? JsonObject ?: return@mapNotNull null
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
                ?: return@mapNotNull null
            if (path != null) "`$path`: $msg" else msg
        }
        if (parts.isEmpty()) return null
        val prefix = if (errName.isNotBlank()) "$errName — " else ""
        return (prefix + parts.joinToString("; ")).take(1_200)
    }

    private fun extractFirstUnionErrorMessage(issue: JsonObject): String? {
        val branches = issue["errors"] as? JsonArray ?: return null
        val messages = branches.mapNotNull { branch ->
            val first = (branch as? JsonArray)?.firstOrNull() as? JsonObject
            first?.get("message")?.jsonPrimitive?.contentOrNull?.trim()
        }.distinct()
        return messages.takeIf { it.isNotEmpty() }?.joinToString(" / ")
    }

    fun resolveApiFormat(config: TtsEndpointConfig): String {
        // OpenRouter exposes all TTS providers (including Fish Audio and ElevenLabs) through its
        // unified OpenAI-compatible `/api/v1/audio/speech` schema (`model` + `input`).
        if (isOpenRouterUrl(config.baseUrl)) return "openai"

        val explicit = config.apiFormat.trim().lowercase(Locale.ROOT)
        if (explicit in setOf("fish_audio", "openai", "elevenlabs")) return explicit

        val urlLower = config.baseUrl.trim().lowercase(Locale.ROOT)
        if ("/audio/speech" in urlLower) return "openai"
        if (isDirectFishAudioUrl(urlLower) || urlLower.trimEnd('/').endsWith("/tts")) return "fish_audio"
        if ("elevenlabs" in urlLower || "/text-to-speech" in urlLower) return "elevenlabs"

        val provLower = config.providerName.trim().lowercase(Locale.ROOT)
        return when {
            "fish.audio" in provLower || "fishaudio" in provLower ||
                "fish-audio" in provLower || "fish audio" in provLower -> "fish_audio"
            "elevenlabs" in provLower -> "elevenlabs"
            else -> "openai"
        }
    }

    fun synthesize(
        text: String,
        config: TtsEndpointConfig,
        voiceOverride: String? = null,
        featureTag: String = "book_tts",
    ): Result<TtsSynthesisResult> = synthesizeStream(
        text = text,
        config = config,
        voiceOverride = voiceOverride,
        featureTag = featureTag,
        onAudioChunk = { _, _ -> },
    )

    /**
     * Streams TTS audio chunks progressively as HTTP bytes arrive (supporting direct, SOCKS5, and
     * authenticated HTTP CONNECT proxies), while still handling 400/404/ZodError format retries
     * before the first audio byte is emitted and returning the full bytes for persistent caching.
     */
    fun synthesizeStream(
        text: String,
        config: TtsEndpointConfig,
        voiceOverride: String? = null,
        featureTag: String = "book_tts",
        shouldCancel: () -> Boolean = { false },
        onStreamReady: (mimeType: String, fileExtension: String) -> Unit = { _, _ -> },
        onAudioChunk: (bytes: ByteArray, length: Int) -> Unit,
    ): Result<TtsSynthesisResult> = runCatching {
        val cleanText = text.trim()
        check(cleanText.isNotEmpty()) { "Пустой текст для синтеза речи" }
        val cleanBase = config.baseUrl.trim().trimEnd('/')
        check(cleanBase.startsWith("http://", true) || cleanBase.startsWith("https://", true)) {
            "Некорректный Base URL TTS-провайдера"
        }
        check(config.apiKey.isNotBlank()) { "Не указан API-ключ TTS-модели" }

        val started = System.currentTimeMillis()
        val rawFormat = config.apiFormat.trim().lowercase(Locale.ROOT)
        val isAutoFormat = rawFormat.isBlank() || rawFormat == "auto"
        val isOpenRouter = isOpenRouterUrl(cleanBase)
        val isDirectFish = isDirectFishAudioUrl(cleanBase)
        var usedFormat = resolveApiFormat(config)
        val effectiveVoice = voiceOverride?.trim()?.takeIf { it.isNotEmpty() } ?: config.voiceId.trim()
        val ext = config.audioFormat.trim().lowercase(Locale.ROOT).takeIf { it in setOf("mp3", "wav", "opus") } ?: "mp3"
        val mime = when (ext) {
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "audio/mpeg"
        }

        var spec = buildRequestSpec(
            format = usedFormat,
            cleanBase = cleanBase,
            config = config,
            effectiveVoice = effectiveVoice,
            text = cleanText,
            audioExt = ext,
            includeFishBodyModel = true,
        )

        var responseBytes = ByteArray(0)
        var ttftMs = 0L
        var errorMsg: String? = null
        try {
            var activeStream = executePostStream(spec, config)
            try {
                if (activeStream.statusCode !in 200..299) {
                    val firstErrBody = readBoundedText(activeStream)
                    val firstStatus = activeStream.statusCode
                    activeStream.close()
                    val firstErrNormalized = firstErrBody.replace("\\\"", "\"").lowercase(Locale.ROOT)
                    val firstUrl = spec.url
                    val firstWasFishMissingInput = usedFormat == "fish_audio" &&
                        !isDirectFish &&
                        firstStatus in setOf(400, 422) &&
                        errorMentionsField(firstErrBody, "input")

                    val retrySpec = when {
                        usedFormat == "fish_audio" &&
                            firstStatus in setOf(400, 422) &&
                            errorMentionsField(firstErrBody, "model") &&
                            ("extra_forbidden" in firstErrNormalized ||
                                "unrecognized_key" in firstErrNormalized ||
                                "additional propert" in firstErrNormalized) -> {
                            buildRequestSpec(
                                format = "fish_audio",
                                cleanBase = cleanBase,
                                config = config,
                                effectiveVoice = effectiveVoice,
                                text = cleanText,
                                audioExt = ext,
                                includeFishBodyModel = false,
                            )
                        }
                        firstWasFishMissingInput ||
                            (isAutoFormat &&
                                usedFormat == "fish_audio" &&
                                !isDirectFish &&
                                (firstStatus == 404 ||
                                    (firstStatus in setOf(400, 422) &&
                                        errorMentionsField(firstErrBody, "voice")))) -> {
                            usedFormat = "openai"
                            buildRequestSpec(
                                format = "openai",
                                cleanBase = cleanBase,
                                config = config,
                                effectiveVoice = effectiveVoice,
                                text = cleanText,
                                audioExt = ext,
                            )
                        }
                        usedFormat == "openai" &&
                            !spec.includedVoice &&
                            effectiveVoice.isBlank() &&
                            firstStatus in setOf(400, 422) &&
                            errorMentionsField(firstErrBody, "voice") -> {
                            buildRequestSpec(
                                format = "openai",
                                cleanBase = cleanBase,
                                config = config,
                                effectiveVoice = if (isOpenRouter) "default" else "alloy",
                                text = cleanText,
                                audioExt = ext,
                            )
                        }
                        isAutoFormat &&
                            usedFormat == "openai" &&
                            !isOpenRouter &&
                            (firstStatus == 404 ||
                                (firstStatus in setOf(400, 422) &&
                                    errorMentionsField(firstErrBody, "text") &&
                                    !errorMentionsField(firstErrBody, "input"))) -> {
                            usedFormat = "fish_audio"
                            buildRequestSpec(
                                format = "fish_audio",
                                cleanBase = cleanBase,
                                config = config,
                                effectiveVoice = effectiveVoice,
                                text = cleanText,
                                audioExt = ext,
                                includeFishBodyModel = true,
                            )
                        }
                        else -> null
                    }
                    if (retrySpec == null) {
                        error(formatHttpError(firstStatus, firstErrBody))
                    }
                    spec = retrySpec
                    activeStream = executePostStream(spec, config)

                    if (activeStream.statusCode !in 200..299) {
                        val secondStatus = activeStream.statusCode
                        val secondErrBody = readBoundedText(activeStream)
                        activeStream.close()
                        if (firstWasFishMissingInput && secondStatus == 404 && spec.url != firstUrl) {
                            spec = spec.copy(url = firstUrl)
                            activeStream = executePostStream(spec, config)
                        } else if (usedFormat == "openai" &&
                            !spec.includedVoice &&
                            effectiveVoice.isBlank() &&
                            secondStatus in setOf(400, 422) &&
                            errorMentionsField(secondErrBody, "voice")
                        ) {
                            spec = buildRequestSpec(
                                format = "openai",
                                cleanBase = cleanBase,
                                config = config,
                                effectiveVoice = if (isOpenRouter) "default" else "alloy",
                                text = cleanText,
                                audioExt = ext,
                                urlOverride = spec.url,
                            )
                            activeStream = executePostStream(spec, config)
                        } else {
                            error(formatHttpError(secondStatus, secondErrBody))
                        }
                    }
                }

                if (activeStream.statusCode in 200..299) {
                    val contentType = activeStream.headers.entries
                        .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
                        ?.value
                        ?.trim()
                        ?.lowercase(Locale.ROOT)
                        .orEmpty()
                    if (contentType.startsWith("application/json") || contentType.startsWith("text/")) {
                        val bodyPreview = readBoundedText(activeStream)
                        error("TTS-сервер вернул не аудио ($contentType): ${formatHttpError(activeStream.statusCode, bodyPreview).removePrefix("TTS HTTP ${activeStream.statusCode}: ")}")
                    }
                    onStreamReady(mime, ext)
                    val out = ByteArrayOutputStream(32 * 1024)
                    val buf = ByteArray(4096)
                    val stream = activeStream.bodyStream
                    while (true) {
                        if (shouldCancel() || Thread.currentThread().isInterrupted) {
                            throw java.io.InterruptedIOException("Синтез речи отменён")
                        }
                        val n = stream.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            if (ttftMs == 0L) {
                                ttftMs = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                            }
                            out.write(buf, 0, n)
                            onAudioChunk(buf, n)
                        }
                    }
                    responseBytes = out.toByteArray()
                    check(responseBytes.isNotEmpty()) { "TTS-сервер вернул пустой аудиопоток" }
                } else {
                    val errBody = readBoundedText(activeStream)
                    error(formatHttpError(activeStream.statusCode, errBody))
                }
            } finally {
                activeStream.close()
            }
        } catch (t: Throwable) {
            errorMsg = t.message ?: "Ошибка TTS синтеза"
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            val errLog = buildTelemetry(
                featureTag = featureTag,
                config = config,
                usedFormat = usedFormat,
                endpointUrl = spec.url,
                effectiveVoice = effectiveVoice,
                text = cleanText,
                ttftMs = ttftMs.takeIf { it > 0L } ?: elapsed,
                elapsedMs = elapsed,
                audioBytesCount = 0,
                errorMessage = errorMsg,
            )
            throw TtsSynthesisException(errorMsg, errLog, t)
        }

        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val okLog = buildTelemetry(
            featureTag = featureTag,
            config = config,
            usedFormat = usedFormat,
            endpointUrl = spec.url,
            effectiveVoice = effectiveVoice,
            text = cleanText,
            ttftMs = ttftMs.takeIf { it > 0L } ?: elapsed,
            elapsedMs = elapsed,
            audioBytesCount = responseBytes.size,
            errorMessage = null,
        )
        TtsSynthesisResult(
            audioBytes = responseBytes,
            mimeType = mime,
            fileExtension = ext,
            telemetryLog = okLog,
        )
    }

    private fun executePostStream(spec: RequestSpec, config: TtsEndpointConfig) =
        ProxyHttpExecutor.postStream(
            url = spec.url,
            headers = spec.headers,
            bodyBytes = spec.bodyJson.toByteArray(Charsets.UTF_8),
            proxy = config.proxy,
            proxyCredentials = config.proxyCredentials,
            connectTimeoutMs = 20_000,
            readTimeoutMs = 90_000,
        )

    private fun readBoundedText(resp: app.mbrowser.engine.ProxyHttpStreamResponse, maxBytes: Int = 64 * 1024): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2048)
        var total = 0
        while (total < maxBytes) {
            val n = resp.bodyStream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private data class RequestSpec(
        val url: String,
        val headers: Map<String, String>,
        val bodyJson: String,
        val includedVoice: Boolean = false,
    )

    private fun buildRequestSpec(
        format: String,
        cleanBase: String,
        config: TtsEndpointConfig,
        effectiveVoice: String,
        text: String,
        audioExt: String,
        includeFishBodyModel: Boolean = true,
        urlOverride: String? = null,
    ): RequestSpec {
        return when (format) {
            "fish_audio" -> {
                val effectiveModel = config.modelId.trim().ifBlank { "s1" }
                val url = urlOverride ?: when {
                    cleanBase.endsWith("/v1/tts", true) -> cleanBase
                    cleanBase.endsWith("/v1", true) -> "$cleanBase/tts"
                    else -> "$cleanBase/v1/tts"
                }
                val headers = buildMap {
                    put("Authorization", "Bearer ${config.apiKey.trim()}")
                    put("Content-Type", "application/json")
                    put("model", effectiveModel)
                }
                val body = buildJsonObject {
                    if (includeFishBodyModel) {
                        put("model", effectiveModel)
                    }
                    put("text", text)
                    put("format", audioExt)
                    if (audioExt == "mp3") put("mp3_bitrate", 128)
                    put("normalize", true)
                    put("latency", "normal")
                    if (effectiveVoice.isNotBlank()) {
                        put("reference_id", effectiveVoice)
                    }
                }.toString()
                RequestSpec(url, headers, body, includedVoice = effectiveVoice.isNotBlank())
            }
            "elevenlabs" -> {
                val voice = effectiveVoice.ifBlank { "21m00Tcm4TlvDq8ikWAM" }
                val base = cleanBase.removeSuffix("/v1").removeSuffix("/V1")
                val url = urlOverride ?: "$base/v1/text-to-speech/$voice"
                val headers = mapOf(
                    "xi-api-key" to config.apiKey.trim(),
                    "Content-Type" to "application/json",
                    "Accept" to "audio/mpeg",
                )
                val body = buildJsonObject {
                    put("text", text)
                    put("model_id", config.modelId.trim().ifBlank { "eleven_multilingual_v2" })
                }.toString()
                RequestSpec(url, headers, body, includedVoice = true)
            }
            else -> {
                val url = urlOverride ?: resolveOpenAiSpeechUrl(cleanBase)
                val headers = mapOf(
                    "Authorization" to "Bearer ${config.apiKey.trim()}",
                    "Content-Type" to "application/json",
                )
                val resolvedVoice = effectiveVoice.ifBlank {
                    if (shouldDefaultOpenAiVoice(cleanBase, config.modelId)) "alloy" else ""
                }
                val body = buildJsonObject {
                    put("model", config.modelId.trim().ifBlank { "tts-1" })
                    put("input", text)
                    if (resolvedVoice.isNotBlank()) {
                        put("voice", resolvedVoice)
                    }
                    put("response_format", audioExt)
                }.toString()
                RequestSpec(url, headers, body, includedVoice = resolvedVoice.isNotBlank())
            }
        }
    }

    private fun buildTelemetry(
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
        val approxTokens = (text.length / 4).coerceAtLeast(1)
        val sanitizedUrl = endpointUrl.substringBefore('?')
        val voiceMeta = if (effectiveVoice.isNotBlank()) " · voice=$effectiveVoice" else ""
        val requestMetaLine = "POST $sanitizedUrl · format=$usedFormat · model=${config.modelId.ifBlank { "s1" }}$voiceMeta"
        return AiRequestTelemetryDto(
            id = "tts-${System.currentTimeMillis()}-${(text.hashCode() and 0xFFFF)}",
            timestampMs = System.currentTimeMillis(),
            feature = featureTag,
            provider = config.providerName.ifBlank { usedFormat },
            modelName = config.modelId.ifBlank { "s1" },
            role = "tts",
            status = if (errorMessage == null) "success" else "error",
            proxyUsed = config.proxyLabel,
            promptTextBlocks = listOf(requestMetaLine, text.take(2_000)),
            providedTools = listOf(
                AiToolSpecDto("synthesize_tts", "Синтез аудио для фрагмента книги")
            ),
            responsePreview = if (errorMessage == null) {
                "Синтезировано ${audioBytesCount / 1024} КБ аудио (TTFT ${ttftMs} мс)"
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

class TtsSynthesisException(
    override val message: String,
    val telemetryLog: AiRequestTelemetryDto,
    cause: Throwable? = null,
) : Exception(message, cause)
