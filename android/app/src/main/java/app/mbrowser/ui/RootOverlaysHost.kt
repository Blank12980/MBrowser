package app.mbrowser.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.ui.screens.AgentActionDialog
import app.mbrowser.ui.screens.AgentScreen
import app.mbrowser.ui.screens.AiLogOptionsSheet
import app.mbrowser.ui.screens.AttachmentPickerTab
import app.mbrowser.ui.screens.AudioTranscriptDialog
import app.mbrowser.ui.screens.BrowserMenuModalSheet
import app.mbrowser.ui.screens.CameraCaptureMode
import app.mbrowser.ui.screens.DubbingSheet
import app.mbrowser.ui.screens.CleanLinkPreviewDialog
import app.mbrowser.ui.screens.LocalDocumentScreen
import app.mbrowser.ui.screens.MBrowserAttachmentPickerSheet
import app.mbrowser.ui.screens.OcrSettingsSheet
import app.mbrowser.ui.screens.PhotoEditorScreen
import app.mbrowser.ui.screens.rememberOcrDownloadController
import app.mbrowser.ui.screens.PointImageDialog
import app.mbrowser.ui.screens.PointLinkDialog
import app.mbrowser.ui.screens.PointTextDialog
import app.mbrowser.ui.screens.ProxyCurrentSiteDialog
import app.mbrowser.ui.screens.ReaderSettingsDialog
import app.mbrowser.ui.screens.SiteInfoDialog
import app.mbrowser.ui.screens.TransferProgress
import app.mbrowser.ui.screens.TranslatorSheetDialog
import app.mbrowser.ui.screens.WebPromptHost
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserBanner
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserModalSheet
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.ArchiveProgress
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoSession

