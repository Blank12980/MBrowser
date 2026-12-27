package app.mbrowser.viewmodel

import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.LocalLlmCatalogItem
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.rust.PluginAiAvailableModelWireDto
import app.mbrowser.rust.PluginAiCatalogDto
import app.mbrowser.rust.PluginAiRouteDecisionDto
import app.mbrowser.rust.PluginAiRouteSelectEventDto
import app.mbrowser.rust.PluginHookMask
import app.mbrowser.rust.RustPluginBridge
import app.mbrowser.rust.resolveAiRoute
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal const val PLUGIN_VIRTUAL_PREFIX = "plugin:"
private const val SHA256_HEX_LEN = 64
private const val MAX_SNAPSHOT_ITEMS = 64
private const val MAX_ROUTE_PROMPT_PREVIEW = 512
private const val MAX_ROUTE_CLOUD_MODELS = 32
private const val MAX_ROUTE_LOCAL_MODELS = 16
private const val MIN_ROUTE_ROUNDS = 1
private const val MAX_ROUTE_ROUNDS = 8
private const val MIN_ROUTE_TOKENS = 64
private const val MAX_ROUTE_TOKENS = 16_384
private const val MAX_ROUTE_TEMP = 2.0f
private val ALLOWED_PLUGIN_ROUTE_MODES = setOf("chat", "summarize", "search_sources", "fact_check")
private val OUTBOUND_TAINT_COMMANDS = setOf("open_tab", "navigate_tab", "start_download")

internal data class AgentLaunchRoute(
    val decision: PluginAiRouteDecisionDto?,
    val effectiveMode: String,
    val requestedLocalId: String?,
    val cancelReason: String? = null,
)

/**
 * Bridges Plugin System v2 AI hooks (`ai_model_catalog`, `ai_route_select`,
 * `host_browser_query` snapshot sync, and `pluginCommands` execution) into Android coordinators.
 */
internal object PluginAiBridgeHelper {
    @Volatile
    private var lastSnapshotHash: Int = 0

    fun isVirtualPluginModelId(modelId: String?): Boolean =
        modelId != null && modelId.startsWith(PLUGIN_VIRTUAL_PREFIX)

    fun loadCatalog(isIncognito: Boolean): PluginAiCatalogDto {
        if (!RustPluginBridge.hasHook(PluginHookMask.AI_MODEL_CATALOG)) return PluginAiCatalogDto()
        return RustPluginBridge.getAiCatalog(isIncognito)
    }

    fun virtualRuntime(
        modelId: String,
        catalog: PluginAiCatalogDto,
        state: MBrowserUiState,
    ): ResolvedAiModelRuntime? {
        val spec = catalog.models.firstOrNull { it.id == modelId } ?: return null
        val provSpec = catalog.providers.firstOrNull { it.id == spec.providerId } ?: return null
        val role = AiModelRole.entries.firstOrNull { it.wire == spec.role } ?: AiModelRole.LLM
        val baseUrl = spec.baseUrlOverride?.takeIf { it.isNotBlank() } ?: provSpec.baseUrl
        val parsedHost = runCatching { URI(baseUrl).host }.getOrNull()
        if (!baseUrl.startsWith("https://") ||
            parsedHost.isNullOrBlank() ||
            !app.mbrowser.engine.NetworkAddressPolicy.isLexicallyPublicHost(parsedHost)
        ) {
            return null
        }
        val provider = AiProvider(
            id = provSpec.id,
            name = "${provSpec.name} [Plugin]",
            baseUrl = baseUrl,
            defaultProxyProfileId = "global",
            supportsSubProviders = provSpec.supportsSubProviders,
            notes = provSpec.notes,
        )
        val model = AiModelConfig(
            id = spec.id,
            modelId = spec.modelName,
            displayName = spec.displayName.ifBlank { spec.modelName },
            apiKeyId = "plugin-key:${spec.pluginId}",
            role = role,
            supportsVision = spec.supportsVision,
            preferredSubProvider = spec.preferredSubProvider,
            priority = spec.priority,
            enabled = true,
            reasoningEffort = spec.reasoningEffort ?: "low",
        )
        val dummyKey = AiApiKey(
            id = model.apiKeyId,
            label = "Plugin Gateway",
            providerId = provider.id,
            secretKey = "",
        )
        val route = state.proxyRouting().resolve(baseUrl, state.activeTab.incognito, state.activeTab.incognitoProxyEnabled)
        val proxyUri = if (route.blocked) "blocked://kill-switch" else route.profile?.toUri()
        return ResolvedAiModelRuntime(
            model = model,
            apiKey = dummyKey,
            provider = provider,
            effectiveBaseUrl = baseUrl,
            effectiveSecretKey = "",
            effectiveProxyProfileId = "global",
            effectiveProxyUri = proxyUri,
            connectionScope = state.activeProfileId.takeUnless { state.activeTab.incognito },
        )
    }

