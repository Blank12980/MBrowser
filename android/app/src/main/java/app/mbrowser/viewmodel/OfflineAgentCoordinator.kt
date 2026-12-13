package app.mbrowser.viewmodel

import android.net.Uri
import android.os.SystemClock
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageHttpServer
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineAgent
import app.mbrowser.engine.agent.OfflineAgentContext
import app.mbrowser.engine.agent.OfflineCommand
import app.mbrowser.engine.agent.OfflineInference
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.AiToolCallRecordDto
import app.mbrowser.rust.AiToolSpecDto
import app.mbrowser.rust.StageTimingDto
import app.mbrowser.rust.withinImageBudget
import app.mbrowser.rust.withoutPrivatePayload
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
) {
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
        var live = AgentLiveReply(conversationId, phase = "Офлайн-ассистент", model = OFFLINE_AGENT_LABEL)
        fun publish() {
            state.update { if (it.agentLiveReply?.conversationId == conversationId) it.copy(agentLiveReply = live) else it }
        }
        val logs = Collections.synchronizedList(mutableListOf<AiRequestTelemetryDto>())
        var lastStreamMs = 0L
        val reply = executeOfflineAgentSession(
            model = model,
            prompt = prompt,
            mode = mode,
            history = history,
            tab = tab,
            conversationId = conversationId,
            logs = logs,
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
                        phase = "Отвечает на устройстве",
                        outputTokens = outTokens,
                        ttftMs = if (ttftMs > 0L) ttftMs else live.ttftMs,
                    )
                    publish()
                }
            },
        )
        ensureActive()
        finalizeOfflineTurn(tab, conversationId, mode, reply, live, logs, started)
    }

    private suspend fun executeOfflineAgentSession(
        model: File,
        prompt: String,
        mode: String,
        history: String,
        tab: BrowserTabState,
        conversationId: String,
        logs: MutableList<AiRequestTelemetryDto>,
        currentLive: () -> AgentLiveReply,
        updateLive: (AgentLiveReply) -> Unit,
        onStream: (String, Int, Long) -> Unit,
    ): String = runCatching {
        OfflineAgent().run(
            model,
            prompt,
            mode,
            history,
            context = { includePage -> buildBrowserContext(tab, includePage) },
            execute = { action, command, snapshot ->
                withContext(Dispatchers.Main.immediate) {
                    executeOfflineAction(action, command, snapshot, conversationId)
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
            onInference = { logs += offlineAgentTelemetry(it, mode) },
            onStream = onStream,
        )
    }.getOrElse { failure ->
        when (failure) {
            is CancellationException -> throw failure
            is LinkageError -> {
                state.update { it.copy(agentLastError = "Локальный движок недоступен в этой сборке") }
                ""
            }
            else -> {
                state.update { it.copy(agentLastError = failure.message ?: "Ошибка локальной модели") }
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
            val withLogs = if (turnLogs.isEmpty()) {
                cur
            } else {
                val mergedLogs = (turnLogs.withoutPrivatePayload(tab.incognito) + cur.aiLogs)
                    .take(AiModelsCoordinator.MAX_AI_LOG_ENTRIES)
                    .withinImageBudget()
                cur.copy(aiLogs = mergedLogs)
            }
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
        persistence.persistActiveProfile()
    }

    private fun offlineAgentTelemetry(inference: OfflineInference, mode: String): AiRequestTelemetryDto {
        val command = inference.command
        val action = command?.validated()
        val answered = action == OfflineAction.DONE || action == OfflineAction.ASK_USER
        val produced = inference.ttftMs > 0L
        val afterFirstToken = (inference.inferenceMs - inference.ttftMs).coerceAtLeast(0L)
        return AiRequestTelemetryDto(
            id = "offline-agent-${UUID.randomUUID()}",
            timestampMs = System.currentTimeMillis(),
            feature = "agent",
            provider = "На устройстве · llama.cpp",
            modelName = offlineModelTitle(),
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
                if (inference.loadMs > 0L) add(StageTimingDto("Загрузка модели", inference.loadMs))
                if (produced) {
                    add(StageTimingDto("Prefill", inference.prefillMs))
                    add(StageTimingDto("Decode", (inference.inferenceMs - inference.prefillMs).coerceAtLeast(0L)))
                }
            },
            errorMessage = inference.error,
        )
    }

    private suspend fun buildBrowserContext(origin: BrowserTabState, includePageContext: Boolean): OfflineBrowserContext {
        val st = state.value
        val tab = st.activeTab
        check(tab.profileId == origin.profileId && tab.incognito == origin.incognito) { "Контекст браузера изменился" }
        val tabs = st.tabs.filter { it.profileId == origin.profileId && it.incognito == origin.incognito }.take(MAX_CONTEXT_ITEMS)
        val saved = if (origin.incognito) emptyList() else st.readingList.filter { it.offlineHtmlPath.isNotBlank() }.take(MAX_CONTEXT_ITEMS)
        val includePage = includePageContext && st.agentUsePageContext && !st.showNewTabHome
        val dom = fetchOfflineDomSnapshot(includePage, tab)
        val pageText = dom?.optString("text").orEmpty().ifBlank {
            val savedText = if (includePage && tab.isOffline) saved.firstOrNull { it.id == tab.offlineEntryId }?.offlineText else null
            savedText.orEmpty().take(MAX_OFFLINE_TEXT_SNIPPET)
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

    private suspend fun executeOfflineAction(
        action: OfflineAction,
        command: OfflineCommand,
        context: OfflineBrowserContext,
        conversationId: String,
    ): OfflineObservation {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val origin = context.tab
        val changed = OfflineObservation("Контекст браузера изменился. Повторите команду.", true)
        if (!isOfflineContextCurrent(job, origin, conversationId)) return changed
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
        changed: OfflineObservation,
        domAction: suspend (String) -> JSONObject?,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation = when (action) {
        OfflineAction.TABS -> result(
            context.tabs.take(MAX_TABS_LIST).mapIndexed { index, tab ->
                "${index + 1}. ${tab.title.take(MAX_TITLE_CHARS)}${if (tab.id == origin.id) " (текущая)" else ""}"
            }.joinToString("\n"),
            false,
        )
        OfflineAction.NEW_TAB -> {
            navHooks.createTab(origin.incognito)
            result("Открыта новая вкладка.", true)
        }
        OfflineAction.SELECT_TAB, OfflineAction.CLOSE_TAB -> handleTabSwitchOrClose(action, id, context, curState, origin, approve, result)
        OfflineAction.BACK -> handleBack(origin, approve, result)
        OfflineAction.FORWARD -> handleForward(origin, approve, result)
        OfflineAction.SHOW_HISTORY -> if (origin.incognito) {
            result("История обычных вкладок скрыта в инкогнито.", true)
        } else {
            navHooks.openHistoryScreen()
            result("Открыта история браузера.", true)
        }
        OfflineAction.HISTORY -> result(searchHistoryText(curState, context.saved, origin, query), false)
        OfflineAction.SAVED -> result(searchSavedText(context.saved, origin, query), false)
        OfflineAction.OPEN_SAVED -> openSavedById(context, curState, id, result)
        OfflineAction.FIND -> findTextOnOfflinePage(curState, context, query, result)
        OfflineAction.SCROLL_UP, OfflineAction.SCROLL_DOWN -> when (domAction(action.wire)?.optBoolean("moved")) {
            null -> result("Страница недоступна или изменилась.", false)
            true -> result("Страница прокручена.", false)
            false -> result("Достигнута граница страницы.", false)
        }
        OfflineAction.CLICK_LINK, OfflineAction.DOWNLOAD_LINK, OfflineAction.NAVIGATE, OfflineAction.SEARCH ->
            handleNetworkAction(action, curState, origin, query, domAction, approve, changed, result)
        OfflineAction.THEME -> applyOfflineTheme(query, origin, job, result)
        OfflineAction.SUMMARIZE_DOCUMENT, OfflineAction.SEARCH_BOOK, OfflineAction.BOOKMARKS,
        OfflineAction.TRANSLATE_PAGE, OfflineAction.READER_MODE, OfflineAction.TOGGLE_PROXY ->
            OfflineAgentToolExecutor.execute(action, query, curState, navHooks, approve)
        OfflineAction.DONE, OfflineAction.ASK_USER -> result(query, true)
    }

    private fun openSavedById(
        context: OfflineBrowserContext,
        curState: MBrowserUiState,
        id: Int,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        val item = context.saved.getOrNull(id - 1)?.takeIf { it in curState.readingList }
            ?: return result("Офлайн-копия с таким номером недоступна.", false)
        navHooks.openOfflineReadingItem(item)
        return result("Открываю офлайн-копию «${item.title}».", true)
    }

    private fun findTextOnOfflinePage(
        curState: MBrowserUiState,
        context: OfflineBrowserContext,
        query: String,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!curState.agentUsePageContext || context.pageText.isBlank()) {
            return result("Для поиска нужен доступный текст страницы.", false)
        }
        val hits = context.pageText.lineSequence().filter { it.contains(query, true) }.take(MAX_FIND_LINES)
            .joinToString("\n").take(MAX_FIND_CHARS).ifBlank { "В доступном тексте страницы совпадений нет." }
        return result(hits, false)
    }

    private suspend fun applyOfflineTheme(
        query: String,
        origin: BrowserTabState,
        job: Job,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (query !in VALID_THEMES) return result("Доступные темы — system, light, dark.", false)
        val response = actionsHandler.handleAgentAction(
            JSONObject().put("kind", "setSetting").put("args", JSONObject().put("setting", "theme").put("value", query)),
            origin,
            job,
        )
        return result(if (response.optBoolean("allowed")) "Тема изменена." else "Изменение темы отменено.", true)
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
            ?: return result("Вкладка с таким номером недоступна.", false)
        return if (action == OfflineAction.SELECT_TAB) {
            navHooks.selectTab(tab.id)
            result("Открыта вкладка «${tab.title}».", true)
        } else if (tab.pinned) {
            result("Вкладка закреплена.", false)
        } else if (!approve("Закрыть вкладку?", tab.title.take(MAX_CONFIRM_DETAIL))) {
            result("Закрытие отменено.", true)
        } else {
            navHooks.closeTab(tab.id)
            result("Вкладка закрыта.", true)
        }
    }

    private suspend fun handleBack(
        origin: BrowserTabState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!origin.isOffline && !origin.canGoBack) return result("Предыдущей страницы нет.", true)
        if (!origin.isOffline && !approve("Перейти на предыдущую страницу?", origin.title.take(MAX_CONFIRM_DETAIL))) {
            return result("Переход отменён.", true)
        }
        navHooks.browserBack()
        return result("Выполнен переход назад.", true)
    }

    private suspend fun handleForward(
        origin: BrowserTabState,
        approve: suspend (String, String) -> Boolean,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        if (!origin.canGoForward || origin.isOffline) return result("Следующей страницы нет.", true)
        if (!approve("Перейти на следующую страницу?", origin.title.take(MAX_CONFIRM_DETAIL))) {
            return result("Переход отменён.", true)
        }
        navHooks.goForward(origin.id)
        return result("Выполнен переход вперёд.", true)
    }

    private fun searchHistoryText(
        curState: MBrowserUiState,
        saved: List<ReadingListEntry>,
        origin: BrowserTabState,
        query: String,
    ): String {
        if (origin.incognito) return "История обычных вкладок скрыта в инкогнито."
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
            "• ${item.title.take(MAX_TITLE_CHARS)} · ${item.host}${if (savedId > 0) " · офлайн-копия №$savedId" else ""}"
        }.toList()
        return matches.joinToString("\n").ifBlank { "В истории ничего не найдено." }
    }

    private fun searchSavedText(saved: List<ReadingListEntry>, origin: BrowserTabState, query: String): String {
        if (origin.incognito) return "Офлайн-библиотека обычного режима скрыта в инкогнито."
        val matches = saved.mapIndexedNotNull { index, item ->
            val hay = "${item.title} ${item.url}"
            if (hay.contains(query, ignoreCase = true)) "${index + 1}. ${item.title.take(MAX_TITLE_CHARS)}" else null
        }.take(MAX_SEARCH_RESULTS)
        return matches.joinToString("\n").ifBlank { "Подходящих офлайн-копий нет." }
    }

    private suspend fun handleNetworkAction(
        action: OfflineAction,
        curState: MBrowserUiState,
        origin: BrowserTabState,
        query: String,
        domAction: suspend (String) -> JSONObject?,
        approve: suspend (String, String) -> Boolean,
        changed: OfflineObservation,
        result: (String, Boolean) -> OfflineObservation,
    ): OfflineObservation {
        val fromDom = action == OfflineAction.CLICK_LINK || action == OfflineAction.DOWNLOAD_LINK
        val url = when {
            fromDom -> domAction("resolve_link")?.optString("href").orEmpty()
            action == OfflineAction.SEARCH -> curState.activeSearchEngine.buildSearchUrl(
                query.take(MAX_SEARCH_CHARS),
                Uri.encode(query.take(MAX_SEARCH_CHARS)),
            )
            else -> query
        }
        val validated = runCatching { java.net.URI(url).parseServerAuthority() }.getOrNull()
            ?.takeIf {
                it.scheme?.lowercase() in setOf("http", "https") && it.host != null &&
                    it.rawUserInfo == null && it.port in -1..MAX_PORT && url.length <= MAX_URL_CHARS
            }
            ?: return result("Адрес недоступен или ссылка на странице изменилась.", false)
        val downloading = action == OfflineAction.DOWNLOAD_LINK
        if (!approve(if (downloading) "Скачать файл?" else "Открыть сетевой адрес?", validated.toASCIIString())) {
            return result("Сетевое действие отменено.", true)
        }
        if (fromDom && domAction("resolve_link")?.optString("href") != url) return changed
        if (downloading) navHooks.startDownload(url) else navHooks.navigateToUrl(url, origin.isOffline)
        return result(if (downloading) "Загрузка добавлена." else "Открываю сайт ${validated.host}.", true)
    }

    private companion object {
        const val DOM_CMD_TIMEOUT_MS = 1_200L
        const val STREAM_THROTTLE_MS = 50L
        const val MAX_TOOL_PREVIEW_CHARS = 750
        const val MAX_RESPONSE_PREVIEW_CHARS = 360
        const val MILLIS_PER_SEC_F = 1000.0
        const val MAX_CONTEXT_ITEMS = 100
        const val MAX_OFFLINE_TEXT_SNIPPET = 1_600
        const val MAX_PROMPT_TABS = 10
        const val MAX_TAB_TITLE = 72
        const val MAX_TITLE_CHARS = 120
        const val MAX_PROMPT_LINKS = 12
        const val MAX_LINK_LABEL = 70
        const val MAX_PAGE_TEXT_CHARS = 1_800
        const val MAX_TABS_LIST = 24
        const val MAX_FIND_LINES = 5
        const val MAX_FIND_CHARS = 900
        const val MAX_CONFIRM_DETAIL = 160
        const val MAX_SEARCH_RESULTS = 8
        const val MAX_SEARCH_CHARS = 300
        const val MAX_URL_CHARS = 2048
        const val MAX_PORT = 65535
        val HISTORY_STOPWORDS = setOf("yesterday", "про", "страницу", "страница", "о")
        val VALID_THEMES = setOf("system", "light", "dark")
    }
}
