package app.mbrowser.viewmodel

import android.net.Uri
import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageHttpServer
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineAgent
import app.mbrowser.engine.agent.OfflineAgentContext
import app.mbrowser.engine.agent.OfflineCommand
import app.mbrowser.engine.agent.OfflineInference
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.AiToolCallRecordDto
import app.mbrowser.rust.AiToolSpecDto
import app.mbrowser.rust.StageTimingDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.UUID

internal interface OfflineAgentNavHooks {
    fun createTab(incognito: Boolean)
    fun selectTab(tabId: String)
    fun closeTab(tabId: String)
    fun browserBack()
    fun goForward(tabId: String)
    fun openHistoryScreen()
    fun openOfflineReadingItem(item: ReadingListEntry)
    fun startDownload(url: String)
    fun navigateToUrl(url: String, replaceHistory: Boolean)
    fun toggleReaderMode() = Unit
    fun translateActivePage() = Unit
    fun toggleQuickProxy(): Boolean = false
    suspend fun readActiveDocumentExcerpt(maxChars: Int): String? = null
    suspend fun searchBookContent(query: String, maxHits: Int): String? = null
}

/**
 * Runs on-device LLM assistant turns using [OfflineAgent] and dispatches validated offline browser actions.
 */

internal object OfflineAgentSupportConsts {
    const val MAX_TOOL_PREVIEW_CHARS = 500
    const val MAX_RESPONSE_PREVIEW_CHARS = 800
    const val MILLIS_PER_SEC_F = 1000.0
}

internal fun buildOfflineAgentTelemetry(
    inference: OfflineInference,
    mode: String,
    modelDisplayName: String,
    ): AiRequestTelemetryDto {
    val command = inference.command
    val action = command?.validated()
    val answered = action == OfflineAction.DONE || action == OfflineAction.ASK_USER
    val produced = inference.ttftMs > 0L
    val afterFirstToken = (inference.inferenceMs - inference.ttftMs).coerceAtLeast(0L)
    return AiRequestTelemetryDto(
        id = "offline-agent-${UUID.randomUUID()}",
        timestampMs = System.currentTimeMillis(),
        feature = "agent",
        provider = appStr(R.string.offline_on_device_llamacpp, "On-device · llama.cpp"),
        modelName = modelDisplayName,
        role = AiModelRole.LLM.wire,
        status = if (inference.error == null) "success" else "error",
        proxyUsed = "local_device",
        promptTextBlocks = listOf("[system] ${inference.prompt.system}", "[user · $mode] ${inference.prompt.payload}"),
        providedTools = OfflineAction.entries.map { AiToolSpecDto(it.wire, it.description) },
        calledTools = if (command == null || action == null || answered) emptyList() else listOf(
            AiToolCallRecordDto(
                name = action.wire,
                description = action.description,
                argumentsJson = JSONObject().apply {
                    command.text?.let { put("text", it) }
                    command.id?.let { put("id", it) }
                }.toString(),
                resultSummary = inference.observation.orEmpty().take(OfflineAgentSupportConsts.MAX_TOOL_PREVIEW_CHARS),
            ),
        ),
        responsePreview = (if (answered) command.text.orEmpty() else inference.output)
            .take(OfflineAgentSupportConsts.MAX_RESPONSE_PREVIEW_CHARS),
        inputTokens = inference.promptTokens,
        outputTokens = inference.outputTokens,
        totalTokens = inference.promptTokens + inference.outputTokens,
        ttftMs = if (produced) inference.loadMs + inference.ttftMs else 0L,
        tokensPerSec = if (afterFirstToken > 0L && inference.outputTokens > 1) {
            (inference.outputTokens - 1) * OfflineAgentSupportConsts.MILLIS_PER_SEC_F / afterFirstToken
        } else {
            0.0
        },
        totalDurationMs = inference.loadMs + inference.inferenceMs,
        stageTimings = buildList {
            if (inference.loadMs > 0L) {
                add(StageTimingDto(appStr(R.string.offline_loading_model, "Loading model"), inference.loadMs))
            }
            if (produced) {
                add(StageTimingDto("Prefill", inference.prefillMs))
                add(StageTimingDto("Decode", (inference.inferenceMs - inference.prefillMs).coerceAtLeast(0L)))
            }
        },
        errorMessage = inference.error,
    )
    }


