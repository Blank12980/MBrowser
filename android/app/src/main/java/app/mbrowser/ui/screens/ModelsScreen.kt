@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.mbrowser.data.*
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val TAB_MODELS = 0
private const val TAB_ROUTING = 1
private const val TAB_KEYS = 2
private const val TAB_PROVIDERS = 3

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
    val primaryText = when {
        resolution.configuredModelDisabled ->
            "Назначенная модель отключена · авто: ${resolution.primary?.displayName ?: "не задана"}"
        resolution.usingExplicitRoute && resolution.primary != null ->
            "Назначена: ${resolution.primary.displayName}"
        resolution.primary != null ->
            "Автовыбор: ${resolution.primary.displayName}"
        feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION ->
            "Нет включённой LLM с Vision"
        feature == AiRoutingFeature.DECISION_GATE ->
            "Не задана · быстрая эвристика"
        else ->
            "Нет модели (${feature.defaultRole.label})"
    }
    if (!feature.supportsFallback || resolution.primary == null) return primaryText
    val fallbackText = when {
        !enableFallbackModel -> "резерв отключён"
        resolution.fallback != null -> "резерв: ${resolution.fallback.displayName}"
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
                    tabs = listOf("Модели", "Маршрутизация", "Ключи", "Провайдеры"),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }

            when (activeTab) {
                TAB_MODELS -> {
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
                                    add("$${String.format(java.util.Locale.US, "%.2f", b.inputCostPer1m)}/$${String.format(java.util.Locale.US, "%.2f", b.outputCostPer1m)} /1M")
                                }
                            }
                            val detail = buildString {
                                append(m.role.label)
                                append(" · ")
                                append(if (m.priority == 1) "основная" else "резервная")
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
                                        Switch(checked = m.enabled, onCheckedChange = { viewModel.toggleAiModelEnabled(m.id) })
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = "Удалить модель",
                                            onClick = { viewModel.deleteAiModel(m.id) },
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
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
                            )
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
                                    detail = "При сбое основной модели автоматический переход на резервную модель не выполнится. Включить можно в разделе «Память и потоки».",
                                    tone = SemanticTone.WARNING,
                                )
                            } else {
                                Text(
                                    text = "Назначьте модель для отдельной функции или оставьте автовыбор по приоритету. Резервный переход (fallback) сохраняется.",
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
                                ) { viewModel.resolveModelRuntime(it) != null }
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
                                        onClick = { viewModel.clearAllAiFeatureRoutes() },
                                    )
                                }
                                MBrowserTextButton(
                                    label = "Настройки резерва",
                                    onClick = { viewModel.navigateScreen(MBrowserScreen.STORAGE) },
                                )
                                MBrowserTextButton(
                                    label = "Статистика",
                                    onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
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
                                        onClick = { viewModel.deleteApiKey(k.id) },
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
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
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
                                else -> state.proxyProfiles.firstOrNull { it.id == p.defaultProxyProfileId }?.name ?: p.defaultProxyProfileId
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
                                        onClick = { viewModel.deleteProvider(p.id) },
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
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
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
            MBrowserTextField(label = "Базовый URL", value = baseUrl, onValueChange = { baseUrl = it }, placeholder = "https://openrouter.ai/api/v1")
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
                        viewModel.addOrUpdateProvider(name, baseUrl, proxyId, supportsSub, notes, editingProvider?.id)
                        showProviderDialog = false
                    },
                )
            }
        }
    }

    // 2. API Key Edit Sheet
    if (showKeyDialog) {
        var selectedProvId by remember(editingKey) { mutableStateOf(editingKey?.providerId ?: state.aiProviders.firstOrNull()?.id.orEmpty()) }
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
                        viewModel.addOrUpdateApiKey(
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
        var selectedKeyId by remember(editingModel) { mutableStateOf(editingModel?.apiKeyId ?: state.aiApiKeys.firstOrNull()?.id.orEmpty()) }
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

        val reasoningOptions = listOf(
            "low" to "Низкий (по умолчанию)",
            "medium" to "Средний",
            "high" to "Высокий",
            "none" to "Выкл",
            "auto" to "Авто (провайдер)",
        )
        val routeOptions = listOf("" to "Наследовать", "direct" to "Прямой") +
            state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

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
            MBrowserTextField(label = "Идентификатор модели", value = modelId, onValueChange = { modelId = it }, placeholder = "google/gemini-2.5-flash")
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
                    append("Цены /1M: вх $${String.format(java.util.Locale.US, "%.2f", b.inputCostPer1m)}, исх $${String.format(java.util.Locale.US, "%.2f", b.outputCostPer1m)}, кэш $${String.format(java.util.Locale.US, "%.3f", b.cachedCostPer1m)} · TTFT ${b.medianTtftMs} мс · ${b.medianTps.toInt()} т/с")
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
                        viewModel.addOrUpdateAiModel(
                            modelId = modelId,
                            displayName = displayName,
                            apiKeyId = selectedKeyId,
                            role = role,
                            supportsVision = supportsVision,
                            preferredSubProvider = preferredSubProvider.ifBlank { null },
                            priority = priority,
                            proxyProfileIdOverride = proxyOverride.ifBlank { null },
                            reasoningEffort = reasoningEffort,
                            metadata = editingModel?.metadata ?: AiModelMetadata(),
                            existingId = editingModel?.id,
                        )
                        showModelDialog = false
                    },
                )
                editingModel?.let { edited ->
                    MBrowserSecondaryButton(
                        label = "Обновить бенчмарки",
                        onClick = { viewModel.refreshModelBenchmarks(edited.id) },
                    )
                }
            }
        }
    }

    // 4. Feature Routing Picker Sheet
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
        canResolve = { viewModel.resolveModelRuntime(it) != null },
    )
    val autoResolution = resolveFeatureModelConfigs(
        feature = feature,
        models = state.aiModels,
        routing = emptyMap(),
        enableFallbackModel = state.concurrencySettings.enableFallbackModel,
    ) { viewModel.resolveModelRuntime(it) != null }
    val configuredId = state.aiFeatureRouting[feature.wire]
    val disabledConfigured = configuredId?.let { id ->
        state.aiModels.firstOrNull { it.id == id && (!it.enabled || viewModel.resolveModelRuntime(it) == null) }
    }
    val autoSubtitle = when {
        feature == AiRoutingFeature.DECISION_GATE && autoResolution.primary == null ->
            "Сейчас: быстрая эвристика без запроса к модели"
        autoResolution.primary != null ->
            "Сейчас: ${autoResolution.primary.displayName} (${autoResolution.primary.modelId})"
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
                    viewModel.setAiFeatureRoute(feature, null)
                    onDismiss()
                },
                trailing = if (configuredId == null) checkTrailing else null,
            )
            selectable.forEachIndexed { idx, m ->
                val isSelected = configuredId == m.id
                val provName = viewModel.resolveModelRuntime(m)?.provider?.name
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
                        viewModel.setAiFeatureRoute(feature, m.id)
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
                    "Резервная модель отключена в разделе «Память и потоки»."
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}
