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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiRoutingFeature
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
                text = "История текущей приватной сессии.",
                style = MaterialTheme.typography.bodySmall,
                color = c.privateInk,
            )
        }
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserPrimaryButton(
                label = "Новый чат",
                icon = MBrowserIcons.Plus,
                onClick = onStartNewConversation,
                modifier = Modifier.testTag(MBrowserTestTags.AGENT_NEW_CHAT_BUTTON),
            )
        }
        if (state.currentSessionConversations.isNotEmpty()) {
            MBrowserTextField(
                label = "Поиск по чатам",
                value = historySearch,
                onValueChange = onHistorySearchChange,
                placeholder = "Название или сайт",
            )
        }
        if (filtered.isEmpty()) {
            EmptyStateView(
                icon = MBrowserIcons.History,
                title = if (state.currentSessionConversations.isEmpty()) "История пока пуста" else "Совпадений нет",
                detail = if (state.currentSessionConversations.isEmpty()) {
                    "Отправьте первое сообщение, чтобы начать беседу."
                } else {
                    "Попробуйте изменить поисковый запрос."
                },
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
    val offlineInstalled = remember(revision) { viewModel.translation.isOfflineAgentInstalled() }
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
    MBrowserBottomSheet(
        title = "Модель",
        onDismiss = onDismiss,
    ) {
        MBrowserRuleList {
            RuleListRow(
                title = "Автовыбор",
                detail = autoAgentResolution.primary?.let {
                    if (autoAgentResolution.usingExplicitRoute) "По маршрутизации: ${it.displayName}"
                    else "По умолчанию: ${it.displayName}"
                } ?: "По настройкам ассистента",
                active = state.agentSelectedModelId == null,
                showBottomDivider = true,
                showChevron = false,
                onClick = {
                    viewModel.agent.setAgentSelectedModel(null)
                    onDismiss()
                },
                trailing = if (state.agentSelectedModelId == null) {
                    { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                } else null,
            )
            RuleListRow(
                title = OFFLINE_AGENT_LABEL,
                detail = if (offlineInstalled) "Работает без облачного провайдера" else "Скачать веса · 580 МБ",
                active = offlineAgentSelected,
                showBottomDivider = llmModels.isNotEmpty(),
                showChevron = !offlineInstalled,
                onClick = {
                    onDismiss()
                    if (offlineInstalled) viewModel.agent.setAgentSelectedModel(OFFLINE_AGENT_ID)
                    else viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
                },
                trailing = if (offlineAgentSelected) {
                    { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                } else null,
            )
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
                        { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            }
        }
        if (llmModels.isEmpty()) {
            Text(
                text = "Пользовательские LLM модели пока не добавлены.",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}
