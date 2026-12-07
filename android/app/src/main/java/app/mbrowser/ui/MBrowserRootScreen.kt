package app.mbrowser.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.screens.AddressEditorScreen
import app.mbrowser.ui.screens.AgentActionDialog
import app.mbrowser.ui.screens.AgentScreen
import app.mbrowser.ui.screens.AiLogOptionsSheet
import app.mbrowser.ui.screens.AiRequestDetailScreen
import app.mbrowser.ui.screens.AiStatsScreen
import app.mbrowser.ui.screens.AppearanceSubScreen
import app.mbrowser.ui.screens.AttachmentPickerTab
import app.mbrowser.ui.screens.AudioTranscriptDialog
import app.mbrowser.ui.screens.BrowserMenuModalSheet
import app.mbrowser.ui.screens.BrowserScreen
import app.mbrowser.ui.screens.CameraCaptureMode
import app.mbrowser.ui.screens.CleanLinkPreviewDialog
import app.mbrowser.ui.screens.DataBackupScreen
import app.mbrowser.ui.screens.DataMemoryScreen
import app.mbrowser.ui.screens.DeveloperDiagnosticsScreen
import app.mbrowser.ui.screens.DeveloperHubScreen
import app.mbrowser.ui.screens.DeveloperLogsScreen
import app.mbrowser.ui.screens.DeveloperStressScreen
import app.mbrowser.ui.screens.HelpScreen
import app.mbrowser.ui.screens.HomeSettingsSubScreen
import app.mbrowser.ui.screens.LibraryScreen
import app.mbrowser.ui.screens.LocalDocumentScreen
import app.mbrowser.ui.screens.MBrowserAttachmentPickerSheet
import app.mbrowser.ui.screens.ModelsScreen
import app.mbrowser.ui.screens.OcrSettingsSheet
import app.mbrowser.ui.screens.PhotoEditorScreen
import app.mbrowser.ui.screens.PointImageDialog
import app.mbrowser.ui.screens.PointLinkDialog
import app.mbrowser.ui.screens.PointTextDialog
import app.mbrowser.ui.screens.PrivacyProxyScreen
import app.mbrowser.ui.screens.ProfilesSubScreen
import app.mbrowser.ui.screens.ProxyCurrentSiteDialog
import app.mbrowser.ui.screens.ReaderSettingsDialog
import app.mbrowser.ui.screens.SearchSettingsSubScreen
import app.mbrowser.ui.screens.SettingsHubScreen
import app.mbrowser.ui.screens.SiteInfoDialog
import app.mbrowser.ui.screens.StorageConcurrencyScreen
import app.mbrowser.ui.screens.TabsScreen
import app.mbrowser.ui.screens.TransferProgress
import app.mbrowser.ui.screens.TranslationSettingsSubScreen
import app.mbrowser.ui.screens.TranslatorSheetDialog
import app.mbrowser.ui.screens.UpdateCenterScreen
import app.mbrowser.ui.screens.WebPromptHost
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserBanner
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserModalSheet
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.viewmodel.ArchiveProgress
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoSession

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MBrowserRootScreen(viewModel: MBrowserViewModel) {
    // Проекция без быстро меняющихся полей: прогресс страницы, стрим ассистента и журналы читают листовые экраны.
    val state by viewModel.stableUiState.collectAsStateWithLifecycle()
    val c = MBrowserColors

    val showMenuSheet = remember { mutableStateOf(false) }
    var showProxySiteDialog by remember { mutableStateOf(false) }
    var showTranslatorSheet by remember { mutableStateOf(false) }
    var showSiteInfoSheet by remember { mutableStateOf(false) }
    var showReaderSettings by remember { mutableStateOf(false) }
    var showAiLogOptionsSheet by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val downloadPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.downloads.refreshDownloadNotifications()
    }
    var downloadPermissionRequested by rememberSaveable { mutableStateOf(false) }
    val activeDownload = state.downloads.firstOrNull { it.kind == "file" && !it.completed && !it.paused &&
        it.failedMessage == null && (!it.notificationPrivate || state.activeTab.incognito) }
    val hasModelDownloads by viewModel.translation.hasModelDownloads.collectAsStateWithLifecycle()
    val hasNotifiableDownload = hasModelDownloads || state.downloads.any {
        it.kind == "file" && !it.completed && !it.paused && it.failedMessage == null && !it.notificationPrivate
    }
    LaunchedEffect(hasNotifiableDownload) {
        val canAskNotifications = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !downloadPermissionRequested &&
            hasNotifiableDownload
        if (canAskNotifications &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            downloadPermissionRequested = true
            downloadPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val screenState = rememberSaveableStateHolder()
    val onBack: () -> Unit = { viewModel.chrome.navigateBack() }

    BackHandler(
        enabled = state.showAgentSheet || state.activeScreen != MBrowserScreen.BROWSER ||
            !state.showNewTabHome || state.missingOfflineEntry != null
    ) {
        when {
            state.showAgentSheet -> viewModel.agent.closeAgentSheet()
            state.activeScreen != MBrowserScreen.BROWSER -> viewModel.chrome.navigateBack()
            else -> viewModel.tabs.browserBack()
        }
    }

    val banner = state.undoBanner ?: state.statusBanner
    LaunchedEffect(banner, state.customization.bannerDurationSeconds) {
        if (banner != null) {
            delay(state.customization.bannerDurationSeconds.coerceIn(1, 60) * 1000L)
            if (banner is app.mbrowser.data.UndoBannerState) viewModel.library.dismissUndoBanner()
            else viewModel.diagnostics.dismissBanner()
        }
    }

    val applySubScreenImePadding = state.activeScreen != MBrowserScreen.BROWSER &&
        !state.customization.keyboardOverlaysContent
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
    ) {
        val editingAddress = state.activeScreen == MBrowserScreen.ADDRESS_EDITOR
        if (state.activeScreen == MBrowserScreen.BROWSER || (editingAddress && !state.showNewTabHome)) {
            BrowserScreen(
                state = state,
                viewModel = viewModel,
                onOpenMenu = { showMenuSheet.value = true },
                onOpenSiteInfo = { showSiteInfoSheet = true },
                onOpenTranslator = { showTranslatorSheet = true },
                onOpenReaderSettings = { showReaderSettings = true },
                coveredByAddressEditor = editingAddress,
            )
        }

        if (state.activeScreen != MBrowserScreen.BROWSER) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (applySubScreenImePadding) Modifier.imePadding() else Modifier)
            ) {
                when (state.activeScreen) {
                    MBrowserScreen.BROWSER -> Unit

            MBrowserScreen.ADDRESS_EDITOR -> AddressEditorScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.TABS -> TabsScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.LIBRARY -> screenState.SaveableStateProvider("library-${state.activeProfileId}") {
                LibraryScreen(state, viewModel, onBack)
            }

            MBrowserScreen.PRIVACY -> PrivacyProxyScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
                onOpenSiteInfo = { showSiteInfoSheet = true },
            )

            MBrowserScreen.SETTINGS_HUB -> SettingsHubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.PROFILES -> ProfilesSubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.APPEARANCE -> AppearanceSubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.SEARCH_SETTINGS -> SearchSettingsSubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.HOME_SETTINGS -> HomeSettingsSubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.TRANSLATION_SETTINGS -> TranslationSettingsSubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.DATA_MEMORY -> DataMemoryScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.STORAGE -> StorageConcurrencyScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.MODELS -> ModelsScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.AI_STATS -> AiStatsScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
                onOpenLogOptions = { showAiLogOptionsSheet = true },
            )

            MBrowserScreen.AI_REQUEST_DETAIL -> AiRequestDetailScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
                onOpenLogOptions = { showAiLogOptionsSheet = true },
            )

            MBrowserScreen.HELP_FAQ -> HelpScreen(onBack = onBack)

            MBrowserScreen.UPDATES -> UpdateCenterScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.BACKUP -> DataBackupScreen(
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.DEVELOPER_HUB -> DeveloperHubScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.DEVELOPER_LOGS -> DeveloperLogsScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

            MBrowserScreen.DEVELOPER_STRESS -> DeveloperStressScreen(
                state = state,
                viewModel = viewModel,
                onBack = onBack,
            )

                    MBrowserScreen.DEVELOPER_DIAGNOSTICS -> DeveloperDiagnosticsScreen(
                        state = state,
                        viewModel = viewModel,
                        onBack = onBack,
                    )
                }
            }
        }

        RootBottomStatusOverlay(
            state = state,
            archiveProgressFlow = viewModel.archiveProgress,
            modelDownloadFlow = viewModel.translation.modelDownloads,
            modelImportFlow = viewModel.translation.modelImports,
            activeDownload = activeDownload,
            onOpenDownloads = viewModel.downloads::openDownloadsFromNotification,
            onOpenTranslationModels = viewModel.downloads::openCurrentModelDownloads,
            onUndo = viewModel.library::performUndo,
            onDismissUndo = viewModel.library::dismissUndoBanner,
            onDismissBanner = viewModel.diagnostics::dismissBanner,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    BrowserMenuHost(
        visible = showMenuSheet,
        state = state,
        viewModel = viewModel,
        onOpenProxyCurrentSite = { showMenuSheet.value = false; showProxySiteDialog = true },
        onOpenTranslator = { showMenuSheet.value = false; showTranslatorSheet = true },
        onOpenSiteInfo = { showMenuSheet.value = false; showSiteInfoSheet = true },
        onOpenReaderSettings = { showMenuSheet.value = false; showReaderSettings = true },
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
                    .navBarBottomUnlessIme(state.customization.keyboardOverlaysContent)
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
            ocrProxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                viewModel.privacy.resolveOcrJavaProxy()
            },
            visionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                viewModel.aiModels.resolveOcrVisionFallback()
            },
            onSaveToGalleryAndDownloads = viewModel.docs::saveEditedPhotoBytesToGalleryAndDownloads,
            onTranslateSnippet = viewModel.translation::translateSnippetQuick,
            onTranslateImage = viewModel.translation::translatePhoto,
            translationUsesGoogle = state.translationSettings.engine(true) ==
                app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT,
            onAskAi = viewModel.pointText::openAgentWithSnippet,
            onOpenOcrSettings = viewModel.profiles::openOcrSettings,
            onNotify = viewModel.diagnostics::notifyStatus,
            onClose = viewModel.docs::closeLocalMedia,
        )
    }

    if (state.showOcrSettingsSheet) {
        OcrSettingsSheet(
            settings = state.ocrSettings,
            ocrManager = viewModel.ocrManager,
            proxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                viewModel.privacy.resolveOcrJavaProxy()
            },
            hasVisionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                viewModel.aiModels.resolveOcrVisionFallback() != null
            },
            onUpdate = viewModel.profiles::updateOcrSettings,
            onDismiss = viewModel.profiles::closeOcrSettings,
        )
    }

    state.agentConfirmation?.let { request ->
        AgentActionDialog(request.title, request.detail,
            onDismiss = { viewModel.agent.decideAgentAction(request.id, false) },
            onConfirm = { viewModel.agent.decideAgentAction(request.id, true) })
    }

    if (showProxySiteDialog) {
        ProxyCurrentSiteDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showProxySiteDialog = false },
        )
    }

    if (showTranslatorSheet) {
        TranslatorSheetDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showTranslatorSheet = false },
            onOpenTranslationSettings = {
                showTranslatorSheet = false
                viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
            },
            onOpenModelCatalog = {
                showTranslatorSheet = false
                viewModel.downloads.openModelCatalogFromNotification()
            },
            onOpenAiModels = {
                showTranslatorSheet = false
                viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
            },
        )
    }

    if (showSiteInfoSheet) {
        SiteInfoDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showSiteInfoSheet = false },
            onOpenProxyCurrentSite = { showSiteInfoSheet = false; showProxySiteDialog = true },
        )
    }

    if (showReaderSettings) {
        ReaderSettingsDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showReaderSettings = false },
        )
    }

    if (showAiLogOptionsSheet) {
        AiLogOptionsSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAiLogOptionsSheet = false },
        )
    }

    state.pointImageContext?.let { ctx ->
        PointImageDialog(contextState = ctx, viewModel = viewModel)
    }

    state.pointLinkContext?.let { link ->
        PointLinkDialog(contextState = link, viewModel = viewModel)
    }

    state.pointTextState?.let { txt ->
        PointTextDialog(textState = txt, viewModel = viewModel)
    }

    state.cleanLinkPreview?.let { preview ->
        CleanLinkPreviewDialog(preview = preview, viewModel = viewModel)
    }

    state.audioTranscriptState?.let { audio ->
        AudioTranscriptDialog(audioState = audio, viewModel = viewModel)
    }

    state.pendingWebFilePrompt?.let { req ->
        val isImageOnly = req.mimeTypes.isNotEmpty() && req.mimeTypes.all { it.startsWith("image/", ignoreCase = true) }
        val isVideoOnly = req.mimeTypes.isNotEmpty() && req.mimeTypes.all { it.startsWith("video/", ignoreCase = true) }
        val acceptsImages = req.mimeTypes.isEmpty() || req.mimeTypes.any { it == "*/*" || it.startsWith("image/", ignoreCase = true) }
        val acceptsVideos = req.mimeTypes.isEmpty() || req.mimeTypes.any { it == "*/*" || it.startsWith("video/", ignoreCase = true) }
        val wantsCamera = req.captureMode != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE
        val wantsFront = req.captureMode == GeckoSession.PromptDelegate.FilePrompt.Capture.USER
        MBrowserAttachmentPickerSheet(
            title = req.title.ifBlank {
                when {
                    isVideoOnly -> "Запись или выбор видео"
                    isImageOnly -> "Выбор фотографий"
                    else -> "Прикрепить файл"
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
            recentDownloads = state.downloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            isIncognitoSession = state.activeTab.incognito,
            onCameraPrivacyChange = { updated ->
                if (!state.activeTab.incognito) {
                    viewModel.privacy.updateCameraPrivacy { updated }
                }
            },
            onEditPhoto = { srcUri, memBytes, onResult ->
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Редактирование"
                viewModel.docs.openLocalMedia(
                    app.mbrowser.engine.LocalMediaSource(
                        title = editTitle,
                        uri = if (memBytes == null) srcUri else null,
                        bytes = memBytes,
                        openInEditMode = true,
                        onApplyEditedFile = { file ->
                            val outUri = androidx.core.content.FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            onResult(outUri)
                        },
                    )
                )
            },
            onConfirmItems = { items -> viewModel.pointActions.completeWebFilePrompt(items.map { it.uri }) },
            onDismiss = { viewModel.pointActions.completeWebFilePrompt(null) },
        )
    }

    state.pendingMediaPermission?.let { req ->
        val permTitle = when {
            req.requestsCamera && req.requestsMicrophone -> "Камера и микрофон"
            req.requestsCamera -> "Доступ к камере"
            else -> "Доступ к микрофону"
        }
        val whatText = when {
            req.requestsCamera && req.requestsMicrophone -> "камере и микрофону"
            req.requestsCamera -> "камере"
            else -> "микрофону"
        }
        MBrowserBottomSheet(
            title = permTitle,
            onDismiss = { viewModel.privacy.respondToMediaPermission(false) },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = "Запретить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.privacy.respondToMediaPermission(false) },
                    )
                    MBrowserPrimaryButton(
                        label = "Разрешить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.privacy.respondToMediaPermission(true) },
                    )
                }
            },
        ) {
            Text(
                text = "Сайт ${req.host} запрашивает доступ к $whatText.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
            Text(
                text = "Выбор сохранится в разрешениях сайта.",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }

    state.pendingContentPermission?.let { req ->
        MBrowserBottomSheet(
            title = req.title.ifBlank { "Разрешение сайта" },
            onDismiss = { viewModel.privacy.respondToContentPermission(false) },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = "Запретить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.privacy.respondToContentPermission(false) },
                    )
                    MBrowserPrimaryButton(
                        label = "Разрешить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.privacy.respondToContentPermission(true) },
                    )
                }
            },
        ) {
            Text(
                text = req.detail.ifBlank { "Сайт ${req.host} запрашивает разрешение." },
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
            Text(
                text = "Выбор сохранится в разрешениях сайта.",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }

    WebPromptHost(
        promptFlow = viewModel.activeWebPrompt,
        onClearPrompt = viewModel.pointActions::clearWebPromptIfMatches,
    )
}

@Composable
private fun BrowserMenuHost(
    visible: MutableState<Boolean>,
    state: app.mbrowser.viewmodel.MBrowserUiState,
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
private fun RootBottomStatusOverlay(
    state: app.mbrowser.viewmodel.MBrowserUiState,
    archiveProgressFlow: StateFlow<Map<String, ArchiveProgress>>,
    modelDownloadFlow: StateFlow<Map<String, ModelTransferProgress>>,
    modelImportFlow: StateFlow<Map<String, ModelTransferProgress>>,
    activeDownload: app.mbrowser.data.DownloadTaskEntry?,
    onOpenDownloads: () -> Unit,
    onOpenTranslationModels: () -> Unit,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
