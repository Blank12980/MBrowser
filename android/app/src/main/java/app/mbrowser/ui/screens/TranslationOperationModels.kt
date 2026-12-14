@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.engine.translation.ModelPackageCategory
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TranslationOperationModelsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    selectedMode: TranslationMode? = null,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val store = viewModel.translation.translationModels
    val packages = remember(store) {
        store.packages.filter {
            it.category != ModelPackageCategory.OFFLINE_AGENT && it.category != ModelPackageCategory.LOCAL_LLM
        }
    }
    val catalogRevision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    var installedIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(store, catalogRevision) {
        try {
            installedIds = withContext(Dispatchers.IO) {
                packages.filter(store::installed).mapTo(mutableSetOf()) { it.id }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            installedIds = emptySet()
        }
    }

    var editingOperation by remember { mutableStateOf<TranslationOperationKind?>(null) }

    MBrowserRuleList {
        val operations = if (state.translationSettings.offlineOnly) {
            TranslationOperationKind.entries.filterNot {
                it == TranslationOperationKind.IMAGE_OVERLAY_VISION ||
                    it == TranslationOperationKind.IMAGE_REDRAW ||
                    it == TranslationOperationKind.DECISION_GATE
            }
        } else {
            TranslationOperationKind.entries
        }
        operations.forEachIndexed { idx, op ->
            val summary = translationOperationSummary(
                operation = op,
                state = state,
                packages = packages,
                installedIds = installedIds,
                canResolveAi = { viewModel.aiModels.resolveModelRuntime(it) != null },
            )
            val isActive = isTranslationOperationActiveForMode(op, selectedMode, state.translationSettings)
            RuleListRow(
                title = stringResource(op.titleRes),
                detail = summary,
                leadingIcon = op.icon,
                active = isActive,
                showBottomDivider = idx < operations.lastIndex,
                onClick = { editingOperation = op },
            )
        }
    }

    editingOperation?.let { op ->
        TranslationOperationModelPickerSheet(
            operation = op,
            state = state,
            viewModel = viewModel,
            packages = packages,
            installedIds = installedIds,
            onSwitchOperation = { editingOperation = it },
            onDismiss = { editingOperation = null },
            onOpenAiModels = {
                editingOperation = null
                onOpenAiModels()
            },
            onOpenModelCatalog = {
                editingOperation = null
                onOpenModelCatalog()
            },
            onOpenOcrSettings = {
                editingOperation = null
                viewModel.profiles.openOcrSettings()
            },
        )
    }
}

@Composable
internal fun AiFeatureModelPickerList(
    feature: AiRoutingFeature,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onSelected: () -> Unit,
    onOpenAiModels: () -> Unit,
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
    val autoPrimary = autoResolution.primary
    val autoSubtitle = when {
        feature == AiRoutingFeature.DECISION_GATE && autoPrimary == null ->
            stringResource(R.string.mod_auto_heuristic_now)
        autoPrimary != null ->
            stringResource(R.string.mod_auto_model_now, autoPrimary.displayName, autoPrimary.modelId)
        else ->
            stringResource(R.string.tr_route_role_priority, feature.defaultRole.label)
    }
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = stringResource(R.string.prompt_selected),
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserRuleList {
        RuleListRow(
            title = stringResource(R.string.mod_auto_default),
            detail = autoSubtitle,
            active = configuredId == null,
            showBottomDivider = selectable.isNotEmpty(),
            showChevron = false,
            onClick = {
                viewModel.aiModels.setAiFeatureRoute(feature, null)
                onSelected()
            },
            trailing = if (configuredId == null) checkTrailing else null,
        )
        selectable.forEachIndexed { idx, model ->
            val selected = configuredId == model.id
            val provName = viewModel.aiModels.resolveModelRuntime(model)?.provider?.name
            val priorityLabel = stringResource(
                if (model.priority == 1) R.string.tr_route_primary else R.string.tr_route_fallback,
            )
            val detail = buildString {
                append(model.modelId)
                append(" · ")
                append(priorityLabel)
                if (feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION && model.supportsVision) {
                    append(" · Vision")
                }
                if (!provName.isNullOrBlank()) {
                    append(" · ")
                    append(provName)
                }
            }
            RuleListRow(
                title = model.displayName,
                detail = detail,
                active = selected,
                showBottomDivider = idx < selectable.lastIndex,
                showChevron = false,
                onClick = {
                    viewModel.aiModels.setAiFeatureRoute(feature, model.id)
                    onSelected()
                },
                trailing = if (selected) checkTrailing else null,
            )
        }
    }
    if (selectable.isEmpty()) {
        Text(
            text = when (feature) {
                AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> stringResource(R.string.tr_no_vision_llm)
                AiRoutingFeature.DECISION_GATE -> stringResource(R.string.tr_no_decision_llm)
                else -> stringResource(R.string.tr_no_role_models, feature.defaultRole.label)
            },
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
        MBrowserSecondaryButton(label = stringResource(R.string.tr_configure_ai_models), onClick = onOpenAiModels)
    }
}

@Composable
internal fun MarianPackPickerList(
    packs: List<TranslationModelPackage>,
    installedIds: Set<String>,
    selectedId: String,
    includeFollowText: Boolean,
    followTextDetail: String = "",
    onSelect: (String) -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = stringResource(R.string.prompt_selected),
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserRuleList {
            if (includeFollowText) {
                RuleListRow(
                    title = stringResource(R.string.tr_same_as_text),
                    detail = followTextDetail,
                    active = selectedId.isBlank(),
                    showBottomDivider = packs.isNotEmpty(),
                    showChevron = false,
                    onClick = { onSelect("") },
                    trailing = if (selectedId.isBlank()) checkTrailing else null,
                )
            }
            packs.forEachIndexed { idx, pack ->
                val selected = selectedId == pack.id
                val installed = pack.id in installedIds
                val statusTag = stringResource(
                    if (installed) R.string.tr_installed_f else R.string.tr_not_downloaded_f,
                )
                RuleListRow(
                    title = pack.displayTitle,
                    detail = "$statusTag (${formatFileSizeRu(pack.bytes)})",
                    active = selected,
                    showBottomDivider = idx < packs.lastIndex,
                    showChevron = false,
                    onClick = { onSelect(pack.id) },
                    trailing = if (selected) checkTrailing else null,
                )
            }
        }
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton(label = stringResource(R.string.tr_offline_catalog_btn), onClick = onOpenModelCatalog)
        }
    }
}
