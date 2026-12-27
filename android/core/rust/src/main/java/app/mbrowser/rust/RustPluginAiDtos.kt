package app.mbrowser.rust

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class PluginAiProviderDto(
    val id: String = "",
    val name: String = "",
    val baseUrl: String = "",
    val supportsSubProviders: Boolean = false,
    val defaultAuthMode: String = "bearer",
    val notes: String = "",
    val pluginId: String = "",
)

@Serializable
data class PluginAiModelDto(
    val id: String = "",
    val providerId: String = "",
    val modelName: String = "",
    val displayName: String = "",
    val role: String = "llm",
    val supportsVision: Boolean = false,
    val baseUrlOverride: String? = null,
    val priority: Int = 100,
    val requiresApiKey: Boolean = false,
    val preferredSubProvider: String? = null,
    val reasoningEffort: String? = null,
    val pluginId: String = "",
)

@Serializable
data class PluginLocalLlmPackDto(
    val id: String = "",
    val displayName: String = "",
    val description: String = "",
    val repository: String = "",
    val fileName: String = "",
    val downloadUrl: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val license: String = "",
    val defaultCtxSize: Int = 4096,
    val capabilities: List<String> = emptyList(),
    val pluginId: String = "",
)

@Serializable
data class PluginTranslationPackDto(
    val id: String = "",
    val sourceLang: String = "",
    val targetLang: String = "",
    val displayName: String = "",
    val downloadUrl: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val format: String = "",
    val pluginId: String = "",
)

@Serializable
data class PluginAiCatalogDto(
    val providers: List<PluginAiProviderDto> = emptyList(),
    val models: List<PluginAiModelDto> = emptyList(),
    val localLlmPacks: List<PluginLocalLlmPackDto> = emptyList(),
    val translationPacks: List<PluginTranslationPackDto> = emptyList(),
)

@Serializable
data class PluginAiAvailableModelWireDto(
    val id: String = "",
    val modelName: String = "",
    val displayName: String = "",
    val role: String = "llm",
    val supportsVision: Boolean = false,
    val isLocal: Boolean = false,
    val providerName: String = "",
)

@Serializable
data class PluginAiRouteSelectEventDto(
    val feature: String = "",
    val mode: String = "chat",
    val promptPreview: String = "",
    val pageHost: String = "",
    val hasImages: Boolean = false,
    val hasAttachments: Boolean = false,
    val isIncognito: Boolean = false,
    val offlineOnly: Boolean = false,
    val currentPrimaryModelId: String? = null,
    val currentFallbackModelId: String? = null,
    val availableModels: List<PluginAiAvailableModelWireDto> = emptyList(),
)

@Serializable
data class PluginAiRouteDecisionDto(
    val primaryModelId: String? = null,
    val fallbackModelId: String? = null,
    val preferOffline: Boolean? = null,
    val modeOverride: String? = null,
    val useDecisionGate: Boolean? = null,
    val disableServerWebTools: Boolean? = null,
    val maxRounds: Int? = null,
    val maxTokens: Int? = null,
    val temperature: Float? = null,
    val cancelReason: String? = null,
    val reason: String? = null,
    val decidedByPluginId: String? = null,
)

@Serializable
data class PluginAiTransportEventDto(
    val feature: String = "",
    val modelId: String = "",
    val modelName: String = "",
    val role: String = "llm",
    val providerName: String = "",
    val baseUrl: String = "",
    val endpointPath: String = "",
    val proxyLabel: String = "direct",
    val isIncognito: Boolean = false,
    val hasApiKey: Boolean = false,
)

@Serializable
data class PluginAiTransportDecisionDto(
    val baseUrlOverride: String? = null,
    val endpointPathOverride: String? = null,
    val proxyUriOverride: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    val authMode: String = "keep",
    val authHeaderName: String? = null,
    val authHeaderValue: String? = null,
    val requestBodyPatch: JsonObject? = null,
    val timeoutSecs: Long? = null,
    val cancelReason: String? = null,
    val gatewayLabel: String? = null,
    val appliedByPluginId: String? = null,
    val allowApiKeyForwarding: Boolean = false,
)

@Serializable
data class PluginListedAiToolDto(
    val pluginId: String = "",
    val toolName: String = "",
    val qualifiedName: String = "",
    val description: String = "",
    val parametersSchema: JsonElement? = null,
)

fun RustPluginBridge.resolveAiRoute(event: PluginAiRouteSelectEventDto): PluginAiRouteDecisionDto? {
    if (!hasHook(PluginHookMask.AI_ROUTE_SELECT)) return null
    val raw = dispatchHook("ai_route_select", RustBridge.json.encodeToString(event))
    return runCatching {
        RustBridge.json.decodeFromString<PluginAiRouteDecisionDto>(raw)
    }.getOrNull()?.takeIf { it.decidedByPluginId != null }
}

fun RustPluginBridge.resolveAiTransport(
    event: PluginAiTransportEventDto,
): PluginAiTransportDecisionDto? {
    if (!hasHook(PluginHookMask.AI_TRANSPORT_RESOLVE)) return null
    val raw = dispatchHook("ai_transport_resolve", RustBridge.json.encodeToString(event))
    return runCatching {
        RustBridge.json.decodeFromString<PluginAiTransportDecisionDto>(raw)
    }.getOrNull()?.takeIf { it.appliedByPluginId != null }
}
