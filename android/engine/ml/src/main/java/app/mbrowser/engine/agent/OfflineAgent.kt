package app.mbrowser.engine.agent

import androidx.annotation.Keep
import androidx.annotation.StringRes
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom


const val OFFLINE_AGENT_ID = "offline-agent-qwen35"
val OFFLINE_AGENT_LABEL: String
    get() = mlStr(R.string.ml_offline_agent_label, "On device · Qwen3.5")

enum class AgentArgument { NONE, TEXT, ID }

enum class OfflineAction(
    val wire: String,
    @param:StringRes val descriptionRes: Int,
    private val fallbackDescription: String,
    val argument: AgentArgument = AgentArgument.NONE,
) {
    DONE("done", R.string.ml_act_done, "Reply to the user and finish the task", AgentArgument.TEXT),
    ASK_USER("ask_user", R.string.ml_act_ask, "Ask the user a clarifying question", AgentArgument.TEXT),
    TABS("tabs", R.string.ml_act_tabs, "Show tabs in the current mode"),
    NEW_TAB("new_tab", R.string.ml_act_new_tab, "Open a new tab"),
    SELECT_TAB("select_tab", R.string.ml_act_select_tab, "Switch to a tab by number", AgentArgument.ID),
    CLOSE_TAB("close_tab", R.string.ml_act_close_tab, "Close a tab by number after confirmation", AgentArgument.ID),
    BACK("back", R.string.ml_act_back, "Go back to the previous page"),
    FORWARD("forward", R.string.ml_act_forward, "Go forward to the next page"),
    HISTORY("history", R.string.ml_act_history, "Search pages in history", AgentArgument.TEXT),
    SHOW_HISTORY("show_history", R.string.ml_act_show_history, "Open history screen"),
    SAVED("saved", R.string.ml_act_saved, "Search offline copies", AgentArgument.TEXT),
    OPEN_SAVED("open_saved", R.string.ml_act_open_saved, "Open an offline copy by number", AgentArgument.ID),
    FIND("find", R.string.ml_act_find, "Find text on the current page", AgentArgument.TEXT),
    SCROLL_UP("scroll_up", R.string.ml_act_scroll_up, "Scroll page up"),
    SCROLL_DOWN("scroll_down", R.string.ml_act_scroll_down, "Scroll page down"),
    CLICK_LINK("click_link", R.string.ml_act_click_link, "Open a page link by number", AgentArgument.ID),
    DOWNLOAD_LINK("download_link", R.string.ml_act_download_link, "Download file from a page link", AgentArgument.ID),
    NAVIGATE("navigate", R.string.ml_act_navigate, "Open an HTTP(S) URL", AgentArgument.TEXT),
    SEARCH("search", R.string.ml_act_search, "Search using the selected search engine", AgentArgument.TEXT),
    THEME("theme", R.string.ml_act_theme, "Change theme: system, light, or dark", AgentArgument.TEXT),
    SUMMARIZE_DOCUMENT(
        "summarize_document",
        R.string.ml_act_summarize_doc,
        "Read and summarize the open document or book",
    ),
    SEARCH_BOOK("search_book", R.string.ml_act_search_book, "Search a passage in the open book or library", AgentArgument.TEXT),
    BOOKMARKS("bookmarks", R.string.ml_act_bookmarks, "Show or search browser bookmarks", AgentArgument.TEXT),
    TRANSLATE_PAGE("translate_page", R.string.ml_act_translate_page, "Translate the current page"),
    READER_MODE("reader_mode", R.string.ml_act_reader_mode, "Toggle reader mode"),
    TOGGLE_PROXY("toggle_proxy", R.string.ml_act_toggle_proxy, "Toggle proxy after confirmation");

    val description: String
        get() = mlStr(descriptionRes, fallbackDescription)
}

@Serializable
data class OfflineCommand(val action: String, val text: String? = null, val id: Int? = null) {
    fun validated(): OfflineAction? {
        val tool = OfflineAction.entries.firstOrNull { it.wire == action } ?: return null
        val valid = when (tool.argument) {
            AgentArgument.NONE -> text == null && id == null
            AgentArgument.TEXT -> id == null && text != null && text.isNotBlank() && text.length <= 3_200
            AgentArgument.ID -> text == null && id != null && id in 1..100
        }
        return tool.takeIf { valid }
    }
}

data class OfflineObservation(val text: String, val terminal: Boolean = false)

interface OfflineAgentContext {
    val promptData: String
    val scope: String
}

/** One local completion as the AI log shows it. Times are in milliseconds. */
data class OfflineInference(
    val prompt: OfflinePrompt,
    val output: String,
    val promptTokens: Int,
    val outputTokens: Int,
    val loadMs: Long,
    val prefillMs: Long,
    val ttftMs: Long,
    val inferenceMs: Long,
    val command: OfflineCommand? = null,
    val observation: String? = null,
    val error: String? = null,
)

