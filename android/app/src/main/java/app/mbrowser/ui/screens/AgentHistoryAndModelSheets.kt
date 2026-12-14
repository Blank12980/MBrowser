package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun AgentHistoryPanel(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    historySearch: String,
    onHistorySearchChange: (String) -> Unit,
    onStartNewConversation: () -> Unit,
) {
    val c = MBrowserColors
    val dateFormat = remember { SimpleDateFormat("dd.MM · HH:mm", Locale.US) }
    val filtered = remember(state.currentSessionConversations, historySearch) {
        val q = historySearch.trim().lowercase()
        state.currentSessionConversations
            .sortedByDescending { it.updatedAtMs }
            .filter {
                q.isEmpty() ||
                    it.title.lowercase().contains(q) ||
                    it.sourceDomain.lowercase().contains(q)
            }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (state.activeTab.incognito) {
            Text(
                text = stringResource(R.string.ag_incognito_session_history),
                style = MaterialTheme.typography.bodySmall,
                color = c.privateInk,
            )
        }
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserPrimaryButton(
                label = stringResource(R.string.ag_new_chat),
                icon = MBrowserIcons.Plus,
                onClick = onStartNewConversation,
                modifier = Modifier.testTag(MBrowserTestTags.AGENT_NEW_CHAT_BUTTON),
            )
        }
        if (state.currentSessionConversations.isNotEmpty()) {
            MBrowserTextField(
                label = stringResource(R.string.ag_search_chats_label),
                value = historySearch,
                onValueChange = onHistorySearchChange,
                placeholder = stringResource(R.string.ag_search_chats_hint),
            )
        }
        if (filtered.isEmpty()) {
            EmptyStateView(
                icon = MBrowserIcons.History,
                title = stringResource(
                    if (state.currentSessionConversations.isEmpty()) R.string.ag_history_empty else R.string.bm_no_matches,
                ),
                detail = stringResource(
                    if (state.currentSessionConversations.isEmpty()) R.string.ag_history_empty_sub else R.string.ag_history_no_matches_sub,
                ),
            )
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(filtered, key = { it.id }) { conv ->
                    RuleListRow(
                        title = conv.title,
                        detail = listOfNotNull(
                            conv.sourceDomain.takeIf { it.isNotBlank() },
                            dateFormat.format(Date(conv.updatedAtMs)),
                        ).joinToString(" · "),
                        leadingIcon = MBrowserIcons.Agent,
                        active = conv.id == state.activeAgentConversationId,
                        onClick = { viewModel.agent.selectAgentConversation(conv.id) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun AgentModelPickerSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    llmModels: List<AiModelConfig>,
    offlineAgentSelected: Boolean,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val revision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val localRevision by viewModel.translation.localLlms.revision.collectAsStateWithLifecycle()
    val localModels = remember(revision, localRevision) {
        viewModel.translation.localLlms.installedModels().filter { it.enabled }
    }
    val offlineInstalled = localModels.isNotEmpty() || remember(revision) { viewModel.translation.isOfflineAgentInstalled() }
    val autoAgentResolution = remember(
        state.aiModels,
        state.aiFeatureRouting,
        state.concurrencySettings.enableFallbackModel,
    ) {
        resolveFeatureModelConfigs(
            feature = AiRoutingFeature.AGENT,
            models = state.aiModels,
            routing = state.aiFeatureRouting,
            enableFallbackModel = state.concurrencySettings.enableFallbackModel,
        ) { viewModel.aiModels.resolveModelRuntime(it) != null }
    }
    val autoRouteId = state.aiFeatureRouting[AiRoutingFeature.AGENT.wire]
    val autoLocalName = if (LocalLlmEntry.isLocalRoutingId(autoRouteId)) {
        localModels.firstOrNull { it.routingId == autoRouteId || it.id == autoRouteId }?.displayName
    } else null
    val selectedDesc = stringResource(R.string.prompt_selected)
    MBrowserBottomSheet(
        title = stringResource(R.string.ag_model_label),
        onDismiss = onDismiss,
    ) {
        MBrowserRuleList {
            RuleListRow(
                title = stringResource(R.string.ag_model_auto_choice),
                detail = autoLocalName?.let { stringResource(R.string.ag_route_local_fmt, it) }
                    ?: autoAgentResolution.primary?.let {
                        stringResource(
                            if (autoAgentResolution.usingExplicitRoute) R.string.ag_route_cloud_fmt else R.string.ag_default_model_fmt,
                            it.displayName,
                        )
                    } ?: stringResource(R.string.ag_by_assistant_settings),
                active = state.agentSelectedModelId == null,
                showBottomDivider = true,
                showChevron = false,
                onClick = {
                    viewModel.agent.setAgentSelectedModel(null)
                    onDismiss()
                },
                trailing = if (state.agentSelectedModelId == null) {
                    { Icon(MBrowserIcons.Check, contentDescription = selectedDesc, tint = c.accent, modifier = Modifier.size(20.dp)) }
                } else null,
            )
            if (localModels.isEmpty()) {
                RuleListRow(
                    title = OFFLINE_AGENT_LABEL,
                    detail = stringResource(if (offlineInstalled) R.string.ag_offline_sub_ready else R.string.ag_offline_sub_download),
                    active = offlineAgentSelected,
                    showBottomDivider = llmModels.isNotEmpty(),
                    showChevron = !offlineInstalled,
                    onClick = {
                        onDismiss()
                        if (offlineInstalled) viewModel.agent.setAgentSelectedModel(OFFLINE_AGENT_ID)
                        else viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
                    },
                    trailing = if (offlineAgentSelected) {
                        { Icon(MBrowserIcons.Check, contentDescription = selectedDesc, tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            } else {
                localModels.forEachIndexed { idx, local ->
                    val isSel = state.agentSelectedModelId == local.routingId || state.agentSelectedModelId == local.id
                    RuleListRow(
                        title = local.displayName,
                        detail = stringResource(R.string.ag_local_llm_spec, formatFileSizeRu(local.sizeBytes), local.config.ctxSize),
                        active = isSel,
                        showBottomDivider = llmModels.isNotEmpty() || idx < localModels.lastIndex,
                        showChevron = false,
                        onClick = {
                            viewModel.agent.setAgentSelectedModel(local.routingId)
                            onDismiss()
                        },
                        trailing = if (isSel) {
                            {
                                Icon(
                                    MBrowserIcons.Check,
                                    contentDescription = selectedDesc,
                                    tint = c.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else null,
                    )
                }
            }
            llmModels.forEachIndexed { idx, m ->
                val isSel = state.agentSelectedModelId == m.id
                RuleListRow(
                    title = m.displayName,
                    detail = m.modelId,
                    active = isSel,
                    showBottomDivider = idx < llmModels.lastIndex,
                    showChevron = false,
                    onClick = {
                        viewModel.agent.setAgentSelectedModel(m.id)
                        onDismiss()
                    },
                    trailing = if (isSel) {
                        { Icon(MBrowserIcons.Check, contentDescription = selectedDesc, tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            }
        }
        if (llmModels.isEmpty()) {
            Text(
                text = stringResource(R.string.ag_no_custom_llm),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}
