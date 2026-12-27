package app.mbrowser.engine.translation

import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.ProxyHttpExecutor
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.StageTimingDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.Proxy
import java.util.Locale
import java.util.PriorityQueue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong


internal object AtlasVlmPayloads {
    fun buildSuccessLog(
        endpoint: AtlasVlmEndpoint,
        sysPrompt: String,
        userPrompt: String,
        atlasId: String,
        atlasDataUrl: String,
        outcome: StreamReadOutcome,
        startedAt: Long,
        totalMs: Long,
    ): AiRequestTelemetryDto {
        val fallbackIn = (sysPrompt.length + userPrompt.length) / AtlasVlmConsts.CHARS_PER_TOKEN + AtlasVlmConsts.EST_IMAGE_TOKENS
        val effIn = if (outcome.inTokens > 0) outcome.inTokens else fallbackIn
        val effOut = if (outcome.outTokens > 0) {
            outcome.outTokens
        } else {
            (outcome.fullText.length / AtlasVlmConsts.OUT_CHARS_PER_TOKEN).coerceAtLeast(AtlasVlmConsts.MIN_EST_OUT_TOKENS)
        }
        val sizeKb = atlasDataUrl.length * AtlasVlmConsts.BASE64_TO_KB_FACTOR
        return AiRequestTelemetryDto(
            id = "som-${UUID.randomUUID()}",
            timestampMs = startedAt,
            feature = "translate_image",
            provider = endpoint.providerName,
            modelName = endpoint.modelName,
            role = "llm",
            status = "success",
            proxyUsed = if (endpoint.proxy == Proxy.NO_PROXY) {
                mlStr(R.string.ml_proxy_direct, "Direct")
            } else {
                endpoint.proxy.toString()
            },
            promptTextBlocks = listOf(userPrompt.take(AtlasVlmConsts.MAX_PROMPT_PREVIEW_LEN)),
            promptImages = listOf(PromptImageRefDto(atlasId, atlasDataUrl, sizeKb)),
            responsePreview = outcome.fullText.take(AtlasVlmConsts.MAX_RESPONSE_PREVIEW_LEN),
            inputTokens = effIn,
            cachedTokens = outcome.cachedTokens,
            outputTokens = effOut,
            totalTokens = effIn + effOut,
            ttftMs = outcome.ttftMs.takeIf { it > 0L } ?: totalMs,
            totalDurationMs = totalMs,
            stageTimings = listOf(StageTimingDto("SoM Stream VLM", totalMs)),
        )
    }

    fun failureOutcome(
        isPrimary: Boolean,
        endpoint: AtlasVlmEndpoint,
        userPrompt: String,
        startedAt: Long,
        t0: Long,
        message: String?,
    ): VlmAttemptOutcome {
        val totalMs = ((System.nanoTime() - t0) / AtlasVlmConsts.NS_PER_MS).coerceAtLeast(1L)
        val errMsg = message ?: mlStr(R.string.ml_som_vlm_err, "SoM VLM stream error")
        val log = AiRequestTelemetryDto(
            id = "som-err-${UUID.randomUUID()}",
            timestampMs = startedAt,
            feature = "translate_image",
            provider = endpoint.providerName,
            modelName = endpoint.modelName,
            role = "llm",
            status = "error",
            proxyUsed = if (endpoint.proxy == Proxy.NO_PROXY) {
                mlStr(R.string.ml_proxy_direct, "Direct")
            } else {
                endpoint.proxy.toString()
            },
            promptTextBlocks = listOf(userPrompt.take(AtlasVlmConsts.MAX_ERR_PROMPT_LEN)),
            errorMessage = errMsg,
            totalDurationMs = totalMs,
        )
        return VlmAttemptOutcome(isPrimary, emptyMap(), log, errMsg)
    }

    fun buildChatCompletionsUrl(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    fun buildVlmBody(
        modelName: String,
        sysPrompt: String,
        userPrompt: String,
        atlasDataUrl: String,
        reasoningEffort: String?,
        isOpenRouter: Boolean,
    ): JsonObject = buildJsonObject {
        put("model", modelName)
        put("stream", true)
        put("temperature", AtlasVlmConsts.VLM_TEMPERATURE)
        if (isOpenRouter && !reasoningEffort.isNullOrBlank()) {
            put("reasoning", buildJsonObject { put("effort", reasoningEffort) })
        }
        put(
            "messages",
            buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", sysPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put(
                        "content",
                        buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", userPrompt)
                            })
                            add(buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject {
                                        put("url", atlasDataUrl)
                                        put("detail", "auto")
                                    },
                                )
                            })
                        },
                    )
                })
            },
        )
    }

    fun extractDeltaText(ev: JsonObject?): String =
        ev?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()

    fun parseUsage(usage: JsonObject?): Triple<Int, Int, Int>? {
        if (usage == null) return null
        val inTok = usage["prompt_tokens"]?.jsonPrimitive?.intOrNull
            ?: usage["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        val outTok = usage["completion_tokens"]?.jsonPrimitive?.intOrNull
            ?: usage["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0
        val cached = (usage["prompt_tokens_details"] as? JsonObject)
            ?.get("cached_tokens")?.jsonPrimitive?.intOrNull ?: 0
        return Triple(inTok, cached, outTok)
    }
}