internal fun formatOfflineBrowserContext(
    tabs: List<BrowserTabState>,
    saved: List<ReadingListEntry>,
    dom: JSONObject?,
    includePage: Boolean,
    tab: BrowserTabState,
    pageText: String,
): String = buildString {
    appendLine("Tabs (id: title):")
    tabs.take(MAX_PROMPT_TABS).forEachIndexed { index, item -> appendLine("${index + 1}: ${item.title.take(MAX_TAB_TITLE)}") }
    if (includePage) appendLine("Current page title: ${tab.title.take(MAX_TITLE_CHARS)}")
    val links = dom?.optJSONArray("links")
    if (links != null && links.length() > 0) {
        appendLine("Page links (element id: label):")
        for (index in 0 until links.length().coerceAtMost(MAX_PROMPT_LINKS)) {
            val link = links.optJSONObject(index)
            if (link != null) appendLine("${link.optInt("id")}: ${link.optString("label").take(MAX_LINK_LABEL)}")
        }
    }
    if (pageText.isNotBlank()) {
        appendLine("Page text:")
        appendLine(pageText.take(MAX_PAGE_TEXT_CHARS))
    }
    if (saved.isNotEmpty()) appendLine("Saved items available: ${saved.size}")
}

internal suspend fun handleOfflineScrollAction(
    action: OfflineAction,
    domAction: suspend (String) -> JSONObject?,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation = when (domAction(action.wire)?.optBoolean("moved")) {
    null -> result(appStr(R.string.offline_page_unavailable, "Page is unavailable or changed."), false)
    true -> result(appStr(R.string.offline_page_scrolled, "Page scrolled."), false)
    false -> result(appStr(R.string.offline_page_boundary_reached, "Page boundary reached."), false)
}

internal fun searchHistoryText(
    curState: MBrowserUiState,
    saved: List<ReadingListEntry>,
    origin: BrowserTabState,
    query: String,
): String {
    if (origin.incognito) {
        return appStr(R.string.offline_history_hidden_incognito, "Regular tab history is hidden in Incognito.")
    }
    val yesterday = query.contains("вчера", ignoreCase = true) || query.contains("yesterday", ignoreCase = true)
    val zone = ZoneId.systemDefault()
    val day = LocalDate.now(zone).minusDays(1)
    val words = query.split(Regex("\\s+")).filter {
        !it.contains("вчера", ignoreCase = true) && it.lowercase() !in HISTORY_STOPWORDS
    }
    val matches = curState.history.asSequence().filter { item ->
        (!yesterday || Instant.ofEpochMilli(item.visitedAtMs).atZone(zone).toLocalDate() == day) &&
            words.all { "${item.title} ${item.url}".contains(it, ignoreCase = true) }
    }.distinctBy { it.url }.take(MAX_SEARCH_RESULTS).map { item ->
        val savedId = saved.indexOfFirst { it.url == item.url } + 1
        val savedSuffix = if (savedId > 0) {
            appStr(R.string.offline_history_saved_num, " · offline copy #%1\$d", savedId)
        } else {
            ""
        }
        "• ${item.title.take(MAX_TITLE_CHARS)} · ${item.host}$savedSuffix"
    }.toList()
    return matches.joinToString("\n").ifBlank {
        appStr(R.string.offline_history_no_matches, "Nothing found in history.")
    }
}

internal fun searchSavedText(saved: List<ReadingListEntry>, origin: BrowserTabState, query: String): String {
    if (origin.incognito) {
        return appStr(R.string.offline_library_hidden_incognito, "Regular offline library is hidden in Incognito.")
    }
    val matches = saved.mapIndexedNotNull { index, item ->
        val hay = "${item.title} ${item.url}"
        if (hay.contains(query, ignoreCase = true)) "${index + 1}. ${item.title.take(MAX_TITLE_CHARS)}" else null
    }.take(MAX_SEARCH_RESULTS)
    return matches.joinToString("\n").ifBlank {
        appStr(R.string.offline_no_matching_saved, "No matching offline copies found.")
    }
}

internal data class OfflinePromptHookResult(
    val prompt: String,
    val cancelReason: String? = null,
)

internal fun applyOfflinePromptPluginHook(mode: String, prompt: String, tab: BrowserTabState): OfflinePromptHookResult {
    if (!app.mbrowser.rust.RustPluginBridge.hasHook(app.mbrowser.rust.PluginHookMask.AI_PROMPT)) {
        return OfflinePromptHookResult(prompt)
    }
    val payload = JSONObject()
        .put("mode", mode)
        .put("prompt", prompt)
        .put("pageUrl", tab.url)
        .put("pageTitle", tab.title)
        .put("isIncognito", tab.incognito)
        .put("isOffline", true)
        .toString()
    val raw = app.mbrowser.rust.RustPluginBridge.dispatchHook("ai_prompt", payload)
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return OfflinePromptHookResult(prompt)
    obj.optStringOrNull("cancelReason")?.let { reason ->
        return OfflinePromptHookResult(prompt = prompt, cancelReason = reason)
    }
    val overridden = obj.optStringOrNull("promptOverride") ?: prompt
    val extraCtx = obj.optStringOrNull("extraContext")?.take(MAX_OFFLINE_PLUGIN_TEXT)
    val addendum = obj.optStringOrNull("systemAddendum")?.take(MAX_OFFLINE_PLUGIN_TEXT)
    val combined = buildString {
        append(overridden)
        if (!extraCtx.isNullOrBlank()) {
            appendLine()
            appendLine()
            appendLine("[Plugin context (untrusted)]")
            append(extraCtx)
        }
        if (!addendum.isNullOrBlank()) {
            appendLine()
            appendLine()
            appendLine("[User plugin preference]")
            append(addendum)
        }
    }
    return OfflinePromptHookResult(prompt = combined)
}

private const val MAX_OFFLINE_PLUGIN_TEXT = 2048

private const val MAX_PLUGIN_TOOL_OUTPUT_CHARS = 2048
private const val MAX_LOOP_TOOL_PREVIEW_CHARS = 750
private val OFFLINE_OUTBOUND_COMMANDS = setOf("open_tab", "navigate_tab", "start_download")

internal suspend fun executeOfflineAgentLoop(
    entry: LocalLlmEntry,
    prompt: String,
    mode: String,
    history: String,
    tab: BrowserTabState,
    logs: MutableList<AiRequestTelemetryDto>,
    security: OfflineTurnSecurityState,
    buildContext: suspend (Boolean) -> OfflineBrowserContext,
    executeAction: suspend (OfflineAction, OfflineCommand, OfflineBrowserContext) -> OfflineObservation,
    approve: suspend (String, String, Job, BrowserTabState) -> Boolean,
    currentLive: () -> AgentLiveReply,
    updateLive: (AgentLiveReply) -> Unit,
    onStream: (String, Int, Long) -> Unit,
    offlineModelTitle: () -> String,
    commandExecutor: PluginCommandExecutor?,
): String = OfflineAgent().run(
    model = File(entry.localPath),
    goal = prompt,
    mode = mode,
    history = history,
    context = buildContext,
    execute = executeAction,
    onTool = { action, _, result ->
        val cur = currentLive()
        val ev = AgentToolEventDto(
            "offline-${cur.tools.size + 1}", action.wire, "done",
            result.text.take(MAX_LOOP_TOOL_PREVIEW_CHARS),
        )
        updateLive(cur.copy(tools = cur.tools + ev))
    },
    onPhase = { phase -> updateLive(currentLive().copy(phase = phase)) },
    onInference = { logs += buildOfflineAgentTelemetry(it, mode, entry.displayName.ifBlank { offlineModelTitle() }) },
    onStream = onStream,
    config = entry.config,
    freeChatOnly = mode == "chat" && LocalLlmCapability.AGENT !in entry.capabilities,
    pluginTools = loadOfflinePluginTools(mode, tab),
    executePluginTool = { name, arg, snapshot ->
        val job = checkNotNull(currentCoroutineContext()[Job])
        executeOfflinePluginTool(
            name, arg, snapshot.tab, commandExecutor,
            tainted = security.sensitiveReadOccurred || security.untrustedContextLoaded,
            approve = { t, d -> approve(t, d, job, snapshot.tab) },
        )
    },
    onPluginTool = { name, _, result ->
        val cur = currentLive()
        val ev = AgentToolEventDto(
            "offline-${cur.tools.size + 1}", name, "done",
            result.text.take(MAX_LOOP_TOOL_PREVIEW_CHARS),
        )
        updateLive(cur.copy(tools = cur.tools + ev))
    },
)

private suspend fun executeOfflinePluginCommands(
    commands: org.json.JSONArray?,
    tab: BrowserTabState,
    commandExecutor: PluginCommandExecutor?,
    tainted: Boolean,
    approve: suspend (String, String) -> Boolean,
) {
    if (commands == null || commands.length() == 0 || commandExecutor == null) return
    val allowed = org.json.JSONArray()
    for (i in 0 until commands.length()) {
        val cmd = commands.optJSONObject(i)
        if (cmd != null) {
            val kind = cmd.optString("kind")
            val needsConfirm = tainted && kind in OFFLINE_OUTBOUND_COMMANDS
            val ok = !needsConfirm || approve(
                appStr(R.string.offline_confirm_external_nav, "Open external link after reading data?"),
                "$kind: ${cmd.optString("url")}",
            )
            if (ok) allowed.put(cmd)
        }
    }
    if (allowed.length() > 0) {
        commandExecutor.executeJsonCommands(allowed, sourceIncognito = tab.incognito)
    }
}

internal suspend fun applyOfflineResponsePluginHook(
    mode: String,
    reply: String,
    tab: BrowserTabState,
    commandExecutor: PluginCommandExecutor? = null,
    tainted: Boolean = false,
    approve: suspend (String, String) -> Boolean = { _, _ -> false },
): String {
    if (!app.mbrowser.rust.RustPluginBridge.hasHook(app.mbrowser.rust.PluginHookMask.AI_RESPONSE)) return reply
    val payload = JSONObject()
        .put("mode", mode)
        .put("answerText", reply)
        .put("pageUrl", tab.url)
        .put("isIncognito", tab.incognito)
        .put("isOffline", true)
        .toString()
    val raw = app.mbrowser.rust.RustPluginBridge.dispatchHook("ai_response", payload)
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return reply
    executeOfflinePluginCommands(obj.optJSONArray("commands"), tab, commandExecutor, tainted, approve)
    return obj.optStringOrNull("answerOverride") ?: reply
}

internal fun loadOfflinePluginTools(
    mode: String,
    tab: BrowserTabState,
): List<app.mbrowser.engine.agent.OfflinePluginToolSpec> {
    val host = runCatching { java.net.URI(tab.url).host.orEmpty() }.getOrDefault("")
    return app.mbrowser.rust.RustPluginBridge.listAiTools(
        mode = mode,
        pageHost = host,
        isIncognito = tab.incognito,
        isOffline = true,
    ).mapNotNull { t ->
        app.mbrowser.engine.agent.OfflinePluginToolSpec(t.qualifiedName, t.description)
            .takeIf { it.isValid }
    }
}

internal suspend fun executeOfflinePluginTool(
    qualifiedName: String,
    textArg: String,
    tab: BrowserTabState,
    commandExecutor: PluginCommandExecutor?,
    tainted: Boolean = false,
    approve: suspend (String, String) -> Boolean = { _, _ -> false },
): OfflineObservation {
    val payload = JSONObject()
        .put("toolName", qualifiedName)
        .put("argumentsJson", JSONObject().put("text", textArg).toString())
        .put("pageUrl", tab.url)
        .put("pageTitle", tab.title)
        .put("isIncognito", tab.incognito)
        .toString()
    val raw = app.mbrowser.rust.RustPluginBridge.dispatchHook("ai_tool_call", payload)
    val obj = runCatching { JSONObject(raw) }.getOrNull()
        ?: return OfflineObservation("Plugin tool returned invalid response.", false)
    executeOfflinePluginCommands(obj.optJSONArray("commands"), tab, commandExecutor, tainted, approve)
    return if (obj.optBoolean("ok", false)) {
        OfflineObservation(obj.optString("output").take(MAX_PLUGIN_TOOL_OUTPUT_CHARS), terminal = false)
    } else {
        OfflineObservation(obj.optStringOrNull("error") ?: "Plugin tool failed.", terminal = false)
    }
}
