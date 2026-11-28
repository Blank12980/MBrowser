package app.mbrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.screens.*
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel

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

    BackHandler(
        enabled = state.showAgentSheet || state.activeScreen != MBrowserScreen.BROWSER || state.chromeHidden
    ) {
        when {
            state.chromeHidden -> viewModel.restoreChrome()
            state.showAgentSheet -> viewModel.closeAgentSheet()
            else -> viewModel.navigateBack()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        when (state.activeScreen) {
            MBrowserScreen.BROWSER -> BrowserScreen(
                state = state,
                viewModel = viewModel,
                onOpenMenu = { showMenuSheet = true },
                onOpenSiteInfo = { showSiteInfoSheet = true },
                onOpenTranslator = { showTranslatorSheet = true },
                onOpenReaderSettings = { showReaderSettings = true },
            )

            MBrowserScreen.ADDRESS_EDITOR -> AddressEditorScreen(
                state = state,
                viewModel = viewModel,
                onBack = { viewModel.navigateBack() },
            )

            MBrowserScreen.TABS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Вкладки", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { TabsScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.LIBRARY -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Библиотека", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { LibraryScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.PRIVACY -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Приватность", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) {
                    PrivacyProxyScreen(
                        state = state,
                        viewModel = viewModel,
                        onOpenSiteInfo = { showSiteInfoSheet = true },
                    )
                }
            }

            MBrowserScreen.SETTINGS_HUB -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Настройки", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { SettingsHubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.PROFILES -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Профили", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { ProfilesSubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.APPEARANCE -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Оформление", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { AppearanceSubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.SEARCH_SETTINGS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Поисковые системы", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { SearchSettingsSubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.HOME_SETTINGS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Настроить стартовую", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { HomeSettingsSubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.TRANSLATION_SETTINGS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Перевод страниц", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { TranslationSettingsSubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.STORAGE -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Память и потоки", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { StorageConcurrencyScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.MODELS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Модели ИИ", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { ModelsScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.AI_STATS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Статистика ИИ", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) {
                    AiStatsScreen(
                        state = state,
                        viewModel = viewModel,
                        onOpenLogOptions = { showAiLogOptionsSheet = true },
                    )
                }
            }

            MBrowserScreen.AI_REQUEST_DETAIL -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Детали запроса ИИ", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) {
                    AiRequestDetailScreen(
                        state = state,
                        viewModel = viewModel,
                        onOpenLogOptions = { showAiLogOptionsSheet = true },
                    )
                }
            }

            MBrowserScreen.HELP_FAQ -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Справка", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { HelpScreen() }
            }

            MBrowserScreen.DEVELOPER_HUB -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Для разработчиков", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { DeveloperHubScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.DEVELOPER_LOGS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Журнал приложения", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { DeveloperLogsScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.DEVELOPER_STRESS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Стресс-тест", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { DeveloperStressScreen(state = state, viewModel = viewModel) }
            }

            MBrowserScreen.DEVELOPER_DIAGNOSTICS -> Column(Modifier.fillMaxSize()) {
                SectionTopBar(title = "Диагностика", onBack = { viewModel.navigateBack() })
                Box(Modifier.weight(1f)) { DeveloperDiagnosticsScreen(state = state, viewModel = viewModel) }
            }
        }

        // Undo Banner or Status Notification above bottom dock
        val bottomClearance = if (state.activeScreen == MBrowserScreen.BROWSER && !state.chromeHidden) 118.dp else 16.dp
        val activeUndo = state.undoBanner
        val activeToast = state.statusBanner
        if (activeUndo != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 14.dp, end = 14.dp, bottom = bottomClearance)
            ) {
                UndoSnackbarBanner(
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
                    .padding(start = 14.dp, end = 14.dp, bottom = bottomClearance)
            ) {
                UndoSnackbarBanner(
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
                    .fillMaxHeight(0.90f)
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

    state.pointTextState?.let { txt ->
        PointTextDialog(textState = txt, viewModel = viewModel)
    }

    state.audioTranscriptState?.let { audio ->
        AudioTranscriptDialog(audioState = audio, viewModel = viewModel)
    }
}
