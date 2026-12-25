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

enum class StreamPriority { P0_EXPRESS, P1_CHAPTER, P2_SFX }

private const val MAX_MUX_SLOTS = 16
private const val MIN_HEDGE_MS = 150L
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val NS_PER_MS = 1_000_000L
private const val MAX_GLOSSARY_ITEMS = 20
private const val CHARS_PER_TOKEN = 4
private const val EST_IMAGE_TOKENS = 350
private const val MIN_EST_OUT_TOKENS = 4
private const val OUT_CHARS_PER_TOKEN = 3
private const val MAX_PROMPT_PREVIEW_LEN = 400
private const val MAX_ERR_PROMPT_LEN = 300
private const val MAX_RESPONSE_PREVIEW_LEN = 800
private const val BASE64_TO_KB_FACTOR = 0.75 / 1024.0
private const val VLM_TEMPERATURE = 0.25

/** Bounded async connection slot multiplexer (up to 16 parallel requests) with strict stream priority ordering. */
class PrioritySlotMultiplexer(maxSlots: Int = MAX_MUX_SLOTS) {
    private val capacity = maxSlots.coerceIn(1, MAX_MUX_SLOTS)
    private val mutex = Mutex()
    private val seq = AtomicLong(0L)
    private val waiters = PriorityQueue<Waiter>(
        compareBy<Waiter> { it.priority.ordinal }.thenBy { it.order },
    )
    private var inFlight = 0

    private class Waiter(
        val priority: StreamPriority,
        val order: Long,
        val ready: CompletableDeferred<Unit>,
    )

    suspend fun <T> withSlot(priority: StreamPriority, block: suspend () -> T): T {
        val ticket = acquire(priority)
        return try {
            block()
        } finally {
            withContext(NonCancellable) { release() }
            ticket?.cancel()
        }
    }

    private suspend fun acquire(priority: StreamPriority): WaiterToken? {
        var waiter: Waiter? = null
        mutex.withLock {
            if (inFlight < capacity && waiters.isEmpty()) {
                inFlight++
            } else {
                val created = Waiter(priority, seq.getAndIncrement(), CompletableDeferred())
                waiters.add(created)
                waiter = created
            }
        }
        val pending = waiter ?: return null
        try {
            pending.ready.await()
        } catch (err: CancellationException) {
            handleCancelledWaiter(pending)
            throw err
        }
        return WaiterToken(pending)
    }

    private suspend fun handleCancelledWaiter(pending: Waiter) = withContext(NonCancellable) {
        var shouldRelease = false
        mutex.withLock {
            if (!waiters.remove(pending) && pending.ready.isCompleted) {
                shouldRelease = true
            }
        }
        if (shouldRelease) release()
    }

    private suspend fun release() {
        var next: Waiter? = null
        mutex.withLock {
            while (next == null && waiters.isNotEmpty()) {
                val head = waiters.poll()
                if (head != null && !head.ready.isCancelled && head.ready.complete(Unit)) {
                    next = head
                }
            }
            if (next == null) {
                inFlight = (inFlight - 1).coerceAtLeast(0)
            }
        }
    }

    private class WaiterToken(private val waiter: Waiter) {
        fun cancel() {
            waiter.ready.cancel()
        }
    }
}

private val BADGE_TRIM_REGEX = Regex("""^[#\[\s]+|[]\s]+$""")

/** Parses one streamed TSV/pipe line like `1|Привет!`, `#12 | Тест`, or `3\tДавай!`. */
fun parseTsvStreamLine(rawLine: String): Pair<String, String>? {
    val s = rawLine.trim()
    val sepIdx = if (s.isNotEmpty() && !s.startsWith("```")) {
        s.indexOf('|').takeIf { it >= 0 } ?: s.indexOf('\t')
    } else -1
    val cid = if (sepIdx > 0) s.substring(0, sepIdx).replace(BADGE_TRIM_REGEX, "").trim() else ""
    val text = if (sepIdx > 0) s.substring(sepIdx + 1).trim() else ""
    val valid = cid.isNotEmpty() && text.isNotEmpty() && !cid.equals("id", ignoreCase = true)
    return if (valid) cid to text else null
}

data class AtlasVlmEndpoint(
    val modelId: String,
    val modelName: String,
    val baseUrl: String,
    val apiKey: String,
    val providerName: String,
    val proxy: Proxy = Proxy.NO_PROXY,
    val proxyCredentials: HttpProxyCredentials? = null,
    val reasoningEffort: String? = "low",
)

