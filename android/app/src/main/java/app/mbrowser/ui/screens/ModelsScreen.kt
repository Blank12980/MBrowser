@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.PluginCapabilities
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.TtsVoice
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

internal const val TAB_MODELS = 0
internal const val TAB_LOCAL = 1
internal const val TAB_VOICES = 2
internal const val TAB_ROUTING = 3
internal const val TAB_KEYS = 4
internal const val TAB_PROVIDERS = 5

@Composable
fun ModelsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val pluginsUi by viewModel.plugins.pluginsState.collectAsStateWithLifecycle()
    var activeTab by remember { mutableIntStateOf(TAB_MODELS) }
    var showProviderDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<AiProvider?>(null) }
    var showKeyDialog by remember { mutableStateOf(false) }
    var editingKey by remember { mutableStateOf<AiApiKey?>(null) }
    var showModelDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<AiModelConfig?>(null) }
    var showVoiceDialog by remember { mutableStateOf(false) }
    var editingVoice by remember { mutableStateOf<TtsVoice?>(null) }
    var voicePreselectedModelId by remember { mutableStateOf<String?>(null) }
    var pendingSelectedVoiceForModel by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingRouteFeature by remember { mutableStateOf<AiRoutingFeature?>(null) }
    var pendingDeleteModel by remember { mutableStateOf<AiModelConfig?>(null) }
    var pendingDeleteKey by remember { mutableStateOf<AiApiKey?>(null) }
    var pendingDeleteProvider by remember { mutableStateOf<AiProvider?>(null) }
    var configuringLocalEntry by remember { mutableStateOf<LocalLlmEntry?>(null) }
    var showLocalImportSheet by remember { mutableStateOf(false) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.MODELS_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_models)) }
            item {
                ActiveAiPluginsBanner(
                    installedPlugins = pluginsUi.installed,
                    isIncognito = state.activeTab.incognito,
                    filterCaps = PluginCapabilities.AI_MODEL_ROUTING_CAPABILITIES,
                    onOpenPlugins = { viewModel.chrome.navigateScreen(MBrowserScreen.PLUGINS) },
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf(
                        stringResource(R.string.mod_tab_models),
                        stringResource(R.string.mod_tab_local),
                        stringResource(R.string.mod_tab_voices),
                        stringResource(R.string.mod_tab_routing),
                        stringResource(R.string.mod_tab_keys),
                        stringResource(R.string.mod_tab_providers),
                    ),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }

            when (activeTab) {
                TAB_MODELS -> {
                    item(key = "offline-agent") { OfflineAgentModelCard(state, viewModel) }
                    item(key = "plugin-ai-catalog") {
                        PluginAiCatalogSection(
                            catalog = pluginsUi.aiCatalog,
                            onDownloadLocalPack = { url, title, sha ->
                                viewModel.translation.localLlms.downloadFromHttpsUrl(url, title, sha)
                            },
                            onOpenPlugins = { viewModel.chrome.navigateScreen(MBrowserScreen.PLUGINS) },
                        )
                    }
                    if (state.aiModels.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Agent,
                                title = stringResource(R.string.mod_none_added_title),
                                detail = stringResource(R.string.mod_none_sub),
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.aiModels, key = { it.id }) { model ->
                            val assignedFeatures = AiRoutingFeature.entries.filter {
                                state.aiFeatureRouting[it.wire] == model.id
                            }
                            RuleListRow(
                                title = model.displayName,
                                detail = formatModelListDetail(model, assignedFeatures, state.ttsVoices),
                                leadingIcon = MBrowserIcons.Agent,
                                onClick = {
                                    editingModel = model
                                    showModelDialog = true
                                },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(
                                            checked = model.enabled,
                                            onCheckedChange = { viewModel.aiModels.toggleAiModelEnabled(model.id) },
                                        )
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = stringResource(R.string.mod_delete_desc),
                                            onClick = { pendingDeleteModel = model },
                                        )
                                    }
                                },
                            )
                        }
                    }
                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = stringResource(
                                    if (state.aiApiKeys.isEmpty()) R.string.mod_add_key_first else R.string.mod_configure_model,
                                ),
                                icon = MBrowserIcons.Plus,
                                onClick = {
                                    if (state.aiApiKeys.isEmpty()) {
                                        activeTab = if (state.aiProviders.isEmpty()) TAB_PROVIDERS else TAB_KEYS
                                    } else {
                                        editingModel = null
                                        showModelDialog = true
                                    }
                                },
                            )
                            MBrowserTextButton(
                                label = stringResource(R.string.screen_ai_stats),
                                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                            )
                        }
                    }
                }

                TAB_LOCAL -> localModelsTabItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    onConfigureEntry = { entry -> configuringLocalEntry = entry },
                    onOpenImportSheet = { showLocalImportSheet = true },
                )

                TAB_VOICES -> voicesTabItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    onEditVoice = { voice ->
                        editingVoice = voice
                        voicePreselectedModelId = null
                        showVoiceDialog = true
                    },
                )

                TAB_ROUTING -> routingTabItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    onSwitchToModels = { activeTab = TAB_MODELS },
                    onEditRoute = { editingRouteFeature = it },
                )

                TAB_KEYS -> keysTabItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    onEditKey = { key ->
                        editingKey = key
                        showKeyDialog = true
                    },
                    onDeleteKey = { key -> pendingDeleteKey = key },
                    onNeedProvider = { activeTab = TAB_PROVIDERS },
                )

                else -> providersTabItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    onEditProvider = { prov ->
                        editingProvider = prov
                        showProviderDialog = true
                    },
                    onDeleteProvider = { prov -> pendingDeleteProvider = prov },
                )
            }
        }
    }

    if (showProviderDialog) {
        ProviderEditSheet(
            state = state,
            editingProvider = editingProvider,
            viewModel = viewModel,
            onDismiss = { showProviderDialog = false },
        )
    }

    if (showKeyDialog) {
        ApiKeyEditSheet(
            state = state,
            editingKey = editingKey,
            viewModel = viewModel,
            onDismiss = { showKeyDialog = false },
        )
    }

    if (showModelDialog) {
        ModelEditSheet(
            state = state,
            editingModel = editingModel,
            pendingSelectedVoiceForModel = pendingSelectedVoiceForModel,
            onConsumePendingVoice = { pendingSelectedVoiceForModel = null },
            viewModel = viewModel,
            onAddVoiceForModel = { targetModelId ->
                editingVoice = null
                voicePreselectedModelId = targetModelId
                showVoiceDialog = true
            },
            onDismiss = { showModelDialog = false },
        )
    }

    if (showVoiceDialog) {
        VoiceEditSheet(
            state = state,
            editingVoice = editingVoice,
            voicePreselectedModelId = voicePreselectedModelId,
            activeEditingModelId = if (showModelDialog) editingModel?.id else null,
            viewModel = viewModel,
            onLinkVoiceToModel = { targetId, voiceId ->
                pendingSelectedVoiceForModel = targetId to voiceId
            },
            onDismiss = { showVoiceDialog = false },
        )
    }

    editingRouteFeature?.let { feature ->
        RoutingFeaturePickerSheet(
            feature = feature,
            state = state,
            viewModel = viewModel,
            onDismiss = { editingRouteFeature = null },
            onOpenModelsTab = {
                editingRouteFeature = null
                activeTab = TAB_MODELS
            },
        )
    }

    configuringLocalEntry?.let { entry ->
        LocalModelConfigSheet(
            entry = entry,
            viewModel = viewModel,
            onDismiss = { configuringLocalEntry = null },
        )
    }

    if (showLocalImportSheet) {
        LocalModelImportSheet(
            viewModel = viewModel,
            onDismiss = { showLocalImportSheet = false },
        )
    }
    pendingDeleteModel?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.mod_delete_desc),
            detail = target.displayName,
            onConfirm = { viewModel.aiModels.deleteAiModel(target.id) },
            onDismiss = { pendingDeleteModel = null },
        )
    }
    pendingDeleteKey?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.mod_delete_key_desc),
            detail = target.label,
            onConfirm = { viewModel.aiModels.deleteApiKey(target.id) },
            onDismiss = { pendingDeleteKey = null },
        )
    }
    pendingDeleteProvider?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.mod_delete_provider_desc),
            detail = target.name,
            onConfirm = { viewModel.aiModels.deleteProvider(target.id) },
            onDismiss = { pendingDeleteProvider = null },
        )
    }
}

