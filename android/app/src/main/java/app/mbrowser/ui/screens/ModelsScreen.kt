@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelMetadata
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiModelRouteResolution
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.DefaultData
import app.mbrowser.data.FISH_AUDIO_DEFAULT_SKILL_MD
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val TAB_MODELS = 0
private const val TAB_VOICES = 1
private const val TAB_ROUTING = 2
private const val TAB_KEYS = 3
private const val TAB_PROVIDERS = 4

private fun buildVoiceOptionLabels(voices: List<TtsVoice>): Map<String, String> {
    val nameCounts = voices.groupingBy { it.name }.eachCount()
    return voices.associate { v ->
        val label = if ((nameCounts[v.name] ?: 0) > 1) {
            "${v.name} (${v.voiceId.take(10)})"
        } else {
            v.name
        }
        v.id to label
    }
}

@Composable
private fun OfflineAgentModelCard(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val pack = viewModel.translation.offlineAgentPack
    val active by viewModel.translation.modelDownloads.collectAsStateWithLifecycle()
    val imports by viewModel.translation.modelImports.collectAsStateWithLifecycle()
    val revision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val installed = remember(revision) { viewModel.translation.isOfflineAgentInstalled() }
    val pending = remember(revision) { viewModel.translation.translationModels.hasPendingDownload(pack) }
    val transfer = active[OFFLINE_AGENT_ID] ?: imports[OFFLINE_AGENT_ID]
    val busy = state.isAgentBusy && state.agentSelectedModelId == OFFLINE_AGENT_ID
    val pickWeights = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.translation.importOfflineAgentWeights(uri)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubheadTitle("Офлайн-ассистент")
        MBrowserRuleList {
            RuleListRow(
                title = pack.displayTitle,
                detail = if (installed) "Готов к работе на устройстве" else "580 МБ · загрузка весов один раз",
                showChevron = false,
                showBottomDivider = false,
            )
        }
        if (transfer != null) ModelDownloadProgressTelemetry(transfer)
        MBrowserActionsRow {
            when {
                transfer != null -> MBrowserSecondaryButton(
                    label = if (transfer.isImport) "Остановить" else "Приостановить",
                    onClick = { viewModel.translation.pauseModelTransfer(OFFLINE_AGENT_ID) },
                )
                installed -> {
                    MBrowserPrimaryButton(label = "Открыть ассистента", enabled = !state.isAgentBusy, onClick = {
                        viewModel.agent.setAgentSelectedModel(OFFLINE_AGENT_ID)
                        viewModel.agent.openAgentSheet()
                    })
                    MBrowserDangerButton(
                        label = "Удалить веса",
                        enabled = !busy,
                        onClick = { viewModel.translation.deleteTranslationModel(OFFLINE_AGENT_ID) },
                    )
                }
                else -> {
                    MBrowserPrimaryButton(
                        label = if (pending) "Продолжить" else "Скачать модель",
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.translation.downloadTranslationModel(OFFLINE_AGENT_ID) },
                    )
                    MBrowserTextButton(label = "Импорт GGUF", onClick = { pickWeights.launch(arrayOf("*/*")) })
                }
            }
        }
    }
}

private fun routingFeatureIcon(feature: AiRoutingFeature): ImageVector = when (feature) {
    AiRoutingFeature.TEXT_TRANSLATION -> MBrowserIcons.Lang
    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> MBrowserIcons.Layout
    AiRoutingFeature.IMAGE_GENERATION -> MBrowserIcons.Image
    AiRoutingFeature.AGENT -> MBrowserIcons.Agent
    AiRoutingFeature.DECISION_GATE -> MBrowserIcons.Route
    AiRoutingFeature.ASR -> MBrowserIcons.Mic
    AiRoutingFeature.TTS -> MBrowserIcons.Text
}

private fun routingFeatureSummary(
    feature: AiRoutingFeature,
    resolution: AiModelRouteResolution,
    enableFallbackModel: Boolean,
): String {
    val primary = resolution.primary
    val fallback = resolution.fallback
    val primaryText = when {
        resolution.configuredModelDisabled ->
            "Назначенная модель отключена · авто: ${primary?.displayName ?: "не задана"}"
        resolution.usingExplicitRoute && primary != null ->
            "Назначена: ${primary.displayName}"
        primary != null ->
            "Автовыбор: ${primary.displayName}"
        feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION ->
            "Нет включённой LLM с Vision"
        feature == AiRoutingFeature.DECISION_GATE ->
            "Не задана · быстрая эвристика"
        else ->
            "Нет модели (${feature.defaultRole.label})"
    }
    if (!feature.supportsFallback || primary == null) return primaryText
    val fallbackText = when {
        !enableFallbackModel -> "резерв отключён"
        fallback != null -> "резерв: ${fallback.displayName}"
        else -> "резерв не задан"
    }
    return "$primaryText · $fallbackText"
}

