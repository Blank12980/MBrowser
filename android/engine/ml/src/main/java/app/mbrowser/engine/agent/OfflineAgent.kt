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
import java.io.File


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

    fun validatedPluginTool(allowedNames: Set<String>): String? =
        action.takeIf { it in allowedNames && id == null && text != null && text.length <= MAX_CMD_TEXT_LEN }
}

private const val MAX_CMD_TEXT_LEN = 3_200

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
private const val NANOS_PER_MILLISECOND = 1_000_000L
private const val MAX_AGENT_STEPS = 6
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
        pluginTools: List<OfflinePluginToolSpec> = emptyList(),
        executePluginTool: suspend (String, String, T) -> OfflineObservation = { _, _, _ ->
            OfflineObservation("Plugin tool unavailable", false)
        },
        onPluginTool: (String, String, OfflineObservation) -> Unit = { _, _, _ -> },
    ): String = withContext(Dispatchers.Default) {
        val validPluginTools = sanitizeOfflinePluginTools(pluginTools)
        val grammar = buildOfflineGrammar(validPluginTools)
        val pluginToolNames = validPluginTools.mapTo(mutableSetOf()) { it.qualifiedName }
        // The turn timeout cancels the coroutine before the step can log itself, so the
        // pending record is emitted after the timeout instead.
        var unfinished: (() -> Unit)? = null
        withTimeoutOrNull(OFFLINE_TURN_TIMEOUT_MS) {
            val job = checkNotNull(currentCoroutineContext()[Job])
            val cancellation = OfflineAgentNative.Cancellation(job, System.nanoTime() + OFFLINE_TURN_TIMEOUT_NS)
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
                val initialLoadMs = (System.nanoTime() - loadStarted) / NANOS_PER_MILLISECOND
                runSelectedMode(
                    handle, model.name, config, cancellation, initialLoadMs, goal, mode, history,
                    context, execute, onTool, onPhase, onInference, onStream,
                    freeChatOnly, validPluginTools, pluginToolNames, grammar,
                    executePluginTool, onPluginTool, { unfinished = it },
                )
            }
        } ?: OFFLINE_TIMEOUT.also { unfinished?.invoke() }
    }

    private suspend fun <T : OfflineAgentContext> runSelectedMode(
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
        freeChatOnly: Boolean,
        pluginTools: List<OfflinePluginToolSpec>,
        pluginToolNames: Set<String>,
        grammar: String,
        executePluginTool: suspend (String, String, T) -> OfflineObservation,
        onPluginTool: (String, String, OfflineObservation) -> Unit,
        setUnfinished: ((() -> Unit)?) -> Unit,
    ): String = if (freeChatOnly) {
        runFreeChatSession(
            req = FreeChatRequest(
                handle, modelName, config, cancellation, initialLoadMs, goal, history, context(true).promptData,
            ),
            onPhase = onPhase,
            onInference = onInference,
            onStream = onStream,
        )
    } else {
        runAgentLoop(
            handle, modelName, config, cancellation, initialLoadMs, goal, mode, history,
            context, execute, onTool, onPhase, onInference, onStream, setUnfinished,
            pluginTools, pluginToolNames, grammar, executePluginTool, onPluginTool,
        )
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
        pluginTools: List<OfflinePluginToolSpec>,
        pluginToolNames: Set<String>,
        grammar: String,
        executePluginTool: suspend (String, String, T) -> OfflineObservation,
        onPluginTool: (String, String, OfflineObservation) -> Unit,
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
                pluginTools = pluginTools,
                pluginToolNames = pluginToolNames,
                grammar = grammar,
                executePluginTool = executePluginTool,
                onPluginTool = onPluginTool,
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
        pluginTools: List<OfflinePluginToolSpec>,
        pluginToolNames: Set<String>,
        grammar: String,
        executePluginTool: suspend (String, String, T) -> OfflineObservation,
        onPluginTool: (String, String, OfflineObservation) -> Unit,
    ): String? {
        val snapshot = context(true)
        onPhase(mlStr(R.string.ml_offline_thinking, "Thinking on device"))
        val step = completeAgentStep(
            AgentStepRequest(
                handle, modelName, config, cancellation, goal, mode, history,
                snapshot.promptData, observations, loadMs, onInference, onStream,
                setUnfinished, onLoadConsumed, pluginTools, pluginToolNames, grammar,
            ),
        )
        val parsed = step.command
        val pluginName = step.pluginToolName
        val action = step.action
        return when {
            step.terminalMessage != null -> step.terminalMessage
            parsed != null && pluginName != null -> dispatchPluginToolStep(
                step, pluginName, parsed, snapshot, observations, seen, onPhase, executePluginTool, onPluginTool,
            )
            parsed == null || action == null -> step.terminalMessage
            action == OfflineAction.DONE || action == OfflineAction.ASK_USER -> {
                step.logSuccess(null)
                parsed.text.orEmpty()
            }
            else -> dispatchBuiltinActionStep(
                step, action, parsed, snapshot, observations, seen, onPhase, execute, onTool,
            )
        }
    }

    private suspend fun <T : OfflineAgentContext> dispatchPluginToolStep(
        step: AgentStepOutcome,
        pluginName: String,
        parsed: OfflineCommand,
        snapshot: T,
        observations: MutableList<String>,
        seen: MutableSet<Pair<String, OfflineCommand>>,
        onPhase: (String) -> Unit,
        executePluginTool: suspend (String, String, T) -> OfflineObservation,
        onPluginTool: (String, String, OfflineObservation) -> Unit,
    ): String? {
        if (!seen.add(snapshot.scope to parsed)) {
            return stopRepeatedAction(step, observations)
        }
        onPhase(mlStr(R.string.ml_offline_running_cmd, "Running browser command"))
        val argsText = parsed.text.orEmpty()
        val observation = runCatching { executePluginTool(pluginName, argsText, snapshot) }.getOrElse { f ->
            if (f !is CancellationException) {
                step.logError(f.message ?: mlStr(R.string.ml_offline_cmd_failed, "Browser command failed"))
            }
            throw f
        }
        step.logSuccess(observation.text)
        onPluginTool(pluginName, argsText, observation)
        observations += "$pluginName: ${observation.text.take(OBSERVATION_LOG_CHARS)}"
        return if (observation.terminal) observation.text else null
    }

    private suspend fun <T : OfflineAgentContext> dispatchBuiltinActionStep(
        step: AgentStepOutcome,
        action: OfflineAction,
        parsed: OfflineCommand,
        snapshot: T,
        observations: MutableList<String>,
        seen: MutableSet<Pair<String, OfflineCommand>>,
        onPhase: (String) -> Unit,
        execute: suspend (OfflineAction, OfflineCommand, T) -> OfflineObservation,
        onTool: (OfflineAction, OfflineCommand, OfflineObservation) -> Unit,
    ): String? {
        if (!seen.add(snapshot.scope to parsed)) {
            return stopRepeatedAction(step, observations)
        }
        onPhase(mlStr(R.string.ml_offline_running_cmd, "Running browser command"))
        val observation = runCommandChecked(action, parsed, snapshot, execute, step.logError)
        step.logSuccess(observation.text)
        onTool(action, parsed, observation)
        observations += "${action.wire}: ${observation.text.take(OBSERVATION_LOG_CHARS)}"
        return if (observation.terminal) observation.text else null
    }

    private fun stopRepeatedAction(step: AgentStepOutcome, observations: List<String>): String {
        step.logError(mlStr(R.string.ml_offline_repeat_err, "Repeated action"))
        return mlStr(
            R.string.ml_offline_repeat_stop,
            "Assistant stopped repeated action. %1\$s",
            observations.lastOrNull().orEmpty(),
        )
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
}