private const val LAST_KEY_CHARS = 4
private const val MIN_KEY_LEN_FOR_TAIL = 9

internal fun maskApiKeyForDisplay(secretKey: String): String = when {
    secretKey.isBlank() -> ""
    secretKey.length < MIN_KEY_LEN_FOR_TAIL -> "••••••••"
    else -> "•••• ${secretKey.takeLast(LAST_KEY_CHARS)}"
}

private fun androidx.compose.foundation.lazy.LazyListScope.keysTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onEditKey: (AiApiKey?) -> Unit,
    onDeleteKey: (AiApiKey) -> Unit,
    onNeedProvider: () -> Unit,
) {
    if (state.aiApiKeys.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Key,
                title = appStr(R.string.mod_keys_empty_title, "No keys added"),
                detail = appStr(R.string.mod_keys_empty_sub, "Each API key is bound to a provider and encrypted in Android Keystore."),
            )
        }
    } else {
        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
        items(state.aiApiKeys, key = { it.id }) { k ->
            val prov = state.aiProviders.firstOrNull { it.id == k.providerId }
            val tail = maskApiKeyForDisplay(k.secretKey).ifEmpty {
                appStr(R.string.mod_empty_value, "empty")
            }
            RuleListRow(
                title = k.label,
                detail = "${prov?.name ?: k.providerId} · $tail",
                leadingIcon = MBrowserIcons.Key,
                onClick = { onEditKey(k) },
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = stringResource(R.string.mod_delete_key_desc),
                        onClick = { onDeleteKey(k) },
                    )
                },
            )
        }
    }
    item {
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(if (state.aiProviders.isEmpty()) R.string.mod_add_provider_first else R.string.mod_add_key),
                icon = MBrowserIcons.Plus,
                onClick = {
                    if (state.aiProviders.isEmpty()) onNeedProvider() else onEditKey(null)
                },
            )
            MBrowserTextButton(
                label = stringResource(R.string.screen_ai_stats),
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.providersTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onEditProvider: (AiProvider?) -> Unit,
    onDeleteProvider: (AiProvider) -> Unit,
) {
    if (state.aiProviders.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Globe,
                title = appStr(R.string.mod_providers_empty_title, "No providers added"),
                detail = appStr(
                    R.string.mod_providers_empty_sub,
                    "Add a provider (OpenRouter, OpenAI, Gemini, or local server).",
                ),
            )
        }
    } else {
        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
        items(state.aiProviders, key = { it.id }) { p ->
            val routeName = when (p.defaultProxyProfileId) {
                "global" -> appStr(R.string.mod_route_default_chip, "default route")
                "direct" -> appStr(R.string.mod_route_direct_chip, "direct route")
                else -> state.proxyProfiles.firstOrNull { it.id == p.defaultProxyProfileId }?.name
                    ?: p.defaultProxyProfileId
            }
            RuleListRow(
                title = p.name,
                detail = "${p.baseUrl} · $routeName",
                leadingIcon = MBrowserIcons.Globe,
                onClick = { onEditProvider(p) },
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = stringResource(R.string.mod_delete_provider_desc),
                        onClick = { onDeleteProvider(p) },
                    )
                },
            )
        }
    }
    item {
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.mod_add_provider),
                icon = MBrowserIcons.Plus,
                onClick = { onEditProvider(null) },
            )
            MBrowserTextButton(
                label = stringResource(R.string.screen_ai_stats),
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
            )
        }
    }
}

