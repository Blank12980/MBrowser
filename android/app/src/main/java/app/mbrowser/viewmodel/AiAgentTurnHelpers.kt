package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentSourceLink
import app.mbrowser.data.BrowserTabState
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.readableHtmlText
import app.mbrowser.rust.AgentTurnResponseDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

private const val TURN_AGENT_CTX_TIMEOUT_MS = 1_200L

internal data class CloudStreamEventCtx(
    val job: Job,
    val tab: BrowserTabState,
    val convId: String,
    val includePageContext: Boolean,
    val started: Long,
    val state: UiStateHolder,
    val geckoEngine: MBrowserGeckoEngine,
    val actionsHandler: AgentActionsHandler,
    val mainDispatcher: CoroutineDispatcher,
    val elapsedRealtimeMs: () -> Long,
    val pluginCommandExecutor: PluginCommandExecutor? = null,
)

internal fun handleCloudAgentStreamEventHelper(
    raw: String,
    ctx: CloudStreamEventCtx,
    toolDom: String?,
    onToolDom: (String) -> Unit,
    currentLive: () -> AgentLiveReply,
    onLiveUpdated: (AgentLiveReply) -> Unit,
): String? {
    if (!ctx.job.isActive || ctx.state.value.activeProfileId != ctx.tab.profileId) return null
    val event = JSONObject(raw)
    val kind = event.optString("kind")
    val text = event.optString("text")
    return when (kind) {
        "getSettings" -> ctx.actionsHandler.agentSettings().toString()
        "getPageDom" -> {
            val dom = toolDom ?: if (ctx.includePageContext) runBlocking(ctx.job) {
                ctx.geckoEngine.requestTabCommand("extractDomSummary", tabId = ctx.tab.id, timeoutMs = TURN_AGENT_CTX_TIMEOUT_MS)
                    ?.takeIf { it.optString("url") == ctx.tab.url }?.optString("domSummary").orEmpty()
            } else ""
            onToolDom(dom)
            JSONObject().put("dom", dom).put("url", ctx.tab.url.takeIf { ctx.includePageContext }.orEmpty()).toString()
        }
        "extractHtml" -> JSONObject().put("text", readableHtmlText(text)).toString()
        "setSetting", "confirmImage", "confirmFetch" -> runBlocking {
            val dispatcher = (ctx.mainDispatcher as? MainCoroutineDispatcher)?.immediate ?: ctx.mainDispatcher
            withContext(dispatcher) {
                if (!ctx.job.isActive || ctx.state.value.activeProfileId != ctx.tab.profileId) null
                else ctx.actionsHandler.handleAgentAction(event, ctx.tab, ctx.job).toString()
            }
        }
        "pluginCommands" -> {
            PluginAiBridgeHelper.executeAiPluginCommands(
                pluginId = event.optStringOrNull("pluginId"),
                commands = event.optJSONArray("commands"),
                tainted = event.optBoolean("tainted", false),
                tab = ctx.tab,
                commandExecutor = ctx.pluginCommandExecutor,
                actionsHandler = ctx.actionsHandler,
                job = ctx.job,
                mainDispatcher = (ctx.mainDispatcher as? MainCoroutineDispatcher)?.immediate ?: ctx.mainDispatcher,
            )
            "{}"
        }
        else -> {
            val updated = AiAgentCloudHelpers.reduceLiveAgentEvent(
                currentLive(), ctx.convId, kind, text, event, raw, ctx.started, ctx.elapsedRealtimeMs(),
            )
            onLiveUpdated(updated)
            "{}"
        }
    }
}

internal data class FinishCloudTurnArgs(
    val resp: AgentTurnResponseDto,
    val live: AgentLiveReply,
    val tab: BrowserTabState,
    val convId: String,
    val explicitMode: String,
    val includePageContext: Boolean,
)

internal fun finishCloudAgentTurnHelper(
    args: FinishCloudTurnArgs,
    state: UiStateHolder,
    gateway: AgentPlatformGateway,
    nowMs: () -> Long,
    cleanupAttachments: (List<AgentAttachment>) -> Unit,
    persistActiveProfile: () -> Unit,
) {
    var err = args.resp.error
    val outputImage = args.resp.generatedImageDataUrl?.let { data ->
        runCatching { AiAgentCloudHelpers.saveGeneratedAgentImage(data, args.tab.incognito, gateway) }.getOrElse {
            err = appStr(R.string.agent_save_generated_image_failed, "Could not save generated image")
            null
        }
    }
    val assistantMsg = AgentChatMessage(
        id = "msg-a-${UUID.randomUUID()}",
        isUser = false,
        mode = args.explicitMode,
        text = args.resp.answerText.ifBlank { args.live.text },
        attachments = listOfNotNull(outputImage),
        decisionSummary = args.resp.decisionSummary,
        sources = args.resp.sources.map { AgentSourceLink(it.title, it.url) },
        domPatchCss = args.resp.domPatchCss,
        domPatchBanner = args.resp.domPatchBanner,
        domOpsJson = args.resp.domOpsJson,
        domPatchJs = args.resp.domPatchJs,
        patchPageUrl = args.tab.url.takeIf { args.includePageContext },
        patchTabId = args.tab.id.takeIf { args.includePageContext },
        reasoningTokens = args.resp.reasoningTokens ?: args.live.reasoningTokens,
        reasoningText = args.resp.reasoningText.ifBlank { args.live.reasoning }.take(AiAgentCloudHelpers.MAX_REASONING_CHARS),
        toolEvents = args.resp.toolEvents,
    )
    var savedToConv = false
    state.update { st ->
        if (st.activeProfileId != args.tab.profileId) return@update st
        val targetList = if (args.tab.incognito) st.privateAgentConversations else st.agentConversations
        val nextList = targetList.map { c ->
            val hasReply =
                assistantMsg.text.isNotBlank() || assistantMsg.attachments.isNotEmpty() || assistantMsg.toolEvents.isNotEmpty()
            if (c.id == args.convId && hasReply) {
                savedToConv = true
                c.copy(messages = c.messages + assistantMsg, updatedAtMs = nowMs())
            } else c
        }
        AiModelsCoordinator.appendLogsToState(st, args.resp.logs, args.tab.incognito).copy(
            isAgentBusy = false,
            agentLiveReply = null,
            agentLastError = err.takeIf { st.activeAgentConversationId == args.convId },
            agentConversations = if (args.tab.incognito) st.agentConversations else nextList,
            privateAgentConversations = if (args.tab.incognito) nextList else st.privateAgentConversations,
        )
    }
    if (!savedToConv && outputImage != null) {
        cleanupAttachments(listOf(outputImage))
    }
    if (!args.tab.incognito) persistActiveProfile()
}
