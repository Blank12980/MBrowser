package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelMetadata
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.isModelSelectableForFeature
import app.mbrowser.data.pruneTtsVoices
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.PROXY_BLOCKED_MESSAGE
import app.mbrowser.engine.ProxyRoute
import app.mbrowser.engine.appStr
import app.mbrowser.engine.proxyEndpointHost
import app.mbrowser.engine.book.LOCAL_PIPER_TTS_MODEL_ID
import app.mbrowser.engine.book.LlmEndpointConfig
import app.mbrowser.engine.book.LocalTtsSynthesizer
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ModelBenchmarkDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.fetchBenchmarksOnline
import app.mbrowser.rust.lookupBenchmarks
import app.mbrowser.rust.withinImageBudget
import app.mbrowser.rust.withoutPrivatePayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.net.InetSocketAddress
import java.net.Proxy

internal interface AiModelsGateway {
    fun lookupBenchmarks(modelId: String, roleWire: String): ModelBenchmarkDto
    fun fetchBenchmarksOnline(modelId: String, roleWire: String, baseUrl: String, proxyUri: String?): ModelBenchmarkDto
    fun deleteTtsSkillFile(path: String)
    fun importTtsSkillFromUri(uri: Uri): Pair<String, String>?
    fun readTtsSkillContent(path: String, inlineFallback: String = ""): String
    fun saveTtsSkillText(name: String, content: String): String
}

internal class RepoAiModelsGateway(private val repo: MBrowserRepository) : AiModelsGateway {
    override fun lookupBenchmarks(modelId: String, roleWire: String): ModelBenchmarkDto =
        RustBridge.lookupBenchmarks(modelId, roleWire)

    override fun fetchBenchmarksOnline(
        modelId: String,
        roleWire: String,
        baseUrl: String,
        proxyUri: String?,
    ): ModelBenchmarkDto = RustBridge.fetchBenchmarksOnline(modelId, roleWire, baseUrl, proxyUri)

    override fun deleteTtsSkillFile(path: String) = repo.deleteTtsSkillFile(path)
    override fun importTtsSkillFromUri(uri: Uri): Pair<String, String>? = repo.importTtsSkillFromUri(uri)
    override fun readTtsSkillContent(path: String, inlineFallback: String): String =
        repo.readTtsSkillContent(path, inlineFallback)

    override fun saveTtsSkillText(name: String, content: String): String = repo.saveTtsSkillText(name, content)
}

class AiModelsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val gateway: AiModelsGateway,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    localTtsSynthesizer: LocalTtsSynthesizer? = null,
    private val pluginAiCatalogProvider: () -> app.mbrowser.rust.PluginAiCatalogDto = { app.mbrowser.rust.PluginAiCatalogDto() },
) : AiRuntimeResolverPort {
    val tts = TtsCatalogHelper(state, persistence, gateway, localTtsSynthesizer)
    fun addOrUpdateProvider(
        name: String,
        baseUrl: String,
        defaultProxyProfileId: String,
        supportsSubProviders: Boolean,
        notes: String,
        existingId: String? = null,
    ) {
        val provider = AiProvider(
            id = existingId ?: "prov-${System.currentTimeMillis()}",
            name = name.trim(),
            baseUrl = baseUrl.trim().trimEnd('/'),
            defaultProxyProfileId = defaultProxyProfileId,
            supportsSubProviders = supportsSubProviders,
            notes = notes.trim(),
        )
        state.update { st ->
            val next = if (existingId != null) st.aiProviders.map { if (it.id == existingId) provider else it }
            else st.aiProviders + provider
            st.copy(
                aiProviders = next,
                statusBanner = appStr(R.string.ai_provider_saved, "Provider \"%1\$s\" saved", provider.name),
            )
        }
        persistence.persistActiveProfile()
    }

    fun deleteProvider(providerId: String) {
        state.update { st ->
            val removedKeyIds = st.aiApiKeys.filter { it.providerId == providerId }.map { it.id }.toSet()
            val nextModels = st.aiModels.filterNot { it.apiKeyId in removedKeyIds }
            st.copy(
                aiProviders = st.aiProviders.filterNot { it.id == providerId },
                aiApiKeys = st.aiApiKeys.filterNot { it.providerId == providerId },
                aiModels = nextModels,
                ttsVoices = pruneTtsVoices(st.ttsVoices, nextModels),
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistence.persistActiveProfile()
    }

    fun addOrUpdateApiKey(
        label: String,
        providerId: String,
        secretKey: String,
        baseUrlOverride: String?,
        proxyProfileIdOverride: String?,
        existingId: String? = null,
    ) {
        val provider = state.value.aiProviders.firstOrNull { it.id == providerId } ?: return
        val key = AiApiKey(
            id = existingId ?: "key-${System.currentTimeMillis()}",
            label = label.ifBlank { "${provider.name} Key" }.trim(),
            providerId = providerId,
            secretKey = secretKey.trim(),
            baseUrlOverride = baseUrlOverride?.trim()?.takeIf { it.isNotBlank() && it != provider.baseUrl },
            proxyProfileIdOverride = proxyProfileIdOverride?.takeIf { it.isNotBlank() },
        )
        state.update { st ->
            val next = if (existingId != null) st.aiApiKeys.map { if (it.id == existingId) key else it }
            else st.aiApiKeys + key
            st.copy(
                aiApiKeys = next,
                statusBanner = appStr(R.string.ai_api_key_saved_keystore, "API key \"%1\$s\" saved in Keystore", key.label),
            )
        }
        persistence.persistActiveProfile()
    }

    fun deleteApiKey(keyId: String) {
        state.update { st ->
            val nextModels = st.aiModels.filterNot { it.apiKeyId == keyId }
            st.copy(
                aiApiKeys = st.aiApiKeys.filterNot { it.id == keyId },
                aiModels = nextModels,
                ttsVoices = pruneTtsVoices(st.ttsVoices, nextModels),
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistence.persistActiveProfile()
    }

    fun addOrUpdateAiModel(
        modelId: String,
        displayName: String,
        apiKeyId: String,
        role: AiModelRole,
        supportsVision: Boolean,
        preferredSubProvider: String?,
        priority: Int,
        proxyProfileIdOverride: String?,
        reasoningEffort: String = "low",
        metadata: AiModelMetadata,
        existingId: String? = null,
        ttsConfig: TtsModelConfig = TtsModelConfig(),
    ) {
        val bench = gateway.lookupBenchmarks(modelId, role.wire)
        val savedId = existingId ?: "model-${System.currentTimeMillis()}"
        val model = AiModelConfig(
            id = savedId,
            modelId = modelId.trim(),
            displayName = displayName.ifBlank { modelId }.trim(),
            apiKeyId = apiKeyId,
            role = role,
            supportsVision = supportsVision,
            preferredSubProvider = preferredSubProvider?.trim()?.takeIf { it.isNotBlank() },
            priority = priority,
            enabled = true,
            proxyProfileIdOverride = proxyProfileIdOverride?.takeIf { it.isNotBlank() },
            reasoningEffort = reasoningEffort.trim().ifBlank { "low" },
            metadata = metadata,
            benchmark = bench,
            ttsConfig = if (role == AiModelRole.TTS) ttsConfig else TtsModelConfig(),
        )
        state.update { st ->
            val next = if (existingId != null) st.aiModels.map { if (it.id == existingId) model else it }
            else st.aiModels + model
            st.copy(
                aiModels = next,
                ttsVoices = pruneTtsVoices(st.ttsVoices, next),
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, next),
                statusBanner = appStr(
                    R.string.ai_model_saved_updating_bench,
                    "Model %1\$s saved · updating benchmarks…",
                    model.modelId,
                ),
            )
        }
        persistence.persistActiveProfile()
        refreshModelBenchmarks(savedId, silent = true)
    }

    fun refreshModelBenchmarks(modelConfigId: String, silent: Boolean = false) {
        val st = state.value
        val model = st.aiModels.firstOrNull { it.id == modelConfigId } ?: return
        val profileId = st.activeProfileId
        val key = st.aiApiKeys.firstOrNull { it.id == model.apiKeyId }
        val provider = key?.let { k -> st.aiProviders.firstOrNull { it.id == k.providerId } }
        val baseUrl = key?.baseUrlOverride?.takeIf { it.isNotBlank() } ?: provider?.baseUrl.orEmpty()
        val proxyId = model.proxyProfileIdOverride
            ?: key?.proxyProfileIdOverride
            ?: provider?.defaultProxyProfileId
            ?: "global"
        val route = resolveAiProxyRoute(st, proxyId, baseUrl)
        if (route.blocked) {
            if (!silent) state.setStatus(PROXY_BLOCKED_MESSAGE)
            return
        }
        val proxyUri = route.profile?.toUri()
        scope.launch(ioDispatcher) {
            val online = gateway.fetchBenchmarksOnline(model.modelId, model.role.wire, baseUrl, proxyUri)
            withContext(mainDispatcher) {
                if (state.value.activeProfileId != profileId) return@withContext
                state.update { cur ->
                    cur.copy(
                        aiModels = cur.aiModels.map { if (it.id == modelConfigId) it.copy(benchmark = online) else it },
                        statusBanner = if (
                            silent &&
                            (online.source.contains("офлайн", true) || online.source.contains("offline", true))
                        ) {
                            appStr(R.string.ai_model_saved_local_bench, "Model %1\$s saved · local benchmarks", model.modelId)
                        } else {
                            appStr(
                                R.string.ai_model_bench_updated,
                                "Benchmarks for %1\$s updated (%2\$s)",
                                model.modelId,
                                online.source,
                            )
                        },
                    )
                }
                persistence.persistActiveProfile()
            }
        }
    }

    fun deleteAiModel(modelId: String) {
        val removed = state.value.aiModels.firstOrNull { it.id == modelId }
        if (removed != null && removed.ttsConfig.skillFilePath.isNotBlank()) {
            gateway.deleteTtsSkillFile(removed.ttsConfig.skillFilePath)
        }
        state.update { st ->
            val nextModels = st.aiModels.filterNot { it.id == modelId }
            st.copy(
                aiModels = nextModels,
                ttsVoices = pruneTtsVoices(st.ttsVoices, nextModels),
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistence.persistActiveProfile()
    }

    fun recordBookAiTelemetry(logs: List<AiRequestTelemetryDto>) {
        if (logs.isEmpty()) return
        val tab = state.value.activeTab
        state.update { st -> appendLogsToState(st, logs, tab.incognito) }
        if (!tab.incognito) persistence.persistActiveProfile()
    }

    fun openModelsSettingsFromReader() {
        state.update { it.copy(localDocument = null, activeScreen = MBrowserScreen.MODELS) }
    }

    fun toggleAiModelEnabled(modelId: String) {
        state.update { st ->
            st.copy(aiModels = st.aiModels.map { if (it.id == modelId) it.copy(enabled = !it.enabled) else it })
        }
        persistence.persistActiveProfile()
    }

    fun setAiFeatureRoute(feature: AiRoutingFeature, modelId: String?, displayNameOverride: String? = null) {
        state.update { st ->
            if (modelId == null) {
                st.copy(
                    aiFeatureRouting = st.aiFeatureRouting - feature.wire,
                    statusBanner = appStr(
                        R.string.ai_route_reset_auto,
                        "Route \"%1\$s\" reset to auto selection",
                        feature.title,
                    ),
                )
            } else if (LocalLlmEntry.isLocalRoutingId(modelId)) {
                val label = displayNameOverride?.takeIf { it.isNotBlank() } ?: LocalLlmEntry.stripRoutingPrefix(modelId)
                st.copy(
                    aiFeatureRouting = st.aiFeatureRouting + (feature.wire to modelId),
                    statusBanner = appStr(
                        R.string.ai_route_selected_local,
                        "Selected local model %2\$s for \"%1\$s\"",
                        feature.title,
                        label,
                    ),
                )
            } else {
                val target = st.aiModels.firstOrNull { it.id == modelId } ?: return@update st
                st.copy(
                    aiFeatureRouting = st.aiFeatureRouting + (feature.wire to modelId),
                    statusBanner = appStr(
                        R.string.ai_route_selected_cloud,
                        "Selected model %2\$s for \"%1\$s\"",
                        feature.title,
                        target.displayName,
                    ),
                )
            }
        }
        persistence.persistActiveProfile()
    }

    fun clearAllAiFeatureRoutes() {
        state.update { st ->
            st.copy(
                aiFeatureRouting = emptyMap(),
                statusBanner = appStr(R.string.ai_all_routes_reset, "Model routing reset to auto selection"),
            )
        }
        persistence.persistActiveProfile()
    }

    fun updateLogVisibility(update: AiLogVisibilityConfig.() -> AiLogVisibilityConfig) {
        state.update { it.copy(logVisibility = it.logVisibility.update()) }
        persistence.persistActiveProfile()
    }

    fun clearAiLogs() {
        state.update { it.copy(aiLogs = emptyList(), privateAiLogs = emptyList()) }
        persistence.persistActiveProfile()
    }

    fun resolveModelRuntime(model: AiModelConfig): ResolvedAiModelRuntime? =
        resolveModelRuntime(model, state.value)

    override fun resolveModelRuntime(model: AiModelConfig, state: MBrowserUiState): ResolvedAiModelRuntime? {
        if (PluginAiBridgeHelper.isVirtualPluginModelId(model.id)) {
            return PluginAiBridgeHelper.virtualRuntime(model.id, pluginAiCatalogProvider(), state)
        }
        val key = state.aiApiKeys.firstOrNull { it.id == model.apiKeyId } ?: return null
        val provider = state.aiProviders.firstOrNull { it.id == key.providerId } ?: return null
        val effectiveBaseUrl = key.baseUrlOverride?.takeIf { it.isNotBlank() } ?: provider.baseUrl
        val effectiveProxyId = model.proxyProfileIdOverride ?: key.proxyProfileIdOverride ?: provider.defaultProxyProfileId
        val route = resolveAiProxyRoute(state, effectiveProxyId, effectiveBaseUrl)
        val proxyUri = if (route.blocked) BLOCKED_PROXY_URI else route.profile?.toUri()
        return ResolvedAiModelRuntime(
            model = model,
            apiKey = key,
            provider = provider,
            effectiveBaseUrl = effectiveBaseUrl,
            effectiveSecretKey = key.secretKey,
            effectiveProxyProfileId = effectiveProxyId,
            effectiveProxyUri = proxyUri,
            connectionScope = state.activeProfileId.takeUnless { state.activeTab.incognito },
        )
    }

    override fun resolveFeatureModels(
        feature: AiRoutingFeature,
        state: MBrowserUiState,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> = resolveFeatureModels(feature, null, state)

    fun resolveFeatureModels(
        feature: AiRoutingFeature,
        explicitOverrideModelId: String? = null,
        st: MBrowserUiState = state.value,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> {
        val allModels = st.aiModels + PluginAiBridgeHelper.virtualModelConfigs(pluginAiCatalogProvider())
        val base = resolveFeatureModelConfigs(
            feature, allModels, st.aiFeatureRouting, explicitOverrideModelId,
            st.concurrencySettings.enableFallbackModel, canResolve = { resolveModelRuntime(it, st) != null },
        )
        val pRt = base.primary?.let { resolveModelRuntime(it, st) }
        val fRt = base.fallback?.let { resolveModelRuntime(it, st) }
        val rDec = PluginAiBridgeHelper.resolveRoute(
            feature, "default", "", st.activeTab, st, st.translationSettings.offlineOnly,
            currentPrimaryId = pRt?.model?.id, currentFallbackId = fRt?.model?.id,
        )
        val pick: (String?) -> ResolvedAiModelRuntime? = { id ->
            id?.takeIf { !LocalLlmEntry.isLocalRoutingId(it) }?.let { tid ->
                allModels.firstOrNull { it.id == tid && it.enabled }?.let { resolveModelRuntime(it, st) }
            }
        }
        return (pick(rDec?.primaryModelId) ?: pRt) to (pick(rDec?.fallbackModelId) ?: fRt)
    }

    override fun resolveJavaProxyForRuntime(rt: ResolvedAiModelRuntime): Pair<Proxy, HttpProxyCredentials?> {
        val st = state.value
        val route = resolveAiProxyRoute(st, rt.effectiveProxyProfileId, rt.effectiveBaseUrl)
        if (route.blocked) {
            return Proxy(
                Proxy.Type.SOCKS,
                InetSocketAddress.createUnresolved("127.0.0.1", BLOCKED_PROXY_PORT),
            ) to null
        }
        val profile = route.profile ?: return Proxy.NO_PROXY to null
        val javaProxy = Proxy(
            if (profile.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(proxyEndpointHost(profile.host), profile.port),
        )
        val creds = profile.takeIf { it.username.isNotBlank() }?.let { HttpProxyCredentials(it.username, it.password) }
        return javaProxy to creds
    }

    private fun resolveAiProxyRoute(state: MBrowserUiState, effectiveProxyId: String, targetUrl: String): ProxyRoute =
        when (effectiveProxyId) {
            "direct" -> ProxyRoute()
            "global" -> state.proxyRouting().resolve(targetUrl, state.activeTab.incognito, state.activeTab.incognitoProxyEnabled)
            else -> state.proxyRouting().route(effectiveProxyId)
        }

    fun resolveImageTextLlm(settings: TranslationSettings): ResolvedAiModelRuntime? =
        resolveFeatureModels(
            AiRoutingFeature.TEXT_TRANSLATION,
            explicitOverrideModelId = settings.imageLlmModelId.takeIf(String::isNotBlank),
        ).first

    fun resolveTtsRuntime(explicitModelId: String? = null): ResolvedAiModelRuntime? =
        resolveFeatureModels(AiRoutingFeature.TTS, explicitOverrideModelId = explicitModelId).first

    fun resolveTtsMarkupLlmRuntime(ttsConfig: TtsModelConfig): ResolvedAiModelRuntime? {
        val st = state.value
        val explicitId = ttsConfig.markupLlmModelId?.takeIf { it.isNotBlank() }
        if (explicitId != null) {
            val explicit = st.aiModels.firstOrNull { it.id == explicitId && it.enabled && it.role == AiModelRole.LLM }
            explicit?.let(::resolveModelRuntime)?.let { return it }
        }
        return resolveFeatureModels(AiRoutingFeature.AGENT).first
            ?: resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
            ?: st.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }
                .sortedBy { it.priority }
                .firstNotNullOfOrNull(::resolveModelRuntime)
    }

    fun resolveBookTtsPipeline(
        explicitTtsModelId: String? = null,
        explicitVoiceEntityId: String? = null,
    ): ResolvedBookTtsPipeline? {
        if (explicitTtsModelId == LOCAL_PIPER_TTS_MODEL_ID || state.value.translationSettings.offlineOnly) {
            return tts.resolveLocalPiperPipeline(explicitVoiceEntityId)
        }
        val ttsRt = resolveTtsRuntime(explicitTtsModelId)
            ?: return if (explicitTtsModelId.isNullOrBlank()) tts.resolveLocalPiperPipeline(explicitVoiceEntityId) else null
        val cfg = ttsRt.model.ttsConfig
        val resolvedVoice = resolveEffectiveTtsVoice(ttsRt.model, state.value.ttsVoices, explicitVoiceEntityId)
        val (ttsProxy, ttsCreds) = resolveJavaProxyForRuntime(ttsRt)
        val ttsTr = applyPluginTransportToJavaRuntime(ttsRt, "tts", state.value.activeTab.incognito, ttsProxy, ttsCreds)
        val ttsEndpoint = TtsEndpointConfig(
            providerName = ttsRt.provider.name, baseUrl = ttsTr.baseUrl, apiKey = ttsTr.apiKey,
            modelId = ttsRt.model.modelId, apiFormat = cfg.apiFormat, voiceId = resolvedVoice.effectiveVoiceId,
            audioFormat = cfg.audioFormat, proxy = ttsTr.proxy, proxyCredentials = ttsTr.proxyCredentials,
            proxyLabel = ttsTr.proxyLabel, extraHeaders = ttsTr.extraHeaders,
        )
        val skillText = tts.readTtsSkillMarkdown(cfg)
        val llmRt = if (skillText.isNotBlank()) resolveTtsMarkupLlmRuntime(cfg) else null
        val llmEndpoint = llmRt?.let { rt ->
            val (llmProxy, llmCreds) = resolveJavaProxyForRuntime(rt)
            val llmTr = applyPluginTransportToJavaRuntime(rt, "tts_markup", state.value.activeTab.incognito, llmProxy, llmCreds)
            LlmEndpointConfig(
                providerName = rt.provider.name, baseUrl = llmTr.baseUrl, apiKey = llmTr.apiKey,
                modelId = rt.model.modelId, preferredSubProvider = rt.model.preferredSubProvider,
                reasoningEffort = rt.model.reasoningEffort, proxy = llmTr.proxy,
                proxyCredentials = llmTr.proxyCredentials, proxyLabel = llmTr.proxyLabel,
                extraHeaders = llmTr.extraHeaders,
            )
        }
        return ResolvedBookTtsPipeline(
            ttsModel = ttsRt.model,
            ttsEndpoint = ttsEndpoint,
            llmEndpoint = llmEndpoint,
            skillName = cfg.skillName,
            skillContent = skillText,
            chunkMinChars = cfg.chunkMinChars,
            chunkMaxChars = cfg.chunkMaxChars,
            bufferAheadMinutes = cfg.bufferAheadMinutes.coerceIn(1, MAX_TTS_BUFFER_MINUTES),
            voice = resolvedVoice.voice,
            effectiveVoiceLabel = resolvedVoice.displayName,
        )
    }

    fun resolveOcrVisionFallback(): XiaomiOcrEngine.EndpointConfig? {
        val st = state.value
        if (st.translationSettings.offlineOnly) return null
        val rt = resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION).first
            ?: resolveFeatureModels(AiRoutingFeature.AGENT).first?.takeIf { it.model.supportsVision }
            ?: return null
        val (javaProxy, proxyCreds) = resolveJavaProxyForRuntime(rt)
        val tr = applyPluginTransportToJavaRuntime(rt, "ocr_vision", st.activeTab.incognito, javaProxy, proxyCreds)
        return XiaomiOcrEngine.EndpointConfig(
            baseUrl = tr.baseUrl, modelName = rt.model.modelId, apiKey = tr.apiKey,
            proxy = tr.proxy, proxyCredentials = tr.proxyCredentials,
            hasExplicitProxy = rt.effectiveProxyProfileId != "global", extraHeaders = tr.extraHeaders,
        )
    }

    companion object {
        const val MAX_AI_LOG_ENTRIES = 250
        private const val MAX_TTS_BUFFER_MINUTES = 15
        private const val BLOCKED_PROXY_URI = "blocked://kill-switch"
        private const val BLOCKED_PROXY_PORT = 1

        fun prependAiLogs(
            added: List<AiRequestTelemetryDto>,
            existing: List<AiRequestTelemetryDto>,
            incognito: Boolean,
        ): List<AiRequestTelemetryDto> =
            (added.withoutPrivatePayload(incognito) + existing).take(MAX_AI_LOG_ENTRIES).withinImageBudget()

        fun appendLogsToState(
            st: MBrowserUiState,
            added: List<AiRequestTelemetryDto>,
            incognito: Boolean,
        ): MBrowserUiState = when {
            added.isEmpty() -> st
            incognito -> st.copy(privateAiLogs = prependAiLogs(added, st.privateAiLogs, incognito = true))
            else -> st.copy(aiLogs = prependAiLogs(added, st.aiLogs, incognito = false))
        }

        fun resolvedToDtoJson(rt: ResolvedAiModelRuntime): String {
            val m = rt.model
            return """
                {
                  "id": ${RustBridge.json.encodeToString(m.id)},
                  "name": ${RustBridge.json.encodeToString(m.displayName)},
                  "role": ${RustBridge.json.encodeToString(m.role.wire)},
                  "baseUrl": ${RustBridge.json.encodeToString(rt.effectiveBaseUrl)},
                  "apiKey": ${RustBridge.json.encodeToString(rt.effectiveSecretKey)},
                  "modelName": ${RustBridge.json.encodeToString(m.modelId)},
                  "supportsVision": ${m.supportsVision},
                  "proxyUri": ${RustBridge.json.encodeToString(rt.effectiveProxyUri)},
                  "connectionScope": ${RustBridge.json.encodeToString(rt.connectionScope)},
                  "priority": ${m.priority},
                  "preferredSubProvider": ${RustBridge.json.encodeToString(m.preferredSubProvider)},
                  "providerName": ${RustBridge.json.encodeToString(rt.provider.name)},
                  "reasoningEffort": ${RustBridge.json.encodeToString(m.reasoningEffort)}
                }
            """.trimIndent()
        }

        private fun pruneFeatureRouting(
            routing: Map<String, String>,
            models: List<AiModelConfig>,
        ): Map<String, String> {
            val byId = models.associateBy { it.id }
            return routing.filter { (wire, modelId) ->
                val feature = AiRoutingFeature.entries.firstOrNull { it.wire == wire } ?: return@filter false
                if (LocalLlmEntry.isLocalRoutingId(modelId)) return@filter true
                val model = byId[modelId] ?: return@filter false
                isModelSelectableForFeature(feature, model.copy(enabled = true))
            }
        }
    }
}