private fun formatBenchmarkSummaryLine(m: AiModelConfig): String {
    val b = m.benchmark
    val benchParts = buildList {
        b.arenaElo?.let { add("Arena ${it.toInt()}") }
        b.mmluPro?.let { add("MMLU ${String.format(Locale.US, "%.1f", it)}%") }
        b.liveBench?.let { add("LiveBench ${String.format(Locale.US, "%.1f", it)}") }
        b.mmmuVision?.let { add("MMMU ${String.format(Locale.US, "%.1f", it)}%") }
        b.genEval?.let { add("GenEval ${String.format(Locale.US, "%.2f", it)}") }
        b.werPercent?.let { add("WER ${String.format(Locale.US, "%.1f", it)}%") }
        b.mosScore?.let { add("MOS ${String.format(Locale.US, "%.2f", it)}") }
        if (b.contextWindow.isNotBlank()) add("Ctx ${b.contextWindow}")
        if (b.inputCostPer1m > 0.0 || b.outputCostPer1m > 0.0) {
            val inUsd = String.format(Locale.US, "%.2f", b.inputCostPer1m)
            val outUsd = String.format(Locale.US, "%.2f", b.outputCostPer1m)
            add("$$inUsd/$$outUsd /1M")
        }
    }
    return benchParts.joinToString(" · ")
}

private fun formatModelListDetail(
    m: AiModelConfig,
    assignedFeatures: List<AiRoutingFeature>,
    ttsVoices: List<TtsVoice>,
): String {
    val benchLine = formatBenchmarkSummaryLine(m)
    return buildString {
        append(m.role.label)
        append(" · ")
        append(appStr(if (m.priority == 1) R.string.ai_role_primary_lower else R.string.ai_role_fallback_lower, "primary"))
        if (m.role == AiModelRole.TTS) {
            append(formatTtsVoiceSuffix(m, ttsVoices))
        }
        if (assignedFeatures.isNotEmpty()) {
            append(" · ")
            append(assignedFeatures.joinToString(", ") { it.title })
        }
        if (benchLine.isNotEmpty()) {
            append("\n")
            append(benchLine)
        }
    }
}

private fun formatTtsVoiceSuffix(m: AiModelConfig, ttsVoices: List<TtsVoice>): String = buildString {
    val linkedVoices = voicesForTtsModel(ttsVoices, m.id)
    val resolvedVoice = resolveEffectiveTtsVoice(m, ttsVoices)
    if (resolvedVoice.displayName.isNotBlank()) {
        append(appStr(R.string.mod_voice_suffix, " · Voice: "))
        append(resolvedVoice.displayName)
    } else if (linkedVoices.isNotEmpty()) {
        append(appStr(R.string.mod_voices_count_suffix, " · Voices: "))
        append(linkedVoices.size)
    }
    if (m.ttsConfig.skillName.isNotBlank()) {
        append(appStr(R.string.mod_skill_suffix, " · Skill: "))
        append(m.ttsConfig.skillName)
    }
}
