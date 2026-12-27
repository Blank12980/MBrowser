package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AgentSourceLink
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.engine.appStr
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.engine.readableHtmlText
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.rust.AgentTurnResponseDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.runAgent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID

internal const val MAX_CONV_TITLE = 56
internal const val LIVE_PUBLISH_INTERVAL_MS = 50L

internal fun collectRequestAttachments(
    stNow: MBrowserUiState,
    tab: BrowserTabState,
    retry: AgentChatMessage?,
): List<AgentAttachment> = (if (retry != null) {
    retry.attachments.ifEmpty { listOfNotNull(retry.attachment) }
} else {
    listOfNotNull(stNow.pendingAttachment) + stNow.agentPendingAttachments
}).filter { tab.incognito || it.memoryBytes == null }.distinctBy { it.localPath }

internal fun appendUserMessageToConversation(
    state: UiStateHolder,
    tab: BrowserTabState,
    userPrompt: String,
    allAttachments: List<AgentAttachment>,
    userMsg: AgentChatMessage,
    retry: AgentChatMessage? = null,
    sourceDomain: String = "",
    ts: Long = System.currentTimeMillis(),
): String? {
    state.update { st ->
        val currentList = st.currentSessionConversations
        val existing = st.activeAgentConversationId?.let { cid -> currentList.firstOrNull { it.id == cid } }
        val convId = existing?.id ?: "conv-$ts"
        val updatedConv = if (existing != null) {
            val updatedMsgs = if (retry == null) {
                existing.messages + userMsg
            } else {
                existing.messages.takeWhile { it.id != retry.id } + userMsg
            }
            existing.copy(
                messages = updatedMsgs,
                selectedModelId = st.agentSelectedModelId,
                updatedAtMs = ts,
            )
        } else {
            val title = if (userPrompt.length > MAX_CONV_TITLE) userPrompt.take(MAX_CONV_TITLE - 3) + "…"
            else userPrompt.ifBlank { allAttachments.firstOrNull()?.filename.orEmpty() }
            AgentConversation(
                id = convId,
                title = title,
                sourceDomain = sourceDomain,
                isPrivate = tab.incognito,
                selectedModelId = st.agentSelectedModelId,
                messages = listOf(userMsg),
                updatedAtMs = ts,
            )
        }
        val nextList = listOf(updatedConv) + currentList.filterNot { it.id == convId }
        st.copy(
            isAgentBusy = true,
            agentLiveReply = AgentLiveReply(convId),
            agentLastError = null,
            activeAgentConversationId = convId,
            agentConversations = if (tab.incognito) st.agentConversations else nextList,
            privateAgentConversations = if (tab.incognito) nextList else st.privateAgentConversations,
            pendingQuote = null,
            pendingAttachment = null,
            agentPendingAttachments = emptyList(),
        )
    }
    return state.value.activeAgentConversationId
}

internal fun shouldPublishLiveReply(firstText: Boolean, kind: String, elapsedMs: Long): Boolean {
    val isControlEvent = kind != "text" && kind != "reasoning" && kind != "heartbeat"
    return firstText || isControlEvent || elapsedMs >= LIVE_PUBLISH_INTERVAL_MS
}

internal fun publishLiveReply(state: UiStateHolder, job: Job, convId: String, live: AgentLiveReply) {
    state.update { st ->
        if (job.isActive && st.agentLiveReply?.conversationId == convId && st.agentLiveReply != live) {
            st.copy(agentLiveReply = live)
        } else {
            st
        }
    }
}

