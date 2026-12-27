package app.mbrowser.engine.book

import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyHttpExecutor
import app.mbrowser.engine.ProxyHttpStreamResponse
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.rust.AiRequestTelemetryDto
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.Locale

data class TtsEndpointConfig(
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
    val extraHeaders: Map<String, String> = emptyMap(),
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
object TtsSynthesisClient {
    private const val HTTP_OK_START = 200
    private const val HTTP_OK_END = 299
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 90_000
    private const val INITIAL_AUDIO_BUFFER_BYTES = 32 * 1024
    private const val AUDIO_READ_CHUNK_BYTES = 4096
    private const val MAX_TTS_AUDIO_BYTES = 32 * 1024 * 1024
    private const val ERROR_TEXT_LIMIT_BYTES = 64 * 1024
    private const val ERROR_READ_CHUNK_BYTES = 2048
    private val HTTP_SUCCESS_RANGE = HTTP_OK_START..HTTP_OK_END

    fun isOpenRouterUrl(url: String): Boolean = TtsRequestSpecBuilder.isOpenRouterUrl(url)

    fun resolveOpenAiSpeechUrl(cleanBase: String): String = TtsRequestSpecBuilder.resolveOpenAiSpeechUrl(cleanBase)

    fun errorMentionsField(errBody: String, field: String): Boolean =
        TtsRequestSpecBuilder.errorMentionsField(errBody, field)

    fun formatHttpError(statusCode: Int, errBody: String): String =
        TtsRequestSpecBuilder.formatHttpError(statusCode, errBody)

    fun resolveApiFormat(config: TtsEndpointConfig): String {
        // OpenRouter exposes all TTS providers (including Fish Audio and ElevenLabs) through its
        // unified OpenAI-compatible `/api/v1/audio/speech` schema (`model` + `input`).
        if (isOpenRouterUrl(config.baseUrl)) return "openai"

        val explicit = config.apiFormat.trim().lowercase(Locale.ROOT)
        if (explicit in setOf("fish_audio", "openai", "elevenlabs")) return explicit

        val urlLower = config.baseUrl.trim().lowercase(Locale.ROOT)
        if ("/audio/speech" in urlLower) return "openai"
        if (TtsRequestSpecBuilder.isDirectFishAudioUrl(urlLower) || urlLower.trimEnd('/').endsWith("/tts")) return "fish_audio"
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

    private data class StreamExecutionParams(
        val config: TtsEndpointConfig,
        val cleanBase: String,
        val initialSpec: TtsRequestSpec,
        val initialFormat: String,
        val effectiveVoice: String,
        val cleanText: String,
        val ext: String,
        val mime: String,
        val isAutoFormat: Boolean,
        val isOpenRouter: Boolean,
        val isDirectFish: Boolean,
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
        val params = prepareExecutionParams(text, config, voiceOverride)
        val started = System.currentTimeMillis()
        var usedFormat = params.initialFormat
        var lastSpecUrl = params.initialSpec.url
        var ttftMs = 0L

        val responseBytes = runCatching {
            val attempt = openStreamWithFallbacks(params)
            usedFormat = attempt.usedFormat
            lastSpecUrl = attempt.spec.url
            attempt.stream.use {
                readValidatedAudioStream(
                    streamResponse = attempt.stream,
                    mime = params.mime,
                    ext = params.ext,
                    started = started,
                    shouldCancel = shouldCancel,
                    onStreamReady = onStreamReady,
                    onFirstByteMs = { firstMs -> if (ttftMs == 0L) ttftMs = firstMs },
                    onAudioChunk = onAudioChunk,
                )
            }
        }.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            throw buildSynthesisException(failure, featureTag, config, usedFormat, lastSpecUrl, params, started, ttftMs)
        }

        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val okLog = TtsRequestSpecBuilder.buildTelemetry(
            featureTag = featureTag,
            config = config,
            usedFormat = usedFormat,
            endpointUrl = lastSpecUrl,
            effectiveVoice = params.effectiveVoice,
            text = params.cleanText,
            ttftMs = ttftMs.takeIf { it > 0L } ?: elapsed,
            elapsedMs = elapsed,
            audioBytesCount = responseBytes.size,
            errorMessage = null,
        )
        TtsSynthesisResult(responseBytes, params.mime, params.ext, okLog)
    }

    private fun prepareExecutionParams(
        text: String,
        config: TtsEndpointConfig,
        voiceOverride: String?,
    ): StreamExecutionParams {
        val cleanText = text.trim()
        check(cleanText.isNotEmpty()) { docStr(R.string.doc_tts_err_empty, "Empty text for speech synthesis") }
        val cleanBase = config.baseUrl.trim().trimEnd('/')
        check(cleanBase.startsWith("http://", true) || cleanBase.startsWith("https://", true)) {
            docStr(R.string.doc_tts_err_url, "Invalid TTS provider Base URL")
        }
        check(config.apiKey.isNotBlank()) { docStr(R.string.doc_tts_err_key, "TTS model API key not specified") }
        val rawFormat = config.apiFormat.trim().lowercase(Locale.ROOT)
        val initialFormat = resolveApiFormat(config)
        val effectiveVoice = voiceOverride?.trim()?.takeIf { it.isNotEmpty() } ?: config.voiceId.trim()
        val ext = config.audioFormat.trim().lowercase(Locale.ROOT).takeIf { it in setOf("mp3", "wav", "opus") } ?: "mp3"
        val mime = when (ext) {
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "audio/mpeg"
        }
        val initialSpec = TtsRequestSpecBuilder.buildRequestSpec(
            format = initialFormat,
            cleanBase = cleanBase,
            config = config,
            effectiveVoice = effectiveVoice,
            text = cleanText,
            audioExt = ext,
            includeFishBodyModel = true,
        )
        return StreamExecutionParams(
            config = config,
            cleanBase = cleanBase,
            initialSpec = initialSpec,
            initialFormat = initialFormat,
            effectiveVoice = effectiveVoice,
            cleanText = cleanText,
            ext = ext,
            mime = mime,
            isAutoFormat = rawFormat.isBlank() || rawFormat == "auto",
            isOpenRouter = isOpenRouterUrl(cleanBase),
            isDirectFish = TtsRequestSpecBuilder.isDirectFishAudioUrl(cleanBase),
        )
    }

    private fun buildSynthesisException(
        failure: Throwable,
        featureTag: String,
        config: TtsEndpointConfig,
        usedFormat: String,
        lastSpecUrl: String,
        params: StreamExecutionParams,
        started: Long,
        ttftMs: Long,
    ): TtsSynthesisException {
        val errMsg = failure.message ?: docStr(R.string.doc_tts_err_generic, "TTS synthesis error")
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val errLog = TtsRequestSpecBuilder.buildTelemetry(
            featureTag = featureTag,
            config = config,
            usedFormat = usedFormat,
            endpointUrl = lastSpecUrl,
            effectiveVoice = params.effectiveVoice,
            text = params.cleanText,
            ttftMs = ttftMs.takeIf { it > 0L } ?: elapsed,
            elapsedMs = elapsed,
            audioBytesCount = 0,
            errorMessage = errMsg,
        )
        return TtsSynthesisException(errMsg, errLog, failure)
    }

    private data class StreamAttempt(
        val spec: TtsRequestSpec,
        val usedFormat: String,
        val stream: ProxyHttpStreamResponse,
    )

    private fun openStreamWithFallbacks(params: StreamExecutionParams): StreamAttempt {
        var usedFormat = params.initialFormat
        var spec = params.initialSpec
        var activeStream = executePostStream(spec, params.config)
        if (activeStream.statusCode in HTTP_SUCCESS_RANGE) return StreamAttempt(spec, usedFormat, activeStream)

        val (firstStatus, firstErrBody) = activeStream.use { it.statusCode to readBoundedText(it) }
        val firstWasFishMissingInput = usedFormat == "fish_audio" &&
            !params.isDirectFish &&
            TtsRequestSpecBuilder.isRetryableSchemaCode(firstStatus) &&
            errorMentionsField(firstErrBody, "input")

        val firstRetry = TtsRequestSpecBuilder.resolveFirstRetrySpec(
            usedFormat = usedFormat,
            firstStatus = firstStatus,
            firstErrBody = firstErrBody,
            spec = spec,
            cleanBase = params.cleanBase,
            config = params.config,
            effectiveVoice = params.effectiveVoice,
            cleanText = params.cleanText,
            audioExt = params.ext,
            isAutoFormat = params.isAutoFormat,
            isOpenRouter = params.isOpenRouter,
            firstWasFishMissingInput = firstWasFishMissingInput,
        ) ?: error(formatHttpError(firstStatus, firstErrBody))

        spec = firstRetry.first
        usedFormat = firstRetry.second
        activeStream = executePostStream(spec, params.config)
        if (activeStream.statusCode in HTTP_SUCCESS_RANGE) return StreamAttempt(spec, usedFormat, activeStream)

        val (secondStatus, secondErrBody) = activeStream.use { it.statusCode to readBoundedText(it) }
        val secondSpec = TtsRequestSpecBuilder.resolveSecondRetrySpec(
            usedFormat = usedFormat,
            firstWasFishMissingInput = firstWasFishMissingInput,
            firstUrl = params.initialSpec.url,
            secondStatus = secondStatus,
            secondErrBody = secondErrBody,
            spec = spec,
            cleanBase = params.cleanBase,
            config = params.config,
            effectiveVoice = params.effectiveVoice,
            cleanText = params.cleanText,
            audioExt = params.ext,
            isOpenRouter = params.isOpenRouter,
        ) ?: error(formatHttpError(secondStatus, secondErrBody))

        return StreamAttempt(secondSpec, usedFormat, executePostStream(secondSpec, params.config))
    }

    private fun readValidatedAudioStream(
        streamResponse: ProxyHttpStreamResponse,
        mime: String,
        ext: String,
        started: Long,
        shouldCancel: () -> Boolean,
        onStreamReady: (String, String) -> Unit,
        onFirstByteMs: (Long) -> Unit,
        onAudioChunk: (ByteArray, Int) -> Unit,
    ): ByteArray {
        if (streamResponse.statusCode !in HTTP_SUCCESS_RANGE) {
            error(formatHttpError(streamResponse.statusCode, readBoundedText(streamResponse)))
        }
        val contentType = streamResponse.headers.entries
            .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
            ?.value?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (contentType.startsWith("application/json") || contentType.startsWith("text/")) {
            val detail = formatHttpError(streamResponse.statusCode, readBoundedText(streamResponse))
                .removePrefix("TTS HTTP ${streamResponse.statusCode}: ")
            error(
                docStr(
                    R.string.doc_tts_err_not_audio,
                    "TTS server returned non-audio (%1\$s): %2\$s",
                    contentType,
                    detail,
                ),
            )
        }
        onStreamReady(mime, ext)
        val out = ByteArrayOutputStream(INITIAL_AUDIO_BUFFER_BYTES)
        val buf = ByteArray(AUDIO_READ_CHUNK_BYTES)
        var readCount = streamResponse.bodyStream.read(buf)
        while (readCount >= 0) {
            if (shouldCancel() || Thread.currentThread().isInterrupted) {
                throw InterruptedIOException(docStr(R.string.doc_tts_err_cancelled, "Speech synthesis cancelled"))
            }
            if (readCount > 0) {
                check(readCount <= MAX_TTS_AUDIO_BYTES - out.size()) {
                    docStr(R.string.doc_doc_too_large, "File exceeds built-in viewer limit")
                }
                onFirstByteMs((System.currentTimeMillis() - started).coerceAtLeast(1L))
                out.write(buf, 0, readCount)
                onAudioChunk(buf, readCount)
            }
            readCount = streamResponse.bodyStream.read(buf)
        }
        return out.toByteArray().also {
            check(it.isNotEmpty()) { docStr(R.string.doc_tts_err_empty_audio, "TTS server returned empty audio stream") }
        }
    }

    private fun executePostStream(spec: TtsRequestSpec, config: TtsEndpointConfig) =
        ProxyHttpExecutor.postStream(
            url = spec.url,
            headers = spec.headers,
            bodyBytes = spec.bodyJson.toByteArray(Charsets.UTF_8),
            proxy = config.proxy,
            proxyCredentials = config.proxyCredentials,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
        )

    private fun readBoundedText(
        resp: ProxyHttpStreamResponse,
        maxBytes: Int = ERROR_TEXT_LIMIT_BYTES,
    ): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(ERROR_READ_CHUNK_BYTES)
        var total = 0
        while (total < maxBytes) {
            val n = resp.bodyStream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }
}

class TtsSynthesisException(
    override val message: String,
    val telemetryLog: AiRequestTelemetryDto,
    cause: Throwable? = null,
) : Exception(message, cause)
