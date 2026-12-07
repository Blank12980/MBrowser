@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AiModelRouteResolution
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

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

internal fun LazyListScope.routingTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onSwitchToModels: () -> Unit,
    onEditRoute: (AiRoutingFeature) -> Unit,
) {
    if (state.aiModels.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Route,
                title = "Модели не добавлены",
                detail = "Добавьте модели во вкладке «Модели», чтобы назначать их для перевода, ассистента и речи.",
                actionLabel = "Перейти к моделям",
                onAction = onSwitchToModels,
            )
        }
        return
    }
    item { RoutingFallbackStatusHeader(state.concurrencySettings.enableFallbackModel) }
    routingGroups().forEach { (groupTitle, features) ->
        routingGroupItems(groupTitle, features, state, viewModel, c, onEditRoute)
    }
    routingFooterActionsItem(state, viewModel)
}

private fun routingGroups(): List<Pair<String, List<AiRoutingFeature>>> = listOf(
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

@Composable
private fun RoutingFallbackStatusHeader(enableFallbackModel: Boolean) {
    val c = MBrowserColors
    Spacer(Modifier.height(12.dp))
    if (!enableFallbackModel) {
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

private fun LazyListScope.routingGroupItems(
    groupTitle: String,
    features: List<AiRoutingFeature>,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onEditRoute: (AiRoutingFeature) -> Unit,
) {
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
            onClick = { onEditRoute(feature) },
        )
    }
}

private fun LazyListScope.routingFooterActionsItem(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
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

@Composable
internal fun RoutingFeaturePickerSheet(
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
        state.aiModels.firstOrNull {
            it.id == id && (!it.enabled || viewModel.aiModels.resolveModelRuntime(it) == null)
        }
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

    MBrowserBottomSheet(title = feature.title, onDismiss = onDismiss) {
        Text(text = feature.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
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
                MBrowserSecondaryButton(label = "Открыть модели", onClick = onOpenModelsTab)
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
