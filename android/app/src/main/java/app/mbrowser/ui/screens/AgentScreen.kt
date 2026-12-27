@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.isModelSelectableForFeature
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.SheetHeaderBar
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun AgentActionDialog(
    title: String,
    detail: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = stringResource(R.string.common_confirm),
) {
    val c = MBrowserColors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(
                text = detail,
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { MBrowserPrimaryButton(confirmLabel, onClick = onConfirm) },
        dismissButton = { MBrowserTextButton(stringResource(R.string.common_cancel), onClick = onDismiss) },
        shape = MBrowserTokens.SheetTopShape,
        containerColor = c.surface,
        titleContentColor = c.ink,
        textContentColor = c.inkSecondary,
    )
}

@Composable
fun AgentScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    var promptInput by remember(state.activeTab.incognito, state.activeProfileId) { mutableStateOf("") }
    var composerPanel by remember { mutableStateOf("") }
    var pickerTab by remember(state.activeTab.incognito, state.activeProfileId) {
        mutableStateOf<AttachmentPickerTab?>(null)
    }
    var showModelPickerModal by remember { mutableStateOf(false) }
    var historySearch by remember { mutableStateOf("") }
    var expandedPatchId by remember { mutableStateOf<String?>(null) }
    var pendingPatch by remember { mutableStateOf<AgentChatMessage?>(null) }
    var avatar by remember { mutableStateOf<AgentAttachment?>(null) }
    var previewImage by remember { mutableStateOf<AgentAttachment?>(null) }

    LaunchedEffect(state.agentDraftSeed) {
        state.agentDraftSeed?.let {
            promptInput = it
            viewModel.agent.consumeAgentDraftSeed()
        }
    }

    AgentScreenOverlays(
        state = state,
        viewModel = viewModel,
        pendingPatch = pendingPatch,
        onClearPendingPatch = { pendingPatch = null },
        avatar = avatar,
        onClearAvatar = { avatar = null },
        onSetAvatar = { avatar = it },
        previewImage = previewImage,
        onClearPreviewImage = { previewImage = null },
    )

    val offlineAgentSelected = LocalLlmEntry.isLocalRoutingId(state.agentSelectedModelId)
    val pluginsUi by viewModel.plugins.pluginsState.collectAsStateWithLifecycle()
    val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val localRev by viewModel.translation.localLlms.revision.collectAsStateWithLifecycle()
    val localLlms = remember(catalogRev, localRev) {
        viewModel.translation.localLlms.installedModels().filter { it.enabled }
    }
    val hostDomain = remember(state.activeTab.url, state.showNewTabHome) {
        if (state.showNewTabHome) ""
        else runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }
            .getOrDefault("")
            .ifBlank { state.activeTab.title }
    }
    val llmModels = remember(state.aiModels, pluginsUi.aiCatalog) {
        val virtual = app.mbrowser.viewmodel.PluginAiBridgeHelper.virtualModelConfigs(pluginsUi.aiCatalog)
        (state.aiModels + virtual)
            .filter { isModelSelectableForFeature(AiRoutingFeature.AGENT, it) }
            .sortedBy { it.priority }
    }
    val autoLabel = stringResource(R.string.fp_auto)
    val selectedModelLabel = remember(state.agentSelectedModelId, llmModels, localLlms, autoLabel) {
        val selId = state.agentSelectedModelId
        when {
            LocalLlmEntry.isLocalRoutingId(selId) -> localLlms.firstOrNull {
                it.routingId == selId || it.id == selId
            }?.displayName ?: OFFLINE_AGENT_LABEL
            selId != null -> llmModels.firstOrNull { it.id == selId }?.displayName ?: autoLabel
            else -> autoLabel
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.AGENT_SCREEN)
            .background(c.surface),
    ) {
        SheetHeaderBar(
            title = stringResource(if (state.showAgentHistory) R.string.ag_history_title else R.string.ag_role_assistant),
            onClose = onClose,
            extraActions = {
                ActiveAiPluginsBanner(
            installedPlugins = pluginsUi.installed,
            isIncognito = state.activeTab.incognito,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        if (state.showAgentHistory) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Back,
                        contentDescription = stringResource(R.string.ag_back_to_chat),
                        onClick = { viewModel.agent.closeAgentHistory() },
                    )
                } else if (!state.isAgentBusy) {
                    if (state.activeAgentConversation?.isPrivate == true && !state.isSavingPrivateConversation) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Archive,
                            contentDescription = stringResource(R.string.ag_keep_incognito_history),
                            onClick = viewModel.agent::savePrivateAgentConversation,
                        )
                    }
                    MBrowserIconButton(
                        icon = MBrowserIcons.History,
                        contentDescription = stringResource(R.string.ag_history_title),
                        onClick = { viewModel.agent.openAgentHistory() },
                        modifier = Modifier.testTag(MBrowserTestTags.AGENT_HISTORY_BUTTON),
                    )
                }
            },
        )

        ActiveAiPluginsBanner(
            installedPlugins = pluginsUi.installed,
            isIncognito = state.activeTab.incognito,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        if (state.showAgentHistory) {
            AgentHistoryPanel(
                state = state,
                viewModel = viewModel,
                historySearch = historySearch,
                onHistorySearchChange = { historySearch = it },
                onStartNewConversation = {
                    viewModel.agent.startNewAgentConversation()
                    promptInput = ""
                },
            )
        } else {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AgentMessagesPane(
                    state = state,
                    viewModel = viewModel,
                    hostDomain = hostDomain,
                    offlineAgentSelected = offlineAgentSelected,
                    expandedPatchId = expandedPatchId,
                    onTogglePatch = { expandedPatchId = it },
                    onPendingPatch = { pendingPatch = it },
                    onPreviewImage = { previewImage = it },
                    onPickAvatar = { avatar = it },
                    onNewChat = {
                        viewModel.agent.startNewAgentConversation()
                        promptInput = ""
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                if (!state.isAgentBusy) {
                    AgentComposerPanel(
                        state = state,
                        viewModel = viewModel,
                        promptInput = promptInput,
                        onPromptChange = { promptInput = it },
                        composerPanel = composerPanel,
                        onComposerPanelChange = { composerPanel = it },
                        selectedModelLabel = selectedModelLabel,
                        onOpenModelPicker = { showModelPickerModal = true },
                        onOpenPickerTab = { pickerTab = it },
                    )
                }
            }
        }
    }

    pickerTab?.let { tab ->
        val recentDownloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()
        val editFallbackTitle = stringResource(R.string.ag_editing_label)
        MBrowserAttachmentPickerSheet(
            title = stringResource(
                when (tab) {
                    AttachmentPickerTab.CAMERA, AttachmentPickerTab.GALLERY -> R.string.ag_attach_photos
                    AttachmentPickerTab.FILES -> R.string.ag_attach_files
                },
            ),
            allowMultiple = true,
            initialTab = if (tab == AttachmentPickerTab.FILES) AttachmentPickerTab.FILES else AttachmentPickerTab.GALLERY,
            allowGallery = true,
            allowFiles = true,
            allowCamera = true,
            allowCameraPhoto = true,
            allowCameraVideo = false,
            startInCamera = (tab == AttachmentPickerTab.CAMERA),
            mimeTypes = if (tab == AttachmentPickerTab.FILES) listOf("*/*") else listOf("image/*"),
            recentDownloads = recentDownloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            isIncognitoSession = state.activeTab.incognito,
            onCameraPrivacyChange = { updated ->
                if (!state.activeTab.incognito) viewModel.privacy.updateCameraPrivacy { updated }
            },
            privateAttachments = state.activeTab.incognito,
            onEditPhoto = { srcUri, memBytes, onResult ->
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: editFallbackTitle
                viewModel.docs.openLocalMedia(
                    LocalMediaSource(
                        title = editTitle,
                        uri = if (memBytes == null) srcUri else null,
                        bytes = memBytes,
                        openInEditMode = true,
                        onApplyEditedFile = { file ->
                            val outUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            onResult(outUri)
                        },
                    ),
                )
            },
            onConfirmItems = { items ->
                items.forEach { item ->
                    viewModel.agent.addAgentAttachmentFromUri(
                        uri = item.uri,
                        isImage = item.isImage,
                        uncompressed = item.uncompressed,
                        pickedBytes = item.memoryBytes,
                    )
                }
                pickerTab = null
            },
            onDismiss = { pickerTab = null },
        )
    }

    if (showModelPickerModal) {
        AgentModelPickerSheet(
            state = state,
            viewModel = viewModel,
            llmModels = llmModels,
            offlineAgentSelected = offlineAgentSelected,
            onDismiss = { showModelPickerModal = false },
        )
    }
}