@Composable
fun ModelsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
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

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        ) {
            item { SectionIntroHeader("Модели ИИ") }
            item {
                ActionTabRow(
                    tabs = listOf("Модели", "Голоса", "Маршрутизация", "Ключи", "Провайдеры"),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }

            when (activeTab) {
                TAB_MODELS -> {
                    item(key = "offline-agent") { OfflineAgentModelCard(state, viewModel) }
                    if (state.aiModels.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Agent,
                                title = "Модели не добавлены",
                                detail = "Свяжите провайдера, ключ API и модель для перевода и ассистента.",
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.aiModels, key = { it.id }) { m ->
                            val assignedFeatures = AiRoutingFeature.entries.filter { state.aiFeatureRouting[it.wire] == m.id }
                            val b = m.benchmark
                            val benchParts = buildList {
                                b.arenaElo?.let { add("Arena ${it.toInt()}") }
                                b.mmluPro?.let { add("MMLU ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                                b.liveBench?.let { add("LiveBench ${String.format(java.util.Locale.US, "%.1f", it)}") }
                                b.mmmuVision?.let { add("MMMU ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                                b.genEval?.let { add("GenEval ${String.format(java.util.Locale.US, "%.2f", it)}") }
                                b.werPercent?.let { add("WER ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                                b.mosScore?.let { add("MOS ${String.format(java.util.Locale.US, "%.2f", it)}") }
                                if (b.contextWindow.isNotBlank()) add("Ctx ${b.contextWindow}")
                                if (b.inputCostPer1m > 0.0 || b.outputCostPer1m > 0.0) {
                                    val inUsd = String.format(java.util.Locale.US, "%.2f", b.inputCostPer1m)
                                    val outUsd = String.format(java.util.Locale.US, "%.2f", b.outputCostPer1m)
                                    add("$$inUsd/$$outUsd /1M")
                                }
                            }
                            val detail = buildString {
                                append(m.role.label)
                                append(" · ")
                                append(if (m.priority == 1) "основная" else "резервная")
                                if (m.role == AiModelRole.TTS) {
                                    val linkedVoices = voicesForTtsModel(state.ttsVoices, m.id)
                                    val resolvedVoice = resolveEffectiveTtsVoice(m, state.ttsVoices)
                                    if (resolvedVoice.displayName.isNotBlank()) {
                                        append(" · Голос: ")
                                        append(resolvedVoice.displayName)
                                    } else if (linkedVoices.isNotEmpty()) {
                                        append(" · Голосов: ")
                                        append(linkedVoices.size)
                                    }
                                    if (m.ttsConfig.skillName.isNotBlank()) {
                                        append(" · Скилл: ")
                                        append(m.ttsConfig.skillName)
                                    }
                                }
                                if (assignedFeatures.isNotEmpty()) {
                                    append(" · ")
                                    append(assignedFeatures.joinToString(", ") { it.title })
                                }
                                if (benchParts.isNotEmpty()) {
                                    append("\n")
                                    append(benchParts.joinToString(" · "))
                                }
                            }
                            RuleListRow(
                                title = m.displayName,
                                detail = detail,
                                leadingIcon = MBrowserIcons.Agent,
                                onClick = { editingModel = m; showModelDialog = true },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(checked = m.enabled, onCheckedChange = { viewModel.aiModels.toggleAiModelEnabled(m.id) })
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = "Удалить модель",
                                            onClick = { viewModel.aiModels.deleteAiModel(m.id) },
                                        )
                                    }
                                }
                            )
                        }
                    }
                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = if (state.aiApiKeys.isEmpty()) "Сначала добавьте ключ" else "Настроить модель",
                                icon = MBrowserIcons.Plus,
                                onClick = {
                                    if (state.aiApiKeys.isEmpty()) activeTab = if (state.aiProviders.isEmpty()) TAB_PROVIDERS else TAB_KEYS
                                    else { editingModel = null; showModelDialog = true }
                                },
                            )
                            MBrowserTextButton(
                                label = "Статистика",
                                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                            )
                        }
                    }
                }

                TAB_VOICES -> {
                    val ttsModels = state.aiModels.filter { it.role == AiModelRole.TTS }
                    if (ttsModels.isEmpty()) {
                        item {
                            Spacer(Modifier.height(12.dp))
                            StatusBox(
                                title = "Нет TTS-моделей",
                                detail = "Голос ссылается на поддерживаемые модели озвучки. Вы можете создать " +
                                    "голос сейчас и привязать его к модели позже во вкладке «Модели».",
                                tone = SemanticTone.WARNING,
                            )
                        }
                    }
                    if (state.ttsVoices.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Headphones,
                                title = "Голоса не добавлены",
                                detail = "Создайте голос (название, описание и ID провайдера) и выберите поддерживаемые TTS-модели.",
                                actionLabel = "Добавить голос",
                                onAction = {
                                    editingVoice = null
                                    voicePreselectedModelId = null
                                    showVoiceDialog = true
                                },
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.ttsVoices, key = { it.id }) { voice ->
                            val supportedModels = ttsModels.filter { it.id in voice.supportedModelIds }
                            val voiceDetail = buildString {
                                append("ID: ")
                                append(voice.voiceId)
                                append(" · ")
                                if (supportedModels.isNotEmpty()) {
                                    append(supportedModels.joinToString(", ") { it.displayName })
                                } else {
                                    append("Модели не выбраны")
                                }
                                if (voice.description.isNotBlank()) {
                                    append("\n")
                                    append(voice.description)
                                }
                            }
                            RuleListRow(
                                title = voice.name,
                                detail = voiceDetail,
                                leadingIcon = MBrowserIcons.Headphones,
                                onClick = {
                                    editingVoice = voice
                                    voicePreselectedModelId = null
                                    showVoiceDialog = true
                                },
                                trailing = {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = "Удалить голос",
                                        onClick = { viewModel.aiModels.tts.deleteTtsVoice(voice.id) },
                                    )
                                },
                            )
                        }
                        item {
                            MBrowserActionsRow {
                                MBrowserPrimaryButton(
                                    label = "Добавить голос",
                                    icon = MBrowserIcons.Plus,
                                    onClick = {
                                        editingVoice = null
                                        voicePreselectedModelId = null
                                        showVoiceDialog = true
                                    },
                                )
                            }
                        }
                    }
                }

                TAB_ROUTING -> {
                    if (state.aiModels.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Route,
                                title = "Модели не добавлены",
                                detail = "Добавьте модели во вкладке «Модели», чтобы назначать их для перевода, ассистента и речи.",
                                actionLabel = "Перейти к моделям",
                                onAction = { activeTab = TAB_MODELS },
                            )
                        }
                    } else {
                        item {
                            Spacer(Modifier.height(12.dp))
                            if (!state.concurrencySettings.enableFallbackModel) {
                                StatusBox(
                                    title = "Резервная модель отключена",
                                    detail = "При сбое основной модели автоматический переход на резервную модель " +
                                        "не выполнится. Включить можно в разделе «Лимиты и потоки».",
                                    tone = SemanticTone.WARNING,
                                )
                            } else {
                                Text(
                                    text = "Назначьте модель для отдельной функции или оставьте автовыбор по приоритету. " +
                                        "Резервный переход (fallback) сохраняется.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            }
                        }

                        val routingGroups = listOf(
                            "Перевод" to listOf(
                                AiRoutingFeature.TEXT_TRANSLATION,
                                AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
                                AiRoutingFeature.IMAGE_GENERATION,
                            ),
                            "Ассистент и речь" to listOf(
                                AiRoutingFeature.AGENT,
                                AiRoutingFeature.DECISION_GATE,
                                AiRoutingFeature.ASR,
                                AiRoutingFeature.TTS,
                            ),
                        )
                        routingGroups.forEach { (groupTitle, features) ->
                            item(key = "route-grp-$groupTitle") {
                                SubheadTitle(groupTitle)
                                HorizontalDivider(thickness = 1.dp, color = c.divider)
                            }
                            items(features, key = { it.wire }) { feature ->
                                val resolution = resolveFeatureModelConfigs(
                                    feature = feature,
                                    models = state.aiModels,
                                    routing = state.aiFeatureRouting,
                                    enableFallbackModel = state.concurrencySettings.enableFallbackModel,
                                ) { viewModel.aiModels.resolveModelRuntime(it) != null }
                                RuleListRow(
                                    title = feature.title,
                                    detail = routingFeatureSummary(
                                        feature = feature,
                                        resolution = resolution,
                                        enableFallbackModel = state.concurrencySettings.enableFallbackModel,
                                    ),
                                    leadingIcon = routingFeatureIcon(feature),
                                    active = resolution.usingExplicitRoute,
                                    onClick = { editingRouteFeature = feature },
                                )
                            }
                        }

                        item {
                            MBrowserActionsRow {
                                if (state.aiFeatureRouting.isNotEmpty()) {
                                    MBrowserTextButton(
                                        label = "Сбросить всё",
                                        onClick = { viewModel.aiModels.clearAllAiFeatureRoutes() },
                                    )
                                }
                                MBrowserTextButton(
                                    label = "Настройки резерва",
                                    onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) },
                                )
                                MBrowserTextButton(
                                    label = "Статистика",
                                    onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                                )
                            }
                        }
                    }
                }

                TAB_KEYS -> {
                    if (state.aiApiKeys.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Key,
                                title = "Ключи не добавлены",
                                detail = "Ключ API привязывается к провайдеру и шифруется в Android Keystore.",
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.aiApiKeys, key = { it.id }) { k ->
                            val prov = state.aiProviders.firstOrNull { it.id == k.providerId }
                            val tail = if (k.secretKey.isBlank()) "пусто" else "•••• ${k.secretKey.takeLast(4)}"
                            RuleListRow(
                                title = k.label,
                                detail = "${prov?.name ?: k.providerId} · $tail",
                                leadingIcon = MBrowserIcons.Key,
                                onClick = { editingKey = k; showKeyDialog = true },
                                trailing = {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = "Удалить ключ",
                                        onClick = { viewModel.aiModels.deleteApiKey(k.id) },
                                    )
                                }
                            )
                        }
                    }
                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = if (state.aiProviders.isEmpty()) "Сначала добавьте провайдера" else "Добавить ключ",
                                icon = MBrowserIcons.Plus,
                                onClick = {
                                    if (state.aiProviders.isEmpty()) activeTab = TAB_PROVIDERS
                                    else { editingKey = null; showKeyDialog = true }
                                },
                            )
                            MBrowserTextButton(
                                label = "Статистика",
                                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                            )
                        }
                    }
                }

                else -> {
                    if (state.aiProviders.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Globe,
                                title = "Провайдеры не добавлены",
                                detail = "Добавьте провайдера (OpenRouter, OpenAI, Gemini или локальный сервер).",
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.aiProviders, key = { it.id }) { p ->
                            val routeName = when (p.defaultProxyProfileId) {
                                "global" -> "маршрут по умолчанию"
                                "direct" -> "прямой маршрут"
                                else -> state.proxyProfiles.firstOrNull { it.id == p.defaultProxyProfileId }?.name
                                    ?: p.defaultProxyProfileId
                            }
                            RuleListRow(
                                title = p.name,
                                detail = "${p.baseUrl} · $routeName",
                                leadingIcon = MBrowserIcons.Globe,
                                onClick = { editingProvider = p; showProviderDialog = true },
                                trailing = {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = "Удалить провайдера",
                                        onClick = { viewModel.aiModels.deleteProvider(p.id) },
                                    )
                                }
                            )
                        }
                    }
                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = "Добавить провайдера",
                                icon = MBrowserIcons.Plus,
                                onClick = { editingProvider = null; showProviderDialog = true },
                            )
                            MBrowserTextButton(
                                label = "Статистика",
                                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                            )
                        }
                    }
                }
            }
        }
    }

    // 1. Provider Edit Sheet
    if (showProviderDialog) {
        var name by remember(editingProvider) { mutableStateOf(editingProvider?.name ?: "") }
        var baseUrl by remember(editingProvider) { mutableStateOf(editingProvider?.baseUrl ?: "") }
        var proxyId by remember(editingProvider) { mutableStateOf(editingProvider?.defaultProxyProfileId ?: "global") }
        var supportsSub by remember(editingProvider) { mutableStateOf(editingProvider?.supportsSubProviders ?: false) }
        var notes by remember(editingProvider) { mutableStateOf(editingProvider?.notes ?: "") }

        val presetNames = listOf("Вручную") + DefaultData.providerPresets.map { it.name }
        val routeOptions = listOf("global" to "Наследовать", "direct" to "Прямой") +
            state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

        MBrowserBottomSheet(
            title = "Настройка провайдера",
            onDismiss = { showProviderDialog = false },
        ) {
            if (editingProvider == null) {
                MBrowserSelectField(
                    label = "Шаблон провайдера",
                    options = presetNames,
                    selected = DefaultData.providerPresets.firstOrNull { it.name == name }?.name ?: "Вручную",
                    onSelect = { chosen ->
                        DefaultData.providerPresets.firstOrNull { it.name == chosen }?.let { tpl ->
                            name = tpl.name
                            baseUrl = tpl.baseUrl
                            supportsSub = tpl.supportsSubProviders
                        }
                    },
                )
            }
            MBrowserTextField(label = "Название", value = name, onValueChange = { name = it })
            MBrowserTextField(
                label = "Базовый URL",
                value = baseUrl,
                onValueChange = { baseUrl = it },
                placeholder = "https://openrouter.ai/api/v1",
            )
            MBrowserSelectField(
                label = "Маршрут",
                options = routeOptions.map { it.second },
                selected = routeOptions.firstOrNull { it.first == proxyId }?.second ?: "Наследовать",
                onSelect = { chosen ->
                    proxyId = routeOptions.firstOrNull { it.second == chosen }?.first ?: "global"
                },
            )
            MBrowserToggleRow(
                title = "Подпровайдеры",
                subtitle = "Например, через OpenRouter",
                checked = supportsSub,
                onCheckedChange = { supportsSub = it },
                showBottomDivider = false,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                    onClick = {
                        viewModel.aiModels.addOrUpdateProvider(name, baseUrl, proxyId, supportsSub, notes, editingProvider?.id)
                        showProviderDialog = false
                    },
                )
            }
        }
    }

    // 2. API Key Edit Sheet
    if (showKeyDialog) {
        var selectedProvId by remember(editingKey) {
            mutableStateOf(editingKey?.providerId ?: state.aiProviders.firstOrNull()?.id.orEmpty())
        }
        val selectedProvider = state.aiProviders.firstOrNull { it.id == selectedProvId }
        var label by remember(editingKey) { mutableStateOf(editingKey?.label ?: "") }
        var secret by remember(editingKey) { mutableStateOf(editingKey?.secretKey ?: "") }
        var baseUrlOverride by remember(selectedProvId, editingKey) {
            mutableStateOf(editingKey?.baseUrlOverride ?: selectedProvider?.baseUrl.orEmpty())
        }
        var proxyOverride by remember(editingKey) { mutableStateOf(editingKey?.proxyProfileIdOverride ?: "") }

        val routeOptions = listOf("" to "Наследовать", "direct" to "Прямой") +
            state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

        MBrowserBottomSheet(
            title = "Настройка ключа",
            onDismiss = { showKeyDialog = false },
        ) {
            MBrowserSelectField(
                label = "Провайдер",
                options = state.aiProviders.map { it.name },
                selected = selectedProvider?.name ?: "",
                onSelect = { chosen ->
                    state.aiProviders.firstOrNull { it.name == chosen }?.let { selectedProvId = it.id }
                },
            )
            MBrowserTextField(label = "Название ключа", value = label, onValueChange = { label = it })
            MBrowserTextField(
                label = "Ключ API",
                value = secret,
                onValueChange = { secret = it },
                visualTransformation = PasswordVisualTransformation(),
            )
            MBrowserTextField(label = "Base URL (опционально)", value = baseUrlOverride, onValueChange = { baseUrlOverride = it })
            MBrowserSelectField(
                label = "Маршрут",
                options = routeOptions.map { it.second },
                selected = routeOptions.firstOrNull { it.first == proxyOverride }?.second ?: "Наследовать",
                onSelect = { chosen ->
                    proxyOverride = routeOptions.firstOrNull { it.second == chosen }?.first ?: ""
                },
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = selectedProvId.isNotBlank() && secret.isNotBlank(),
                    onClick = {
                        viewModel.aiModels.addOrUpdateApiKey(
                            label = label,
                            providerId = selectedProvId,
                            secretKey = secret,
                            baseUrlOverride = baseUrlOverride,
                            proxyProfileIdOverride = proxyOverride.ifBlank { null },
                            existingId = editingKey?.id,
                        )
                        showKeyDialog = false
                    },
                )
            }
        }
    }

    // 3. Model Edit Sheet
    if (showModelDialog) {
        var selectedKeyId by remember(editingModel) {
            mutableStateOf(editingModel?.apiKeyId ?: state.aiApiKeys.firstOrNull()?.id.orEmpty())
        }
        val selectedKey = state.aiApiKeys.firstOrNull { it.id == selectedKeyId }
        val selectedProv = state.aiProviders.firstOrNull { it.id == selectedKey?.providerId }

        var modelId by remember(editingModel) { mutableStateOf(editingModel?.modelId ?: "") }
        var displayName by remember(editingModel) { mutableStateOf(editingModel?.displayName ?: "") }
        var role by remember(editingModel) { mutableStateOf(editingModel?.role ?: AiModelRole.LLM) }
        var supportsVision by remember(editingModel) { mutableStateOf(editingModel?.supportsVision ?: true) }
        var preferredSubProvider by remember(editingModel) { mutableStateOf(editingModel?.preferredSubProvider ?: "") }
        var priority by remember(editingModel) { mutableStateOf(editingModel?.priority ?: 1) }
        var proxyOverride by remember(editingModel) { mutableStateOf(editingModel?.proxyProfileIdOverride ?: "") }
        var reasoningEffort by remember(editingModel) { mutableStateOf(editingModel?.reasoningEffort ?: "low") }

        val initialTts = editingModel?.ttsConfig ?: TtsModelConfig()
        var ttsApiFormat by remember(editingModel) { mutableStateOf(initialTts.apiFormat) }
        var ttsVoiceId by remember(editingModel) { mutableStateOf(initialTts.voiceId) }
        var ttsDefaultVoiceEntityId by remember(editingModel) { mutableStateOf(initialTts.defaultVoiceEntityId ?: "") }
        LaunchedEffect(pendingSelectedVoiceForModel, editingModel?.id) {
            val pending = pendingSelectedVoiceForModel ?: return@LaunchedEffect
            if (editingModel?.id == pending.first) {
                ttsDefaultVoiceEntityId = pending.second
                pendingSelectedVoiceForModel = null
            }
        }
        var ttsSkillName by remember(editingModel) { mutableStateOf(initialTts.skillName) }
        var ttsSkillFilePath by remember(editingModel) { mutableStateOf(initialTts.skillFilePath) }
        var ttsSkillContent by remember(editingModel) {
            mutableStateOf(
                if (initialTts.skillFilePath.isNotBlank() || initialTts.skillContent.isNotBlank()) {
                    viewModel.aiModels.tts.readTtsSkillMarkdown(initialTts)
                } else ""
            )
        }
        var ttsMarkupLlmId by remember(editingModel) { mutableStateOf(initialTts.markupLlmModelId ?: "") }
        var ttsChunkMin by remember(editingModel) { mutableIntStateOf(initialTts.chunkMinChars) }
        var ttsChunkMax by remember(editingModel) { mutableIntStateOf(initialTts.chunkMaxChars) }
        var ttsBufferAheadMinutes by remember(editingModel) { mutableIntStateOf(initialTts.bufferAheadMinutes.coerceIn(1, 15)) }
        var showSkillEditor by remember(editingModel) { mutableStateOf(false) }

        val pickSkillLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.aiModels.tts.importTtsSkillFile(uri)?.let { (name, path, content) ->
                    ttsSkillName = name
                    ttsSkillFilePath = path
                    ttsSkillContent = content
                }
            }
        }

        val reasoningOptions = listOf(
            "low" to "Низкий (по умолчанию)",
            "medium" to "Средний",
            "high" to "Высокий",
            "none" to "Выкл",
            "auto" to "Авто (провайдер)",
        )
        val routeOptions = listOf("" to "Наследовать", "direct" to "Прямой") +
            state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }
        val ttsFormatOptions = listOf(
            "auto" to "Авто (рекомендуется)",
            "openai" to "OpenAI / OpenRouter (/audio/speech)",
            "fish_audio" to "Fish Audio напрямую (api.fish.audio)",
            "elevenlabs" to "ElevenLabs",
        )
        val llmOptions = listOf("" to "Автовыбор (LLM)") +
            state.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }.map { it.id to it.displayName }
        val chunkSizeOptions = listOf(
            (200 to 450) to "Короткие (200–450 симв.)",
            (250 to 600) to "Средние (250–600 симв.)",
            (500 to 1000) to "Длинные (500–1000 симв.)",
        )
        val bufferAheadOptions = listOf(
            1 to "1 минута",
            2 to "2 минуты",
            3 to "3 минуты (по умолчанию)",
            5 to "5 минут",
            10 to "10 минут",
            15 to "15 минут",
        )

        MBrowserBottomSheet(
            title = "Настройка модели",
            onDismiss = { showModelDialog = false },
        ) {
            MBrowserSelectField(
                label = "Ключ",
                options = state.aiApiKeys.map { it.label },
                selected = selectedKey?.label ?: "",
                onSelect = { chosen ->
                    state.aiApiKeys.firstOrNull { it.label == chosen }?.let { selectedKeyId = it.id }
                },
            )
            selectedProv?.let {
                Text(
                    text = "Base URL: ${selectedKey?.baseUrlOverride ?: it.baseUrl}",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.accent,
                )
            }
            MBrowserSelectField(
                label = "Роль",
                options = AiModelRole.entries.map { it.label },
                selected = role.label,
                onSelect = { chosen ->
                    role = AiModelRole.entries.firstOrNull { it.label == chosen } ?: AiModelRole.LLM
                },
            )
            MBrowserTextField(label = "Название модели", value = displayName, onValueChange = { displayName = it })
            MBrowserTextField(
                label = "Идентификатор модели",
                value = modelId,
                onValueChange = { modelId = it },
                placeholder = if (role == AiModelRole.TTS) "fish-audio/s3-pro:free, s1 или tts-1" else "google/gemini-2.5-flash",
            )
            MBrowserSelectField(
                label = "Приоритет",
                options = listOf("Основная", "Резервная"),
                selected = if (priority == 1) "Основная" else "Резервная",
                onSelect = { chosen -> priority = if (chosen == "Основная") 1 else 2 },
            )
            MBrowserSelectField(
                label = "Маршрут",
                options = routeOptions.map { it.second },
                selected = routeOptions.firstOrNull { it.first == proxyOverride }?.second ?: "Наследовать",
                onSelect = { chosen ->
                    proxyOverride = routeOptions.firstOrNull { it.second == chosen }?.first ?: ""
                },
            )
            if (role == AiModelRole.TTS) {
                MBrowserSelectField(
                    label = "API формат TTS",
                    options = ttsFormatOptions.map { it.second },
                    selected = ttsFormatOptions.firstOrNull { it.first == ttsApiFormat }?.second ?: "Авто (рекомендуется)",
                    onSelect = { chosen ->
                        ttsApiFormat = ttsFormatOptions.firstOrNull { it.second == chosen }?.first ?: "auto"
                    },
                )
                val effectiveBaseUrl = selectedKey?.baseUrlOverride ?: selectedProv?.baseUrl.orEmpty()
                if ("openrouter.ai" in effectiveBaseUrl.lowercase() && ttsApiFormat == "fish_audio") {
                    Text(
                        text = "Для OpenRouter автоматически используется совместимый эндпоинт /audio/speech " +
                            "(в том числе для моделей Fish Audio).",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
                val compatibleVoices = remember(state.ttsVoices, editingModel?.id) {
                    editingModel?.let { voicesForTtsModel(state.ttsVoices, it.id) }.orEmpty()
                }
                if (compatibleVoices.isNotEmpty()) {
                    val noneOption = "Не выбран (или ID вручную)"
                    val voiceLabels = buildVoiceOptionLabels(compatibleVoices)
                    val voiceOptions = listOf(noneOption) + compatibleVoices.map { voiceLabels.getValue(it.id) }
                    val voiceSubtitles = compatibleVoices.associate { v ->
                        val label = voiceLabels.getValue(v.id)
                        val sub = buildString {
                            append("ID: ")
                            append(v.voiceId)
                            if (v.description.isNotBlank()) {
                                append(" · ")
                                append(v.description)
                            }
                        }
                        label to sub
                    }
                    val selectedLabel = compatibleVoices
                        .firstOrNull { it.id == ttsDefaultVoiceEntityId }
                        ?.let { voiceLabels.getValue(it.id) }
                        ?: noneOption
                    MBrowserSelectField(
                        label = "Голос по умолчанию",
                        options = voiceOptions,
                        selected = selectedLabel,
                        optionSubtitles = voiceSubtitles,
                        onSelect = { chosen ->
                            ttsDefaultVoiceEntityId = if (chosen == noneOption) {
                                ""
                            } else {
                                compatibleVoices.firstOrNull { voiceLabels[it.id] == chosen }?.id ?: ""
                            }
                        },
                    )
                }
                if (editingModel != null) {
                    MBrowserActionsRow {
                        MBrowserTextButton(
                            label = "Добавить голос для модели",
                            icon = MBrowserIcons.Plus,
                            onClick = {
                                editingVoice = null
                                voicePreselectedModelId = editingModel?.id
                                showVoiceDialog = true
                            },
                        )
                    }
                }
                if (ttsDefaultVoiceEntityId.isBlank() || ttsVoiceId.isNotBlank()) {
                    MBrowserTextField(
                        label = if (compatibleVoices.isNotEmpty()) "Голос / Reference ID (вручную)" else "Голос / Reference ID",
                        value = ttsVoiceId,
                        onValueChange = { ttsVoiceId = it },
                        placeholder = "reference_id для Fish Audio или alloy для OpenAI",
                    )
                }
                StatusBox(
                    title = "Скилл разметки (*.md)",
                    detail = if (ttsSkillContent.isNotBlank()) {
                        "Файл: ${ttsSkillName.ifBlank { "tts_skill.md" }} (${ttsSkillContent.length} симв.) — текстовая модель будет расставлять теги и вызывать TTS как инструмент."
                    } else {
                        "Скилл не прикреплён — текст будет отправляться напрямую без разметки тегами."
                    },
                    tone = if (ttsSkillContent.isNotBlank()) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
                )
                MBrowserActionsRow {
                    MBrowserSecondaryButton(
                        label = "Выбрать .md",
                        icon = MBrowserIcons.File,
                        onClick = {
                            pickSkillLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream", "*/*"))
                        },
                    )
                    MBrowserTextButton(
                        label = if (ttsSkillContent.isNotBlank()) "Редактировать" else "Создать .md",
                        onClick = { showSkillEditor = true },
                    )
                    MBrowserTextButton(
                        label = "Шаблон Fish Audio",
                        onClick = {
                            val (savedName, savedPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(
                                ttsSkillName.ifBlank { "fish_audio_skill.md" },
                                FISH_AUDIO_DEFAULT_SKILL_MD,
                            )
                            ttsSkillName = savedName
                            ttsSkillFilePath = savedPath
                            ttsSkillContent = FISH_AUDIO_DEFAULT_SKILL_MD
                        },
                    )
                    if (ttsSkillContent.isNotBlank()) {
                        MBrowserTextButton(
                            label = "Убрать",
                            onClick = {
                                ttsSkillName = ""
                                ttsSkillFilePath = ""
                                ttsSkillContent = ""
                            },
                        )
                    }
                }
                MBrowserSelectField(
                    label = "Текстовая модель для разметки (LLM)",
                    options = llmOptions.map { it.second },
                    selected = llmOptions.firstOrNull { it.first == ttsMarkupLlmId }?.second ?: "Автовыбор (LLM)",
                    onSelect = { chosen ->
                        ttsMarkupLlmId = llmOptions.firstOrNull { it.second == chosen }?.first ?: ""
                    },
                )
                MBrowserSelectField(
                    label = "Размер чанка озвучки",
                    options = chunkSizeOptions.map { it.second },
                    selected = chunkSizeOptions.firstOrNull { it.first == (ttsChunkMin to ttsChunkMax) }?.second
                        ?: "Средние (250–600 симв.)",
                    onSelect = { chosen ->
                        val pair = chunkSizeOptions.firstOrNull { it.second == chosen }?.first ?: (250 to 600)
                        ttsChunkMin = pair.first
                        ttsChunkMax = pair.second
                    },
                )
                MBrowserSelectField(
                    label = "Запас предзагрузки озвучки",
                    options = bufferAheadOptions.map { it.second },
                    selected = bufferAheadOptions.firstOrNull { it.first == ttsBufferAheadMinutes }?.second
                        ?: "$ttsBufferAheadMinutes мин",
                    onSelect = { chosen ->
                        ttsBufferAheadMinutes = bufferAheadOptions.firstOrNull { it.second == chosen }?.first ?: 3
                    },
                )
            } else {
                MBrowserTextField(
                    label = "Подпровайдер (опционально)",
                    value = preferredSubProvider,
                    onValueChange = { preferredSubProvider = it },
                )
                if (role == AiModelRole.LLM || role == AiModelRole.DECISION || role == AiModelRole.IMAGE_GENERATE) {
                    MBrowserSelectField(
                        label = "Уровень рассуждения (Reasoning)",
                        options = reasoningOptions.map { it.second },
                        selected = reasoningOptions.firstOrNull { it.first == reasoningEffort }?.second ?: "Низкий (по умолчанию)",
                        onSelect = { chosen ->
                            reasoningEffort = reasoningOptions.firstOrNull { it.second == chosen }?.first ?: "low"
                        },
                    )
                }
                MBrowserToggleRow(
                    title = "Поддержка Vision",
                    checked = supportsVision,
                    onCheckedChange = { supportsVision = it },
                    showBottomDivider = false,
                )
            }
            editingModel?.let { edited ->
                val latestModel = state.aiModels.firstOrNull { it.id == edited.id } ?: edited
                val b = latestModel.benchmark
                val benchSummary = buildString {
                    appendLine("Источник: ${b.source} · Провайдер: ${b.provider} · Контекст: ${b.contextWindow}")
                    val scoreLines = buildList {
                        b.arenaElo?.let { add("Arena ELO: ${it.toInt()}") }
                        b.mmluPro?.let { add("MMLU-Pro: ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                        b.liveBench?.let { add("LiveBench: ${String.format(java.util.Locale.US, "%.1f", it)}") }
                        b.mmmuVision?.let { add("MMMU: ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                        b.genEval?.let { add("GenEval: ${String.format(java.util.Locale.US, "%.2f", it)}") }
                        b.werPercent?.let { add("WER: ${String.format(java.util.Locale.US, "%.1f", it)}%") }
                        b.mosScore?.let { add("MOS: ${String.format(java.util.Locale.US, "%.2f", it)}") }
                    }
                    if (scoreLines.isNotEmpty()) appendLine(scoreLines.joinToString(" · "))
                    val inCost = String.format(java.util.Locale.US, "%.2f", b.inputCostPer1m)
                    val outCost = String.format(java.util.Locale.US, "%.2f", b.outputCostPer1m)
                    val cacheCost = String.format(java.util.Locale.US, "%.3f", b.cachedCostPer1m)
                    append("Цены /1M: вх $$inCost, исх $$outCost, кэш $$cacheCost · ")
                    append("TTFT ${b.medianTtftMs} мс · ${b.medianTps.toInt()} т/с")
                }
                StatusBox(
                    title = "Бенчмарки и цены",
                    detail = benchSummary,
                )
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = selectedKeyId.isNotBlank() && modelId.isNotBlank(),
                    onClick = {
                        val finalTtsConfig = if (role == AiModelRole.TTS) {
                            val persistedSkill = if (ttsSkillContent.isNotBlank()) {
                                val (sName, sPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(
                                    ttsSkillName.ifBlank { "tts_skill.md" },
                                    ttsSkillContent,
                                )
                                Triple(sName, sPath, ttsSkillContent)
                            } else {
                                Triple("", "", "")
                            }
                            TtsModelConfig(
                                apiFormat = ttsApiFormat,
                                voiceId = ttsVoiceId.trim(),
                                defaultVoiceEntityId = ttsDefaultVoiceEntityId.ifBlank { null },
                                audioFormat = "mp3",
                                skillName = persistedSkill.first,
                                skillFilePath = persistedSkill.second,
                                skillContent = persistedSkill.third,
                                markupLlmModelId = ttsMarkupLlmId.ifBlank { null },
                                chunkMinChars = ttsChunkMin,
                                chunkMaxChars = ttsChunkMax,
                                bufferAheadMinutes = ttsBufferAheadMinutes,
                            )
                        } else TtsModelConfig()

                        viewModel.aiModels.addOrUpdateAiModel(
                            modelId = modelId,
                            displayName = displayName,
                            apiKeyId = selectedKeyId,
                            role = role,
                            supportsVision = if (role == AiModelRole.TTS) false else supportsVision,
                            preferredSubProvider = preferredSubProvider.ifBlank { null },
                            priority = priority,
                            proxyProfileIdOverride = proxyOverride.ifBlank { null },
                            reasoningEffort = reasoningEffort,
                            metadata = editingModel?.metadata ?: AiModelMetadata(),
                            existingId = editingModel?.id,
                            ttsConfig = finalTtsConfig,
                        )
                        showModelDialog = false
                    },
                )
                editingModel?.let { edited ->
                    MBrowserSecondaryButton(
                        label = "Обновить бенчмарки",
                        onClick = { viewModel.aiModels.refreshModelBenchmarks(edited.id) },
                    )
                }
            }
        }

        if (showSkillEditor) {
            var draftName by remember(ttsSkillName) { mutableStateOf(ttsSkillName.ifBlank { "fish_audio_skill.md" }) }
            var draftContent by remember(ttsSkillContent) { mutableStateOf(ttsSkillContent.ifBlank { FISH_AUDIO_DEFAULT_SKILL_MD }) }
            MBrowserBottomSheet(
                title = "Редактор скилла (*.md)",
                onDismiss = { showSkillEditor = false },
            ) {
                MBrowserTextField(
                    label = "Имя файла скилла",
                    value = draftName,
                    onValueChange = { draftName = it },
                    placeholder = "fish_audio_skill.md",
                )
                MBrowserTextField(
                    label = "Инструкция и теги Markdown",
                    value = draftContent,
                    onValueChange = { draftContent = it },
                    singleLine = false,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Применить скилл",
                        enabled = draftContent.isNotBlank(),
                        onClick = {
                            val (savedName, savedPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(draftName, draftContent)
                            ttsSkillName = savedName
                            ttsSkillFilePath = savedPath
                            ttsSkillContent = draftContent
                            showSkillEditor = false
                        },
                    )
                    MBrowserTextButton(
                        label = "Отмена",
                        onClick = { showSkillEditor = false },
                    )
                }
            }
        }
    }

    // 4. Voice Create/Edit Sheet
    if (showVoiceDialog) {
        val ttsModels = remember(state.aiModels) {
            state.aiModels.filter { it.role == AiModelRole.TTS }
        }
        var voiceName by remember(editingVoice, showVoiceDialog) { mutableStateOf(editingVoice?.name ?: "") }
        var voiceProviderId by remember(editingVoice, showVoiceDialog) { mutableStateOf(editingVoice?.voiceId ?: "") }
        var voiceDescription by remember(editingVoice, showVoiceDialog) { mutableStateOf(editingVoice?.description ?: "") }
        var selectedModelIds by remember(editingVoice, voicePreselectedModelId, ttsModels, showVoiceDialog) {
            val initialIds = when {
                editingVoice != null -> editingVoice!!.supportedModelIds.filter { id -> ttsModels.any { it.id == id } }.toSet()
                voicePreselectedModelId != null -> setOf(voicePreselectedModelId!!).filter { id -> ttsModels.any { it.id == id } }.toSet()
                ttsModels.size == 1 -> setOf(ttsModels.first().id)
                else -> emptySet()
            }
            mutableStateOf(initialIds)
        }

        MBrowserBottomSheet(
            title = if (editingVoice != null) "Редактировать голос" else "Новый голос",
            onDismiss = { showVoiceDialog = false },
        ) {
            MBrowserTextField(
                label = "Название",
                value = voiceName,
                onValueChange = { voiceName = it },
                placeholder = "Например: Диктор Алексей",
            )
            MBrowserTextField(
                label = "ID голоса",
                value = voiceProviderId,
                onValueChange = { voiceProviderId = it },
                placeholder = "reference_id для Fish Audio, alloy для OpenAI…",
            )
            MBrowserTextField(
                label = "Описание",
                value = voiceDescription,
                onValueChange = { voiceDescription = it },
                singleLine = false,
                placeholder = "Тембр, настроение, язык, для каких книг подходит",
            )

            if (ttsModels.isEmpty()) {
                StatusBox(
                    title = "Нет добавленных TTS-моделей",
                    detail = "Добавьте модель с ролью «TTS (Текст в речь)» во вкладке «Модели», чтобы привязать к ней этот голос.",
                    tone = SemanticTone.NEUTRAL,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Поддерживаемые модели (${selectedModelIds.size}/${ttsModels.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = c.ink,
                    )
                    if (ttsModels.size > 1) {
                        val allSelected = selectedModelIds.size == ttsModels.size
                        MBrowserTextButton(
                            label = if (allSelected) "Снять все" else "Выбрать все",
                            onClick = {
                                selectedModelIds = if (allSelected) emptySet() else ttsModels.map { it.id }.toSet()
                            },
                        )
                    }
                }
                MBrowserRuleList {
                    ttsModels.forEachIndexed { idx, model ->
                        val provName = viewModel.aiModels.resolveModelRuntime(model)?.provider?.name
                        val subtitle = buildString {
                            append(model.modelId)
                            if (!provName.isNullOrBlank()) {
                                append(" · ")
                                append(provName)
                            }
                            if (!model.enabled) {
                                append(" · отключена")
                            }
                        }
                        MBrowserToggleRow(
                            title = model.displayName,
                            subtitle = subtitle,
                            checked = model.id in selectedModelIds,
                            onCheckedChange = { checked ->
                                selectedModelIds = if (checked) {
                                    selectedModelIds + model.id
                                } else {
                                    selectedModelIds - model.id
                                }
                            },
                            showBottomDivider = idx < ttsModels.lastIndex,
                        )
                    }
                }
                if (selectedModelIds.isEmpty()) {
                    Text(
                        text = "Выберите хотя бы одну модель, чтобы голос отображался при озвучке.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            }

            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = voiceName.isNotBlank() && voiceProviderId.isNotBlank(),
                    onClick = {
                        val savedVoice = viewModel.aiModels.tts.addOrUpdateTtsVoice(
                            name = voiceName,
                            description = voiceDescription,
                            voiceId = voiceProviderId,
                            supportedModelIds = ttsModels.map { it.id }.filter { it in selectedModelIds },
                            existingId = editingVoice?.id,
                        )
                        val targetModelId = editingModel?.id
                        if (showModelDialog && targetModelId != null && targetModelId in savedVoice.supportedModelIds) {
                            pendingSelectedVoiceForModel = targetModelId to savedVoice.id
                        }
                        showVoiceDialog = false
                    },
                )
                MBrowserTextButton(
                    label = "Отмена",
                    onClick = { showVoiceDialog = false },
                )
            }
        }
    }

    // 5. Feature Routing Picker Sheet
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
}

@Composable
private fun RoutingFeaturePickerSheet(
    feature: AiRoutingFeature,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenModelsTab: () -> Unit,
) {
    val c = MBrowserColors
    val selectable = selectableModelsForFeature(
        feature = feature,
        models = state.aiModels,
        canResolve = { viewModel.aiModels.resolveModelRuntime(it) != null },
    )
    val autoResolution = resolveFeatureModelConfigs(
        feature = feature,
        models = state.aiModels,
        routing = emptyMap(),
        enableFallbackModel = state.concurrencySettings.enableFallbackModel,
    ) { viewModel.aiModels.resolveModelRuntime(it) != null }
    val configuredId = state.aiFeatureRouting[feature.wire]
    val disabledConfigured = configuredId?.let { id ->
        state.aiModels.firstOrNull { it.id == id && (!it.enabled || viewModel.aiModels.resolveModelRuntime(it) == null) }
    }
    val autoPrimary = autoResolution.primary
    val autoSubtitle = when {
        feature == AiRoutingFeature.DECISION_GATE && autoPrimary == null ->
            "Сейчас: быстрая эвристика без запроса к модели"
        autoPrimary != null ->
            "Сейчас: ${autoPrimary.displayName} (${autoPrimary.modelId})"
        else ->
            "По приоритету роли «${feature.defaultRole.label}»"
    }
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = "Выбрано",
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserBottomSheet(
        title = feature.title,
        onDismiss = onDismiss,
    ) {
        Text(
            text = feature.description,
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        if (disabledConfigured != null) {
            StatusBox(
                title = "Назначенная модель отключена",
                detail = "Модель «${disabledConfigured.displayName}» выключена или недоступна, поэтому используется автовыбор.",
                tone = SemanticTone.WARNING,
            )
        }
        MBrowserRuleList {
            RuleListRow(
                title = "Автовыбор (по умолчанию)",
                detail = autoSubtitle,
                active = configuredId == null,
                showBottomDivider = selectable.isNotEmpty(),
                showChevron = false,
                onClick = {
                    viewModel.aiModels.setAiFeatureRoute(feature, null)
                    onDismiss()
                },
                trailing = if (configuredId == null) checkTrailing else null,
            )
            selectable.forEachIndexed { idx, m ->
                val isSelected = configuredId == m.id
                val provName = viewModel.aiModels.resolveModelRuntime(m)?.provider?.name
                val modelDetail = buildString {
                    append(m.modelId)
                    append(" · ")
                    append(if (m.priority == 1) "основная" else "резервная")
                    if (feature == AiRoutingFeature.DECISION_GATE) {
                        append(" · ")
                        append(m.role.label)
                    }
                    if (feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION && m.supportsVision) {
                        append(" · Vision")
                    }
                    if (!provName.isNullOrBlank()) {
                        append(" · ")
                        append(provName)
                    }
                }
                RuleListRow(
                    title = m.displayName,
                    detail = modelDetail,
                    active = isSelected,
                    showBottomDivider = idx < selectable.lastIndex,
                    showChevron = false,
                    onClick = {
                        viewModel.aiModels.setAiFeatureRoute(feature, m.id)
                        onDismiss()
                    },
                    trailing = if (isSelected) checkTrailing else null,
                )
            }
        }
        if (selectable.isEmpty()) {
            Text(
                text = when (feature) {
                    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> "Нет включённых LLM-моделей с поддержкой Vision."
                    AiRoutingFeature.DECISION_GATE -> "Нет включённых моделей Decision Model или LLM."
                    else -> "Нет включённых моделей с ролью «${feature.defaultRole.label}»."
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Открыть модели",
                    onClick = onOpenModelsTab,
                )
            }
        } else if (feature.supportsFallback) {
            Text(
                text = if (state.concurrencySettings.enableFallbackModel) {
                    "Резервный переход (fallback) сохраняется и при ошибке выберет другую доступную модель."
                } else {
                    "Резервная модель отключена в разделе «Лимиты и потоки»."
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}
