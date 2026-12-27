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

class AiAgentCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val aiResolver: AiRuntimeResolverPort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val gateway: AgentPlatformGateway,
    private val actionsHandler: AgentActionsHandler,
    private val offlineCoordinator: OfflineAgentCoordinator,
    private val offlineModelFile: () -> File?,
    private val isOfflineModelInstalled: () -> Boolean,
    private val scope: CoroutineScope,
    private val resolveLocalLlm: (String?) -> LocalLlmEntry? = { null },
    private val defaultLocalLlm: () -> LocalLlmEntry? = { null },
    private val pluginCommandExecutor: () -> PluginCommandExecutor? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private var activeAgentJob: Job? = null

    fun clearTransientState() {
        abortAgentTask()
    }

    fun openAgentSheet() {
        state.update { it.copy(showAgentSheet = true, showAgentHistory = false, chromeHidden = false, chromeManualHidden = false) }
    }

    fun openAvatarAgent() {
        if (state.value.isAgentBusy) return
        startNewAgentConversation()
        state.update {
            it.copy(
                showAgentSheet = true,
                agentUsePageContext = false,
                agentDraftSeed = appStr(R.string.agent_avatar_prompt_seed, "Create a square profile avatar. Style: "),
            )
        }
    }

    fun consumeAgentDraftSeed() {
        state.update { it.copy(agentDraftSeed = null) }
    }

    fun closeAgentSheet() {
        state.value.agentConfirmation?.let { actionsHandler.decideAgentAction(it.id, false) }
        state.update { it.copy(showAgentSheet = false, showAgentHistory = false) }
    }

    fun openAgentHistory() {
        state.update { it.copy(showAgentHistory = true) }
    }

    fun closeAgentHistory() {
        state.update { it.copy(showAgentHistory = false) }
    }

    fun startNewAgentConversation() {
        if (state.value.isAgentBusy) abortAgentTask()
        val pendingToClean = state.value.agentPendingAttachments
        state.update {
            it.copy(
                activeAgentConversationId = null,
                showAgentHistory = false,
                pendingQuote = null,
                pendingAttachment = null,
                agentPendingAttachments = emptyList(),
                agentLastError = null,
            )
        }
        cleanupUnreferencedAttachmentFiles(pendingToClean)
        persistence.persistActiveProfile()
    }

    fun clearAgentChat() = startNewAgentConversation()

    fun selectAgentConversation(convId: String) {
        state.update { st ->
            val found = st.currentSessionConversations.firstOrNull { it.id == convId }
            st.copy(
                activeAgentConversationId = found?.id,
                agentSelectedModelId = found?.selectedModelId,
                showAgentHistory = false,
                agentLastError = null,
            )
        }
    }

    fun setAgentUsePageContext(enabled: Boolean) {
        state.update { it.copy(agentUsePageContext = enabled) }
    }

    fun setAgentSelectedModel(modelId: String?) {
        state.update { st ->
            val convId = st.activeAgentConversationId
            val updateList: (List<AgentConversation>) -> List<AgentConversation> = { list ->
                list.map { if (it.id == convId) it.copy(selectedModelId = modelId) else it }
            }
            st.copy(
                agentSelectedModelId = modelId,
                agentConversations = if (st.activeTab.incognito) st.agentConversations else updateList(st.agentConversations),
                privateAgentConversations =
                    if (st.activeTab.incognito) updateList(st.privateAgentConversations) else st.privateAgentConversations,
            )
        }
        persistence.persistActiveProfile()
    }

    fun savePrivateAgentConversation() {
        val initial = state.value
        val conversation = initial.activeAgentConversation?.takeIf { it.isPrivate } ?: return
        if (initial.isAgentBusy || initial.isSavingPrivateConversation) return
        state.update { it.copy(isSavingPrivateConversation = true) }
        scope.launch {
            val files = mutableMapOf<String, AgentAttachment>()
            var committed = false
            try {
                val saved = withContext(ioDispatcher) {
                    fun save(attachment: AgentAttachment) = files.getOrPut(attachment.localPath) {
                        gateway.saveAgentAttachmentFromMemory(attachment)
                    }
                    conversation.copy(
                        id = "conv-${UUID.randomUUID()}",
                        isPrivate = false,
                        updatedAtMs = nowMs(),
                        messages = conversation.messages.map { message ->
                            message.copy(
                                attachment = message.attachment?.let(::save),
                                attachments = message.attachments.map(::save),
                            )
                        },
                    )
                }
                if (state.value.activeProfileId == initial.activeProfileId) {
                    state.update { st ->
                        st.copy(
                            agentConversations = (listOf(saved) + st.agentConversations).take(MAX_SAVED_CONVERSATIONS),
                            statusBanner = appStr(
                                R.string.agent_private_saved_to_history,
                                "Conversation copy saved to regular history",
                            ),
                        )
                    }
                    persistence.persistActiveProfile()
                    committed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.update {
                    it.copy(statusBanner = appStr(R.string.agent_save_conversation_failed, "Could not save conversation"))
                }
            } finally {
                if (!committed) files.values.forEach { File(it.localPath).delete() }
                state.update { it.copy(isSavingPrivateConversation = false) }
            }
        }
    }

    fun addAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean = false, pickedBytes: ByteArray? = null) {
        val tab = state.value.activeTab
        scope.launch(ioDispatcher) {
            val attachment = if (tab.incognito) {
                val res = if (pickedBytes != null && pickedBytes.isNotEmpty() && pickedBytes.size <= MAX_MEMORY_ATT_BYTES) {
                    val name = uri.lastPathSegment ?: if (isImage) "photo.jpg" else "file"
                    Result.success(
                        AgentAttachment(name, "memory:${UUID.randomUUID()}", pickedBytes.size.toLong(), isImage, uncompressed, pickedBytes),
                    )
                } else {
                    gateway.readMemoryAttachment(uri, isImage, uncompressed, MAX_MEMORY_ATT_BYTES)
                }
                res.getOrElse {
                    state.update { st ->
                        st.copy(
                            statusBanner = appStr(
                                R.string.agent_memory_attachment_failed,
                                "Could not load attachment into memory · max 24 MiB",
                            ),
                        )
                    }
                    return@launch
                }
            } else {
                gateway.saveAgentAttachmentFromUri(uri, isImage, uncompressed) ?: return@launch
            }
            var added = false
            state.update { st ->
                when {
                    st.activeTab.id != tab.id || st.activeProfileId != tab.profileId -> st
                    st.agentPendingAttachments.size >= MAX_PENDING_ATTACHMENTS ->
                        st.copy(
                            statusBanner = appStr(
                                R.string.agent_max_attachments,
                                "Maximum %1\$d attachments per request",
                                MAX_PENDING_ATTACHMENTS,
                            ),
                        )
                    else -> {
                        added = true
                        st.copy(agentPendingAttachments = st.agentPendingAttachments + attachment)
                    }
                }
            }
            if (!added && attachment.memoryBytes == null && attachment.localPath.isNotBlank()) {
                cleanupUnreferencedAttachmentFiles(listOf(attachment))
            }
        }
    }

    fun removeAgentAttachment(localPath: String) {
        val removed = state.value.agentPendingAttachments.firstOrNull { it.localPath == localPath }
        state.update { st ->
            st.copy(agentPendingAttachments = st.agentPendingAttachments.filterNot { it.localPath == localPath })
        }
        if (removed != null) cleanupUnreferencedAttachmentFiles(listOf(removed))
    }

    private fun cleanupUnreferencedAttachmentFiles(candidates: List<AgentAttachment>) {
        if (candidates.isEmpty()) return
        val st = state.value
        val referencedPaths = buildSet {
            (st.agentConversations + st.privateAgentConversations).forEach { conv ->
                conv.messages.forEach { msg ->
                    msg.attachment?.localPath?.let(::add)
                    msg.attachments.forEach { add(it.localPath) }
                }
            }
            st.agentPendingAttachments.forEach { add(it.localPath) }
            st.pendingAttachment?.localPath?.let(::add)
        }
        val toDelete = candidates
            .filter { it.memoryBytes == null && it.localPath.isNotBlank() && it.localPath !in referencedPaths }
            .map { it.localPath }
        if (toDelete.isEmpty()) return
        scope.launch(ioDispatcher) {
            toDelete.forEach { path ->
                runCatching {
                    val f = File(path)
                    if (f.isFile && f.parentFile?.name == "agent_attachments") f.delete()
                }
            }
        }
    }

    fun clearPendingAgentContext() {
        state.update { it.copy(pendingQuote = null, pendingAttachment = null) }
    }

    fun abortAgentTask() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        state.value.agentConfirmation?.let { actionsHandler.decideAgentAction(it.id, false) }
        state.update { it.copy(isAgentBusy = false, agentLastError = null, agentLiveReply = null) }
        logger.log(
            appStr(R.string.log_cat_operations, "Operations"),
            "WARN",
            appStr(R.string.agent_stopped_by_user, "Assistant request stopped by user"),
        )
    }

    fun retryAgentTask() {
        val message = state.value.agentMessages.lastOrNull { it.isUser } ?: return
        runAgentTask(message.text, message.mode, message)
    }

    fun decideAgentAction(id: String, allowed: Boolean) = actionsHandler.decideAgentAction(id, allowed)

    fun applyOrUndoAgentPatch(message: AgentChatMessage, remove: Boolean) = actionsHandler.applyOrUndoAgentPatch(message, remove)

    fun runAgentTask(userPrompt: String, explicitMode: String = "chat", retry: AgentChatMessage? = null) {
        val started = elapsedRealtimeMs()
        val stNow = state.value
        if (stNow.isAgentBusy) return
        val tab = stNow.activeTab
        val explicitId = stNow.agentSelectedModelId
        val routedId = stNow.aiFeatureRouting[AiRoutingFeature.AGENT.wire]
        val routeRes = PluginAiBridgeHelper.resolveAgentLaunchRoute(
            stNow, tab, userPrompt, explicitMode, explicitId, routedId,
            collectRequestAttachments(stNow, tab, retry), defaultLocalLlm(),
        )
        if (routeRes.cancelReason != null) {
            state.update { it.copy(agentLastError = routeRes.cancelReason) }
            return
        }
        val routeDec = routeRes.decision
        val effectiveMode = routeRes.effectiveMode
        val requestedLocalId = routeRes.requestedLocalId
        val useOfflineAgent = requestedLocalId != null
        val offlineEntry = resolveOfflineEntryOrNotify(requestedLocalId)
        if (useOfflineAgent && offlineEntry == null) return
        val (llm, fallbackLlm) = if (useOfflineAgent) null to null else resolveAgentModelPair(stNow, routeDec)
        if (llm == null && offlineEntry == null) {
            showNoModelError()
            return
        }
        val quote = if (retry != null) retry.quote else stNow.pendingQuote.takeIf { !stNow.pendingQuoteFromIncognito || tab.incognito }
        val allAttachments = collectRequestAttachments(stNow, tab, retry)
        val hasImages = allAttachments.any { it.isImage }
        if (useOfflineAgent && (hasImages || explicitMode == "modify_code")) {
            state.update {
                it.copy(
                    agentLastError = appStr(
                        R.string.agent_offline_text_docs_only,
                        "Offline assistant works with text and documents. Select a cloud model for images and code edits.",
                    ),
                )
            }
            return
        }
        dispatchResolvedAgentTask(
            userPrompt, effectiveMode, retry, started, stNow, tab, offlineEntry, llm, fallbackLlm, quote, allAttachments, routeDec,
        )
    }

    private fun resolveOfflineEntryOrNotify(requestedLocalId: String?): LocalLlmEntry? {
        if (requestedLocalId == null) return null
        val resolved = resolveLocalLlm(requestedLocalId)
            ?: defaultLocalLlm()?.takeIf { requestedLocalId == OFFLINE_AGENT_ID }
            ?: offlineModelFile()?.takeIf { requestedLocalId == OFFLINE_AGENT_ID }?.let { file ->
                LocalLlmEntry(
                    id = OFFLINE_AGENT_ID,
                    displayName = OFFLINE_AGENT_LABEL,
                    fileName = file.name,
                    localPath = file.absolutePath,
                    sizeBytes = file.length(),
                )
            }
        if (resolved == null) {
            state.update {
                it.copy(
                    agentLastError = appStr(
                        R.string.agent_download_or_enable_local_llm,
                        "Download or enable a local LLM under AI Models → Local.",
                    ),
                )
            }
        }
        return resolved
    }

    private fun dispatchResolvedAgentTask(
        userPrompt: String,
        explicitMode: String,
        retry: AgentChatMessage?,
        started: Long,
        stNow: MBrowserUiState,
        tab: BrowserTabState,
        offlineEntry: LocalLlmEntry?,
        llm: ResolvedAiModelRuntime?,
        fallbackLlm: ResolvedAiModelRuntime?,
        quote: AgentChatQuote?,
        allAttachments: List<AgentAttachment>,
        routeDec: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ) {
        val cfg = stNow.concurrencySettings
        val userMsg = retry ?: AgentChatMessage(
            id = "msg-u-${UUID.randomUUID()}",
            isUser = true,
            mode = explicitMode,
            text = userPrompt,
            quote = quote,
            attachment = allAttachments.firstOrNull(),
            attachments = allAttachments,
        )
        val includePageContext = !stNow.showNewTabHome && stNow.agentUsePageContext
        val sourceDomain = if (includePageContext) {
            runCatching { URI(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        } else ""
        val convId = appendUserMessageToConversation(
            state, tab, userPrompt, allAttachments, userMsg, retry = retry, sourceDomain = sourceDomain, ts = nowMs(),
        ) ?: return
        if (!tab.incognito) persistence.persistActiveProfile()
        if (offlineEntry != null) {
            val history = stNow.agentMessages.takeWhile { it.id != retry?.id }.takeLast(OFFLINE_HISTORY_COUNT).joinToString("\n") {
                "${if (it.isUser) "User" else "Assistant"}: ${it.text.take(OFFLINE_HISTORY_CHARS)}"
            }
            activeAgentJob = scope.launch {
                val job = currentCoroutineContext()[Job]!!
                try {
                    val prompt = withContext(ioDispatcher) {
                        AiAgentCloudHelpers.buildOfflineTurnPrompt(
                            userPrompt, quote, allAttachments, gateway, MAX_OFFLINE_QUOTE_CHARS,
                        )
                    }
                    offlineCoordinator.runTurnSuspend(offlineEntry, prompt, explicitMode, history, tab, convId, started)
                } finally {
                    resetFailedCloudTurn(tab.profileId, job, null)
                }
            }
            return
        }
        val decision = if (explicitMode == "chat" && (routeDec?.useDecisionGate ?: cfg.enableDecisionModelOptimization)) {
            aiResolver.resolveFeatureModels(AiRoutingFeature.DECISION_GATE, stNow).first
        } else null
        val imgGen = aiResolver.resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION, stNow).first
        launchCloudAgentTurn(
            requireNotNull(llm), fallbackLlm, decision, imgGen, cfg, stNow, tab, convId, userPrompt,
            explicitMode, quote, allAttachments, includePageContext, retry, started, routeDec,
        )
    }

    private fun resolveAgentModelPair(
        stNow: MBrowserUiState,
        routeDec: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> =
        PluginAiBridgeHelper.resolveAgentModelPairWithRoute(stNow, aiResolver, routeDec)

    private fun showNoModelError() {
        val hasLocal = defaultLocalLlm() != null || isOfflineModelInstalled()
        state.update {
            it.copy(
                agentLastError = if (hasLocal) {
                    appStr(
                        R.string.agent_no_cloud_model_has_local,
                        "No cloud AI model configured. Choose a local LLM in the assistant model picker or add a provider in Settings " +
                            "→ AI Models.",
                    )
                } else {
                    appStr(
                        R.string.agent_no_model_configured,
                        "No AI model configured. Open Settings → AI Models and add a provider, API key, and model.",
                    )
                },
                statusBanner = appStr(
                    R.string.agent_add_provider_key_model_banner,
                    "Add a Provider, API key, and LLM model in AI Models",
                ),
            )
        }
    }

    private fun launchCloudAgentTurn(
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
        routeDec: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ) {
        activeAgentJob = scope.launch(ioDispatcher) {
            val job = currentCoroutineContext()[Job]!!
            var finished = false
            var failureMessage: String? = null
            try {
                finished = executeCloudAgentTurn(
                    job, llm, fallbackLlm, decision, imgGen, cfg, stNow, tab, convId,
                    userPrompt, explicitMode, quote, allAttachments, includePageContext, retry, started, routeDec,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: java.io.IOException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: IllegalStateException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: IllegalArgumentException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: SecurityException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: org.json.JSONException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: kotlinx.serialization.SerializationException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } finally {
                if (!finished) {
                    resetFailedCloudTurn(tab.profileId, job, failureMessage)
                }
            }
        }
    }


    private val cloudRunner by lazy {
        AiAgentCloudRunner(
            state, geckoEngine, gateway, actionsHandler, persistence,
            mainDispatcher, nowMs, elapsedRealtimeMs,
            ::cleanupUnreferencedAttachmentFiles, pluginCommandExecutor(),
        ) { activeAgentJob === it }
    }

    private suspend fun executeCloudAgentTurn(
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
        routeDec: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ): Boolean = cloudRunner.execute(
        job, llm, fallbackLlm, decision, imgGen, cfg, stNow, tab, convId, userPrompt,
        explicitMode, quote, allAttachments, includePageContext, retry, started, AGENT_CTX_TIMEOUT_MS, routeDec,
    )

    private fun resetFailedCloudTurn(profileId: String, job: Job, failureMessage: String?) =
        cloudRunner.resetFailed(profileId, job, failureMessage)

    private companion object {
        const val MAX_SAVED_CONVERSATIONS = 40
        const val MAX_PENDING_ATTACHMENTS = 8
        const val MAX_MEMORY_ATT_BYTES = 24 * 1024 * 1024
        const val MAX_OFFLINE_QUOTE_CHARS = 900
        const val OFFLINE_HISTORY_COUNT = 4
        const val OFFLINE_HISTORY_CHARS = 250
        const val AGENT_CTX_TIMEOUT_MS = 1_200L
    }
}