@Composable
internal fun RootOverlaysHost(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    showMenuSheet: MutableState<Boolean>,
    showProxySiteDialog: MutableState<Boolean>,
    showTranslatorSheet: MutableState<Boolean>,
    showSiteInfoSheet: MutableState<Boolean>,
    showReaderSettings: MutableState<Boolean>,
    showAiLogOptionsSheet: MutableState<Boolean>,
) {
    val context = LocalContext.current
    val ocrDownloadController = rememberOcrDownloadController(
        ocrManager = viewModel.ocrManager,
        resolveProxy = viewModel.privacy::resolveOcrJavaProxy,
    )

    BrowserMenuHost(
        visible = showMenuSheet,
        state = state,
        viewModel = viewModel,
        onOpenProxyCurrentSite = { showMenuSheet.value = false; showProxySiteDialog.value = true },
        onOpenTranslator = { showMenuSheet.value = false; showTranslatorSheet.value = true },
        onOpenSiteInfo = { showMenuSheet.value = false; showSiteInfoSheet.value = true },
        onOpenReaderSettings = { showMenuSheet.value = false; showReaderSettings.value = true },
    )

    if (state.showAgentSheet) {
        MBrowserModalSheet(
            onDismiss = viewModel.agent::closeAgentSheet,
            overlayKeyboard = state.customization.keyboardOverlaysContent,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .fillMaxHeight(0.92f)
                    .then(if (state.customization.keyboardOverlaysContent) Modifier else Modifier.imePadding())
                    .navBarBottomUnlessIme(state.customization.keyboardOverlaysContent),
            ) {
                AgentScreen(
                    state = state,
                    viewModel = viewModel,
                    onClose = { viewModel.agent.closeAgentSheet() },
                )
            }
        }
    }

    state.localDocument?.let { document ->
        LocalDocumentScreen(
            source = document,
            overlayKeyboard = state.customization.keyboardOverlaysContent,
            state = state,
            viewModel = viewModel,
            onClose = viewModel.docs::closeLocalDocument,
        )
    }

    state.localMedia?.let { media ->
        PhotoEditorScreen(
            source = media,
            ocrManager = viewModel.ocrManager,
            ocrSettings = state.ocrSettings,
            ocrProxy = viewModel.privacy::resolveOcrJavaProxy,
            visionFallback = remember(
                state.aiModels,
                state.aiProviders,
                state.aiApiKeys,
                state.aiFeatureRouting,
                state.proxyProfiles,
                state.globalProxyId,
                state.proxyKillSwitch,
            ) {
                viewModel.aiModels.resolveOcrVisionFallback()
            },
            onSaveToGalleryAndDownloads = viewModel.docs::saveEditedPhotoBytesToGalleryAndDownloads,
            onTranslateSnippet = viewModel.translation::translateSnippetQuick,
            onTranslateImage = viewModel.translation::translatePhoto,
            translationUsesGoogle = state.translationSettings.engine(true) == TranslationEngineKind.ML_KIT,
            onAskAi = viewModel.pointText::openAgentWithSnippet,
            onOpenOcrSettings = viewModel.profiles::openOcrSettings,
            onNotify = viewModel.diagnostics::notifyStatus,
            onClose = viewModel.docs::closeLocalMedia,
            isIncognito = state.activeTab.incognito,
        )
    }

    if (state.showOcrSettingsSheet) {
        OcrSettingsSheet(
            settings = state.ocrSettings,
            ocrManager = viewModel.ocrManager,
            downloadController = ocrDownloadController,
            hasVisionFallback = remember(
                state.aiModels,
                state.aiProviders,
                state.aiApiKeys,
                state.aiFeatureRouting,
                state.proxyProfiles,
                state.globalProxyId,
                state.proxyKillSwitch,
            ) {
                viewModel.aiModels.resolveOcrVisionFallback() != null
            },
            onUpdate = viewModel.profiles::updateOcrSettings,
            onDismiss = viewModel.profiles::closeOcrSettings,
        )
    }

    state.agentConfirmation?.let { request ->
        AgentActionDialog(
            title = request.title,
            detail = request.detail,
            onDismiss = { viewModel.agent.decideAgentAction(request.id, false) },
            onConfirm = { viewModel.agent.decideAgentAction(request.id, true) },
        )
    }

    if (showProxySiteDialog.value) {
        ProxyCurrentSiteDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showProxySiteDialog.value = false },
        )
    }

    if (showTranslatorSheet.value) {
        TranslatorSheetDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showTranslatorSheet.value = false },
            onOpenTranslationSettings = {
                showTranslatorSheet.value = false
                viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
            },
            onOpenModelCatalog = {
                showTranslatorSheet.value = false
                viewModel.downloads.openModelCatalogFromNotification()
            },
            onOpenAiModels = {
                showTranslatorSheet.value = false
                viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
            },
        )
    }

    if (showSiteInfoSheet.value) {
        SiteInfoDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showSiteInfoSheet.value = false },
            onOpenProxyCurrentSite = { showSiteInfoSheet.value = false; showProxySiteDialog.value = true },
        )
    }

    if (showReaderSettings.value) {
        ReaderSettingsDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showReaderSettings.value = false },
        )
    }

    if (showAiLogOptionsSheet.value) {
        AiLogOptionsSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAiLogOptionsSheet.value = false },
        )
    }

    state.pointImageContext?.let { ctx ->
        PointImageDialog(contextState = ctx, viewModel = viewModel)
    }
    state.pointLinkContext?.let { link ->
        PointLinkDialog(contextState = link, viewModel = viewModel, state = state)
    }
    state.pointTextState?.let { txt ->
        PointTextDialog(textState = txt, viewModel = viewModel)
    }
    state.cleanLinkPreview?.let { preview ->
        CleanLinkPreviewDialog(preview = preview, viewModel = viewModel)
    }
    DubbingSheet(state, viewModel, suppressed = showTranslatorSheet.value)
    state.audioTranscriptState?.let { audio ->
        AudioTranscriptDialog(audioState = audio, viewModel = viewModel)
    }

    RootWebFileAndPermissionSheets(state = state, viewModel = viewModel, context = context)

    WebPromptHost(
        promptFlow = viewModel.activeWebPrompt,
        onClearPrompt = viewModel.pointActions::clearWebPromptIfMatches,
    )
}