data class AtlasStreamResult(
    val translations: Map<String, String>,
    val logs: List<AiRequestTelemetryDto>,
    val error: String?,
)

private data class VlmAttemptOutcome(
    val isPrimary: Boolean,
    val translations: Map<String, String>,
    val log: AiRequestTelemetryDto,
    val error: String?,
)

private data class StreamReadOutcome(
    val parsed: Map<String, String>,
    val fullText: String,
    val ttftMs: Long,
    val inTokens: Int,
    val cachedTokens: Int,
    val outTokens: Int,
)

suspend fun streamAtlasSomVlm(
    atlasId: String,
    atlasDataUrl: String,
    cropIds: List<String>,
    targetLanguage: String,
    primary: AtlasVlmEndpoint,
    fallback: AtlasVlmEndpoint? = null,
    glossary: Map<String, String> = emptyMap(),
    ocrHints: Map<String, String> = emptyMap(),
    hedgeMs: Long = 4_500L,
    onLine: suspend (String, String) -> Unit = { _, _ -> },
): AtlasStreamResult {
    val prompts = AtlasVlmHelpers.buildSomPrompts(cropIds, targetLanguage, glossary, ocrHints)
    val firstToken = CompletableDeferred<Unit>()
    val emitted = ConcurrentHashMap.newKeySet<String>()
    suspend fun handleLine(cid: String, txt: String) {
        if (!firstToken.isCompleted) firstToken.complete(Unit)
        if (emitted.add(cid)) onLine(cid, txt)
    }

    val useFallback = fallback != null && fallback.apiKey.isNotBlank() && fallback.modelName != primary.modelName
    if (!useFallback) {
        val out = AtlasVlmHelpers.streamVlmAttempt(true, atlasId, atlasDataUrl, primary, prompts, ::handleLine)
        return AtlasStreamResult(out.translations, listOf(out.log), out.error)
    }
    return AtlasVlmHelpers.runHedgedRace(
        atlasId = atlasId,
        atlasDataUrl = atlasDataUrl,
        primary = primary,
        fallback = fallback!!,
        prompts = prompts,
        hedgeMs = hedgeMs,
        firstToken = firstToken,
        onLine = ::handleLine,
    )
}

private object AtlasVlmHelpers {
    fun buildSomPrompts(
        cropIds: List<String>,
        targetLanguage: String,
        glossary: Map<String, String>,
        ocrHints: Map<String, String>,
    ): Pair<String, String> {
        val hintsText = cropIds.joinToString(", ") { cid ->
            val hint = ocrHints[cid]?.trim().orEmpty()
            if (hint.isNotEmpty()) "#$cid (ocr hint: $hint)" else "#$cid"
        }
        val glossaryBlock = if (glossary.isNotEmpty()) {
            val rows = glossary.entries.take(MAX_GLOSSARY_ITEMS).joinToString("\n") { "- ${it.key} -> ${it.value}" }
            "Glossary:\n$rows\n"
        } else ""
        val sysPrompt = buildString {
            append("You are a fast manhwa/manga Set-of-Mark VLM translator targeting ")
            append(targetLanguage)
            append(". Each region in the sprite atlas has a badge like #1, #2 in its top-left corner. ")
            append("Read the dialogue/SFX in each badge, fix any OCR hint mistakes directly from the pixels, ")
            append("and stream ONE line per crop strictly as: id|translated text\n")
            append("Output ONLY id|translation lines without JSON or markdown fences.")
        }
        return sysPrompt to "${glossaryBlock}Translate crops [$hintsText] into $targetLanguage:"
    }

    suspend fun runHedgedRace(
        atlasId: String,
        atlasDataUrl: String,
        primary: AtlasVlmEndpoint,
        fallback: AtlasVlmEndpoint,
        prompts: Pair<String, String>,
        hedgeMs: Long,
        firstToken: CompletableDeferred<Unit>,
        onLine: suspend (String, String) -> Unit,
    ): AtlasStreamResult = coroutineScope {
        val primaryJob = async(Dispatchers.IO) {
            streamVlmAttempt(true, atlasId, atlasDataUrl, primary, prompts, onLine)
        }
        val earlyEvent = withTimeoutOrNull(hedgeMs.coerceAtLeast(MIN_HEDGE_MS)) {
            select<Int> {
                primaryJob.onAwait { 0 }
                firstToken.onAwait { 1 }
            }
        }
        if (earlyEvent != null) {
            val p = primaryJob.await()
            if (p.error == null && p.translations.isNotEmpty()) {
                return@coroutineScope AtlasStreamResult(p.translations, listOf(p.log), null)
            }
            val f = streamVlmAttempt(false, atlasId, atlasDataUrl, fallback, prompts, onLine)
            return@coroutineScope AtlasStreamResult(f.translations, listOf(p.log, f.log), f.error)
        }
        val fallbackJob = async(Dispatchers.IO) {
            streamVlmAttempt(false, atlasId, atlasDataUrl, fallback, prompts, onLine)
        }
        pickWinningOutcome(primaryJob, fallbackJob)
    }