internal val OFFLINE_TIMEOUT: String
    get() = mlStr(R.string.ml_offline_timeout, "Offline assistant timed out.")
internal val OFFLINE_TIMEOUT_LOG: String
    get() = mlStr(R.string.ml_offline_timeout_log, "Timed out")
private const val OFFLINE_TURN_TIMEOUT_MS = 90_000L
private const val OFFLINE_TURN_TIMEOUT_NS = 90_000_000_000L
private const val MIN_SLM_THREADS = 2
private const val MAX_SLM_THREADS = 4
private const val NANOS_PER_MILLISECOND = 1_000_000L
private const val MAX_AGENT_STEPS = 6
private const val STATS_ARRAY_SIZE = 5
private const val STAT_PROMPT_TOKENS = 0
private const val STAT_COMPLETION_TOKENS = 1
private const val STAT_PREFILL_MS = 2
private const val STAT_DECODE_MS = 3
private const val STAT_TOTAL_MS = 4
private const val OBSERVATION_LOG_CHARS = 750

/** The model emits one typed command at a time. Only the browser can execute it. */
class OfflineAgent {
    suspend fun <T : OfflineAgentContext> run(
        model: File,
        goal: String,
        mode: String,
        history: String,
        context: suspend (includePage: Boolean) -> T,
        execute: suspend (OfflineAction, OfflineCommand, T) -> OfflineObservation,
        onTool: (OfflineAction, OfflineCommand, OfflineObservation) -> Unit,
        onPhase: (String) -> Unit,
        onInference: (OfflineInference) -> Unit = {},
        onStream: (text: String, outputTokens: Int, ttftMs: Long) -> Unit = { _, _, _ -> },
        config: LocalLlmConfig = LocalLlmConfig(),
        freeChatOnly: Boolean = false,
    ): String = withContext(Dispatchers.Default) {
        // The turn timeout cancels the coroutine before the step can log itself, so the
        // pending record is emitted after the timeout instead.
        var unfinished: (() -> Unit)? = null
        withTimeoutOrNull(OFFLINE_TURN_TIMEOUT_MS) {
            val job = checkNotNull(currentCoroutineContext()[Job])
            val deadline = System.nanoTime() + OFFLINE_TURN_TIMEOUT_NS
            val cancellation = OfflineAgentNative.Cancellation(job, deadline)
            val direct = if (freeChatOnly) null else directOfflineCommand(goal.takeIf { mode == "chat" }.orEmpty())
            if (direct != null) {
                val action = checkNotNull(direct.validated())
                val observation = execute(action, direct, context(false))
                onTool(action, direct, observation)
                return@withTimeoutOrNull observation.text
            }
            onPhase(mlStr(R.string.ml_offline_loading_model, "Loading local model"))
            val loadStarted = System.nanoTime()
            OfflineMlRuntimePool.withLocalSlm(model, cancellation, config) { handle ->
                // The load belongs to the first completion of the turn only.
                val initialLoadMs = (System.nanoTime() - loadStarted) / NANOS_PER_MILLISECOND
                if (freeChatOnly) {
                    runFreeChatSession(
                        req = FreeChatRequest(
                            handle = handle,
                            modelName = model.name,
                            config = config,
                            cancellation = cancellation,
                            initialLoadMs = initialLoadMs,
                            goal = goal,
                            history = history,
                            snapshotData = context(true).promptData,
                        ),
                        onPhase = onPhase,
                        onInference = onInference,
                        onStream = onStream,
                    )
                } else {
                    runAgentLoop(
                        handle = handle,
                        modelName = model.name,
                        config = config,
                        cancellation = cancellation,
                        initialLoadMs = initialLoadMs,
                        goal = goal,
                        mode = mode,
                        history = history,
                        context = context,
                        execute = execute,
                        onTool = onTool,
                        onPhase = onPhase,
                        onInference = onInference,
                        onStream = onStream,
                        setUnfinished = { unfinished = it },
                    )
                }
            }
        } ?: OFFLINE_TIMEOUT.also { unfinished?.invoke() }
    }

