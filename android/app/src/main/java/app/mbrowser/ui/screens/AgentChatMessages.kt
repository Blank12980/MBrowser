package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.AgentLiveReply
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
internal fun AgentMessagesPane(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hostDomain: String,
    offlineAgentSelected: Boolean,
    expandedPatchId: String?,
    onTogglePatch: (String?) -> Unit,
    onPendingPatch: (AgentChatMessage) -> Unit,
    onPreviewImage: (AgentAttachment) -> Unit,
    onPickAvatar: (AgentAttachment) -> Unit,
    onNewChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val starterActions = if (offlineAgentSelected) {
        listOf(
            Triple(
                stringResource(R.string.screen_tabs),
                stringResource(R.string.ag_chip_tabs_prompt),
                "chat",
            ),
            Triple(
                stringResource(R.string.lib_tab_history),
                stringResource(R.string.ag_chip_history_prompt),
                "chat",
            ),
            Triple(
                stringResource(R.string.ag_chip_summarize_title),
                stringResource(R.string.ag_chip_summarize_prompt),
                "summarize",
            ),
        )
    } else {
        listOf(
            Triple(
                stringResource(R.string.ag_chip_factcheck_title),
                stringResource(R.string.ag_chip_factcheck_prompt),
                "fact_check",
            ),
            Triple(
                stringResource(R.string.ag_chip_rewrite_title),
                stringResource(R.string.ag_chip_rewrite_prompt),
                "modify_code",
            ),
            Triple(
                stringResource(R.string.ag_chip_sources_title),
                stringResource(R.string.ag_chip_sources_prompt),
                "search_sources",
            ),
        )
    }

    val listState = rememberLazyListState()
    val liveReply by viewModel.agentLiveReply.collectAsStateWithLifecycle()
    val live = liveReply?.takeIf { it.conversationId == state.activeAgentConversation?.id }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(state.activeAgentConversationId, state.agentMessages.size, state.isAgentBusy, imeBottom) {
        withFrameNanos { }
        val last = listState.layoutInfo.totalItemsCount - 1
        if (last >= 0) listState.scrollToItem(last)
    }
    LaunchedEffect(live?.text, live?.reasoning, live?.tools?.size, live?.sources?.size) {
        val layout = listState.layoutInfo
        val last = layout.visibleItemsInfo.lastOrNull()
        val isNearBottom = last != null &&
            last.index == layout.totalItemsCount - 1 &&
            last.offset + last.size <= layout.viewportEndOffset + 160
        if (isNearBottom && !listState.isScrollInProgress) {
            listState.scrollBy(160f)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            AgentSourcesBanner(
                state = state,
                viewModel = viewModel,
                hostDomain = hostDomain,
            )
        }

        if (state.agentMessages.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Agent,
                    title = stringResource(R.string.ag_empty_title),
                    detail = stringResource(
                        if (hostDomain.isNotBlank()) R.string.ag_empty_page_sub else R.string.ag_empty_sub,
                    ),
                )
                if (hostDomain.isNotBlank() && state.agentUsePageContext) {
                    val quickPrompt = stringResource(R.string.ag_quick_summarize_prompt)
                    MBrowserActionsRow(modifier = Modifier.padding(top = 4.dp)) {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.ag_quick_summarize_btn),
                            onClick = {
                                viewModel.agent.runAgentTask(
                                    quickPrompt,
                                    explicitMode = "summarize",
                                )
                            },
                        )
                    }
                }
            }
            if (hostDomain.isNotBlank() && state.agentUsePageContext) {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(starterActions) { (title, prompt, mode) ->
                    RuleListRow(
                        title = title,
                        detail = prompt,
                        leadingIcon = MBrowserIcons.Next,
                        onClick = { viewModel.agent.runAgentTask(prompt, explicitMode = mode) },
                    )
                }
            }
        } else {
            items(state.agentMessages, key = { it.id }) { msg ->
                if (msg.isUser) {
                    UserChatBubble(msg = msg, viewModel = viewModel, onPreviewImage = onPreviewImage)
                } else {
                    AssistantChatMessageBlock(
                        msg = msg,
                        state = state,
                        viewModel = viewModel,
                        expandedPatchId = expandedPatchId,
                        onTogglePatch = onTogglePatch,
                        onPendingPatch = onPendingPatch,
                        onPreviewImage = onPreviewImage,
                        onPickAvatar = onPickAvatar,
                        onNewChat = onNewChat,
                    )
                }
            }
        }

        if (live != null) {
            item(key = "agent-live") {
                AgentLiveReplyItem(live = live, viewModel = viewModel)
            }
        }

        state.agentLastError?.takeIf { !state.isAgentBusy }?.let { err ->
            item {
                StatusBox(
                    title = stringResource(R.string.ag_request_failed),
                    detail = err,
                    tone = SemanticTone.ERROR,
                )
                if (state.agentMessages.any { it.isUser }) {
                    MBrowserActionsRow {
                        MBrowserPrimaryButton(
                            label = stringResource(R.string.common_retry),
                            onClick = viewModel.agent::retryAgentTask,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentSourcesBanner(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hostDomain: String,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (hostDomain.isNotBlank()) {
            if (state.agentUsePageContext) {
                RuleListRow(
                    title = stringResource(R.string.ag_ctx_page),
                    detail = hostDomain,
                    showChevron = false,
                    trailing = {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = stringResource(R.string.ag_ctx_remove_page),
                            onClick = { viewModel.agent.setAgentUsePageContext(false) },
                        )
                    },
                )
            } else {
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserTextButton(
                        label = stringResource(R.string.ag_ctx_add_page),
                        onClick = { viewModel.agent.setAgentUsePageContext(true) },
                    )
                }
            }
        }
        state.pendingQuote?.let { q ->
            RuleListRow(
                title = stringResource(R.string.ag_ctx_quote),
                detail = q.text,
                showChevron = false,
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = stringResource(R.string.ag_ctx_remove_quote),
                        onClick = { viewModel.agent.clearPendingAgentContext() },
                    )
                },
            )
        }
        state.pendingAttachment?.let { att ->
            RuleListRow(
                title = stringResource(R.string.ag_ctx_attachment),
                detail = "${att.filename} · ${formatAttachmentBytes(att.sizeBytes)}",
                showChevron = false,
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = stringResource(R.string.ag_ctx_remove_attachment),
                        onClick = { viewModel.agent.clearPendingAgentContext() },
                    )
                },
            )
        }
        val hasPageSource = hostDomain.isNotBlank() && state.agentUsePageContext
        val hasSelectedSources = hasPageSource || state.pendingQuote != null || state.pendingAttachment != null
        val offlineSelected = state.agentSelectedModelId == app.mbrowser.engine.agent.OFFLINE_AGENT_ID
        if (hasSelectedSources) {
            Text(
                text = stringResource(if (offlineSelected) R.string.ag_notice_local else R.string.ag_notice_cloud),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun UserChatBubble(
    msg: AgentChatMessage,
    viewModel: MBrowserViewModel,
    onPreviewImage: (AgentAttachment) -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp)
            .clip(MBrowserTokens.ControlShape)
            .background(c.surfaceQuiet)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        msg.quote?.let { q ->
            Text(
                text = "«${q.text}» · ${q.pageTitle}",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
        val msgAttachments = msg.attachments.ifEmpty { listOfNotNull(msg.attachment) }
        if (msgAttachments.isNotEmpty()) {
            ChatAttachmentsBlock(msgAttachments) { attachment ->
                if (attachment.isImage) onPreviewImage(attachment)
                else viewModel.docs.openAgentAttachment(attachment)
            }
        }
        Text(
            text = msg.text,
            style = MaterialTheme.typography.bodyMedium,
            color = c.ink,
        )
    }
}

@Composable
private fun AssistantChatMessageBlock(
    msg: AgentChatMessage,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    expandedPatchId: String?,
    onTogglePatch: (String?) -> Unit,
    onPendingPatch: (AgentChatMessage) -> Unit,
    onPreviewImage: (AgentAttachment) -> Unit,
    onPickAvatar: (AgentAttachment) -> Unit,
    onNewChat: () -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MBrowserMark(Modifier.size(28.dp))
            Text(stringResource(R.string.ag_role_assistant), style = MaterialTheme.typography.titleMedium, color = c.ink)
        }
        AgentRunDetails(msg.reasoningText, msg.reasoningTokens, msg.toolEvents)
        if (msg.text.isNotBlank()) {
            SelectionContainer { MarkdownContent(msg.text) }
        }
        if (msg.attachments.isNotEmpty()) {
            ChatAttachmentsBlock(msg.attachments) { attachment ->
                if (attachment.isImage) onPreviewImage(attachment)
                else viewModel.docs.openAgentAttachment(attachment)
            }
            val firstImg = msg.attachments.firstOrNull { it.isImage }
            if (firstImg != null && !state.activeTab.incognito) {
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserTextButton(
                        label = stringResource(R.string.ag_save_to_downloads),
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.pointText.saveAgentImageToDownloads(firstImg) },
                    )
                    MBrowserTextButton(label = stringResource(R.string.ag_set_profile_avatar), onClick = { onPickAvatar(firstImg) })
                }
            }
        }
        if (msg.sources.isNotEmpty()) {
            MBrowserRuleList {
                msg.sources.forEach { src ->
                    RuleListRow(
                        title = src.title,
                        detail = src.url,
                        leadingIcon = MBrowserIcons.Globe,
                        onClick = { viewModel.tabs.navigateToInput(src.url) },
                    )
                }
            }
        }
        val domPatchPreview = listOfNotNull(
            msg.domPatchBanner,
            msg.domPatchCss,
            msg.domOpsJson,
            msg.domPatchJs,
        ).joinToString("\n")
        if (domPatchPreview.isNotBlank()) {
            val expanded = expandedPatchId == msg.id
            MBrowserControlledDisclosure(
                title = stringResource(R.string.ag_proposed_page_edit),
                expanded = expanded,
                onToggle = { onTogglePatch(if (expanded) null else msg.id) },
            ) {
                Text(text = domPatchPreview, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                MBrowserSecondaryButton(
                    label = stringResource(if (msg.domPatchApplied) R.string.ag_revert_edit else R.string.ag_apply_to_page),
                    onClick = {
                        if (msg.domPatchApplied) viewModel.agent.applyOrUndoAgentPatch(msg, remove = true)
                        else onPendingPatch(msg)
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.ag_new_chat), onClick = onNewChat)
            }
        }
    }
}