    private suspend fun pickWinningOutcome(
        primaryJob: Deferred<VlmAttemptOutcome>,
        fallbackJob: Deferred<VlmAttemptOutcome>,
    ): AtlasStreamResult {
        val first = select<VlmAttemptOutcome> {
            primaryJob.onAwait { it }
            fallbackJob.onAwait { it }
        }
        val secondJob = if (first.isPrimary) fallbackJob else primaryJob
        return if (first.error == null && first.translations.isNotEmpty()) {
            secondJob.cancel()
            AtlasStreamResult(first.translations, listOf(first.log), null)
        } else {
            val second = secondJob.await()
            val logs = listOf(first.log, second.log)
            if (second.error == null && second.translations.isNotEmpty()) {
                AtlasStreamResult(second.translations, logs, null)
            } else {
                AtlasStreamResult(first.translations + second.translations, logs, second.error ?: first.error)
            }
        }
    }

    suspend fun streamVlmAttempt(
        isPrimary: Boolean,
        atlasId: String,
        atlasDataUrl: String,
        endpoint: AtlasVlmEndpoint,
        prompts: Pair<String, String>,
        onLine: suspend (String, String) -> Unit,
    ): VlmAttemptOutcome = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val t0 = System.nanoTime()
        val (sysPrompt, userPrompt) = prompts
        try {
            val outcome = executeStreamingRequest(endpoint, sysPrompt, userPrompt, atlasDataUrl, t0, onLine)
            val totalMs = ((System.nanoTime() - t0) / NS_PER_MS).coerceAtLeast(1L)
            val log = AtlasVlmPayloads.buildSuccessLog(
                endpoint, sysPrompt, userPrompt, atlasId, atlasDataUrl, outcome, startedAt, totalMs,
            )
            VlmAttemptOutcome(isPrimary, outcome.parsed, log, null)
        } catch (err: IOException) {
            AtlasVlmPayloads.failureOutcome(isPrimary, endpoint, userPrompt, startedAt, t0, err.message)
        } catch (err: IllegalStateException) {
            AtlasVlmPayloads.failureOutcome(isPrimary, endpoint, userPrompt, startedAt, t0, err.message)
        } catch (err: IllegalArgumentException) {
            AtlasVlmPayloads.failureOutcome(isPrimary, endpoint, userPrompt, startedAt, t0, err.message)
        } catch (err: SerializationException) {
            AtlasVlmPayloads.failureOutcome(isPrimary, endpoint, userPrompt, startedAt, t0, err.message)
        }
    }

    private suspend fun executeStreamingRequest(
        endpoint: AtlasVlmEndpoint,
        sysPrompt: String,
        userPrompt: String,
        atlasDataUrl: String,
        t0: Long,
        onLine: suspend (String, String) -> Unit,
    ): StreamReadOutcome {
        val url = AtlasVlmPayloads.buildChatCompletionsUrl(endpoint.baseUrl)
        val isOpenRouter = url.contains("openrouter.ai", ignoreCase = true)
        val headers = linkedMapOf("Authorization" to "Bearer ${endpoint.apiKey}", "Content-Type" to "application/json")
        if (isOpenRouter) {
            headers["HTTP-Referer"] = "https://mbrowser.local"
            headers["X-Title"] = "MBrowser"
        }
        val bodyObj = AtlasVlmPayloads.buildVlmBody(
            endpoint.modelName, sysPrompt, userPrompt, atlasDataUrl, endpoint.reasoningEffort, isOpenRouter,
        )
        ProxyHttpExecutor.postStream(
            url = url,
            headers = headers,
            bodyBytes = bodyObj.toString().toByteArray(Charsets.UTF_8),
            proxy = endpoint.proxy,
            proxyCredentials = endpoint.proxyCredentials,
        ).use { resp ->
            check(resp.statusCode in HTTP_OK_MIN..HTTP_OK_MAX) { "HTTP ${resp.statusCode}" }
            val ctype = resp.headers["content-type"].orEmpty().lowercase(Locale.ROOT)
            val reader = BufferedReader(InputStreamReader(resp.bodyStream, Charsets.UTF_8))
            return if (ctype.contains("event-stream")) {
                readSseResponse(reader, t0, onLine)
            } else {
                readJsonResponse(reader, t0, onLine)
            }
        }
    }

    private suspend fun readJsonResponse(
        reader: BufferedReader,
        t0: Long,
        onLine: suspend (String, String) -> Unit,
    ): StreamReadOutcome {
        val raw = reader.readText()
        val ttft = (System.nanoTime() - t0) / NS_PER_MS
        val root = runCatching { RustBridge.json.parseToJsonElement(raw).jsonObject }.getOrNull()
        val (inTok, cached, outTok) = AtlasVlmPayloads.parseUsage(root?.get("usage") as? JsonObject) ?: Triple(0, 0, 0)
        val text = root?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
        val parsed = LinkedHashMap<String, String>()
        for (ln in text.lineSequence()) {
            parseTsvStreamLine(ln)?.let { (k, v) -> if (parsed.putIfAbsent(k, v) == null) onLine(k, v) }
        }
        return StreamReadOutcome(parsed, text, ttft, inTok, cached, outTok)
    }

    private suspend fun readSseResponse(
        reader: BufferedReader,
        t0: Long,
        onLine: suspend (String, String) -> Unit,
    ): StreamReadOutcome {
        val parsed = LinkedHashMap<String, String>()
        val fullText = StringBuilder()
        var buf = ""
        var ttftMs = 0L
        var inTok = 0
        var cachedTok = 0
        var outTok = 0
        var rawLine: String? = reader.readLine()
        while (rawLine != null) {
            currentCoroutineContext().ensureActive()
            val s = rawLine.trim()
            val payload = if (s.startsWith("data:")) s.removePrefix("data:").trim() else ""
            if (payload.isNotEmpty() && payload != "[DONE]") {
                val ev = runCatching { RustBridge.json.parseToJsonElement(payload).jsonObject }.getOrNull()
                AtlasVlmPayloads.parseUsage(ev?.get("usage") as? JsonObject)
                    ?.let { (i, c, o) -> inTok = i; cachedTok = c; outTok = o }
                val delta = AtlasVlmPayloads.extractDeltaText(ev)
                if (delta.isNotEmpty()) {
                    if (ttftMs == 0L) ttftMs = (System.nanoTime() - t0) / NS_PER_MS
                    fullText.append(delta)
                    buf = flushBufferLines(buf + delta, parsed, onLine)
                }
            }
            rawLine = reader.readLine()
        }
        if (buf.isNotBlank()) {
            parseTsvStreamLine(buf)?.let { (k, v) -> if (parsed.putIfAbsent(k, v) == null) onLine(k, v) }
        }
        return StreamReadOutcome(parsed, fullText.toString(), ttftMs, inTok, cachedTok, outTok)
    }

    private suspend fun flushBufferLines(
        initial: String,
        parsed: MutableMap<String, String>,
        onLine: suspend (String, String) -> Unit,
    ): String {
        var buf = initial
        while ('\n' in buf) {
            val nl = buf.indexOf('\n')
            val one = buf.substring(0, nl)
            buf = buf.substring(nl + 1)
            parseTsvStreamLine(one)?.let { (k, v) ->
                if (parsed.putIfAbsent(k, v) == null) onLine(k, v)
            }
        }
        return buf
    }
}

private object AtlasVlmPayloads {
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
        val fallbackIn = (sysPrompt.length + userPrompt.length) / CHARS_PER_TOKEN + EST_IMAGE_TOKENS
        val effIn = if (outcome.inTokens > 0) outcome.inTokens else fallbackIn
        val effOut = if (outcome.outTokens > 0) {
            outcome.outTokens
        } else {
            (outcome.fullText.length / OUT_CHARS_PER_TOKEN).coerceAtLeast(MIN_EST_OUT_TOKENS)
        }
        val sizeKb = atlasDataUrl.length * BASE64_TO_KB_FACTOR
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
            promptTextBlocks = listOf(userPrompt.take(MAX_PROMPT_PREVIEW_LEN)),
            promptImages = listOf(PromptImageRefDto(atlasId, atlasDataUrl, sizeKb)),
            responsePreview = outcome.fullText.take(MAX_RESPONSE_PREVIEW_LEN),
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
        val totalMs = ((System.nanoTime() - t0) / NS_PER_MS).coerceAtLeast(1L)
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
            promptTextBlocks = listOf(userPrompt.take(MAX_ERR_PROMPT_LEN)),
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
        put("temperature", VLM_TEMPERATURE)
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
