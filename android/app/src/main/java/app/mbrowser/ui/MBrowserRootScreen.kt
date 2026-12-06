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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.screens.*
import app.mbrowser.ui.theme.*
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
        if (granted) viewModel.refreshDownloadNotifications()
    }
    var downloadPermissionRequested by rememberSaveable { mutableStateOf(false) }
    val activeDownload = state.downloads.firstOrNull { it.kind == "file" && !it.completed && !it.paused &&
        it.failedMessage == null && (!it.notificationPrivate || state.activeTab.incognito) }
    val hasModelDownloads by viewModel.hasModelDownloads.collectAsStateWithLifecycle()
    val hasNotifiableDownload = hasModelDownloads || state.downloads.any {
        it.kind == "file" && !it.completed && !it.paused && it.failedMessage == null && !it.notificationPrivate
    }
    LaunchedEffect(hasNotifiableDownload) {
        if (Build.VERSION.SDK_INT >= 33 && !downloadPermissionRequested && hasNotifiableDownload &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            downloadPermissionRequested = true
            downloadPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val screenState = rememberSaveableStateHolder()
    val onBack: () -> Unit = { viewModel.navigateBack() }

    BackHandler(
        enabled = state.showAgentSheet || state.activeScreen != MBrowserScreen.BROWSER ||
            !state.showNewTabHome || state.missingOfflineEntry != null
    ) {
        when {
            state.showAgentSheet -> viewModel.closeAgentSheet()
            state.activeScreen != MBrowserScreen.BROWSER -> viewModel.navigateBack()
            else -> viewModel.browserBack()
        }
    }

    val banner = state.undoBanner ?: state.statusBanner
    LaunchedEffect(banner, state.customization.bannerDurationSeconds) {
        if (banner != null) {
            delay(state.customization.bannerDurationSeconds.coerceIn(1, 60) * 1000L)
            if (banner is app.mbrowser.data.UndoBannerState) viewModel.dismissUndoBanner()
            else viewModel.dismissBanner()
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
            modelDownloadFlow = viewModel.modelDownloads,
            modelImportFlow = viewModel.modelImports,
            activeDownload = activeDownload,
            onOpenDownloads = viewModel::openDownloadsFromNotification,
            onOpenTranslationModels = viewModel::openCurrentModelDownloads,
            onUndo = viewModel::performUndo,
            onDismissUndo = viewModel::dismissUndoBanner,
            onDismissBanner = viewModel::dismissBanner,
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
            onDismiss = viewModel::closeAgentSheet,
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
                    onClose = { viewModel.closeAgentSheet() },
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
            onClose = viewModel::closeLocalDocument,
        )
    }

    state.localMedia?.let { media ->
        PhotoEditorScreen(
            source = media,
            ocrManager = viewModel.ocrManager,
            ocrSettings = state.ocrSettings,
            ocrProxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                viewModel.resolveOcrJavaProxy()
            },
            visionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                viewModel.resolveOcrVisionFallback()
            },
            onSaveToGalleryAndDownloads = viewModel::saveEditedPhotoBytesToGalleryAndDownloads,
            onTranslateSnippet = viewModel::translateSnippetQuick,
            onTranslateImage = viewModel::translatePhoto,
            translationUsesGoogle = state.translationSettings.engine(true) ==
                app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT,
            onAskAi = viewModel::openAgentWithSnippet,
            onOpenOcrSettings = viewModel::openOcrSettings,
            onNotify = viewModel::notifyStatus,
            onClose = viewModel::closeLocalMedia,
        )
    }

    if (state.showOcrSettingsSheet) {
        OcrSettingsSheet(
            settings = state.ocrSettings,
            ocrManager = viewModel.ocrManager,
            proxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                viewModel.resolveOcrJavaProxy()
            },
            hasVisionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                viewModel.resolveOcrVisionFallback() != null
            },
            onUpdate = viewModel::updateOcrSettings,
            onDismiss = viewModel::closeOcrSettings,
        )
    }

    state.agentConfirmation?.let { request ->
        AgentActionDialog(request.title, request.detail,
            onDismiss = { viewModel.decideAgentAction(request.id, false) },
            onConfirm = { viewModel.decideAgentAction(request.id, true) })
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
                viewModel.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
            },
            onOpenModelCatalog = {
                showTranslatorSheet = false
                viewModel.openModelCatalogFromNotification()
            },
            onOpenAiModels = {
                showTranslatorSheet = false
                viewModel.navigateScreen(MBrowserScreen.MODELS)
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
                    viewModel.updateCameraPrivacy { updated }
                }
            },
            onEditPhoto = { srcUri, memBytes, onResult ->
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Редактирование"
                viewModel.openLocalMedia(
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
            onConfirmItems = { items -> viewModel.completeWebFilePrompt(items.map { it.uri }) },
            onDismiss = { viewModel.completeWebFilePrompt(null) },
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
            onDismiss = { viewModel.respondToMediaPermission(false) },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = "Запретить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.respondToMediaPermission(false) },
                    )
                    MBrowserPrimaryButton(
                        label = "Разрешить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.respondToMediaPermission(true) },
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
            onDismiss = { viewModel.respondToContentPermission(false) },
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = "Запретить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.respondToContentPermission(false) },
                    )
                    MBrowserPrimaryButton(
                        label = "Разрешить",
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.respondToContentPermission(true) },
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
        onClearPrompt = viewModel::clearWebPromptIfMatches,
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
    val targetBottomClearance = if (state.activeScreen == MBrowserScreen.BROWSER && !state.chromeHidden &&
        !state.activeTab.isOffline && !state.activeTab.readerMode && state.missingOfflineEntry == null
    ) 114.dp else 14.dp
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