@Composable
private fun RootWebFileAndPermissionSheets(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    context: android.content.Context,
) {
    val c = MBrowserColors
    state.pendingWebFilePrompt?.let { req ->
        val recentDownloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()
        val isImageOnly = req.mimeTypes.isNotEmpty() && req.mimeTypes.all { it.startsWith("image/", ignoreCase = true) }
        val isVideoOnly = req.mimeTypes.isNotEmpty() && req.mimeTypes.all { it.startsWith("video/", ignoreCase = true) }
        val acceptsImages = req.mimeTypes.isEmpty() || req.mimeTypes.any { it == "*/*" || it.startsWith("image/", ignoreCase = true) }
        val acceptsVideos = req.mimeTypes.isEmpty() || req.mimeTypes.any { it == "*/*" || it.startsWith("video/", ignoreCase = true) }
        val wantsCamera = req.captureMode != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE
        val wantsFront = req.captureMode == GeckoSession.PromptDelegate.FilePrompt.Capture.USER
        MBrowserAttachmentPickerSheet(
            title = req.title.ifBlank {
                when {
                    isVideoOnly -> stringResource(R.string.prompt_record_or_choose_video)
                    isImageOnly -> stringResource(R.string.common_choose_photos)
                    else -> stringResource(R.string.common_attach_file)
                }
            },
            allowMultiple = req.allowMultiple,
            initialTab = if (acceptsImages || acceptsVideos) AttachmentPickerTab.GALLERY else AttachmentPickerTab.FILES,
            allowGallery = acceptsImages || acceptsVideos,
            allowFiles = !wantsCamera || (!isImageOnly && !isVideoOnly),
            allowCamera = acceptsImages || acceptsVideos || wantsCamera,
            allowCameraPhoto = acceptsImages || (!acceptsVideos && wantsCamera),
            allowCameraVideo = acceptsVideos,
            initialCameraMode = if (isVideoOnly) CameraCaptureMode.VIDEO else CameraCaptureMode.PHOTO,
            startInCamera = wantsCamera,
            initialFrontCamera = wantsFront,
            mimeTypes = req.mimeTypes,
            recentDownloads = recentDownloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            isIncognitoSession = state.activeTab.incognito,
            onCameraPrivacyChange = { updated ->
                if (!state.activeTab.incognito) {
                    viewModel.privacy.updateCameraPrivacy { updated }
                }
            },
            onEditPhoto = { srcUri, memBytes, onResult ->
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() }
                    ?: appStr(R.string.prompt_editing_fallback, "Editing")
                viewModel.docs.openLocalMedia(
                    LocalMediaSource(
                        title = editTitle,
                        uri = if (memBytes == null) srcUri else null,
                        bytes = memBytes,
                        openInEditMode = true,
                        onApplyEditedFile = { file ->
                            val outUri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            onResult(outUri)
                        },
                    ),
                )
            },
            onConfirmItems = { items -> viewModel.pointActions.completeWebFilePrompt(items.map { it.uri }) },
            onDismiss = { viewModel.pointActions.completeWebFilePrompt(null) },
        )
    }

    state.pendingMediaPermission?.let { req ->
        val permTitle = when {
            req.requestsCamera && req.requestsMicrophone -> stringResource(R.string.perm_camera_and_mic)
            req.requestsCamera -> stringResource(R.string.perm_camera_access)
            else -> stringResource(R.string.perm_mic_access)
        }
        val whatText = when {
            req.requestsCamera && req.requestsMicrophone -> stringResource(R.string.perm_target_camera_and_mic)
            req.requestsCamera -> stringResource(R.string.perm_target_camera)
            else -> stringResource(R.string.perm_target_mic)
        }
        PermissionConfirmSheet(
            title = permTitle,
            body = stringResource(R.string.perm_media_request_body, req.host, whatText),
            isIncognito = req.isIncognito,
            onDeny = { viewModel.privacy.respondToMediaPermission(false) },
            onAllow = { viewModel.privacy.respondToMediaPermission(true) },
        )
    }

    state.pendingContentPermission?.let { req ->
        PermissionConfirmSheet(
            title = req.title.ifBlank { stringResource(R.string.perm_site_title_fallback) },
            body = req.detail.ifBlank { stringResource(R.string.perm_site_request_fallback, req.host) },
            isIncognito = req.isIncognito,
            onDeny = { viewModel.privacy.respondToContentPermission(false) },
            onAllow = { viewModel.privacy.respondToContentPermission(true) },
        )
    }

    state.pendingCredentialSave?.let { req ->
        CredentialSaveConfirmSheet(
            host = req.host,
            username = req.username,
            onDismiss = { viewModel.library.confirmPendingCredentialSave(false) },
            onSave = { viewModel.library.confirmPendingCredentialSave(true) },
        )
    }
}

