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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AiModelRouteResolution
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.engine.appStr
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
    localOverrideName: String? = null,
): String {
    if (localOverrideName != null) {
        return appStr(R.string.mod_route_local_llm, "Local LLM: %1\$s", localOverrideName)
    }
    val primary = resolution.primary
    val fallback = resolution.fallback
    val primaryText = when {
        resolution.configuredModelDisabled ->
            appStr(
                R.string.mod_route_disabled_auto,
                "Assigned model disabled · auto: %1\$s",
                primary?.displayName ?: appStr(R.string.tr_sum_unset, "not set"),
            )
        resolution.usingExplicitRoute && primary != null ->
            appStr(R.string.mod_route_assigned, "Assigned: %1\$s", primary.displayName)
        primary != null ->
            appStr(R.string.mod_route_auto, "Auto: %1\$s", primary.displayName)
        feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION ->
            appStr(R.string.mod_no_vision_llm, "No enabled LLM with Vision")
        feature == AiRoutingFeature.DECISION_GATE ->
            appStr(R.string.mod_not_set_heuristic, "Unset · fast heuristic")
        else ->
            appStr(R.string.mod_no_model_role, "No model (%1\$s)", feature.defaultRole.label)
    }
    if (!feature.supportsFallback || primary == null) return primaryText
    val fallbackText = when {
        !enableFallbackModel -> appStr(R.string.mod_fallback_off_chip, "fallback disabled")
        fallback != null -> appStr(R.string.mod_fallback_chip, "fallback: %1\$s", fallback.displayName)
        else -> appStr(R.string.mod_fallback_unset_chip, "no fallback set")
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
    val hasLocalLlms = viewModel.translation.localLlms.installedModels().isNotEmpty()
    if (state.aiModels.isEmpty() && !hasLocalLlms) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Route,
                title = appStr(R.string.mod_none_added_title, "No models added"),
                detail = appStr(
                    R.string.mod_none_added_routing_sub,
                    "Add cloud or local models to assign them to translation and the assistant.",
                ),
                actionLabel = appStr(R.string.mod_go_to_models, "Go to models"),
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
    appStr(R.string.dock_translate, "Translation") to listOf(
        AiRoutingFeature.TEXT_TRANSLATION,
        AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
        AiRoutingFeature.IMAGE_GENERATION,
    ),
    appStr(R.string.mod_group_assistant_speech, "Assistant & speech") to listOf(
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
            title = stringResource(R.string.mod_fallback_disabled_title),
            detail = stringResource(R.string.mod_fallback_disabled_sub),
            tone = SemanticTone.WARNING,
        )
    } else {
        Text(
            text = stringResource(R.string.mod_routing_lead),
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
        val routeId = state.aiFeatureRouting[feature.wire]
        val localName = if (feature == AiRoutingFeature.AGENT && LocalLlmEntry.isLocalRoutingId(routeId)) {
            viewModel.translation.localLlms.resolveModel(routeId)?.displayName ?: LocalLlmEntry.stripRoutingPrefix(routeId.orEmpty())
        } else null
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
                localOverrideName = localName,
            ),
            leadingIcon = routingFeatureIcon(feature),
            active = resolution.usingExplicitRoute || localName != null,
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
                    label = stringResource(R.string.mod_reset_all),
                    onClick = { viewModel.aiModels.clearAllAiFeatureRoutes() },
                )
            }
            MBrowserTextButton(
                label = stringResource(R.string.mod_fallback_settings),
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) },
            )
            MBrowserTextButton(
                label = stringResource(R.string.screen_ai_stats),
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
    val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val localRev by viewModel.translation.localLlms.revision.collectAsStateWithLifecycle()
    val localModels = remember(feature, catalogRev, localRev) {
        if (feature == AiRoutingFeature.AGENT) {
            viewModel.translation.localLlms.installedModels().filter { it.enabled }
        } else emptyList()
    }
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
            stringResource(R.string.mod_auto_heuristic_now)
        autoPrimary != null ->
            stringResource(R.string.mod_auto_model_now, autoPrimary.displayName, autoPrimary.modelId)
        else ->
            stringResource(R.string.mod_by_role_priority, feature.defaultRole.label)
    }
    val selectedDesc = stringResource(R.string.prompt_selected)
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = selectedDesc,
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserBottomSheet(title = feature.title, onDismiss = onDismiss) {
        Text(text = feature.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        if (disabledConfigured != null) {
            StatusBox(
                title = stringResource(R.string.mod_disabled_banner_title),
                detail = stringResource(R.string.mod_disabled_banner_sub, disabledConfigured.displayName),
                tone = SemanticTone.WARNING,
            )
        }
        MBrowserRuleList {
            RuleListRow(
                title = stringResource(R.string.mod_auto_default),
                detail = autoSubtitle,
                active = configuredId == null,
                showBottomDivider = selectable.isNotEmpty() || localModels.isNotEmpty(),
                showChevron = false,
                onClick = {
                    viewModel.aiModels.setAiFeatureRoute(feature, null)
                    onDismiss()
                },
                trailing = if (configuredId == null) checkTrailing else null,
            )
            localModels.forEachIndexed { idx, local ->
                val isSelected = configuredId == local.routingId || configuredId == local.id
                RuleListRow(
                    title = local.displayName,
                    detail = stringResource(R.string.mod_local_spec, formatFileSizeRu(local.sizeBytes), local.config.ctxSize),
                    active = isSelected,
                    showBottomDivider = selectable.isNotEmpty() || idx < localModels.lastIndex,
                    showChevron = false,
                    onClick = {
                        viewModel.aiModels.setAiFeatureRoute(feature, local.routingId, local.displayName)
                        onDismiss()
                    },
                    trailing = if (isSelected) checkTrailing else null,
                )
            }
            selectable.forEachIndexed { idx, m ->
                val isSelected = configuredId == m.id
                val provName = viewModel.aiModels.resolveModelRuntime(m)?.provider?.name
                val roleWord = stringResource(if (m.priority == 1) R.string.ai_role_primary_lower else R.string.ai_role_fallback_lower)
                val modelDetail = buildString {
                    append(m.modelId)
                    append(" · ")
                    append(roleWord)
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
        if (selectable.isEmpty() && localModels.isEmpty()) {
            Text(
                text = when (feature) {
                    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> stringResource(R.string.mod_no_vision_llms_detail)
                    AiRoutingFeature.DECISION_GATE -> stringResource(R.string.mod_no_decision_llms_detail)
                    else -> stringResource(R.string.mod_no_role_models_detail, feature.defaultRole.label)
                },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(label = stringResource(R.string.mod_open_models), onClick = onOpenModelsTab)
            }
        } else if (feature.supportsFallback) {
            Text(
                text = stringResource(
                    if (state.concurrencySettings.enableFallbackModel) R.string.mod_fallback_kept_note else R.string.mod_fallback_off_note,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}
