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

internal interface AgentPlatformGateway {
    fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment
    fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment?
    fun readMemoryAttachment(uri: Uri, isImage: Boolean, uncompressed: Boolean, maxBytes: Int): Result<AgentAttachment>
    suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String?
    fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double>
    fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto
}

internal class AndroidAgentPlatformGateway(
    private val appContext: Context,
    private val repo: MBrowserRepository,
) : AgentPlatformGateway {
    override fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment =
        repo.saveAgentAttachmentFromMemory(attachment)

    override fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment? =
        repo.saveAgentAttachmentFromUri(uri, isImage, uncompressed)

    override fun readMemoryAttachment(
        uri: Uri,
        isImage: Boolean,
        uncompressed: Boolean,
        maxBytes: Int,
    ): Result<AgentAttachment> = runCatching {
        val stream = if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
        else appContext.contentResolver.openInputStream(uri)
        val bytes = stream?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = input.read(buffer)
            while (count >= 0) {
                check(out.size() + count <= maxBytes) {
                    appStr(R.string.agent_file_limit_24mb, "Size exceeds 24 MiB limit")
                }
                out.write(buffer, 0, count)
                count = input.read(buffer)
            }
            out.toByteArray()
        } ?: error(appStr(R.string.agent_file_open_failed, "Could not open file"))
        check(bytes.isNotEmpty()) { appStr(R.string.agent_file_empty_attachment, "Empty attachment") }
        val name = if (uri.scheme == "content") runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull() else uri.lastPathSegment
        AgentAttachment(
            filename = name ?: if (isImage) "photo.jpg" else "file",
            localPath = "memory:${UUID.randomUUID()}",
            sizeBytes = bytes.size.toLong(),
            isImage = isImage,
            uncompressed = uncompressed,
            memoryBytes = bytes,
        )
    }

    override suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String? {
        val file = File(attachment.localPath)
        val path = file.absolutePath.takeIf { attachment.memoryBytes == null }
        return when {
            attachment.filename.endsWith(".pdf", true) -> runCatching {
                val src = LocalDocumentSource(name = attachment.filename, path = path, bytes = attachment.memoryBytes)
                PdfTextExtractor.extractPlainText(appContext, src, maxChars = maxChars).ifBlank { null }
            }.getOrNull()
            supportsLocalDocument(attachment.filename) -> runCatching {
                readLocalDocument(appContext, LocalDocumentSource(attachment.filename, path = path, bytes = attachment.memoryBytes))
                    .plainText(maxChars)
            }.getOrNull()
            attachment.sizeBytes <= MAX_PLAIN_TEXT_ATT_BYTES -> {
                val ext = attachment.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val bytes = attachment.memoryBytes ?: runCatching { file.readBytes() }.getOrNull()
                bytes?.takeIf { ext in PLAIN_TEXT_EXTS || it.none { byte -> byte == 0.toByte() } }
                    ?.toString(Charsets.UTF_8)?.take(maxChars)
            }
            else -> null
        }
    }

    override fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double> {
        val comp = RustBridge.compressImage(rawBytes, maxDim, quality)
        val compB64 = if (comp.dataBase64.isNotBlank()) comp.dataBase64 else Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        val compMime = if (comp.dataBase64.isNotBlank()) comp.mimeType else "image/jpeg"
        val compKb = (if (comp.compressedBytes > 0) comp.compressedBytes else rawBytes.size.toLong()).toDouble() / KB_DIVISOR
        return Triple(compB64, compMime, compKb)
    }

    override fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto =
        RustBridge.runAgent(payloadJson, onEvent)

    private companion object {
        const val KB_DIVISOR = 1024.0
        const val MAX_PLAIN_TEXT_ATT_BYTES = 512 * 1024L
        val PLAIN_TEXT_EXTS = setOf(
            "txt", "md", "json", "csv", "xml", "html", "htm", "kt", "java",
            "rs", "py", "js", "ts", "log", "yaml", "yml", "toml", "ini",
        )
    }
}