    fun virtualModelConfigs(catalog: PluginAiCatalogDto): List<AiModelConfig> =
        catalog.models.mapNotNull { spec ->
            if (spec.requiresApiKey) return@mapNotNull null
            val role = AiModelRole.entries.firstOrNull { it.wire == spec.role } ?: return@mapNotNull null
            AiModelConfig(
                id = spec.id,
                modelId = spec.modelName,
                displayName = spec.displayName.ifBlank { spec.modelName },
                apiKeyId = "plugin-key:${spec.pluginId}",
                role = role,
                supportsVision = spec.supportsVision,
                preferredSubProvider = spec.preferredSubProvider,
                priority = spec.priority,
                enabled = true,
                reasoningEffort = spec.reasoningEffort ?: "low",
            )
        }

    fun pluginLocalLlmCatalogItems(catalog: PluginAiCatalogDto): List<LocalLlmCatalogItem> =
        catalog.localLlmPacks.mapNotNull { pack ->
            if (pack.sha256.length != SHA256_HEX_LEN || !pack.downloadUrl.startsWith("https://")) {
                return@mapNotNull null
            }
            val caps = pack.capabilities.mapNotNull { c ->
                when (c) {
                    "agent" -> LocalLlmCapability.AGENT
                    "chat" -> LocalLlmCapability.CHAT
                    "translate" -> LocalLlmCapability.TRANSLATE
                    else -> null
                }
            }.toSet().ifEmpty { setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT) }
            LocalLlmCatalogItem(
                id = pack.id,
                displayName = pack.displayName,
                description = pack.description,
                repository = pack.repository,
                fileName = pack.fileName,
                downloadUrl = pack.downloadUrl,
                sizeBytes = pack.sizeBytes,
                sha256 = pack.sha256,
                license = pack.license,
                defaultCtxSize = pack.defaultCtxSize,
                capabilities = caps,
                pluginSourceId = pack.pluginId,
            )
        }

    fun resolveAgentLaunchRoute(
        stNow: MBrowserUiState,
        tab: BrowserTabState,
        userPrompt: String,
        explicitMode: String,
        explicitId: String?,
        routedId: String?,
        attachments: List<app.mbrowser.data.AgentAttachment>,
        defaultLocal: LocalLlmEntry?,
    ): AgentLaunchRoute {
        val dec = resolveRoute(
            AiRoutingFeature.AGENT, explicitMode, userPrompt, tab, stNow,
            stNow.translationSettings.offlineOnly, attachments.any { it.isImage },
            attachments.isNotEmpty(), explicitId ?: routedId, null,
        )
        if (dec?.cancelReason != null) {
            return AgentLaunchRoute(dec, explicitMode, null, dec.cancelReason)
        }
        val localId = when {
            dec?.preferOffline == true -> defaultLocal?.routingId ?: app.mbrowser.engine.agent.OFFLINE_AGENT_ID
            LocalLlmEntry.isLocalRoutingId(dec?.primaryModelId) -> dec?.primaryModelId
            LocalLlmEntry.isLocalRoutingId(explicitId) -> explicitId
            explicitId == null && LocalLlmEntry.isLocalRoutingId(routedId) -> routedId
            else -> null
        }
        return AgentLaunchRoute(dec, dec?.modeOverride ?: explicitMode, localId)
    }

    private fun buildAvailableModelsList(
        state: MBrowserUiState,
        localModels: List<LocalLlmEntry>,
    ): List<PluginAiAvailableModelWireDto> = buildList {
        state.aiModels.filter { it.enabled }.take(MAX_ROUTE_CLOUD_MODELS).forEach { m ->
            add(PluginAiAvailableModelWireDto(m.id, m.modelId, m.displayName, m.role.wire, m.supportsVision, false))
        }
        localModels.filter { it.enabled }.take(MAX_ROUTE_LOCAL_MODELS).forEach { lm ->
            add(
                PluginAiAvailableModelWireDto(
                    lm.routingId, lm.fileName, lm.displayName, "llm", false, true, "On-device",
                ),
            )
        }
    }

    fun resolveRoute(
        feature: AiRoutingFeature,
        mode: String,
        promptPreview: String,
        tab: BrowserTabState,
        state: MBrowserUiState,
        offlineOnly: Boolean,
        hasImages: Boolean = false,
        hasAttachments: Boolean = false,
        currentPrimaryId: String? = null,
        currentFallbackId: String? = null,
        localModels: List<LocalLlmEntry> = emptyList(),
    ): PluginAiRouteDecisionDto? {
        if (!RustPluginBridge.hasHook(PluginHookMask.AI_ROUTE_SELECT)) return null
        val host = runCatching { URI(tab.url).host.orEmpty() }.getOrDefault("")
        val raw = RustPluginBridge.resolveAiRoute(
            PluginAiRouteSelectEventDto(
                feature = feature.wire,
                mode = mode,
                promptPreview = promptPreview.take(MAX_ROUTE_PROMPT_PREVIEW),
                pageHost = host,
                hasImages = hasImages,
                hasAttachments = hasAttachments,
                isIncognito = tab.incognito,
                offlineOnly = offlineOnly,
                currentPrimaryModelId = currentPrimaryId,
                currentFallbackModelId = currentFallbackId,
                availableModels = buildAvailableModelsList(state, localModels),
            ),
        ) ?: return null
        return raw.copy(
            primaryModelId = raw.primaryModelId?.takeIf { !offlineOnly || LocalLlmEntry.isLocalRoutingId(it) },
            fallbackModelId = raw.fallbackModelId?.takeIf { !offlineOnly || LocalLlmEntry.isLocalRoutingId(it) },
            preferOffline = if (offlineOnly) true else raw.preferOffline,
            modeOverride = raw.modeOverride?.takeIf { it in ALLOWED_PLUGIN_ROUTE_MODES },
            maxRounds = raw.maxRounds?.coerceIn(MIN_ROUTE_ROUNDS, MAX_ROUTE_ROUNDS),
            maxTokens = raw.maxTokens?.coerceIn(MIN_ROUTE_TOKENS, MAX_ROUTE_TOKENS),
            temperature = raw.temperature?.takeIf { it.isFinite() }?.coerceIn(0f, MAX_ROUTE_TEMP),
        )
    }

    fun pushBrowserSnapshotIfNeeded(state: MBrowserUiState, hasEnabledPlugins: Boolean) {
        if (!hasEnabledPlugins) return
        val json = buildBrowserSnapshotJson(state)
        val hash = json.hashCode()
        if (hash == lastSnapshotHash) return
        lastSnapshotHash = hash
        RustPluginBridge.updateBrowserSnapshot(json)
    }

    private fun buildSnapshotTabJson(tab: BrowserTabState): JSONObject = JSONObject()
        .put("id", tab.id)
        .put("url", tab.url)
        .put("title", tab.title)
        .put("isIncognito", tab.incognito)

    private fun buildSnapshotModelsJson(state: MBrowserUiState): JSONArray = JSONArray().apply {
        state.aiModels.filter { it.enabled }.take(MAX_SNAPSHOT_ITEMS).forEach { m ->
            put(
                JSONObject()
                    .put("id", m.id)
                    .put("modelName", m.modelId)
                    .put("displayName", m.displayName)
                    .put("role", m.role.wire)
                    .put("supportsVision", m.supportsVision)
                    .put("isLocal", false),
            )
        }
    }

    fun buildBrowserSnapshotJson(state: MBrowserUiState): String {
        val regularTabs = JSONArray()
        val incogTabs = JSONArray()
        state.tabs.take(MAX_SNAPSHOT_ITEMS).forEach { tab ->
            if (tab.incognito) incogTabs.put(buildSnapshotTabJson(tab)) else regularTabs.put(buildSnapshotTabJson(tab))
        }
        val bookmarks = JSONArray().apply {
            state.bookmarks.take(MAX_SNAPSHOT_ITEMS).forEach { bm ->
                put(JSONObject().put("id", bm.id).put("title", bm.title).put("url", bm.url).put("folder", bm.folder))
            }
        }
        val settings = JSONObject()
            .put("theme", state.customization.theme.name)
            .put("readerTheme", state.readerPreferences.theme.name)
            .put("autoHideChrome", state.customization.autoHideChrome)
            .put("chromePinned", state.customization.chromePinned)
            .put("offlineOnly", state.translationSettings.offlineOnly)
        return JSONObject()
            .put("activeTab", buildSnapshotTabJson(state.activeTab))
            .put("tabs", regularTabs)
            .put("incognitoTabs", incogTabs)
            .put("bookmarks", bookmarks)
            .put("settings", settings)
            .put("aiModels", buildSnapshotModelsJson(state))
            .apply {
                state.localDocument?.let { doc ->
                    put("activeDocument", JSONObject().put("name", doc.name).put("isIncognito", state.activeTab.incognito))
                }
            }
            .toString()
    }

    fun executeAiPluginCommands(
        pluginId: String?,
        commands: JSONArray?,
        tainted: Boolean,
        tab: BrowserTabState,
        commandExecutor: PluginCommandExecutor?,
        actionsHandler: AgentActionsHandler,
        job: Job,
        mainDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ) {
        if (commands == null || commands.length() == 0 || commandExecutor == null) return
        val allowedCommands = JSONArray()
        for (i in 0 until commands.length()) {
            val cmd = commands.optJSONObject(i)
            if (cmd != null) {
                val kind = cmd.optString("kind")
                val needsConfirm = tainted && kind in OUTBOUND_TAINT_COMMANDS
                val ok = !needsConfirm || confirmOutboundPluginCommand(
                    pluginId, kind, cmd.optString("url"), tab, actionsHandler, job, mainDispatcher,
                )
                if (ok) allowedCommands.put(cmd)
            }
        }
        if (allowedCommands.length() > 0) {
            commandExecutor.executeJsonCommands(allowedCommands, pluginId, tab.incognito)
        }
    }

    private fun confirmOutboundPluginCommand(
        pluginId: String?,
        kind: String,
        url: String,
        tab: BrowserTabState,
        actionsHandler: AgentActionsHandler,
        job: Job,
        mainDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): Boolean {
        val confirmEvent = JSONObject()
            .put("kind", "confirmFetch")
            .put("url", url)
            .put("text", "Plugin '${pluginId.orEmpty()}' requests $kind: $url")
        return runBlocking {
            withContext(mainDispatcher) {
                actionsHandler.handleAgentAction(confirmEvent, tab, job).optBoolean("allowed", false)
            }
        }
    }

    fun queryUiSnapshot(state: MBrowserUiState): app.mbrowser.data.PluginUiContributionState {
        if (!RustPluginBridge.hasHook(PluginHookMask.UI_RENDER)) return app.mbrowser.data.PluginUiContributionState()
        val tab = state.activeTab
        val payload = JSONObject()
            .put("activeUrl", tab.url)
            .put("activeTitle", tab.title)
            .put("isIncognito", tab.incognito)
            .put("lang", app.mbrowser.engine.AppLocaleManager.effectiveLanguageCode())
            .put("isDarkTheme", state.customization.theme == app.mbrowser.data.ThemePreference.DARK ||
                state.customization.theme == app.mbrowser.data.ThemePreference.DARK_HIGH_CONTRAST)
            .toString()
        val raw = RustPluginBridge.dispatchHook("ui_render", payload)
        val wire = runCatching {
            app.mbrowser.rust.RustBridge.json.decodeFromString<app.mbrowser.rust.PluginUiSnapshotWireDto>(raw)
        }.getOrDefault(app.mbrowser.rust.PluginUiSnapshotWireDto())
        return app.mbrowser.data.PluginUiContributionState(
            menuItems = wire.menuItems.map {
                app.mbrowser.data.PluginUiMenuItem(
                    it.pluginId, it.actionId, it.label, it.labelRu, it.subtitle, it.subtitleRu, it.icon, it.badge,
                )
            },
            widgets = wire.widgets.map {
                app.mbrowser.data.PluginUiWidgetCard(
                    it.pluginId, it.widgetId, it.title, it.titleRu, it.body, it.bodyRu,
                    it.badge, it.actionId, it.actionLabel, it.actionLabelRu,
                )
            },
            themeOverride = wire.themeOverride?.takeIf { it.accentColorHex.isNotBlank() }?.let {
                app.mbrowser.data.PluginThemeOverride(it.accentColorHex, it.pluginId)
            },
            extraCosmeticCss = wire.extraCosmeticCss,
            proxyRules = wire.proxyRules.map {
                app.mbrowser.data.PluginProxyRuleOverride(it.domainPattern, it.proxyUri, it.proxyAllSubresources, it.pluginId)
            },
        )
    }

    fun resolveAgentModelPairWithRoute(
        stNow: MBrowserUiState,
        aiResolver: AiRuntimeResolverPort,
        routeDec: PluginAiRouteDecisionDto?,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> {
        val resolveById: (String) -> ResolvedAiModelRuntime? = { id ->
            if (isVirtualPluginModelId(id)) {
                aiResolver.resolveModelRuntime(
                    AiModelConfig(id = id, modelId = id, displayName = id, apiKeyId = "", role = AiModelRole.LLM),
                    stNow,
                )
            } else {
                stNow.aiModels.firstOrNull { it.id == id && it.enabled }?.let { aiResolver.resolveModelRuntime(it, stNow) }
            }
        }
        val pluginPrimary = routeDec?.primaryModelId?.takeIf { !LocalLlmEntry.isLocalRoutingId(it) }?.let(resolveById)
        val override = stNow.agentSelectedModelId?.takeIf { !LocalLlmEntry.isLocalRoutingId(it) }?.let(resolveById)
        val (primary, fallback) = aiResolver.resolveFeatureModels(AiRoutingFeature.AGENT, stNow)
        return (pluginPrimary ?: override ?: primary) to fallback
    }
}