    private suspend fun <T : OfflineAgentContext> runAgentLoop(
        handle: Long,
        modelName: String,
        config: LocalLlmConfig,
        cancellation: OfflineAgentNative.Cancellation,
        initialLoadMs: Long,
        goal: String,
        mode: String,
        history: String,
        context: suspend (includePage: Boolean) -> T,
        execute: suspend (OfflineAction, OfflineCommand, T) -> OfflineObservation,
        onTool: (OfflineAction, OfflineCommand, OfflineObservation) -> Unit,
        onPhase: (String) -> Unit,
        onInference: (OfflineInference) -> Unit,
        onStream: (text: String, outputTokens: Int, ttftMs: Long) -> Unit,
        setUnfinished: ((() -> Unit)?) -> Unit,
    ): String {
        currentCoroutineContext().ensureActive()
        if (!cancellation.active()) return OFFLINE_TIMEOUT
        check(handle != 0L) { mlStr(R.string.ml_offline_start_failed, "Failed to start local model") }
        var loadMs = initialLoadMs
        val observations = mutableListOf<String>()
        val seen = mutableSetOf<Pair<String, OfflineCommand>>()
        var terminalResult: String? = null
        var stepIndex = 0
        while (stepIndex < MAX_AGENT_STEPS && terminalResult == null) {
            terminalResult = executeAgentStep(
                handle = handle,
                modelName = modelName,
                config = config,
                cancellation = cancellation,
                goal = goal,
                mode = mode,
                history = history,
                context = context,
                execute = execute,
                onTool = onTool,
                onPhase = onPhase,
                onInference = onInference,
                onStream = onStream,
                setUnfinished = setUnfinished,
                loadMs = loadMs,
                onLoadConsumed = { loadMs = 0L },
                observations = observations,
                seen = seen,
            )
            stepIndex++
        }
        return terminalResult ?: mlStr(
            R.string.ml_offline_step_limit,
            "Step limit reached. %1\$s",
            observations.lastOrNull().orEmpty(),
        )
    }

    private suspend fun <T : OfflineAgentContext> executeAgentStep(
        handle: Long,
        modelName: String,
        config: LocalLlmConfig,
        cancellation: OfflineAgentNative.Cancellation,
        goal: String,
        mode: String,
        history: String,
        context: suspend (includePage: Boolean) -> T,
        execute: suspend (OfflineAction, OfflineCommand, T) -> OfflineObservation,
        onTool: (OfflineAction, OfflineCommand, OfflineObservation) -> Unit,
        onPhase: (String) -> Unit,
        onInference: (OfflineInference) -> Unit,
        onStream: (text: String, outputTokens: Int, ttftMs: Long) -> Unit,
        setUnfinished: ((() -> Unit)?) -> Unit,
        loadMs: Long,
        onLoadConsumed: () -> Unit,
        observations: MutableList<String>,
        seen: MutableSet<Pair<String, OfflineCommand>>,
    ): String? {
        val snapshot = context(true)
        onPhase(mlStr(R.string.ml_offline_thinking, "Thinking on device"))
        val step = completeAgentStep(
            handle = handle,
            modelName = modelName,
            config = config,
            cancellation = cancellation,
            goal = goal,
            mode = mode,
            history = history,
            snapshotPromptData = snapshot.promptData,
            observations = observations,
            loadMs = loadMs,
            onInference = onInference,
            onStream = onStream,
            setUnfinished = setUnfinished,
            onLoadConsumed = onLoadConsumed,
        )
        val parsed = step.command
        val action = step.action
        return when {
            step.terminalMessage != null -> step.terminalMessage
            parsed == null || action == null -> step.terminalMessage
            action == OfflineAction.DONE || action == OfflineAction.ASK_USER -> {
                step.logSuccess(null)
                parsed.text.orEmpty()
            }
            !seen.add(snapshot.scope to parsed) -> {
                step.logError(mlStr(R.string.ml_offline_repeat_err, "Repeated action"))
                mlStr(
                    R.string.ml_offline_repeat_stop,
                    "Assistant stopped repeated action. %1\$s",
                    observations.lastOrNull().orEmpty(),
                )
            }
            else -> {
                onPhase(mlStr(R.string.ml_offline_running_cmd, "Running browser command"))
                val observation = runCommandChecked(action, parsed, snapshot, execute, step.logError)
                step.logSuccess(observation.text)
                onTool(action, parsed, observation)
                observations += "${action.wire}: ${observation.text.take(OBSERVATION_LOG_CHARS)}"
                if (observation.terminal) observation.text else null
            }
        }
    }

