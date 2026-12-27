package app.mbrowser.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.UndoBannerState
import app.mbrowser.ui.screens.BrowserScreen
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

@Composable
fun MBrowserRootScreen(viewModel: MBrowserViewModel) {
    // Проекция без быстро меняющихся полей: прогресс страницы, стрим ассистента и журналы читают листовые экраны.
    val state by viewModel.stableUiState.collectAsStateWithLifecycle()
    val c = MBrowserColors

    val showMenuSheet = remember { mutableStateOf(false) }
    val showProxySiteDialog = remember { mutableStateOf(false) }
    val showTranslatorSheet = remember { mutableStateOf(false) }
    val showSiteInfoSheet = remember { mutableStateOf(false) }
    val showReaderSettings = remember { mutableStateOf(false) }
    val showAiLogOptionsSheet = remember { mutableStateOf(false) }

    DownloadNotificationPermissionEffect(
        downloadsFlow = viewModel.downloadsFlow,
        hasModelDownloadsFlow = viewModel.translation.hasModelDownloads,
        onGranted = { viewModel.downloads.refreshDownloadNotifications() },
    )

    val findState by viewModel.mediaFind.findState.collectAsStateWithLifecycle()
    val fullscreenState by viewModel.mediaFind.fullscreenState.collectAsStateWithLifecycle()
    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val incognitoLocked = shouldSuppressRootOverlays(
        activeTabIncognito = state.activeTab.incognito,
        biometricLockIncognito = state.customization.biometricLockIncognito,
        incognitoUnlocked = biometric.incognitoUnlocked,
    )

    LaunchedEffect(incognitoLocked) {
        if (incognitoLocked) {
            showMenuSheet.value = false
            showProxySiteDialog.value = false
            showTranslatorSheet.value = false
            showSiteInfoSheet.value = false
            showReaderSettings.value = false
            showAiLogOptionsSheet.value = false
        }
    }

    val screenState = rememberSaveableStateHolder()
    val onBack: () -> Unit = { viewModel.chrome.navigateBack() }

    BackHandler(
        enabled = (!incognitoLocked && (fullscreenState.isFullscreen || findState.visible || state.showAgentSheet)) ||
            state.activeScreen != MBrowserScreen.BROWSER ||
            (!incognitoLocked && (!state.showNewTabHome || state.missingOfflineEntry != null)),
    ) {
        when {
            !incognitoLocked && fullscreenState.isFullscreen -> viewModel.mediaFind.exitFullScreen()
            !incognitoLocked && findState.visible -> viewModel.mediaFind.closeFindInPage()
            !incognitoLocked && state.showAgentSheet -> viewModel.agent.closeAgentSheet()
            state.activeScreen != MBrowserScreen.BROWSER -> viewModel.chrome.navigateBack()
            !incognitoLocked -> viewModel.tabs.browserBack()
        }
    }

    val banner = state.undoBanner ?: state.statusBanner
    LaunchedEffect(banner, state.customization.bannerDurationSeconds) {
        if (banner != null) {
            delay(state.customization.bannerDurationSeconds.coerceIn(1, 60) * 1000L)
            if (banner is UndoBannerState) viewModel.library.dismissUndoBanner()
            else viewModel.diagnostics.dismissBanner()
        }
    }

    val applySubScreenImePadding = state.activeScreen != MBrowserScreen.BROWSER &&
        !state.customization.keyboardOverlaysContent
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        val editingAddress = state.activeScreen == MBrowserScreen.ADDRESS_EDITOR
        if (state.activeScreen == MBrowserScreen.BROWSER || (editingAddress && !state.showNewTabHome)) {
            BrowserScreen(
                state = state,
                viewModel = viewModel,
                onOpenMenu = { showMenuSheet.value = true },
                onOpenSiteInfo = { showSiteInfoSheet.value = true },
                onOpenTranslator = { showTranslatorSheet.value = true },
                onOpenReaderSettings = { showReaderSettings.value = true },
                coveredByAddressEditor = editingAddress,
            )
        }

        if (state.activeScreen != MBrowserScreen.BROWSER) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (applySubScreenImePadding) Modifier.imePadding() else Modifier),
            ) {
                RootScreenRouter(
                    state = state,
                    viewModel = viewModel,
                    screenState = screenState,
                    onBack = onBack,
                    onOpenSiteInfo = { showSiteInfoSheet.value = true },
                    onOpenAiLogOptions = { showAiLogOptionsSheet.value = true },
                )
            }
        }

        if (!incognitoLocked) {
            RootBottomStatusOverlay(
                state = state,
                downloadsFlow = viewModel.downloadsFlow,
                archiveProgressFlow = viewModel.archiveProgress,
                modelDownloadFlow = viewModel.translation.modelDownloads,
                modelImportFlow = viewModel.translation.modelImports,
                onOpenDownloads = viewModel.downloads::openDownloadsFromNotification,
                onOpenTranslationModels = viewModel.downloads::openCurrentModelDownloads,
                onUndo = viewModel.library::performUndo,
                onDismissUndo = viewModel.library::dismissUndoBanner,
                onDismissBanner = viewModel.diagnostics::dismissBanner,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (!incognitoLocked) {
        RootOverlaysHost(
            state = state,
            viewModel = viewModel,
            showMenuSheet = showMenuSheet,
            showProxySiteDialog = showProxySiteDialog,
            showTranslatorSheet = showTranslatorSheet,
            showSiteInfoSheet = showSiteInfoSheet,
            showReaderSettings = showReaderSettings,
            showAiLogOptionsSheet = showAiLogOptionsSheet,
        )
    }
}

internal fun shouldSuppressRootOverlays(
    activeTabIncognito: Boolean,
    biometricLockIncognito: Boolean,
    incognitoUnlocked: Boolean,
): Boolean = activeTabIncognito && biometricLockIncognito && !incognitoUnlocked

@Composable
private fun DownloadNotificationPermissionEffect(
    downloadsFlow: StateFlow<List<DownloadTaskEntry>>,
    hasModelDownloadsFlow: StateFlow<Boolean>,
    onGranted: () -> Unit,
) {
    val downloads by downloadsFlow.collectAsStateWithLifecycle()
    val hasModelDownloads by hasModelDownloadsFlow.collectAsStateWithLifecycle()
    val hasNotifiableDownload = hasModelDownloads || downloads.any {
        it.kind == "file" && !it.completed && !it.paused && it.failedMessage == null && !it.notificationPrivate
    }
    val context = LocalContext.current
    val downloadPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onGranted()
    }
    var downloadPermissionRequested by rememberSaveable { mutableStateOf(false) }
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
}
