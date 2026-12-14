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
internal class OfflineAgentCoordinator(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val actionsHandler: AgentActionsHandler,
    private val navHooks: OfflineAgentNavHooks,
    private val offlineModelTitle: () -> String,
    private val scope: CoroutineScope,
    private val onLocalLlmActivity: () -> Unit = {},
) {
    private data class OfflineTurnSecurityState(
        var sensitiveReadOccurred: Boolean = false,
        var untrustedContextLoaded: Boolean = false,
    )

    private data class OfflineBrowserContext(
        val tab: BrowserTabState,
        val tabs: List<BrowserTabState>,
        val saved: List<ReadingListEntry>,
        val dom: JSONObject?,
        val pageText: String,
        override val promptData: String,
    ) : OfflineAgentContext {
        override val scope: String = "${tab.id}|${tab.url}|${dom?.optInt("scrollY")}"
    }

    fun runTurn(
        model: File,
        prompt: String,
        mode: String,
        history: String,
        tab: BrowserTabState,
        conversationId: String,
        started: Long,
    ): Job = scope.launch {
        runTurnSuspend(model, prompt, mode, history, tab, conversationId, started)
    }

    suspend fun runTurnSuspend(
        model: File,
        prompt: String,
        mode: String,
        history: String,
        tab: BrowserTabState,
        conversationId: String,
        started: Long,
    ) {
        val entry = LocalLlmEntry(
            id = OFFLINE_AGENT_ID,
            displayName = offlineModelTitle(),
            fileName = model.name,
            localPath = model.absolutePath,
            sizeBytes = model.length(),
        )
        runTurnSuspend(entry, prompt, mode, history, tab, conversationId, started)
    }

    suspend fun runTurnSuspend(
        entry: LocalLlmEntry,
        prompt: String,
        mode: String,
        history: String,
        tab: BrowserTabState,
        conversationId: String,
        started: Long,
    ) {
        onLocalLlmActivity()
        val modelLabel = entry.displayName.ifBlank { OFFLINE_AGENT_LABEL }
        var live = AgentLiveReply(
            conversationId,
            phase = appStr(R.string.offline_assistant_label, "Offline assistant"),
            model = modelLabel,
        )
        fun publish() {
            state.update { if (it.agentLiveReply?.conversationId == conversationId) it.copy(agentLiveReply = live) else it }
        }
        val logs = Collections.synchronizedList(mutableListOf<AiRequestTelemetryDto>())
        val quoteHdr = appStr(R.string.agent_quote_header, "Quote")
        val fileHdr = appStr(R.string.agent_file_text_header, "File text")
        val security = OfflineTurnSecurityState(
            sensitiveReadOccurred = prompt.contains("\n$quoteHdr\n") ||
                prompt.contains("\n$fileHdr\n") ||
                prompt.contains("\nЦитата\n") ||
                prompt.contains("\nТекст файла\n"),
        )
        var lastStreamMs = 0L
        val reply = try {
            executeOfflineAgentSession(
                entry = entry,
                prompt = prompt,
                mode = mode,
                history = history,
                tab = tab,
                conversationId = conversationId,
                logs = logs,
                security = security,
                currentLive = { live },
                updateLive = { next ->
                    live = next
                    publish()
                },
                onStream = { text, outTokens, ttftMs ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastStreamMs >= STREAM_THROTTLE_MS || outTokens <= 1) {
                        lastStreamMs = now
                        live = live.copy(
                            text = text,
                            phase = appStr(R.string.offline_responding_on_device, "Responding on device"),
                            outputTokens = outTokens,
                            ttftMs = if (ttftMs > 0L) ttftMs else live.ttftMs,
                        )
                        publish()
                    }
                },
            )
        } finally {
            if (tab.incognito) OfflineMlRuntimePool.clearLocalSlm()
        }
        currentCoroutineContext().ensureActive()
        finalizeOfflineTurn(tab, conversationId, mode, reply, live, logs, started)
    }

    private suspend fun executeOfflineAgentSession(
        entry: LocalLlmEntry,
        prompt: String,
        mode: String,
        history: String,
        tab: BrowserTabState,
        conversationId: String,
        logs: MutableList<AiRequestTelemetryDto>,
        security: OfflineTurnSecurityState,
        currentLive: () -> AgentLiveReply,
        updateLive: (AgentLiveReply) -> Unit,
        onStream: (String, Int, Long) -> Unit,
    ): String = runCatching {
        onLocalLlmActivity()
        val modelFile = File(entry.localPath)
        val freeChatOnly = mode == "chat" && LocalLlmCapability.AGENT !in entry.capabilities
        OfflineAgent().run(
            model = modelFile,
            goal = prompt,
            mode = mode,
            history = history,
            context = { includePage -> buildBrowserContext(tab, includePage, security) },
            execute = { action, command, snapshot ->
                withContext(Dispatchers.Main.immediate) {
                    executeOfflineAction(action, command, snapshot, conversationId, security)
                }
            },
            onTool = { action, _, result ->
                val cur = currentLive()
                updateLive(
                    cur.copy(
                        tools = cur.tools + AgentToolEventDto(
                            id = "offline-${cur.tools.size + 1}",
                            name = action.wire,
                            state = "done",
                            text = result.text.take(MAX_TOOL_PREVIEW_CHARS),
                        ),
                    ),
                )
            },
            onPhase = { phase -> updateLive(currentLive().copy(phase = phase)) },
            onInference = { logs += offlineAgentTelemetry(it, mode, entry.displayName) },
            onStream = onStream,
            config = entry.config,
            freeChatOnly = freeChatOnly,
        )
    }.getOrElse { failure ->
        when (failure) {
            is CancellationException -> throw failure
            is LinkageError -> {
                state.update {
                    it.copy(
                        agentLastError = appStr(
                            R.string.offline_engine_unavailable_build,
                            "Local engine is unavailable in this build",
                        ),
                    )
                }
                ""
            }
            else -> {
                state.update {
                    it.copy(
                        agentLastError = failure.message ?: appStr(R.string.offline_model_error, "Local model error"),
                    )
                }
                ""
            }
        }
    }

    private fun finalizeOfflineTurn(
        tab: BrowserTabState,
        conversationId: String,
        mode: String,
        reply: String,
        initialLive: AgentLiveReply,
        logs: MutableList<AiRequestTelemetryDto>,
        started: Long,
    ) {
        val assistant = AgentChatMessage(
            id = "msg-a-${UUID.randomUUID()}",
            isUser = false,
            mode = mode,
            text = reply,
            toolEvents = initialLive.tools,
        )
        val turnLogs = synchronized(logs) { logs.asReversed().toList() }
        state.update { cur ->
            if (cur.activeProfileId != tab.profileId) return@update cur
            val withLogs = AiModelsCoordinator.appendLogsToState(cur, turnLogs, tab.incognito)
            if (cur.agentLiveReply?.conversationId != conversationId) return@update withLogs
            val updated: (List<AgentConversation>) -> List<AgentConversation> = { conversations ->
                conversations.map { conv ->
                    if (conv.id == conversationId && (reply.isNotBlank() || initialLive.tools.isNotEmpty())) {
                        conv.copy(messages = conv.messages + assistant, updatedAtMs = System.currentTimeMillis())
                    } else {
                        conv
                    }
                }
            }
            withLogs.copy(
                isAgentBusy = false,
                agentLiveReply = null,
                agentConversations = if (tab.incognito) cur.agentConversations else updated(cur.agentConversations),
                privateAgentConversations = if (tab.incognito) updated(cur.privateAgentConversations) else cur.privateAgentConversations,
            )
        }
        if (!tab.incognito) persistence.persistActiveProfile()
    }

    private fun offlineAgentTelemetry(
        inference: OfflineInference,
        mode: String,
        modelDisplayName: String = offlineModelTitle(),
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
                    resultSummary = inference.observation.orEmpty().take(MAX_TOOL_PREVIEW_CHARS),
                ),
            ),
            responsePreview = (if (answered) command.text.orEmpty() else inference.output).take(MAX_RESPONSE_PREVIEW_CHARS),
            inputTokens = inference.promptTokens,
            outputTokens = inference.outputTokens,
            totalTokens = inference.promptTokens + inference.outputTokens,
            ttftMs = if (produced) inference.loadMs + inference.ttftMs else 0L,
            tokensPerSec = if (afterFirstToken > 0L && inference.outputTokens > 1) {
                (inference.outputTokens - 1) * MILLIS_PER_SEC_F / afterFirstToken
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

    private suspend fun buildBrowserContext(
        origin: BrowserTabState,
        includePageContext: Boolean,
        security: OfflineTurnSecurityState,
    ): OfflineBrowserContext {
        val st = state.value
        val tab = st.activeTab
        check(tab.profileId == origin.profileId && tab.incognito == origin.incognito) {
            appStr(R.string.offline_context_changed, "Browser context changed")
        }
        val tabs = st.tabs.filter { it.profileId == origin.profileId && it.incognito == origin.incognito }.take(MAX_CONTEXT_ITEMS)
        val saved = if (origin.incognito) emptyList() else st.readingList.filter { it.offlineHtmlPath.isNotBlank() }.take(MAX_CONTEXT_ITEMS)
        val includePage = includePageContext && st.agentUsePageContext && !st.showNewTabHome
        val dom = fetchOfflineDomSnapshot(includePage, tab)
        val pageText = dom?.optString("text").orEmpty().ifBlank {
            val savedText = if (includePage && tab.isOffline) saved.firstOrNull { it.id == tab.offlineEntryId }?.offlineText else null
            savedText.orEmpty().take(MAX_OFFLINE_TEXT_SNIPPET)
        }
        if (includePage && (dom != null || pageText.isNotBlank())) {
            security.untrustedContextLoaded = true
        }
        val context = formatOfflineBrowserContext(tabs, saved, dom, includePage, tab, pageText)
        return OfflineBrowserContext(tab, tabs, saved, dom, pageText, context)
    }

    private suspend fun fetchOfflineDomSnapshot(includePage: Boolean, tab: BrowserTabState): JSONObject? {
        if (!includePage) return null
        val legacyFileUrl = tab.offlineFilePath?.let { Uri.fromFile(File(it)).toString() }
        val loopbackUrl = geckoEngine.offline.urlForTab(tab.id)
        return geckoEngine.requestTabCommand("offlineAgentSnapshot", tab.id, timeoutMs = DOM_CMD_TIMEOUT_MS)
            ?.takeIf { resp ->
                if (resp.optString("documentId").isBlank()) return@takeIf false
                val respUrl = resp.optString("documentUrl")
                if (tab.isOffline) {
                    respUrl == loopbackUrl || OfflinePageHttpServer.isOfflineUrl(respUrl) || respUrl == legacyFileUrl
                } else {
                    respUrl == tab.url
                }
            }
    }

    private suspend fun executeOfflineAction(
        action: OfflineAction,
        command: OfflineCommand,
        context: OfflineBrowserContext,
        conversationId: String,
        security: OfflineTurnSecurityState,
    ): OfflineObservation {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val origin = context.tab
        val changed = OfflineObservation(
            appStr(R.string.offline_context_changed_retry, "Browser context changed. Repeat the command."),
            true,
        )
        if (!isOfflineContextCurrent(job, origin, conversationId)) return changed
        if (action in SENSITIVE_READ_ACTIONS) security.sensitiveReadOccurred = true
        val id = command.id ?: 0
        val query = command.text.orEmpty().trim()
        return dispatchOfflineAction(
            action = action,
            id = id,
            query = query,
            context = context,
            curState = state.value,
            origin = origin,
            job = job,
            security = security,
            changed = changed,
            domAction = { name -> runOfflineDomAction(context, origin, id, name, job, conversationId) },
            approve = { title, detail -> approveOfflineAction(title, detail, job, origin, conversationId) },
            result = ::OfflineObservation,
        )
    }

    private fun isOfflineContextCurrent(job: Job, origin: BrowserTabState, conversationId: String): Boolean = state.value.let {
        job.isActive && it.showAgentSheet && it.activeProfileId == origin.profileId &&
            it.activeTabId == origin.id && it.activeTab.incognito == origin.incognito &&
            it.activeTab.url == origin.url && it.activeAgentConversationId == conversationId
    }

    private suspend fun approveOfflineAction(
        title: String,
        detail: String,
        job: Job,
        origin: BrowserTabState,
        conversationId: String,
    ): Boolean = actionsHandler.awaitAgentApproval(AgentConfirmation(UUID.randomUUID().toString(), title, detail), job) &&
        isOfflineContextCurrent(job, origin, conversationId)

    private suspend fun runOfflineDomAction(
        context: OfflineBrowserContext,
        origin: BrowserTabState,
        elementId: Int,
        name: String,
        job: Job,
        conversationId: String,
    ): JSONObject? {
        val dom = context.dom
        if (dom == null || !isOfflineContextCurrent(job, origin, conversationId) || !state.value.agentUsePageContext) {
            return null
        }
        return geckoEngine.requestTabCommand("offlineAgentDomAction", origin.id, timeoutMs = DOM_CMD_TIMEOUT_MS) {
            put("documentId", dom.optString("documentId"))
            put("documentUrl", dom.optString("documentUrl"))
            put("revision", dom.optInt("revision"))
            put("action", name)
            if (elementId > 0) put("elementId", elementId)
        }?.takeIf { !it.has("error") && isOfflineContextCurrent(job, origin, conversationId) }
    }

    private suspend fun dispatchOfflineAction(
        action: OfflineAction,
        id: Int,
        query: String,
        context: OfflineBrowserContext,
        curState: MBrowserUiState,
        origin: BrowserTabState,
        job: Job,
        security: OfflineTurnSecurityState,
        changed: OfflineObservation,
        domAction: suspend (String) -> JSONObject?,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation = when (action) {
        OfflineAction.TABS -> result(
            context.tabs.take(MAX_TABS_LIST).mapIndexed { index, tab ->
                val curTag = if (tab.id == origin.id) {
                    appStr(R.string.offline_tab_current_suffix, " (current)")
                } else {
                    ""
                }
                "${index + 1}. ${tab.title.take(MAX_TITLE_CHARS)}$curTag"
            }.joinToString("\n"),
            false,
        )
        OfflineAction.NEW_TAB -> handleNewTab(origin, security, approve, result)
        OfflineAction.SELECT_TAB, OfflineAction.CLOSE_TAB -> handleTabSwitchOrClose(action, id, context, curState, origin, approve, result)
        OfflineAction.BACK -> handleBack(origin, approve, result)
        OfflineAction.FORWARD -> handleForward(origin, approve, result)
        OfflineAction.SHOW_HISTORY -> if (origin.incognito) {
            result(
                appStr(R.string.offline_history_hidden_incognito, "Regular tab history is hidden in Incognito."),
                true,
            )
        } else {
            navHooks.openHistoryScreen()
            result(appStr(R.string.offline_history_opened, "Browser history opened."), true)
        }
        OfflineAction.HISTORY -> result(searchHistoryText(curState, context.saved, origin, query), false)
        OfflineAction.SAVED -> result(searchSavedText(context.saved, origin, query), false)
        OfflineAction.OPEN_SAVED -> openSavedById(context, curState, id, security, approve, result)
        OfflineAction.FIND -> findTextOnOfflinePage(curState, context, query, result)
        OfflineAction.SCROLL_UP, OfflineAction.SCROLL_DOWN -> handleOfflineScrollAction(action, domAction, result)
        OfflineAction.CLICK_LINK, OfflineAction.DOWNLOAD_LINK, OfflineAction.NAVIGATE, OfflineAction.SEARCH ->
            OfflineAgentToolExecutor.executeNetworkAction(
                action = action,
                curState = curState,
                origin = origin,
                query = query,
                sensitiveReadOccurred = security.sensitiveReadOccurred,
                navHooks = navHooks,
                domAction = domAction,
                approve = approve,
                changed = changed,
            )
        OfflineAction.THEME -> applyOfflineTheme(query, origin, job, result)
        OfflineAction.SUMMARIZE_DOCUMENT, OfflineAction.SEARCH_BOOK, OfflineAction.BOOKMARKS,
        OfflineAction.TRANSLATE_PAGE, OfflineAction.READER_MODE, OfflineAction.TOGGLE_PROXY ->
            OfflineAgentToolExecutor.execute(
                action = action,
                query = query,
                curState = curState,
                navHooks = navHooks,
                incognito = origin.incognito,
                sensitiveReadOccurred = security.sensitiveReadOccurred,
                untrustedContextLoaded = security.untrustedContextLoaded,
                approve = approve,
            )
        OfflineAction.DONE, OfflineAction.ASK_USER -> result(query, true)
    }

    private suspend fun handleNewTab(
        origin: BrowserTabState,
        security: OfflineTurnSecurityState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        val blocked = security.untrustedContextLoaded && !approve(
            appStr(R.string.offline_confirm_new_tab, "Open new tab?"),
            appStr(R.string.offline_requested_with_web_context, "Requested while active web page content was present."),
        )
        return if (blocked) {
            result(appStr(R.string.offline_new_tab_cancelled, "Opening tab cancelled."), true)
        } else {
            navHooks.createTab(origin.incognito)
            result(appStr(R.string.offline_new_tab_opened, "New tab opened."), true)
        }
    }

    private suspend fun openSavedById(
        context: OfflineBrowserContext,
        curState: MBrowserUiState,
        id: Int,
        security: OfflineTurnSecurityState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        val item = context.saved.getOrNull(id - 1)?.takeIf { it in curState.readingList }
            ?: return result(
                appStr(R.string.offline_saved_num_unavailable, "Offline copy with that number is unavailable."),
                false,
            )
        if (security.untrustedContextLoaded &&
            !approve(
                appStr(R.string.offline_confirm_open_saved, "Open offline copy?"),
                item.title.take(MAX_CONFIRM_DETAIL),
            )
        ) {
            return result(appStr(R.string.offline_open_saved_cancelled, "Opening offline copy cancelled."), true)
        }
        navHooks.openOfflineReadingItem(item)
        return result(
            appStr(R.string.offline_opening_saved_named, "Opening offline copy \"%1\$s\".", item.title),
            true,
        )
    }

    private fun findTextOnOfflinePage(
        curState: MBrowserUiState,
        context: OfflineBrowserContext,
        query: String,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!curState.agentUsePageContext || context.pageText.isBlank()) {
            return result(appStr(R.string.offline_find_needs_page_text, "Page text is required to search."), false)
        }
        val hits = context.pageText.lineSequence().filter { it.contains(query, true) }.take(MAX_FIND_LINES)
            .joinToString("\n").take(MAX_FIND_CHARS)
            .ifBlank { appStr(R.string.offline_find_no_matches, "No matches found in available page text.") }
        return result(hits, false)
    }

    private suspend fun applyOfflineTheme(
        query: String,
        origin: BrowserTabState,
        job: Job,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (query !in VALID_THEMES) {
            return result(appStr(R.string.offline_valid_themes, "Available themes: system, light, dark."), false)
        }
        val response = actionsHandler.handleAgentAction(
            JSONObject().put("kind", "setSetting").put("args", JSONObject().put("setting", "theme").put("value", query)),
            origin,
            job,
        )
        return result(
            if (response.optString("status") == "applied") {
                appStr(R.string.offline_theme_changed, "Theme updated.")
            } else {
                appStr(R.string.offline_theme_cancelled, "Theme change cancelled.")
            },
            true,
        )
    }

    private suspend fun handleTabSwitchOrClose(
        action: OfflineAction,
        id: Int,
        context: OfflineBrowserContext,
        curState: MBrowserUiState,
        origin: BrowserTabState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        val tab = context.tabs.getOrNull(id - 1)
            ?.takeIf { target -> curState.tabs.any { it.id == target.id && it.incognito == origin.incognito } }
            ?: return result(appStr(R.string.offline_tab_num_unavailable, "Tab with that number is unavailable."), false)
        return if (action == OfflineAction.SELECT_TAB) {
            navHooks.selectTab(tab.id)
            result(appStr(R.string.offline_tab_opened_named, "Opened tab \"%1\$s\".", tab.title), true)
        } else if (tab.pinned) {
            result(appStr(R.string.offline_tab_pinned, "Tab pinned."), false)
        } else if (!approve(appStr(R.string.offline_confirm_close_tab, "Close tab?"), tab.title.take(MAX_CONFIRM_DETAIL))) {
            result(appStr(R.string.offline_close_cancelled, "Closing cancelled."), true)
        } else {
            navHooks.closeTab(tab.id)
            result(appStr(R.string.offline_tab_closed, "Tab closed."), true)
        }
    }

    private suspend fun handleBack(
        origin: BrowserTabState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!origin.isOffline && !origin.canGoBack) {
            return result(appStr(R.string.offline_no_prev_page, "No previous page."), true)
        }
        if (!origin.isOffline &&
            !approve(appStr(R.string.offline_confirm_go_back, "Go to previous page?"), origin.title.take(MAX_CONFIRM_DETAIL))
        ) {
            return result(appStr(R.string.offline_nav_cancelled, "Navigation cancelled."), true)
        }
        navHooks.browserBack()
        return result(appStr(R.string.offline_went_back, "Went back."), true)
    }

    private suspend fun handleForward(
        origin: BrowserTabState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!origin.canGoForward || origin.isOffline) {
            return result(appStr(R.string.offline_no_next_page, "No next page."), true)
        }
        if (!approve(appStr(R.string.offline_confirm_go_forward, "Go to next page?"), origin.title.take(MAX_CONFIRM_DETAIL))) {
            return result(appStr(R.string.offline_nav_cancelled, "Navigation cancelled."), true)
        }
        navHooks.goForward(origin.id)
        return result(appStr(R.string.offline_went_forward, "Went forward."), true)
    }

    private companion object {
        const val DOM_CMD_TIMEOUT_MS = 1_200L
        const val STREAM_THROTTLE_MS = 50L
        const val MAX_TOOL_PREVIEW_CHARS = 750
        const val MAX_RESPONSE_PREVIEW_CHARS = 360
        const val MILLIS_PER_SEC_F = 1000.0
        const val MAX_CONTEXT_ITEMS = 100
        const val MAX_OFFLINE_TEXT_SNIPPET = 1_600
        const val MAX_TABS_LIST = 24
        const val MAX_FIND_LINES = 5
        const val MAX_FIND_CHARS = 900
        const val MAX_CONFIRM_DETAIL = 160
        val VALID_THEMES = setOf("system", "light", "dark")
        val SENSITIVE_READ_ACTIONS = setOf(
            OfflineAction.BOOKMARKS,
            OfflineAction.SUMMARIZE_DOCUMENT,
            OfflineAction.SEARCH_BOOK,
            OfflineAction.HISTORY,
            OfflineAction.SAVED,
        )
    }
}

private const val MAX_PROMPT_TABS = 10
private const val MAX_TAB_TITLE = 72
private const val MAX_TITLE_CHARS = 120
private const val MAX_PROMPT_LINKS = 12
private const val MAX_LINK_LABEL = 70
private const val MAX_PAGE_TEXT_CHARS = 1_800
private const val MAX_SEARCH_RESULTS = 8
private val HISTORY_STOPWORDS = setOf("yesterday", "about", "page", "the", "про", "страницу", "страница", "о")

private fun formatOfflineBrowserContext(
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

private suspend fun handleOfflineScrollAction(
    action: OfflineAction,
    domAction: suspend (String) -> JSONObject?,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation = when (domAction(action.wire)?.optBoolean("moved")) {
    null -> result(appStr(R.string.offline_page_unavailable, "Page is unavailable or changed."), false)
    true -> result(appStr(R.string.offline_page_scrolled, "Page scrolled."), false)
    false -> result(appStr(R.string.offline_page_boundary_reached, "Page boundary reached."), false)
}

private fun searchHistoryText(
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

private fun searchSavedText(saved: List<ReadingListEntry>, origin: BrowserTabState, query: String): String {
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