internal class AiAgentCloudRunner(
    private val state: UiStateHolder,
    private val geckoEngine: MBrowserGeckoEngine,
    private val gateway: AgentPlatformGateway,
    private val actionsHandler: AgentActionsHandler,
    private val persistence: ProfilePersistencePort,
    private val mainDispatcher: CoroutineDispatcher,
    private val nowMs: () -> Long,
    private val elapsedRealtimeMs: () -> Long,
    private val cleanupAttachments: (List<AgentAttachment>) -> Unit,
    private val pluginCommandExecutor: PluginCommandExecutor? = null,
    private val isActiveJob: (Job) -> Boolean,
) {
    suspend fun execute(
        job: Job,
        llm: ResolvedAiModelRuntime,
        fallbackLlm: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
        stNow: MBrowserUiState,
        tab: BrowserTabState,
        convId: String,
        userPrompt: String,
        explicitMode: String,
        quote: AgentChatQuote?,
        allAttachments: List<AgentAttachment>,
        includePageContext: Boolean,
        retry: AgentChatMessage?,
        started: Long,
        ctxTimeoutMs: Long,
        routeOverrides: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ): Boolean = withContext(currentCoroutineContext()) {
        val pageContext = if (includePageContext) async {
            geckoEngine.requestTabCommand("extractAgentContext", tabId = tab.id, timeoutMs = ctxTimeoutMs) {
                put("includeDom", explicitMode == "modify_code")
            }?.takeIf { it.optString("url") == tab.url }
        } else null
        val (attachmentImages, attachmentTextContent) = AiAgentCloudHelpers.prepareCloudAttachments(
            allAttachments, cfg, gateway,
        )
        val extractedPage = pageContext?.await()
        val pageDomSummary = extractedPage?.optString("domSummary").orEmpty().trim()
        val payload = AiAgentCloudHelpers.buildCloudPayload(
            llm, fallbackLlm, decision, imgGen, cfg, stNow, tab, userPrompt, explicitMode, quote,
            allAttachments, attachmentImages, attachmentTextContent,
            extractedPage?.optString("text").orEmpty().trim(), pageDomSummary, includePageContext, retry,
            routeOverrides,
        )
        var live = AgentLiveReply(convId)
        var lastPublished = 0L
        var toolDom: String? = pageDomSummary.takeIf(String::isNotEmpty)
        val resp = gateway.runAgent(payload) { raw ->
            handleStreamEvent(
                raw, job, tab, convId, toolDom, includePageContext, started, { toolDom = it }, { live },
            ) { nextLive ->
                live = nextLive
                val now = elapsedRealtimeMs()
                val eventJson = JSONObject(raw)
                val firstText = eventJson.optString("kind") == "text" &&
                    eventJson.optString("text").isNotEmpty() &&
                    live.text == eventJson.optString("text")
                if (shouldPublishLiveReply(firstText, eventJson.optString("kind"), now - lastPublished)) {
                    lastPublished = now
                    publishLiveReply(state, job, convId, live)
                }
            }
        }
        if (!job.isActive) return@withContext false
        finishTurn(resp, live, tab, convId, explicitMode, includePageContext)
        true
    }

    fun resetFailed(profileId: String, job: Job, failureMessage: String?) {
        state.update { st ->
            if (st.activeProfileId != profileId || !isActiveJob(job)) return@update st
            st.copy(
                isAgentBusy = false,
                agentLiveReply = null,
                agentLastError = failureMessage ?: st.agentLastError,
            )
        }
    }

    private fun handleStreamEvent(
        raw: String,
        job: Job,
        tab: BrowserTabState,
        convId: String,
        toolDom: String?,
        includePageContext: Boolean,
        started: Long,
        onToolDom: (String) -> Unit,
        currentLive: () -> AgentLiveReply,
        onLiveUpdated: (AgentLiveReply) -> Unit,
    ): String? = handleCloudAgentStreamEventHelper(
        raw = raw,
        ctx = CloudStreamEventCtx(
            job = job,
            tab = tab,
            convId = convId,
            includePageContext = includePageContext,
            started = started,
            state = state,
            geckoEngine = geckoEngine,
            actionsHandler = actionsHandler,
            mainDispatcher = mainDispatcher,
            elapsedRealtimeMs = elapsedRealtimeMs,
            pluginCommandExecutor = pluginCommandExecutor,
        ),
        toolDom = toolDom,
        onToolDom = onToolDom,
        currentLive = currentLive,
        onLiveUpdated = onLiveUpdated,
    )

    private fun finishTurn(
        resp: AgentTurnResponseDto,
        live: AgentLiveReply,
        tab: BrowserTabState,
        convId: String,
        explicitMode: String,
        includePageContext: Boolean,
    ) = finishCloudAgentTurnHelper(
        args = FinishCloudTurnArgs(resp, live, tab, convId, explicitMode, includePageContext),
        state = state,
        gateway = gateway,
        nowMs = nowMs,
        cleanupAttachments = cleanupAttachments,
        persistActiveProfile = persistence::persistActiveProfile,
    )
}