/**
 * Coordinates the AI assistant UI sheet, conversation history, attachments,
 * cloud/local inference execution, tool streaming, and DOM patch application.
 */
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
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private var activeAgentJob: Job? = null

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
                    else -> st.copy(agentPendingAttachments = st.agentPendingAttachments + attachment)
                }
            }
        }
    }

    fun removeAgentAttachment(localPath: String) {
        state.update { st ->
            st.copy(agentPendingAttachments = st.agentPendingAttachments.filterNot { it.localPath == localPath })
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
        val requestedLocalId = when {
            LocalLlmEntry.isLocalRoutingId(explicitId) -> explicitId
            explicitId == null && LocalLlmEntry.isLocalRoutingId(routedId) -> routedId
            else -> null
        }
        val useOfflineAgent = requestedLocalId != null
        val offlineEntry = resolveOfflineEntryOrNotify(requestedLocalId)
        if (useOfflineAgent && offlineEntry == null) return
        val (llm, fallbackLlm) = if (useOfflineAgent) null to null else resolveAgentModelPair(stNow)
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
            userPrompt, explicitMode, retry, started, stNow, tab, offlineEntry, llm, fallbackLlm, quote, allAttachments,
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
                val prompt = withContext(ioDispatcher) {
                    AiAgentCloudHelpers.buildOfflineTurnPrompt(
                        userPrompt, quote, allAttachments, gateway, MAX_OFFLINE_QUOTE_CHARS,
                    )
                }
                offlineCoordinator.runTurnSuspend(offlineEntry, prompt, explicitMode, history, tab, convId, started)
            }
            return
        }
        val decision = if (explicitMode == "chat" && cfg.enableDecisionModelOptimization) {
            aiResolver.resolveFeatureModels(AiRoutingFeature.DECISION_GATE, stNow).first
        } else null
        val imgGen = aiResolver.resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION, stNow).first
        launchCloudAgentTurn(
            llm = requireNotNull(llm),
            fallbackLlm = fallbackLlm,
            decision = decision,
            imgGen = imgGen,
            cfg = cfg,
            stNow = stNow,
            tab = tab,
            convId = convId,
            userPrompt = userPrompt,
            explicitMode = explicitMode,
            quote = quote,
            allAttachments = allAttachments,
            includePageContext = includePageContext,
            retry = retry,
            started = started,
        )
    }

    private fun resolveAgentModelPair(stNow: MBrowserUiState): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> {
        val override = stNow.agentSelectedModelId
            ?.let { id -> stNow.aiModels.firstOrNull { it.id == id && it.enabled } }
            ?.let { aiResolver.resolveModelRuntime(it, stNow) }
        val (primary, fallback) = aiResolver.resolveFeatureModels(AiRoutingFeature.AGENT, stNow)
        return (override ?: primary) to fallback
    }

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
    ) {
        activeAgentJob = scope.launch(ioDispatcher) {
            val job = currentCoroutineContext()[Job]!!
            var finished = false
            var failureMessage: String? = null
            try {
                finished = executeCloudAgentTurn(
                    job, llm, fallbackLlm, decision, imgGen, cfg, stNow, tab, convId,
                    userPrompt, explicitMode, quote, allAttachments, includePageContext, retry, started,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: java.io.IOException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: IllegalStateException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } catch (err: org.json.JSONException) {
                failureMessage = err.message ?: appStr(R.string.common_error, "Error")
            } finally {
                if (!finished) {
                    resetFailedCloudTurn(tab.profileId, job, failureMessage)
                }
            }
        }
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
    ): Boolean = withContext(currentCoroutineContext()) {
        val pageContext = if (includePageContext) async {
            geckoEngine.requestTabCommand("extractAgentContext", tabId = tab.id, timeoutMs = AGENT_CTX_TIMEOUT_MS) {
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
        )
        var live = AgentLiveReply(convId)
        var lastPublished = 0L
        var toolDom: String? = pageDomSummary.takeIf(String::isNotEmpty)
        val resp = gateway.runAgent(payload) { raw ->
            handleCloudAgentStreamEvent(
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
        finishCloudAgentTurn(resp, live, tab, convId, explicitMode, includePageContext)
        true
    }

    private fun resetFailedCloudTurn(profileId: String, job: Job, failureMessage: String?) {
        state.update { st ->
            if (st.activeProfileId != profileId || activeAgentJob !== job) return@update st
            st.copy(
                isAgentBusy = false,
                agentLiveReply = null,
                agentLastError = failureMessage ?: st.agentLastError,
            )
        }
    }

    private fun handleCloudAgentStreamEvent(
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
    ): String? {
        if (!job.isActive || state.value.activeProfileId != tab.profileId) return null
        val event = JSONObject(raw)
        val kind = event.optString("kind")
        val text = event.optString("text")
        return when (kind) {
            "getSettings" -> actionsHandler.agentSettings().toString()
            "getPageDom" -> {
                val dom = toolDom ?: if (includePageContext) runBlocking(job) {
                    geckoEngine.requestTabCommand("extractDomSummary", tabId = tab.id, timeoutMs = AGENT_CTX_TIMEOUT_MS)
                        ?.takeIf { it.optString("url") == tab.url }?.optString("domSummary").orEmpty()
                } else ""
                onToolDom(dom)
                JSONObject().put("dom", dom).put("url", tab.url.takeIf { includePageContext }.orEmpty()).toString()
            }
            "extractHtml" -> JSONObject().put("text", readableHtmlText(text)).toString()
            "setSetting", "confirmImage", "confirmFetch" -> runBlocking {
                val dispatcher = (mainDispatcher as? MainCoroutineDispatcher)?.immediate ?: mainDispatcher
                withContext(dispatcher) {
                    if (!job.isActive || state.value.activeProfileId != tab.profileId) null
                    else actionsHandler.handleAgentAction(event, tab, job).toString()
                }
            }
            else -> {
                val updated = AiAgentCloudHelpers.reduceLiveAgentEvent(
                    currentLive(), convId, kind, text, event, raw, started, elapsedRealtimeMs(),
                )
                onLiveUpdated(updated)
                "{}"
            }
        }
    }

    private fun finishCloudAgentTurn(
        resp: AgentTurnResponseDto,
        live: AgentLiveReply,
        tab: BrowserTabState,
        convId: String,
        explicitMode: String,
        includePageContext: Boolean,
    ) {
        var err = resp.error
        val outputImage = resp.generatedImageDataUrl?.let { data ->
            runCatching { AiAgentCloudHelpers.saveGeneratedAgentImage(data, tab.incognito, gateway) }.getOrElse {
                err = appStr(R.string.agent_save_generated_image_failed, "Could not save generated image")
                null
            }
        }
        val assistantMsg = AgentChatMessage(
            id = "msg-a-${UUID.randomUUID()}",
            isUser = false,
            mode = explicitMode,
            text = resp.answerText.ifBlank { live.text },
            attachments = listOfNotNull(outputImage),
            decisionSummary = resp.decisionSummary,
            sources = resp.sources.map { AgentSourceLink(it.title, it.url) },
            domPatchCss = resp.domPatchCss,
            domPatchBanner = resp.domPatchBanner,
            domOpsJson = resp.domOpsJson,
            domPatchJs = resp.domPatchJs,
            patchPageUrl = tab.url.takeIf { includePageContext },
            patchTabId = tab.id.takeIf { includePageContext },
            reasoningTokens = resp.reasoningTokens ?: live.reasoningTokens,
            reasoningText = resp.reasoningText.ifBlank { live.reasoning }.take(AiAgentCloudHelpers.MAX_REASONING_CHARS),
            toolEvents = resp.toolEvents,
        )
        state.update { st ->
            if (st.activeProfileId != tab.profileId) return@update st
            val targetList = if (tab.incognito) st.privateAgentConversations else st.agentConversations
            val nextList = targetList.map { c ->
                val hasReply =
                    assistantMsg.text.isNotBlank() || assistantMsg.attachments.isNotEmpty() || assistantMsg.toolEvents.isNotEmpty()
                if (c.id == convId && hasReply) c.copy(messages = c.messages + assistantMsg, updatedAtMs = nowMs()) else c
            }
            AiModelsCoordinator.appendLogsToState(st, resp.logs, tab.incognito).copy(
                isAgentBusy = false,
                agentLiveReply = null,
                agentLastError = err.takeIf { st.activeAgentConversationId == convId },
                agentConversations = if (tab.incognito) st.agentConversations else nextList,
                privateAgentConversations = if (tab.incognito) nextList else st.privateAgentConversations,
            )
        }
        if (!tab.incognito) persistence.persistActiveProfile()
    }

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

private const val MAX_CONV_TITLE = 56
private const val LIVE_PUBLISH_INTERVAL_MS = 50L

private fun collectRequestAttachments(
    stNow: MBrowserUiState,
    tab: BrowserTabState,
    retry: AgentChatMessage?,
): List<AgentAttachment> = (if (retry != null) {
    retry.attachments.ifEmpty { listOfNotNull(retry.attachment) }
} else {
    listOfNotNull(stNow.pendingAttachment) + stNow.agentPendingAttachments
}).filter { tab.incognito || it.memoryBytes == null }.distinctBy { it.localPath }

private fun appendUserMessageToConversation(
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

private fun shouldPublishLiveReply(firstText: Boolean, kind: String, elapsedMs: Long): Boolean {
    val isControlEvent = kind != "text" && kind != "reasoning" && kind != "heartbeat"
    return firstText || isControlEvent || elapsedMs >= LIVE_PUBLISH_INTERVAL_MS
}

private fun publishLiveReply(state: UiStateHolder, job: Job, convId: String, live: AgentLiveReply) {
    state.update { st ->
        if (job.isActive && st.agentLiveReply?.conversationId == convId && st.agentLiveReply != live) {
            st.copy(agentLiveReply = live)
        } else {
            st
        }
    }
}
