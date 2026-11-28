package app.mbrowser.ui

import androidx.activity.compose.BackHandler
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
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import org.mozilla.geckoview.GeckoSession

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MBrowserRootScreen(viewModel: MBrowserViewModel) {
    val state by viewModel.uiState.collectAsState()
    val c = MBrowserColors

    var showMenuSheet by remember { mutableStateOf(false) }
    var showProxySiteDialog by remember { mutableStateOf(false) }
    var showTranslatorSheet by remember { mutableStateOf(false) }
    var showSiteInfoSheet by remember { mutableStateOf(false) }
    var showReaderSettings by remember { mutableStateOf(false) }
    var showAiLogOptionsSheet by remember { mutableStateOf(false) }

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
    ) {
        val editingAddress = state.activeScreen == MBrowserScreen.ADDRESS_EDITOR
        if (state.activeScreen == MBrowserScreen.BROWSER || (editingAddress && !state.showNewTabHome)) {
            BrowserScreen(
                state = if (editingAddress) state.copy(addressInput = "") else state,
                viewModel = viewModel,
                onOpenMenu = { showMenuSheet = true },
                onOpenSiteInfo = { showSiteInfoSheet = true },
                onOpenTranslator = { showTranslatorSheet = true },
                onOpenReaderSettings = { showReaderSettings = true },
                coveredByAddressEditor = editingAddress,
            )
        }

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

        // Banner above bottom dock (.banner)
        val bottomClearance = if (state.activeScreen == MBrowserScreen.BROWSER && !state.chromeHidden && !state.activeTab.isOffline && !state.activeTab.readerMode && state.missingOfflineEntry == null) 114.dp else 14.dp
        val activeUndo = state.undoBanner
        val activeToast = state.statusBanner
        if (activeUndo != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = bottomClearance)
            ) {
                MBrowserBanner(
                    message = activeUndo.message,
                    undoLabel = activeUndo.undoLabel,
                    onUndo = { viewModel.performUndo() },
                    onDismiss = { viewModel.dismissUndoBanner() },
                )
            }
        } else if (activeToast != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = bottomClearance)
            ) {
                MBrowserBanner(
                    message = activeToast,
                    onDismiss = { viewModel.dismissBanner() },
                )
            }
        }
    }

    if (showMenuSheet) {
        BrowserMenuModalSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showMenuSheet = false },
            onOpenProxyCurrentSite = { showMenuSheet = false; showProxySiteDialog = true },
            onOpenTranslator = { showMenuSheet = false; showTranslatorSheet = true },
            onOpenSiteInfo = { showMenuSheet = false; showSiteInfoSheet = true },
            onOpenReaderSettings = { showMenuSheet = false; showReaderSettings = true },
        )
    }

    if (state.showAgentSheet) {
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeAgentSheet() },
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 12.dp),
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 480.dp)
                    .fillMaxHeight(0.92f)
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                AgentScreen(
                    state = state,
                    viewModel = viewModel,
                    onClose = { viewModel.closeAgentSheet() },
                )
            }
        }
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

    state.audioTranscriptState?.let { audio ->
        AudioTranscriptDialog(audioState = audio, viewModel = viewModel)
    }

    state.pendingWebFilePrompt?.let { req ->
        val isImageOnly = req.mimeTypes.isNotEmpty() && req.mimeTypes.all { it.startsWith("image/", ignoreCase = true) }
        val acceptsImages = req.mimeTypes.isEmpty() || req.mimeTypes.any { it == "*/*" || it.startsWith("image/", ignoreCase = true) }
        val wantsCamera = req.captureMode != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE
        val wantsFront = req.captureMode == GeckoSession.PromptDelegate.FilePrompt.Capture.USER
        MBrowserAttachmentPickerSheet(
            title = req.title.ifBlank { if (isImageOnly) "Выбор фотографий" else "Прикрепить файл" },
            allowMultiple = req.allowMultiple,
            initialTab = if (acceptsImages) AttachmentPickerTab.GALLERY else AttachmentPickerTab.FILES,
            allowGallery = acceptsImages,
            allowFiles = !wantsCamera || !isImageOnly,
            allowCamera = acceptsImages || wantsCamera,
            startInCamera = wantsCamera,
            initialFrontCamera = wantsFront,
            mimeTypes = req.mimeTypes,
            recentDownloads = state.downloads,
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
}