@Composable
private fun AgentLiveReplyItem(
    live: AgentLiveReply,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    var nowMs by remember(live.startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live.startedAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(250L)
        }
    }
    val elapsedSec = String.format(
        LocalLocale.current.platformLocale,
        stringResource(R.string.ag_elapsed_s),
        ((nowMs - live.startedAtMs).coerceAtLeast(0L)) / 1000f,
    )
    val liveMetrics = listOfNotNull(
        elapsedSec,
        live.ttftMs?.let { stringResource(R.string.ag_first_token_ms, it.toInt()) },
        if (live.inputTokens != null || live.outputTokens != null) {
            stringResource(R.string.ag_tokens_io, live.inputTokens ?: 0, live.outputTokens ?: 0)
        } else null,
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MBrowserMark(Modifier.size(28.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = listOf(live.phase, live.model).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = liveMetrics,
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                )
            }
        }
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            color = c.accent,
            trackColor = c.surfaceQuiet,
        )
        AgentRunDetails(
            reasoning = live.reasoning,
            tokens = live.reasoningTokens,
            tools = live.tools,
            isLive = true,
            hasAnswerText = live.text.isNotBlank(),
        )
        if (live.text.isNotEmpty()) {
            SelectionContainer { MarkdownContent(live.text) }
        }
        if (live.sources.isNotEmpty()) {
            MBrowserRuleList {
                live.sources.forEach { src ->
                    RuleListRow(
                        title = src.title,
                        detail = src.url,
                        leadingIcon = MBrowserIcons.Globe,
                        onClick = { viewModel.tabs.navigateToInput(src.url) },
                    )
                }
            }
        }
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.common_stop),
                icon = MBrowserIcons.Stop,
                onClick = viewModel.agent::abortAgentTask,
            )
        }
    }
}