@Composable
private fun AgentScreenOverlays(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    pendingPatch: AgentChatMessage?,
    onClearPendingPatch: () -> Unit,
    avatar: AgentAttachment?,
    onClearAvatar: () -> Unit,
    onSetAvatar: (AgentAttachment) -> Unit,
    previewImage: AgentAttachment?,
    onClearPreviewImage: () -> Unit,
) {
    pendingPatch?.let { message ->
        val patchDetail = buildString {
            message.patchPageUrl?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            message.domPatchCss?.takeIf { it.isNotBlank() }?.let { appendLine("CSS:\n$it") }
            message.domOpsJson?.takeIf { it.isNotBlank() }?.let { appendLine("DOM:\n$it") }
        }.trim()
        AgentActionDialog(
            title = stringResource(R.string.ag_confirm_apply_edit),
            detail = patchDetail,
            onDismiss = onClearPendingPatch,
            onConfirm = {
                onClearPendingPatch()
                viewModel.agent.applyOrUndoAgentPatch(message, remove = false)
            },
        )
    }
    avatar?.let { attachment ->
        AgentActionDialog(
            title = stringResource(R.string.ag_confirm_avatar_title),
            detail = stringResource(R.string.ag_confirm_avatar_sub),
            onDismiss = onClearAvatar,
            onConfirm = {
                onClearAvatar()
                viewModel.profiles.setProfileAvatar(attachment)
            },
        )
    }
    previewImage?.let { attachment ->
        MBrowserBottomSheet(
            title = attachment.filename,
            onDismiss = onClearPreviewImage,
            footer = {
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.ag_save_to_downloads),
                        icon = MBrowserIcons.Download,
                        onClick = {
                            viewModel.pointText.saveAgentImageToDownloads(attachment)
                            onClearPreviewImage()
                        },
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.ag_editor_ocr_btn),
                        icon = MBrowserIcons.TextScan,
                        onClick = {
                            onClearPreviewImage()
                            viewModel.docs.openAgentAttachment(attachment)
                        },
                    )
                    if (!state.activeTab.incognito) {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.ag_to_avatar_btn),
                            onClick = {
                                onClearPreviewImage()
                                onSetAvatar(attachment)
                            },
                        )
                    }
                }
            },
        ) {
            AttachmentImage(
                attachment = attachment,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp),
                size = 1440,
            )
        }
    }
}
