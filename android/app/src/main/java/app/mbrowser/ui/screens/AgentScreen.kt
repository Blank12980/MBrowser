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
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AiRoutingFeature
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
    confirmLabel: String = "Подтвердить",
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
        dismissButton = { MBrowserTextButton("Отмена", onClick = onDismiss) },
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

    val offlineAgentSelected = state.agentSelectedModelId == OFFLINE_AGENT_ID
    val hostDomain = remember(state.activeTab.url, state.showNewTabHome) {
        if (state.showNewTabHome) ""
        else runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }
            .getOrDefault("")
            .ifBlank { state.activeTab.title }
    }
    val llmModels = remember(state.aiModels) {
        state.aiModels
            .filter { isModelSelectableForFeature(AiRoutingFeature.AGENT, it) }
            .sortedBy { it.priority }
    }
    val selectedModelLabel = remember(state.agentSelectedModelId, llmModels) {
        if (offlineAgentSelected) OFFLINE_AGENT_LABEL
        else state.agentSelectedModelId
            ?.let { id -> llmModels.firstOrNull { it.id == id }?.displayName }
            ?: "Авто"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.AGENT_SCREEN)
            .background(c.surface),
    ) {
        SheetHeaderBar(
            title = if (state.showAgentHistory) "История чатов" else "Ассистент",
            onClose = onClose,
            extraActions = {
                if (state.showAgentHistory) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Back,
                        contentDescription = "Назад к чату",
                        onClick = { viewModel.agent.closeAgentHistory() },
                    )
                } else if (!state.isAgentBusy) {
                    if (state.activeAgentConversation?.isPrivate == true && !state.isSavingPrivateConversation) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Archive,
                            contentDescription = "Сохранить копию в обычной истории",
                            onClick = viewModel.agent::savePrivateAgentConversation,
                        )
                    }
                    MBrowserIconButton(
                        icon = MBrowserIcons.History,
                        contentDescription = "История чатов",
                        onClick = { viewModel.agent.openAgentHistory() },
                        modifier = Modifier.testTag(MBrowserTestTags.AGENT_HISTORY_BUTTON),
                    )
                }
            },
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
        MBrowserAttachmentPickerSheet(
            title = when (tab) {
                AttachmentPickerTab.CAMERA, AttachmentPickerTab.GALLERY -> "Прикрепить фото"
                AttachmentPickerTab.FILES -> "Прикрепить файлы"
            },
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
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Редактирование"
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
            message.domPatchCss?.takeIf { it.isNotBlank() }?.let { appendLine("CSS: ${it.take(240)}") }
            message.domOpsJson?.takeIf { it.isNotBlank() }?.let { appendLine("DOM: ${it.take(240)}") }
            message.domPatchJs?.takeIf { it.isNotBlank() }?.let { appendLine("JS: ${it.take(240)}") }
        }.trim()
        AgentActionDialog(
            title = "Применить правку страницы?",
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
            title = "Заменить аватар профиля?",
            detail = "Будет использовано изображение из ответа ассистента.",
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
                        label = "Сохранить в загрузки",
                        icon = MBrowserIcons.Download,
                        onClick = {
                            viewModel.pointText.saveAgentImageToDownloads(attachment)
                            onClearPreviewImage()
                        },
                    )
                    MBrowserSecondaryButton(
                        label = "Редактор / OCR",
                        icon = MBrowserIcons.TextScan,
                        onClick = {
                            onClearPreviewImage()
                            viewModel.docs.openAgentAttachment(attachment)
                        },
                    )
                    if (!state.activeTab.incognito) {
                        MBrowserSecondaryButton(
                            label = "На аватар",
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
