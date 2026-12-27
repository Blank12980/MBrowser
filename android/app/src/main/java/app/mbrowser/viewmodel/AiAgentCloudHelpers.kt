package app.mbrowser.viewmodel

import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AgentSourceLink
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.appStr
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

internal object AiAgentCloudHelpers {
    private const val CLOUD_HISTORY_COUNT = 16
    private const val MAX_HISTORY_MSG_CHARS = 6000
    private const val KB_DIVISOR = 1024.0
    private const val MAX_ATT_TEXT_CHARS = 16_000
    private const val MAX_LIVE_TEXT_CHARS = 160_000
    const val MAX_REASONING_CHARS = 32_000
    private const val MAX_SOURCE_LINKS = 15
    private val VALID_GEN_IMAGE_EXTS = setOf("png", "jpeg", "webp")
    private val IMAGE_MIME_BY_EXT = mapOf(
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
    )

    suspend fun prepareCloudAttachments(
        allAttachments: List<AgentAttachment>,
        cfg: ConcurrencyAndCacheSettings,
        gateway: AgentPlatformGateway,
    ): Pair<List<PromptImageRefDto>, String?> {
        val images = mutableListOf<PromptImageRefDto>()
        val textParts = mutableListOf<String>()
        for (attItem in allAttachments) {
            val file = File(attItem.localPath)
            if (attItem.memoryBytes != null || file.isFile) {
                appendCloudAttachment(attItem, file, cfg, gateway, images, textParts)
            }
        }
        return images to textParts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    private suspend fun appendCloudAttachment(
        attItem: AgentAttachment,
        file: File,
        cfg: ConcurrencyAndCacheSettings,
        gateway: AgentPlatformGateway,
        images: MutableList<PromptImageRefDto>,
        textParts: MutableList<String>,
    ) {
        if (attItem.isImage) {
            val rawBytes = attItem.memoryBytes ?: runCatching { file.readBytes() }.getOrNull()
            if (rawBytes == null || rawBytes.isEmpty()) return
            val extLower = attItem.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val (b64, mime, kb) = if (attItem.uncompressed) {
                val rawMime = IMAGE_MIME_BY_EXT[extLower] ?: "image/jpeg"
                Triple(
                    Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                    rawMime,
                    rawBytes.size.toDouble() / KB_DIVISOR,
                )
            } else {
                gateway.compressImageToDataUrl(rawBytes, cfg.maxImageDimensionPx, cfg.webpQuality)
            }
            images.add(PromptImageRefDto(attItem.filename, "data:$mime;base64,$b64", kb))
        } else {
            val text = gateway.extractAttachmentText(attItem, MAX_ATT_TEXT_CHARS)
            val body = if (!text.isNullOrBlank()) {
                text
            } else {
                appStr(R.string.agent_attachment_text_unavailable, "[File text unavailable]")
            }
            textParts.add("=== ${attItem.filename} ===\n$body")
        }
    }

    fun buildCloudPayload(
        llm: ResolvedAiModelRuntime,
        fallbackLlm: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        imgGen: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
        stNow: MBrowserUiState,
        tab: BrowserTabState,
        userPrompt: String,
        explicitMode: String,
        quote: AgentChatQuote?,
        allAttachments: List<AgentAttachment>,
        attachmentImages: List<PromptImageRefDto>,
        attachmentTextContent: String?,
        pageTextContext: String,
        pageDomSummary: String,
        includePageContext: Boolean,
        retry: AgentChatMessage?,
        routeOverrides: app.mbrowser.rust.PluginAiRouteDecisionDto? = null,
    ): String {
        val history = JSONArray()
        stNow.agentMessages.takeWhile { it.id != retry?.id }.takeLast(CLOUD_HISTORY_COUNT).forEach { msg ->
            if (msg.text.isNotBlank()) {
                val item = JSONObject().put("role", if (msg.isUser) "user" else "assistant")
                    .put("content", msg.text.take(MAX_HISTORY_MSG_CHARS))
                history.put(item)
            }
        }
        val attSummary = allAttachments.takeIf { it.isNotEmpty() }
            ?.joinToString(", ") { "${it.filename} (${it.sizeBytes} B)" }
        val toDto = AiModelsCoordinator::resolvedToDtoJson
        val fallbackJson = if (cfg.enableFallbackModel && fallbackLlm != null) toDto(fallbackLlm) else "null"
        return """
            {
              "mode": ${RustBridge.json.encodeToString(explicitMode)},
              "prompt": ${RustBridge.json.encodeToString(userPrompt)},
              "pageTitle": ${RustBridge.json.encodeToString(if (includePageContext) tab.title else "")},
              "pageUrl": ${RustBridge.json.encodeToString(if (includePageContext) tab.url else "")},
              "pageText": ${RustBridge.json.encodeToString(pageTextContext)},
              "pageDomSummary": ${RustBridge.json.encodeToString(pageDomSummary)},
              "quoteText": ${RustBridge.json.encodeToString(quote?.let { "${it.text}\n[${it.pageTitle}](${it.cleanSourceUrl})" })},
              "attachmentSummary": ${RustBridge.json.encodeToString(attSummary)},
              "attachmentImages": ${RustBridge.json.encodeToString(attachmentImages)},
              "attachmentTextContent": ${RustBridge.json.encodeToString(attachmentTextContent)},
              "history": $history,
              "primaryVision": ${llm.model.supportsVision},
              "fallbackVision": ${fallbackLlm?.model?.supportsVision == true},
              "primaryModel": ${toDto(llm)},
              "fallbackModel": $fallbackJson,
              "decisionModel": ${decision?.let(toDto) ?: "null"},
              "imageModel": ${imgGen?.let(toDto) ?: "null"},
              "useDecisionGate": ${decision != null},
              "maxRetries": ${cfg.maxRetries},
              "isIncognito": ${tab.incognito},
              "maxRoundsOverride": ${routeOverrides?.maxRounds ?: "null"},
              "maxTokensOverride": ${routeOverrides?.maxTokens ?: "null"},
              "temperatureOverride": ${routeOverrides?.temperature ?: "null"},
              "disableServerWebTools": ${routeOverrides?.disableServerWebTools == true}
            }
        """.trimIndent()
    }

    fun reduceLiveAgentEvent(
        live: AgentLiveReply,
        convId: String,
        kind: String,
        text: String,
        event: JSONObject,
        raw: String,
        started: Long,
        elapsedNowMs: Long,
    ): AgentLiveReply = when (kind) {
        "phase" -> live.copy(phase = text, model = event.optString("model", live.model))
        "text" -> live.copy(
            phase = appStr(R.string.agent_phase_writing, "Writing response"),
            text = (live.text + text).take(MAX_LIVE_TEXT_CHARS),
            ttftMs = live.ttftMs ?: (elapsedNowMs - started).takeIf { text.isNotEmpty() && live.text.isEmpty() },
        )
        "reasoning" -> live.copy(
            phase = appStr(R.string.agent_phase_reasoning, "Reasoning"),
            reasoning = (live.reasoning + text).take(MAX_REASONING_CHARS),
        )
        "usage" -> live.copy(
            reasoningTokens = if (event.has("tokens") && !event.isNull("tokens")) event.optLong("tokens") else live.reasoningTokens,
            inputTokens = event.optInt("inputTokens", -1).takeIf { it > 0 } ?: live.inputTokens,
            outputTokens = event.optInt("outputTokens", -1).takeIf { it > 0 } ?: live.outputTokens,
        )
        "source" -> reduceSourceEvent(live, event)
        "reset" -> AgentLiveReply(convId, phase = text, startedAtMs = live.startedAtMs)
        "tool" -> reduceToolEvent(live, raw)
        else -> live
    }

    private fun reduceSourceEvent(live: AgentLiveReply, event: JSONObject): AgentLiveReply {
        val srcUrl = event.optString("url")
        val srcTitle = event.optString("title").ifBlank { srcUrl }
        return if (srcUrl.isNotBlank() && live.sources.none { it.url == srcUrl }) {
            live.copy(sources = (live.sources + AgentSourceLink(srcTitle, srcUrl)).take(MAX_SOURCE_LINKS))
        } else {
            live
        }
    }

    private fun reduceToolEvent(live: AgentLiveReply, raw: String): AgentLiveReply {
        val tool = RustBridge.json.decodeFromString<AgentToolEventDto>(raw)
        val existing = live.tools.indexOfLast { it.id == tool.id && it.name == tool.name && it.state == "running" }
        val tools = if (existing < 0) live.tools + tool else live.tools.toMutableList().apply { set(existing, tool) }
        return live.copy(
            phase = if (tool.state == "running") {
                appStr(R.string.agent_phase_tool_call, "Calling tool")
            } else {
                live.phase
            },
            tools = tools,
        )
    }

    fun saveGeneratedAgentImage(
        dataUrl: String,
        incognito: Boolean,
        gateway: AgentPlatformGateway,
    ): AgentAttachment {
        val ext = dataUrl.substringAfter("data:image/").substringBefore(';')
            .takeIf { it in VALID_GEN_IMAGE_EXTS } ?: "webp"
        val bytes = Base64.decode(dataUrl.substringAfter("base64,", ""), Base64.DEFAULT)
        check(bytes.isNotEmpty())
        val memory = AgentAttachment(
            appStr(R.string.agent_generated_image_name, "Image.%1\$s", ext),
            "memory:${UUID.randomUUID()}",
            bytes.size.toLong(),
            isImage = true,
            memoryBytes = bytes,
        )
        return if (incognito) memory else gateway.saveAgentAttachmentFromMemory(memory)
    }

    suspend fun buildOfflineTurnPrompt(
        userPrompt: String,
        quote: AgentChatQuote?,
        allAttachments: List<AgentAttachment>,
        gateway: AgentPlatformGateway,
        maxChars: Int,
    ): String {
        val attachmentSnippet = allAttachments
            .filter { !it.isImage }
            .mapNotNull { att ->
                gateway.extractAttachmentText(att, maxChars)
                    ?.let(AgentSecretRedactor::redactSecrets)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "${att.filename}:\n$it" }
            }
            .joinToString("\n\n")
        return buildString {
            append(userPrompt)
            if (quote != null) {
                val safeQuote = AgentSecretRedactor.redactSecrets(quote.text.take(maxChars))
                append('\n').append('\n').append(appStr(R.string.agent_quote_header, "Quote")).append('\n').append(safeQuote)
            }
            if (attachmentSnippet.isNotBlank()) {
                append('\n').append('\n').append(appStr(R.string.agent_file_text_header, "File text"))
                    .append('\n').append(attachmentSnippet.take(maxChars))
            }
        }
    }
}
