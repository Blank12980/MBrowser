package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import android.app.Activity
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.findActivity
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.delay

@Composable
fun BrowserScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenMenu: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenTranslator: () -> Unit,
    onOpenReaderSettings: () -> Unit,
    coveredByAddressEditor: Boolean = false,
) {
    val c = MBrowserColors
    val activeTab = state.activeTab
    val loadStatus by viewModel.pageLoadStatus.collectAsStateWithLifecycle()
    val fullscreenState by viewModel.mediaFind.fullscreenState.collectAsStateWithLifecycle()
    val findState by viewModel.mediaFind.findState.collectAsStateWithLifecycle()
    val biometricState by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context.findActivity()
    val isOffline = activeTab.isOffline
    val offlineOriginalUrl = activeTab.offlineSourceUrl
        ?: state.readingList.firstOrNull { it.id == activeTab.offlineEntryId }?.url
    val offlineItem = remember(activeTab.offlineEntryId, state.readingList) {
        activeTab.offlineEntryId?.let { id -> state.readingList.firstOrNull { it.id == id } }
    }
    val hideChromeForMedia = fullscreenState.isFullscreen || fullscreenState.inPip
    val hideDock = hideChromeForMedia || activeTab.readerMode || isOffline || state.missingOfflineEntry != null
    val incogProxyName = remember(state.proxyProfiles, state.incognitoDefaultProxyId) {
        state.proxyProfiles.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name ?: "SOCKS5"
    }
    val density = LocalDensity.current
    val overlayKeyboard = state.customization.keyboardOverlaysContent
    val imeInset = if (Build.VERSION.SDK_INT >= 30) WindowInsets.imeAnimationTarget else WindowInsets.ime
    val imeBottomPxRaw = imeInset.getBottom(density)
    val imeTargetBottomPx = if (coveredByAddressEditor) 0 else imeBottomPxRaw
    val imeVisible = imeTargetBottomPx > 0
    val navBarBottomDp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var dockHeightPx by remember { mutableIntStateOf(0) }
    val dockHeightDp = with(density) { dockHeightPx.toDp() }
    val imeBottomDp = with(density) { imeTargetBottomPx.toDp() }
    val dockShouldHide = hideDock || state.chromeHidden || (imeVisible && !overlayKeyboard && !state.showNewTabHome)
    var dockSettledVisible by remember { mutableStateOf(!dockShouldHide) }
    val visibleDockDp = if (hideDock || dockShouldHide) 0.dp else dockHeightDp
    val geckoBottomPaddingDp = when {
        hideDock -> 0.dp
        !overlayKeyboard && imeVisible -> imeBottomDp
        dockShouldHide || !dockSettledVisible -> navBarBottomDp
        else -> dockHeightDp
    }
    val incognitoLocked = activeTab.incognito &&
        state.customization.biometricLockIncognito &&
        !biometricState.incognitoUnlocked

    LaunchedEffect(imeTargetBottomPx, activeTab.id, state.showNewTabHome, overlayKeyboard) {
        if (!overlayKeyboard && !state.showNewTabHome && imeTargetBottomPx > 0) {
            delay(90L)
            viewModel.geckoEngine.sendTabCommand("ensureFocusedInputVisible", activeTab.id)
        }
    }

    if (incognitoLocked) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.canvas),
        ) {
            BiometricLockGate(
                title = stringResource(R.string.tabs_private_locked_title),
                subtitle = stringResource(R.string.browser_private_locked_detail),
                onUnlock = { activity?.let(viewModel.integrations::unlockIncognito) },
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.canvas),
        ) {
            if (!hideChromeForMedia) {
                BrowserHeaderStrips(
                    state = state,
                    activeTab = activeTab,
                    isOffline = isOffline,
                    incogProxyName = incogProxyName,
                    offlineOriginalUrl = offlineOriginalUrl,
                    offlineItem = offlineItem,
                    viewModel = viewModel,
                    onOpenSiteInfo = onOpenSiteInfo,
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                BrowserMainViewportContent(
                    state = state,
                    activeTab = activeTab,
                    loadHasTransition = loadStatus.hasTransition,
                    coveredByAddressEditor = coveredByAddressEditor,
                    geckoBottomPaddingDp = geckoBottomPaddingDp,
                    visibleDockDp = visibleDockDp,
                    viewModel = viewModel,
                    onOpenReaderSettings = onOpenReaderSettings,
                )

                state.activeTextSelection?.let { sel ->
                    TextSelectionActionsBar(
                        selection = sel,
                        visibleDockDp = visibleDockDp,
                        overlayKeyboard = overlayKeyboard,
                        onTranslate = { viewModel.pointText.openPointTextTranslation(sel.text) },
                        onAskAgent = { viewModel.pointText.attachQuoteToAgent(sel.text) },
                        onCopy = { viewModel.geckoEngine.selection.copyActiveSelection() },
                        onPaste = { viewModel.geckoEngine.selection.pasteActiveSelection() },
                        onClear = { viewModel.geckoEngine.selection.clearActiveSelection() },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                val showPdfOcrChip = activeTab.isPdfPage && !state.showNewTabHome && !isOffline
                if (showPdfOcrChip && !hideDock && !dockShouldHide) {
                    PdfOcrFloatingChip(
                        onClick = viewModel.docs::openActiveWebPdfInViewer,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }

                if (findState.visible && !hideChromeForMedia && !state.showNewTabHome) {
                    BrowserFindInPageBar(
                        findState = findState,
                        onQueryChange = viewModel.mediaFind::updateFindQuery,
                        onPrev = viewModel.mediaFind::findPrevious,
                        onNext = viewModel.mediaFind::findNext,
                        onToggleCase = viewModel.mediaFind::toggleFindMatchCase,
                        onClose = viewModel.mediaFind::closeFindInPage,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = visibleDockDp + 4.dp),
                    )
                }

                if (!hideDock) {
                    AnimatedBottomDockHost(
                        dockShouldHide = dockShouldHide,
                        dockHeightPx = dockHeightPx,
                        onHeightChanged = { h -> if (h > 0 && h != dockHeightPx) dockHeightPx = h },
                        onSettledVisibleChanged = { settled -> dockSettledVisible = settled },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        BottomBrowserDock(
                            state = state,
                            isOffline = isOffline,
                            isLoading = loadStatus.isLoading,
                            pageProgress = viewModel.pageProgress,
                            translationProgress = viewModel.translationProgress,
                            overlayKeyboard = overlayKeyboard,
                            onOpenAddressEditor = { viewModel.chrome.openAddressEditor() },
                            onOpenSiteInfo = onOpenSiteInfo,
                            onReloadOrStop = {
                                if (loadStatus.isLoading) viewModel.tabs.stopLoadingActivePage()
                                else viewModel.tabs.reloadActivePage()
                            },
                            onBack = viewModel.tabs::browserBack,
                            onForward = { viewModel.geckoEngine.goForward(activeTab.id) },
                            onOpenTabs = {
                                viewModel.integrations.capturePreviewForTab(activeTab.id, activeTab.incognito)
                                viewModel.chrome.selectTabsCollection(if (activeTab.incognito) 1 else 0)
                                viewModel.chrome.navigateScreen(MBrowserScreen.TABS)
                            },
                            onOpenAgent = { viewModel.agent.openAgentSheet() },
                            onOpenMenu = onOpenMenu,
                            onToggleTranslationOriginal = { viewModel.pageTranslation.toggleActiveTabTranslationOriginal() },
                            onOpenTranslator = onOpenTranslator,
                            onAbortTranslation = { viewModel.pageTranslation.abortTranslation() },
                            onHideTranslationBar = { viewModel.profiles.hideTranslationBar() },
                        )
                    }
                }
            }

            val showOfflineFooter = isOffline && !state.showNewTabHome && state.missingOfflineEntry == null && !activeTab.readerMode
            if (showOfflineFooter) {
                OfflineFooterActions(
                    state = state,
                    activeTab = activeTab,
                    offlineOriginalUrl = offlineOriginalUrl,
                    offlineItem = offlineItem,
                    overlayKeyboard = overlayKeyboard,
                    viewModel = viewModel,
                    onOpenTranslator = onOpenTranslator,
                )
            }
        }
    }
}

@Composable
private fun BrowserMainViewportContent(
    state: MBrowserUiState,
    activeTab: BrowserTabState,
    loadHasTransition: Boolean,
    coveredByAddressEditor: Boolean,
    geckoBottomPaddingDp: Dp,
    visibleDockDp: Dp,
    viewModel: MBrowserViewModel,
    onOpenReaderSettings: () -> Unit,
) {
    when {
        state.missingOfflineEntry != null -> MissingOfflineStateView(
            entry = state.missingOfflineEntry,
            onOpenOriginal = { viewModel.tabs.navigateToInput(state.missingOfflineEntry.url) },
            onBack = viewModel.tabs::browserBack,
        )
        state.showNewTabHome && activeTab.incognito -> IncognitoNewTabStateView(visibleDockDp = visibleDockDp)
        state.showNewTabHome -> NewTabHomeSurface(state = state, viewModel = viewModel, bottomContentPadding = visibleDockDp)
        activeTab.readerMode -> ReaderModeSurface(
            state = state,
            onExitReader = { viewModel.tabs.toggleReaderMode() },
            onOpenSettings = onOpenReaderSettings,
        )
        activeTab.sleeping -> SleepingTabStateView(
            title = activeTab.title,
            visibleDockDp = visibleDockDp,
            onResume = { viewModel.tabs.toggleSleepTab(activeTab.id) },
        )
        else -> WebPageViewportLayer(
            state = state,
            activeTab = activeTab,
            loadHasTransition = loadHasTransition,
            coveredByAddressEditor = coveredByAddressEditor,
            geckoBottomPaddingDp = geckoBottomPaddingDp,
            visibleDockDp = visibleDockDp,
            viewModel = viewModel,
        )
    }
}

@Composable
private fun WebPageViewportLayer(
    state: MBrowserUiState,
    activeTab: BrowserTabState,
    loadHasTransition: Boolean,
    coveredByAddressEditor: Boolean,
    geckoBottomPaddingDp: Dp,
    visibleDockDp: Dp,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val fullscreenState by viewModel.mediaFind.fullscreenState.collectAsStateWithLifecycle()
    val sessionEpoch = state.sessionVersions[activeTab.id] ?: 0
    val session = remember(activeTab.id, activeTab.desktopMode, activeTab.incognito, sessionEpoch) {
        viewModel.geckoEngine.getOrCreateSession(activeTab, state.fingerprintConfig)
    }
    var pullProgress by remember(activeTab.id) { mutableStateOf(0f) }
    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().padding(bottom = geckoBottomPaddingDp)) {
            GeckoViewport(
                session = session,
                resumeCounter = state.foregroundResumeCounter,
                coveredByAddressEditor = coveredByAddressEditor ||
                    loadHasTransition ||
                    !activeTab.lastLoadError.isNullOrBlank(),
                dynamicToolbarMaxHeightPx = 0,
                verticalClippingPx = 0,
                scrollSensitivity = state.customization.chromeScrollSensitivity,
                revealMode = state.customization.chromeRevealMode,
                onVerticalScroll = { down -> viewModel.chrome.onBrowserVerticalScroll(activeTab.id, down) },
                onMultiTap = viewModel.chrome::onBrowserPageMultiTap,
                isAtTopProvider = {
                    !fullscreenState.isFullscreen &&
                        !activeTab.isOffline &&
                        !activeTab.readerMode &&
                        !activeTab.frozen &&
                        viewModel.geckoEngine.pageActions.isTabAtScrollTop(activeTab.id)
                },
                isSettledAtTopProvider = {
                    !fullscreenState.isFullscreen &&
                        !activeTab.isOffline &&
                        !activeTab.readerMode &&
                        !activeTab.frozen &&
                        viewModel.geckoEngine.pageActions.isTabSettledAtScrollTop(activeTab.id)
                },
                pullToRefreshEnabled = state.customization.pullToRefreshEnabled,
                onPullProgress = { progress -> pullProgress = progress },
                onPullRefresh = viewModel.tabs::reloadActivePage,
                onAttachView = viewModel.geckoEngine.pageActions::attachGeckoView,
            )
        }
        if (pullProgress > 0.05f && !fullscreenState.isFullscreen) {
            PullToRefreshIndicatorStrip(
                progress = pullProgress,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        if (activeTab.frozen) {
            Surface(
                color = c.surface.copy(alpha = 0.96f),
                border = androidx.compose.foundation.BorderStroke(1.dp, c.divider),
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 620.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nav_tab_frozen),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.menu_unfreeze),
                        onClick = { viewModel.tabs.toggleFreezeActiveTab() },
                    )
                }
            }
        }
        if (!activeTab.lastLoadError.isNullOrBlank()) {
            TabLoadErrorOverlay(
                activeTab = activeTab,
                visibleDockDp = visibleDockDp,
                onRetry = viewModel.tabs::reloadActivePage,
                onOpenProxySettings = {
                    viewModel.chrome.selectPrivacyTab(1)
                    viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                },
                onOpenCached = viewModel.tabs::openCachedActivePage,
            )
        }
        ActivePageLoadOverlay(
            loadFlow = viewModel.activePageLoad,
            onStop = viewModel.tabs::stopLoadingActivePage,
            onRetry = viewModel.tabs::reloadActivePage,
            onRevealPage = viewModel.tabs::dismissActivePageLoadOverlay,
        )
    }
}

@Composable
private fun PdfOcrFloatingChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = MBrowserColors
    Surface(
        modifier = modifier.statusBarsPadding().padding(top = 12.dp, end = 12.dp),
        shape = RoundedCornerShape(20.dp),
        color = c.surface,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier
                .border(1.dp, c.divider, RoundedCornerShape(20.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(MBrowserIcons.TextScan, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
            Text(
                text = stringResource(R.string.browser_open_pdf_ocr),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = c.ink,
            )
        }
    }
}
