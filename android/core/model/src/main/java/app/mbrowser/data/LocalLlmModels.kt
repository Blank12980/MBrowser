package app.mbrowser.data

import kotlinx.serialization.Serializable

const val LOCAL_LLM_PREFIX = "local:"
const val OFFLINE_AGENT_MODEL_ID = "offline-agent-qwen35"

@Serializable
enum class LocalLlmSource {
    CATALOG,
    IMPORTED,
    DOWNLOADED,
}

@Serializable
enum class LocalLlmCapability(
    private val enLabel: String,
    private val ruLabel: String,
) {
    AGENT("Assistant", "Ассистент"),
    CHAT("Chat", "Чат"),
    TRANSLATE("Translation", "Перевод"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
data class LocalLlmConfig(
    val ctxSize: Int = 4096,
    val threads: Int = 0,
    val maxTokens: Int = 768,
    val temperature: Float = 0.6f,
    val topP: Float = 0.9f,
    val repeatPenalty: Float = 1.08f,
    val kvQuantized: Boolean = true,
    val systemPrompt: String = "",
    val chatTemplateOverride: String = "",
)

@Serializable
data class LocalLlmEntry(
    val id: String,
    val displayName: String,
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val sha256: String = "",
    val source: LocalLlmSource = LocalLlmSource.CATALOG,
    val architecture: String = "",
    val contextLength: Int = 4096,
    val parameterLabel: String = "",
    val hasChatTemplate: Boolean = false,
    val capabilities: Set<LocalLlmCapability> = setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT),
    val license: String = "",
    val enabled: Boolean = true,
    val config: LocalLlmConfig = LocalLlmConfig(),
    val addedAtMs: Long = System.currentTimeMillis(),
) {
    val routingId: String
        get() = toLocalRoutingId(id)

    companion object {
        fun isLocalRoutingId(modelId: String?): Boolean {
            if (modelId.isNullOrBlank()) return false
            if (modelId == OFFLINE_AGENT_MODEL_ID) return true
            return modelId.startsWith(LOCAL_LLM_PREFIX) &&
                modelId.substring(LOCAL_LLM_PREFIX.length).isNotBlank()
        }

        fun stripRoutingPrefix(modelId: String): String =
            if (modelId.startsWith(LOCAL_LLM_PREFIX)) modelId.removePrefix(LOCAL_LLM_PREFIX) else modelId

        fun toLocalRoutingId(rawId: String): String =
            if (rawId == OFFLINE_AGENT_MODEL_ID || rawId.startsWith(LOCAL_LLM_PREFIX)) rawId
            else "$LOCAL_LLM_PREFIX$rawId"
    }
}

@Serializable
data class LocalLlmCatalogItem(
    val id: String,
    val displayName: String,
    val description: String,
    val repository: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val license: String,
    val defaultCtxSize: Int = 4096,
    val capabilities: Set<LocalLlmCapability> = setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT),
    val pluginSourceId: String? = null,
)
