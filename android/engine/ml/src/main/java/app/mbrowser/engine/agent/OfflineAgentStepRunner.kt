package app.mbrowser.engine.agent

import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json

internal const val STATS_ARRAY_SIZE = 5
private const val STAT_PROMPT_TOKENS = 0
private const val STAT_COMPLETION_TOKENS = 1
private const val STAT_PREFILL_MS = 2
private const val STAT_DECODE_MS = 3
private const val STAT_TOTAL_MS = 4
private const val NANOS_PER_MS = 1_000_000L

internal class AgentStepOutcome(
    val command: OfflineCommand? = null,
    val action: OfflineAction? = null,
    val pluginToolName: String? = null,
    val terminalMessage: String? = null,
    val logSuccess: (String?) -> Unit = {},
    val logError: (String) -> Unit = {},
)

internal class AgentStepRequest(
    val handle: Long,
    val modelName: String,
    val config: LocalLlmConfig,
    val cancellation: OfflineAgentNative.Cancellation,
    val goal: String,
    val mode: String,
    val history: String,
    val snapshotPromptData: String,
    val observations: List<String>,
    val loadMs: Long,
    val onInference: (OfflineInference) -> Unit,
    val onStream: (text: String, outputTokens: Int, ttftMs: Long) -> Unit,
    val setUnfinished: ((() -> Unit)?) -> Unit,
    val onLoadConsumed: () -> Unit,
    val pluginTools: List<OfflinePluginToolSpec>,
    val pluginToolNames: Set<String>,
    val grammar: String,
)

private fun logStepInference(
    req: AgentStepRequest,
    prompt: OfflinePrompt,
    text: String,
    stats: LongArray,
    command: OfflineCommand?,
    error: String? = null,
    observation: String? = null,
) {
    req.setUnfinished(null)
    req.onInference(
        OfflineInference(
            prompt = prompt,
            output = text,
            promptTokens = stats[STAT_PROMPT_TOKENS].toInt(),
            outputTokens = stats[STAT_COMPLETION_TOKENS].toInt(),
            loadMs = req.loadMs,
            prefillMs = stats[STAT_PREFILL_MS],
            ttftMs = stats[STAT_DECODE_MS],
            inferenceMs = stats[STAT_TOTAL_MS],
            command = command,
            observation = observation,
            error = error,
        ),
    )
    req.onLoadConsumed()
}

private fun invokeStepCompletion(
    req: AgentStepRequest,
    prompt: OfflinePrompt,
    stats: LongArray,
): ByteArray? {
    val started = System.nanoTime()
    val emitTimeout = {
        val elapsedMs = (System.nanoTime() - started) / NANOS_PER_MS
        req.onInference(
            OfflineInference(
                prompt, "", 0, 0, req.loadMs, 0L, 0L, elapsedMs,
                error = OFFLINE_TIMEOUT_LOG,
            ),
        )
    }
    req.setUnfinished(emitTimeout)
    val output = try {
        val extractor = OfflineJsonStreamExtractor()
        val sink = OfflineAgentNative.TokenSink { piece, generated, ttftMs ->
            extractor.feed(piece)?.let { liveText -> req.onStream(liveText, generated, ttftMs) }
        }
        val formatted = formatPromptWithNativeTemplate(
            handle = req.handle,
            modelName = req.modelName,
            config = req.config,
            prompt = prompt,
            thinkDisabled = true,
        )
        OfflineAgentNative.completeStreaming(
            req.handle,
            formatted.encodeToByteArray(),
            req.grammar,
            req.cancellation,
            sink,
            stats,
        )
    } catch (failure: IllegalStateException) {
        val msg = failure.message ?: mlStr(R.string.ml_offline_model_err, "Local model error")
        logStepInference(req, prompt, "", stats, null, error = msg)
        throw failure
    }
    if (output != null) {
        req.setUnfinished { logStepInference(req, prompt, "", stats, null, error = OFFLINE_TIMEOUT_LOG) }
    }
    return output
}

private fun decodeAgentStepOutcome(
    req: AgentStepRequest,
    prompt: OfflinePrompt,
    stats: LongArray,
    output: ByteArray?,
): AgentStepOutcome {
    if (output == null) {
        logStepInference(req, prompt, "", stats, null, error = OFFLINE_TIMEOUT_LOG)
        return AgentStepOutcome(terminalMessage = OFFLINE_TIMEOUT)
    }
    if (output.isEmpty()) {
        logStepInference(
            req, prompt, "", stats, null,
            error = mlStr(R.string.ml_offline_ctx_exceeded, "Context exceeds local model limit"),
        )
        return AgentStepOutcome(
            terminalMessage = mlStr(
                R.string.ml_offline_ctx_too_long,
                "Request and page data exceed the local model context. " +
                    "Shorten your prompt or disable page context.",
            ),
        )
    }
    val text = output.decodeToString()
    val parsed = runCatching { Json.decodeFromString<OfflineCommand>(text) }.getOrNull()
    val action = parsed?.validated()
    val pluginToolName = parsed?.validatedPluginTool(req.pluginToolNames)
    if (parsed == null || (action == null && pluginToolName == null)) {
        val err = mlStr(R.string.ml_offline_incomplete_cmd, "Model returned an incomplete command")
        logStepInference(req, prompt, text, stats, parsed, error = err)
        return AgentStepOutcome(
            terminalMessage = mlStr(
                R.string.ml_offline_incomplete_msg,
                "Local model returned an incomplete response. Refine your request or split it into steps.",
            ),
        )
    }
    return AgentStepOutcome(
        command = parsed,
        action = action,
        pluginToolName = pluginToolName,
        logSuccess = { obs -> logStepInference(req, prompt, text, stats, parsed, observation = obs) },
        logError = { err -> logStepInference(req, prompt, text, stats, parsed, error = err) },
    )
}

internal suspend fun completeAgentStep(req: AgentStepRequest): AgentStepOutcome {
    val turnNonce = generateTurnNonce()
    var prompt = offlinePrompt(
        req.goal, req.mode, req.history, req.snapshotPromptData, req.observations,
        compact = false, nonce = turnNonce, pluginTools = req.pluginTools,
    )
    var stats = LongArray(STATS_ARRAY_SIZE)
    var output = invokeStepCompletion(req, prompt, stats)
    if (output?.isEmpty() == true) {
        logStepInference(
            req, prompt, "", stats, null,
            error = mlStr(
                R.string.ml_offline_compact_retry,
                "Context exceeded model window. Retrying with trimmed page data.",
            ),
        )
        prompt = offlinePrompt(
            req.goal, req.mode, req.history, req.snapshotPromptData, req.observations,
            compact = true, nonce = turnNonce, pluginTools = req.pluginTools,
        )
        stats = LongArray(STATS_ARRAY_SIZE)
        output = invokeStepCompletion(req, prompt, stats)
    }
    currentCoroutineContext().ensureActive()
    return decodeAgentStepOutcome(req, prompt, stats, output)
}