    private suspend fun completeAgentStep(
        handle: Long,
        modelName: String,
        config: LocalLlmConfig,
        cancellation: OfflineAgentNative.Cancellation,
        goal: String,
        mode: String,
        history: String,
        snapshotPromptData: String,
        observations: List<String>,
        loadMs: Long,
        onInference: (OfflineInference) -> Unit,
        onStream: (text: String, outputTokens: Int, ttftMs: Long) -> Unit,
        setUnfinished: ((() -> Unit)?) -> Unit,
        onLoadConsumed: () -> Unit,
    ): AgentStepOutcome {
        val turnNonce = generateTurnNonce()
        var prompt = offlinePrompt(goal, mode, history, snapshotPromptData, observations, compact = false, nonce = turnNonce)
        var stats = LongArray(STATS_ARRAY_SIZE)
        var text = ""
        var command: OfflineCommand? = null
        fun log(error: String? = null, observation: String? = null) {
            setUnfinished(null)
            onInference(
                OfflineInference(
                    prompt = prompt,
                    output = text,
                    promptTokens = stats[STAT_PROMPT_TOKENS].toInt(),
                    outputTokens = stats[STAT_COMPLETION_TOKENS].toInt(),
                    loadMs = loadMs,
                    prefillMs = stats[STAT_PREFILL_MS],
                    ttftMs = stats[STAT_DECODE_MS],
                    inferenceMs = stats[STAT_TOTAL_MS],
                    command = command,
                    observation = observation,
                    error = error,
                ),
            )
            onLoadConsumed()
        }

        fun complete(): ByteArray? {
            val started = System.nanoTime()
            setUnfinished {
                onInference(
                    OfflineInference(
                        prompt, "", 0, 0, loadMs, 0L, 0L,
                        (System.nanoTime() - started) / NANOS_PER_MILLISECOND,
                        error = OFFLINE_TIMEOUT_LOG,
                    ),
                )
            }
            val output = try {
                val extractor = OfflineJsonStreamExtractor()
                val sink = OfflineAgentNative.TokenSink { piece, generated, ttftMs ->
                    extractor.feed(piece)?.let { liveText -> onStream(liveText, generated, ttftMs) }
                }
                val formatted = formatPromptWithNativeTemplate(
                    handle = handle,
                    modelName = modelName,
                    config = config,
                    prompt = prompt,
                    thinkDisabled = true,
                )
                OfflineAgentNative.completeStreaming(
                    handle,
                    formatted.encodeToByteArray(),
                    offlineGrammar,
                    cancellation,
                    sink,
                    stats,
                )
            } catch (failure: IllegalStateException) {
                log(error = failure.message ?: mlStr(R.string.ml_offline_model_err, "Local model error"))
                throw failure
            }
            if (output != null) setUnfinished { log(error = OFFLINE_TIMEOUT_LOG) }
            return output
        }

        var output = complete()
        if (output?.isEmpty() == true) {
            log(
                error = mlStr(
                    R.string.ml_offline_compact_retry,
                    "Context exceeded model window. Retrying with trimmed page data.",
                ),
            )
            prompt = offlinePrompt(goal, mode, history, snapshotPromptData, observations, compact = true, nonce = turnNonce)
            stats = LongArray(STATS_ARRAY_SIZE)
            output = complete()
        }
        currentCoroutineContext().ensureActive()
        return when {
            output == null -> {
                log(error = OFFLINE_TIMEOUT_LOG)
                AgentStepOutcome(terminalMessage = OFFLINE_TIMEOUT)
            }
            output.isEmpty() -> {
                log(error = mlStr(R.string.ml_offline_ctx_exceeded, "Context exceeds local model limit"))
                AgentStepOutcome(
                    terminalMessage = mlStr(
                        R.string.ml_offline_ctx_too_long,
                        "Request and page data exceed the local model context. " +
                            "Shorten your prompt or disable page context.",
                    ),
                )
            }
            else -> {
                text = output.decodeToString()
                command = runCatching { Json.decodeFromString<OfflineCommand>(text) }.getOrNull()
                val parsed = command
                val action = parsed?.validated()
                if (parsed == null || action == null) {
                    log(error = mlStr(R.string.ml_offline_incomplete_cmd, "Model returned an incomplete command"))
                    AgentStepOutcome(
                        terminalMessage = mlStr(
                            R.string.ml_offline_incomplete_msg,
                            "Local model returned an incomplete response. " +
                                "Refine your request or split it into steps.",
                        ),
                    )
                } else {
                    AgentStepOutcome(
                        command = parsed,
                        action = action,
                        logSuccess = { obs -> log(observation = obs) },
                        logError = { err -> log(error = err) },
                    )
                }
            }
        }
    }

    private suspend fun <T : OfflineAgentContext> runCommandChecked(
        action: OfflineAction,
        parsed: OfflineCommand,
        snapshot: T,
        execute: suspend (OfflineAction, OfflineCommand, T) -> OfflineObservation,
        logError: (String) -> Unit,
    ): OfflineObservation = runCatching {
        execute(action, parsed, snapshot)
    }.getOrElse { failure ->
        if (failure !is CancellationException) {
            logError(failure.message ?: mlStr(R.string.ml_offline_cmd_failed, "Browser command failed"))
        }
        throw failure
    }

    private class AgentStepOutcome(
        val command: OfflineCommand? = null,
        val action: OfflineAction? = null,
        val terminalMessage: String? = null,
        val logSuccess: (String?) -> Unit = {},
        val logError: (String) -> Unit = {},
    )
}