@Composable
private fun CredentialSaveConfirmSheet(
    host: String,
    username: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = stringResource(R.string.pass_save_prompt_title),
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.pass_do_not_save),
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_save),
                    modifier = Modifier.weight(1f),
                    onClick = onSave,
                )
            }
        },
    ) {
        val userLabel = username.ifBlank { stringResource(R.string.pass_no_username) }
        Text(text = stringResource(R.string.pass_site_line, host), style = MaterialTheme.typography.bodyMedium, color = c.ink)
        Text(
            text = stringResource(R.string.pass_username_line, userLabel),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
}

@Composable
private fun PermissionConfirmSheet(
    title: String,
    body: String,
    isIncognito: Boolean,
    onDeny: () -> Unit,
    onAllow: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = title,
        onDismiss = onDeny,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(label = stringResource(R.string.common_deny), modifier = Modifier.weight(1f), onClick = onDeny)
                MBrowserPrimaryButton(label = stringResource(R.string.common_allow), modifier = Modifier.weight(1f), onClick = onAllow)
            }
        },
    ) {
        Text(text = body, style = MaterialTheme.typography.bodyMedium, color = c.ink)
        Text(
            text = stringResource(
                if (isIncognito) R.string.perm_remember_incognito else R.string.perm_remember_site,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
}

@Composable
private fun BrowserMenuHost(
    visible: MutableState<Boolean>,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenProxyCurrentSite: () -> Unit,
    onOpenTranslator: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenReaderSettings: () -> Unit,
) {
    if (!visible.value) return
    BrowserMenuModalSheet(
        state = state,
        viewModel = viewModel,
        onDismiss = { visible.value = false },
        onOpenProxyCurrentSite = onOpenProxyCurrentSite,
        onOpenTranslator = onOpenTranslator,
        onOpenSiteInfo = onOpenSiteInfo,
        onOpenReaderSettings = onOpenReaderSettings,
    )
}

@Composable
internal fun RootBottomStatusOverlay(
    state: MBrowserUiState,
    downloadsFlow: StateFlow<List<DownloadTaskEntry>>,
    archiveProgressFlow: StateFlow<Map<String, ArchiveProgress>>,
    modelDownloadFlow: StateFlow<Map<String, ModelTransferProgress>>,
    modelImportFlow: StateFlow<Map<String, ModelTransferProgress>>,
    onOpenDownloads: () -> Unit,
    onOpenTranslationModels: () -> Unit,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val downloads by downloadsFlow.collectAsStateWithLifecycle()
    val activeDownload = downloads.firstOrNull {
        it.kind == "file" && !it.completed && !it.paused &&
            it.failedMessage == null && (!it.notificationPrivate || state.activeTab.incognito)
    }
    val isVisibleBrowser = state.activeScreen == MBrowserScreen.BROWSER && !state.chromeHidden
    val showDockOverlay = isVisibleBrowser && !state.activeTab.isOffline &&
        !state.activeTab.readerMode && state.missingOfflineEntry == null
    val targetBottomClearance = if (showDockOverlay) 114.dp else 14.dp
    val bottomClearance by animateDpAsState(
        targetValue = targetBottomClearance,
        animationSpec = tween(
            durationMillis = if (LocalReducedMotion.current) 0 else 340,
            easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
        ),
        label = "bottom-clearance",
    )
    val archiveOperations by archiveProgressFlow.collectAsStateWithLifecycle()
    val archiveProgress = archiveOperations.values.lastOrNull { it.profileId == state.activeProfileId }
    val shownModelTransfers = if (state.activeScreen == MBrowserScreen.TRANSLATION_SETTINGS) {
        emptyList()
    } else {
        val downloads by modelDownloadFlow.collectAsStateWithLifecycle()
        val imports by modelImportFlow.collectAsStateWithLifecycle()
        (downloads.values + imports.values).filterNot {
            state.activeScreen == MBrowserScreen.MODELS && it.packageId == OFFLINE_AGENT_ID
        }
    }
    Column(
        modifier = modifier
            .navBarBottomUnlessIme(state.customization.keyboardOverlaysContent)
            .padding(start = 12.dp, end = 12.dp, bottom = bottomClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.activeScreen != MBrowserScreen.ADDRESS_EDITOR) {
            TransferProgress(
                archive = archiveProgress,
                download = activeDownload,
                onDownloads = onOpenDownloads,
                modelTransfers = shownModelTransfers,
                onOpenTranslationModels = onOpenTranslationModels,
            )
        }
        val activeUndo = state.undoBanner
        val activeToast = state.statusBanner
        if (activeUndo != null) {
            MBrowserBanner(
                message = activeUndo.message,
                undoLabel = activeUndo.undoLabel,
                onUndo = onUndo,
                onDismiss = onDismissUndo,
            )
        } else if (activeToast != null) {
            MBrowserBanner(message = activeToast, onDismiss = onDismissBanner)
        }
    }
}
