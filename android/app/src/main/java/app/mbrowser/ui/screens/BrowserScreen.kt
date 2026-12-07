@file:OptIn(
    ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.TranslationMode
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val STRIP_ENTER_MS = 340
private const val STRIP_FADE_IN_MS = 260
private const val STRIP_EXIT_MS = 300
private const val STRIP_FADE_OUT_MS = 200
private const val DOCK_HIDE_MS = 320
private const val DOCK_SHOW_MS = 360
private const val DOCK_COLLAPSE_ALPHA_WEIGHT = 0.45f
private const val DOCK_SETTLED_EPSILON = 0.01f
private const val DOCK_HIDDEN_ALPHA_THRESHOLD = 0.99f
private const val LOADER_REVEAL_MIN_PROGRESS = 20
private const val LOADER_REVEAL_MIN_ELAPSED_MS = 3_000L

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
    // Меняется только при старте и остановке загрузки; шаги прогресса читают листовые composable-функции.
    val loadStatus by viewModel.pageLoadStatus.collectAsStateWithLifecycle()
    val isOffline = activeTab.isOffline
    val offlineOriginalUrl = activeTab.offlineSourceUrl ?: state.readingList.firstOrNull { it.id == activeTab.offlineEntryId }?.url
    val offlineItem = remember(activeTab.offlineEntryId, state.readingList) {
        activeTab.offlineEntryId?.let { id -> state.readingList.firstOrNull { it.id == id } }
    }
    val hideDock = activeTab.readerMode || isOffline || state.missingOfflineEntry != null
    val incogProxyName = remember(state.proxyProfiles, state.incognitoDefaultProxyId) {
        state.proxyProfiles.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name ?: "SOCKS5"
    }
    val density = LocalDensity.current
    val overlayKeyboard = state.customization.keyboardOverlaysContent
    // Use imeAnimationTarget on API 30+ so SurfaceView only resizes ONCE per keyboard toggle
    // instead of 60-120fps synchronous compositor resizes during IME animation.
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
    val visibleDockDp = when {
        hideDock || dockShouldHide -> 0.dp
        else -> dockHeightDp
    }
    val geckoBottomPaddingDp = when {
        hideDock -> 0.dp
        !overlayKeyboard && imeVisible -> imeBottomDp
        dockShouldHide || !dockSettledVisible -> navBarBottomDp
        else -> dockHeightDp
    }

    LaunchedEffect(imeTargetBottomPx, activeTab.id, state.showNewTabHome, overlayKeyboard) {
        if (!overlayKeyboard && !state.showNewTabHome && imeTargetBottomPx > 0) {
            delay(90L)
            viewModel.geckoEngine.sendTabCommand("ensureFocusedInputVisible", activeTab.id)
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val stripShowEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val stripHideEasing = remember { CubicBezierEasing(0.4f, 0f, 0.2f, 1f) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
    ) {
        // Private strip (.private-strip) shown on incognito tabs unless chrome is hidden
        AnimatedVisibility(
            visible = activeTab.incognito && !state.chromeHidden && !activeTab.readerMode && !isOffline,
            enter = expandVertically(
                tween(if (reducedMotion) 0 else STRIP_ENTER_MS, easing = stripShowEasing),
            ) + fadeIn(tween(if (reducedMotion) 0 else STRIP_FADE_IN_MS)),
            exit = shrinkVertically(
                tween(if (reducedMotion) 0 else STRIP_EXIT_MS, easing = stripHideEasing),
            ) + fadeOut(tween(if (reducedMotion) 0 else STRIP_FADE_OUT_MS)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .background(c.privateQuiet)
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MBrowserIcons.Private,
                        contentDescription = null,
                        tint = c.privateInk,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Инкогнито",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.privateInk,
                    )
                }
                Text(
                    text = when {
                        activeTab.lastErrorIsProxy -> "Маршрут недоступен"
                        activeTab.incognitoProxyEnabled -> "Прокси · $incogProxyName"
                        else -> "Прямой"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.privateInk,
                    modifier = Modifier
                        .clip(MBrowserTokens.BadgeShape)
                        .clickable { viewModel.tabs.toggleIncognitoProxy(activeTab.id) }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        // Non-blocking insecure connection warning strip (shown for HTTP / TLS fallback / bad cert)
        val activeHost = remember(activeTab.url) {
            runCatching { Uri.parse(activeTab.url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        }
        val hasConnectionWarning = !activeTab.isConnectionSecure ||
            activeTab.url.startsWith("http://", true) ||
            !activeTab.insecureConnectionWarning.isNullOrBlank()
        val showInsecureStrip = !state.showNewTabHome &&
            !state.chromeHidden &&
            !activeTab.readerMode &&
            !isOffline &&
            activeTab.lastLoadError.isNullOrBlank() &&
            hasConnectionWarning &&
            activeHost !in state.dismissedInsecureHosts
        AnimatedVisibility(
            visible = showInsecureStrip,
            enter = expandVertically(
                tween(if (reducedMotion) 0 else STRIP_ENTER_MS, easing = stripShowEasing),
            ) + fadeIn(tween(if (reducedMotion) 0 else STRIP_FADE_IN_MS)),
            exit = shrinkVertically(
                tween(if (reducedMotion) 0 else STRIP_EXIT_MS, easing = stripHideEasing),
            ) + fadeOut(tween(if (reducedMotion) 0 else STRIP_FADE_OUT_MS)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.warning.copy(alpha = 0.14f))
                    .clickable(onClick = onOpenSiteInfo)
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = MBrowserIcons.Warning,
                    contentDescription = null,
                    tint = c.warning,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Соединение не защищено",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = c.warning,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeTab.insecureConnectionWarning
                            ?: "Данные передаются без шифрования HTTPS.",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (activeHost.isNotBlank()) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = "Скрыть предупреждение",
                        onClick = { viewModel.tabs.dismissInsecureWarningForHost(activeHost) },
                        tint = c.warning,
                    )
                }
            }
        }

        // Offline top bar (matches prototype.js `topBar("Офлайн-копия", "reading", iconLink("Ассистент", ...))`)
        val showOfflineView = isOffline && !state.showNewTabHome && state.missingOfflineEntry == null && !activeTab.readerMode
        if (showOfflineView) {
            MBrowserCompactTopBar(
                title = "Офлайн-копия",
                onBack = viewModel.tabs::browserBack,
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Agent,
                        contentDescription = "Ассистент",
                        onClick = { viewModel.agent.openAgentSheet() },
                    )
                }
            )
            val domain = remember(offlineOriginalUrl, activeTab.url) {
                val u = offlineOriginalUrl ?: activeTab.title
                runCatching { Uri.parse(u).host.orEmpty() }.getOrDefault("").ifBlank { u }
            }
            val savedTime = remember(offlineItem?.savedAtMs) {
                offlineItem?.savedAtMs?.let {
                    SimpleDateFormat("d MMMM, HH:mm", Locale("ru")).format(Date(it))
                }
            }
            val sizeLabel = offlineItem?.offlineSizeKb?.let { "$it КБ" } ?: ""
            Text(
                text = listOfNotNull(domain, savedTime?.let { "сохранено $it" }, sizeLabel.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        // Main Viewport
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.missingOfflineEntry != null -> {
                    val missing = state.missingOfflineEntry
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp)
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                    ) {
                        EmptyStateView(
                            icon = MBrowserIcons.Archive,
                            title = "Файл копии недоступен",
                            detail = "Копия «${missing.title}» отсутствует. Можно снова открыть исходную страницу и сохранить её.",
                            actionLabel = "Открыть оригинал",
                            onAction = { viewModel.tabs.navigateToInput(missing.url) },
                            secondaryActionLabel = "Назад",
                            onSecondaryAction = viewModel.tabs::browserBack,
                        )
                    }
                }

                state.showNewTabHome && activeTab.incognito -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp)
                            .align(Alignment.TopCenter)
                            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp + visibleDockDp),
                    ) {
                        EmptyStateView(
                            icon = MBrowserIcons.Private,
                            title = "Новая вкладка инкогнито",
                            detail = "Адрес или запрос можно ввести в нижней панели.",
                        )
                    }
                }

                state.showNewTabHome -> {
                    NewTabHomeSurface(state = state, viewModel = viewModel, bottomContentPadding = visibleDockDp)
                }

                activeTab.readerMode -> {
                    ReaderModeSurface(
                        state = state,
                        onExitReader = { viewModel.tabs.toggleReaderMode() },
                        onOpenSettings = onOpenReaderSettings,
                    )
                }

                activeTab.sleeping -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 640.dp)
                            .align(Alignment.TopCenter)
                            .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp + visibleDockDp),
                    ) {
                        EmptyStateView(
                            icon = MBrowserIcons.History,
                            title = "Спящая вкладка",
                            detail = "${activeTab.title}. Сохранена позиция чтения.",
                            actionLabel = "Возобновить",
                            onAction = { viewModel.tabs.toggleSleepTab(activeTab.id) },
                        )
                    }
                }

                else -> {
                    val sessionEpoch = state.sessionVersions[activeTab.id] ?: 0
                    val session = remember(activeTab.id, activeTab.desktopMode, activeTab.incognito, sessionEpoch) {
                        viewModel.geckoEngine.getOrCreateSession(activeTab, state.fingerprintConfig)
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = geckoBottomPaddingDp)
                        ) {
                            GeckoViewport(
                                session = session,
                                resumeCounter = state.foregroundResumeCounter,
                                coveredByAddressEditor = coveredByAddressEditor ||
                                    loadStatus.hasTransition ||
                                    !activeTab.lastLoadError.isNullOrBlank(),
                                dynamicToolbarMaxHeightPx = 0,
                                verticalClippingPx = 0,
                                scrollSensitivity = state.customization.chromeScrollSensitivity,
                                revealMode = state.customization.chromeRevealMode,
                                onVerticalScroll = { down -> viewModel.chrome.onBrowserVerticalScroll(activeTab.id, down) },
                                onMultiTap = viewModel.chrome::onBrowserPageMultiTap,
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
                                        text = "Страница заморожена · скрипты и анимации остановлены",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MBrowserTextButton(
                                        label = "Разморозить",
                                        onClick = { viewModel.tabs.toggleFreezeActiveTab() },
                                    )
                                }
                            }
                        }
                        if (!activeTab.lastLoadError.isNullOrBlank()) {
                            val isProxyErr = activeTab.lastErrorIsProxy
                            val host = remember(activeTab.url) {
                                runCatching { Uri.parse(activeTab.url).host.orEmpty() }.getOrDefault("").ifBlank { activeTab.url }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(c.canvas)
                                    .clickable(enabled = true, onClick = {}),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .widthIn(max = 640.dp)
                                        .align(Alignment.TopCenter)
                                        .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp + visibleDockDp),
                                ) {
                                    EmptyStateView(
                                        icon = MBrowserIcons.Warning,
                                        title = if (isProxyErr) "Прокси недоступен" else "Страница не загрузилась",
                                        detail = if (isProxyErr) {
                                            "Заданный маршрут не ответил. ${activeTab.lastLoadError}"
                                        } else {
                                            "$host · ${activeTab.lastLoadError}"
                                        },
                                        actionLabel = "Повторить",
                                        onAction = viewModel.tabs::reloadActivePage,
                                        secondaryActionLabel = when {
                                            isProxyErr || activeTab.incognito -> "Настройки прокси"
                                            else -> "Открыть кэш"
                                        },
                                        onSecondaryAction = if (isProxyErr || activeTab.incognito) {
                                            {
                                                viewModel.chrome.selectPrivacyTab(1)
                                                viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                                            }
                                        } else viewModel.tabs::openCachedActivePage,
                                    )
                                }
                            }
                        }
                        ActivePageLoadOverlay(
                            loadFlow = viewModel.activePageLoad,
                            onStop = viewModel.tabs::stopLoadingActivePage,
                            onRetry = viewModel.tabs::reloadActivePage,
                            onRevealPage = viewModel.tabs::dismissActivePageLoadOverlay,
                        )
                    }
                }
            }

            // Docked Selection Actions Bar (.selection-actions) above bottom dock
            state.activeTextSelection?.let { sel ->
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = visibleDockDp)
                        .background(c.surface)
                        .let { if (visibleDockDp == 0.dp) it.navBarBottomUnlessIme(overlayKeyboard) else it }
                ) {
                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        MBrowserTextButton(
                            label = "Перевести",
                            icon = MBrowserIcons.Lang,
                            onClick = { viewModel.pointText.openPointTextTranslation(sel.text) },
                        )
                        MBrowserTextButton(
                            label = "В чат",
                            onClick = { viewModel.pointText.attachQuoteToAgent(sel.text) },
                        )
                        MBrowserTextButton(
                            label = "Копировать",
                            onClick = { viewModel.geckoEngine.selection.copyActiveSelection() },
                        )
                        if (sel.isEditable) {
                            MBrowserTextButton(
                                label = "Вставить",
                                onClick = { viewModel.geckoEngine.selection.pasteActiveSelection() },
                            )
                        }
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = "Снять выделение",
                            onClick = { viewModel.geckoEngine.selection.clearActiveSelection() },
                        )
                    }
                }
            }

            val showPdfOcrChip = activeTab.isPdfPage && !state.showNewTabHome && !isOffline
            if (showPdfOcrChip && !hideDock && !dockShouldHide) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 12.dp, end = 12.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = c.surface,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .border(1.dp, c.divider, RoundedCornerShape(20.dp))
                            .clickable(onClick = viewModel.docs::openActiveWebPdfInViewer)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        androidx.compose.material3.Icon(
                            MBrowserIcons.TextScan,
                            contentDescription = null,
                            tint = c.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Открыть PDF · OCR",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = c.ink,
                        )
                    }
                }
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
                        overlayKeyboard = overlayKeyboard,
                        onOpenAddressEditor = { viewModel.chrome.openAddressEditor() },
                        onOpenSiteInfo = onOpenSiteInfo,
                        onReloadOrStop = {
                            if (loadStatus.isLoading) {
                                viewModel.tabs.stopLoadingActivePage()
                            } else {
                                viewModel.tabs.reloadActivePage()
                            }
                        },
                        onBack = viewModel.tabs::browserBack,
                        onForward = { viewModel.geckoEngine.goForward(activeTab.id) },
                        onOpenTabs = {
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

        // Offline footer actions (matches prototype.js lines 287-290)
        val showOfflineFooter = isOffline && !state.showNewTabHome && state.missingOfflineEntry == null && !activeTab.readerMode
        if (showOfflineFooter) {
            val showOfflineTranslation = activeTab.translationMode != TranslationMode.OFF &&
                !state.customization.translationBarHidden
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .let { if (!showOfflineTranslation) it.navBarBottomUnlessIme(overlayKeyboard) else it }
            ) {
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 640.dp)
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    MBrowserActionsRow {
                        MBrowserSecondaryButton(
                            label = "Перевести",
                            icon = MBrowserIcons.Lang,
                            onClick = onOpenTranslator,
                        )
                        offlineOriginalUrl?.takeIf { it.startsWith("http") }?.let { origUrl ->
                            MBrowserTextButton(
                                label = "Открыть оригинал",
                                onClick = { viewModel.tabs.navigateToInput(origUrl) },
                            )
                        }
                    }
                    (activeTab.offlineFilePath ?: offlineItem?.offlineHtmlPath)?.takeIf { it.isNotBlank() }?.let { path ->
                        Text(
                            text = "Файл · ${File(path).name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
            }
            if (showOfflineTranslation) {
                TranslationBarStrip(
                    tab = activeTab,
                    state = state,
                    onToggleOriginal = { viewModel.pageTranslation.toggleActiveTabTranslationOriginal() },
                    onOpenTranslator = onOpenTranslator,
                    onAbortTranslation = { viewModel.pageTranslation.abortTranslation() },
                    onHide = { viewModel.profiles.hideTranslationBar() },
                    modifier = Modifier.navBarBottomUnlessIme(overlayKeyboard),
                )
            }
        }
    }
}

@Composable
private fun AnimatedBottomDockHost(
    dockShouldHide: Boolean,
    dockHeightPx: Int,
    onHeightChanged: (Int) -> Unit,
    onSettledVisibleChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val motion = !LocalReducedMotion.current
    val showEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val hideEasing = remember { CubicBezierEasing(0.4f, 0f, 0.2f, 1f) }
    val collapseFraction by animateFloatAsState(
        targetValue = if (dockShouldHide) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (!motion) 0 else if (dockShouldHide) DOCK_HIDE_MS else DOCK_SHOW_MS,
            easing = if (dockShouldHide) hideEasing else showEasing,
        ),
        label = "browserDockCollapse",
    )
    val settledVisible = !dockShouldHide && collapseFraction <= DOCK_SETTLED_EPSILON
    LaunchedEffect(settledVisible) {
        onSettledVisibleChanged(settledVisible)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChanged(it.height) }
            .graphicsLayer {
                translationY = dockHeightPx * collapseFraction
                alpha = if (collapseFraction >= DOCK_HIDDEN_ALPHA_THRESHOLD && dockHeightPx > 0) {
                    0f
                } else {
                    (1f - collapseFraction * DOCK_COLLAPSE_ALPHA_WEIGHT).coerceIn(0f, 1f)
                }
            }
    ) {
        content()
    }
}

private class GeckoViewportTouchHelper(
    private val touchSlop: Float,
    private val density: Float,
    private val onScrollChanged: () -> ((Boolean) -> Unit),
    private val onMultiTapChanged: () -> ((Int) -> Unit),
    private val sensitivityProvider: () -> ChromeScrollSensitivity,
    private val revealModeProvider: () -> ChromeRevealMode,
    private val coveredProvider: () -> Boolean,
) {
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var accumDy = 0f
    private var trackingScroll = false
    private var triggeredDir = 0
    private var tapCandidate = false
    private var tapDownTime = 0L
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapCount = 0
    private var lastTapUpTime = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f

    fun onTouch(event: MotionEvent) {
        if (coveredProvider()) {
            resetAll()
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> resetAll()
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP -> handleUp(event)
            MotionEvent.ACTION_CANCEL -> resetAll()
        }
    }

    private fun handleDown(event: MotionEvent) {
        downX = event.x
        downY = event.y
        lastY = event.y
        accumDy = 0f
        trackingScroll = true
        triggeredDir = 0
        tapCandidate = true
        tapDownTime = event.eventTime
        tapDownX = event.x
        tapDownY = event.y
        val maxRadius = MAX_TAP_RADIUS_DP * density
        val expired = event.eventTime - lastTapUpTime > MAX_INTER_TAP_GAP_MS
        val movedFar = hypot(event.x - lastTapUpX, event.y - lastTapUpY) > maxRadius
        if (tapCount > 0 && (expired || movedFar)) {
            tapCount = 0
        }
    }

    private fun handleMove(event: MotionEvent) {
        if (tapCandidate && (abs(event.x - tapDownX) > touchSlop || abs(event.y - tapDownY) > touchSlop)) {
            tapCandidate = false
        }
        if (!trackingScroll || event.pointerCount != 1) return
        val dx = event.x - downX
        val dyTotal = event.y - downY
        val stepDy = event.y - lastY
        lastY = event.y
        if (abs(dyTotal) > touchSlop && abs(dyTotal) > abs(dx) * VERTICAL_AXIS_BIAS) {
            accumDy = if (accumDy != 0f && (accumDy > 0f) != (stepDy > 0f)) stepDy else accumDy + stepDy
            val sensitivity = sensitivityProvider()
            val hideThresholdPx = sensitivity.hideThresholdDp * density
            val showThresholdPx = sensitivity.showThresholdDp * density
            if (accumDy <= -hideThresholdPx) {
                accumDy = 0f
                if (triggeredDir != 1) {
                    triggeredDir = 1
                    onScrollChanged()(true)
                }
            } else if (accumDy >= showThresholdPx) {
                accumDy = 0f
                if (triggeredDir != -1) {
                    triggeredDir = -1
                    onScrollChanged()(false)
                }
            }
        }
    }

    private fun handleUp(event: MotionEvent) {
        trackingScroll = false
        val isTap = tapCandidate && (event.eventTime - tapDownTime) <= MAX_TAP_DURATION_MS
        tapCandidate = false
        if (!isTap) {
            tapCount = 0
            return
        }
        tapCount += 1
        lastTapUpTime = event.eventTime
        lastTapUpX = event.x
        lastTapUpY = event.y
        when (revealModeProvider()) {
            ChromeRevealMode.TRIPLE_TAP_ONLY -> if (tapCount >= TRIPLE_TAP_COUNT) {
                tapCount = 0
                onMultiTapChanged()(TRIPLE_TAP_COUNT)
            }
            ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            ChromeRevealMode.DOUBLE_TAP_ONLY -> if (tapCount >= DOUBLE_TAP_COUNT) {
                tapCount = 0
                onMultiTapChanged()(DOUBLE_TAP_COUNT)
            }
            ChromeRevealMode.MANUAL_ONLY -> tapCount = 0
        }
    }

    private fun resetAll() {
        trackingScroll = false
        tapCandidate = false
        tapCount = 0
    }

    private companion object {
        const val MAX_TAP_DURATION_MS = 300L
        const val MAX_INTER_TAP_GAP_MS = 420L
        const val MAX_TAP_RADIUS_DP = 48f
        const val VERTICAL_AXIS_BIAS = 1.4f
        const val DOUBLE_TAP_COUNT = 2
        const val TRIPLE_TAP_COUNT = 3
    }
}

@Composable
private fun GeckoViewport(
    session: GeckoSession,
    resumeCounter: Int,
    coveredByAddressEditor: Boolean,
    dynamicToolbarMaxHeightPx: Int,
    verticalClippingPx: Int,
    scrollSensitivity: ChromeScrollSensitivity,
    revealMode: ChromeRevealMode,
    onVerticalScroll: (scrollingDown: Boolean) -> Unit,
    onMultiTap: (tapCount: Int) -> Unit,
) {
    val onScrollChanged by rememberUpdatedState(onVerticalScroll)
    val onTapChanged by rememberUpdatedState(onMultiTap)
    val currentSensitivity by rememberUpdatedState(scrollSensitivity)
    val currentRevealMode by rememberUpdatedState(revealMode)
    val covered by rememberUpdatedState(coveredByAddressEditor)
    val lastMaxHeightHolder = remember { intArrayOf(-1) }
    val lastClippingHolder = remember { intArrayOf(Int.MIN_VALUE) }
    val lastResumeCounter = remember { intArrayOf(resumeCounter) }
    val lastA11yCovered = remember { intArrayOf(-1) }
    AndroidView(
        factory = { context ->
            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            val helper = GeckoViewportTouchHelper(
                touchSlop = touchSlop,
                density = context.resources.displayMetrics.density,
                onScrollChanged = { onScrollChanged },
                onMultiTapChanged = { onTapChanged },
                sensitivityProvider = { currentSensitivity },
                revealModeProvider = { currentRevealMode },
                coveredProvider = { covered },
            )
            GeckoView(context).apply {
                setOnTouchListener { _, event ->
                    helper.onTouch(event)
                    false
                }
            }
        },
        update = { view ->
            val sessionChanged = view.session !== session
            if (sessionChanged) {
                if (view.session != null) view.releaseSession()
                view.setSession(session)
            }
            val resumeChanged = resumeCounter != lastResumeCounter[0]
            if (resumeChanged) lastResumeCounter[0] = resumeCounter
            if ((sessionChanged || resumeChanged) && session.isOpen) {
                session.setActive(true)
                session.setFocused(true)
            }
            if (lastMaxHeightHolder[0] != dynamicToolbarMaxHeightPx) {
                lastMaxHeightHolder[0] = dynamicToolbarMaxHeightPx
                view.setDynamicToolbarMaxHeight(dynamicToolbarMaxHeightPx)
            }
            if (lastClippingHolder[0] != verticalClippingPx) {
                lastClippingHolder[0] = verticalClippingPx
                view.setVerticalClipping(verticalClippingPx)
            }
            val coveredFlag = if (coveredByAddressEditor) 1 else 0
            if (lastA11yCovered[0] != coveredFlag) {
                lastA11yCovered[0] = coveredFlag
                view.importantForAccessibility = if (coveredByAddressEditor) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                } else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        },
        onRelease = { view -> if (view.session != null) view.releaseSession() },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Читает активную загрузку сам, чтобы её шаги не перекомпоновывали весь экран сайта. */
@Composable
private fun ActivePageLoadOverlay(
    loadFlow: StateFlow<PageLoadState?>,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onRevealPage: () -> Unit,
) {
    val loadState by loadFlow.collectAsStateWithLifecycle()
    loadState?.let {
        PageTransitionLoaderOverlay(
            loadState = it,
            onStop = onStop,
            onRetry = onRetry,
            onRevealPage = onRevealPage,
        )
    }
}

/** Полоса прогресса в панели: единственный потребитель шагов прогресса страницы. */
@Composable
private fun DockProgressBar(progressFlow: StateFlow<Int>) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    if (progress in 1..99) {
        val c = MBrowserColors
        MBrowserProgressBar(
            progress = progress / 100f,
            height = 3.dp,
            color = c.accent,
            trackColor = c.surfaceQuiet,
        )
    }
}

@Composable
private fun PageTransitionLoaderOverlay(
    loadState: PageLoadState,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onRevealPage: () -> Unit,
) {
    val c = MBrowserColors
    var nowMs by remember(loadState.startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(loadState.startedAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(100L)
        }
    }
    val elapsedMs = (nowMs - loadState.startedAtMs).coerceAtLeast(0L)
    val elapsedText = String.format(Locale.US, "%.1f с", elapsedMs / 1000f)
    val logListState = rememberLazyListState()
    LaunchedEffect(loadState.logs.size) {
        if (loadState.logs.isNotEmpty()) {
            logListState.scrollToItem(loadState.logs.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .clickable(enabled = true, onClick = {})
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accentQuiet),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MBrowserIcons.Globe,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = loadState.host.ifBlank { "Загрузка страницы" },
                        style = MaterialTheme.typography.titleLarge,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = loadState.targetUrl,
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(
                    progress = { (loadState.progress.coerceIn(1, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = if (loadState.isInsecureWarning) c.warning else c.accent,
                    trackColor = c.surfaceQuiet,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = loadState.stageLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.ink,
                    )
                    Text(
                        text = "${loadState.progress}% · $elapsedText",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                }
            }

            // 2x2 Live Telemetry Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LoaderMetricTile(
                    label = "Маршрут",
                    value = loadState.routeLabel,
                    modifier = Modifier.weight(1f),
                )
                LoaderMetricTile(
                    label = "Протокол",
                    value = loadState.protocolLabel,
                    warning = loadState.isInsecureWarning,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LoaderMetricTile(
                    label = "Время ожидания",
                    value = elapsedText,
                    modifier = Modifier.weight(1f),
                )
                LoaderMetricTile(
                    label = "Блокировки / редиректы",
                    value = "${loadState.blockedCount} / ${loadState.redirectedCount}",
                    modifier = Modifier.weight(1f),
                )
            }

            if (loadState.isInsecureWarning) {
                StatusBox(
                    title = "Незащищённое соединение",
                    detail = "Страница открывается по HTTP без шифрования TLS.",
                    tone = SemanticTone.WARNING,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(MBrowserTokens.CardShape)
                    .background(c.surface)
                    .border(1.dp, c.divider, MBrowserTokens.CardShape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Журнал загрузки",
                    style = MaterialTheme.typography.titleSmall,
                    color = c.ink,
                )
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                LazyColumn(
                    state = logListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(loadState.logs) { entry ->
                        Text(
                            text = "[+${entry.elapsedMs} мс] ${entry.stage}: ${entry.message}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            ),
                            color = if (entry.isWarning) c.warning else c.inkSecondary,
                        )
                    }
                }
            }

            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Остановить",
                    icon = MBrowserIcons.Stop,
                    onClick = onStop,
                )
                MBrowserTextButton(
                    label = "Повторить",
                    icon = MBrowserIcons.Refresh,
                    onClick = onRetry,
                )
                if (loadState.progress >= LOADER_REVEAL_MIN_PROGRESS || elapsedMs >= LOADER_REVEAL_MIN_ELAPSED_MS) {
                    MBrowserTextButton(
                        label = "Показать страницу",
                        onClick = onRevealPage,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoaderMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(c.surfaceQuiet)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (warning) c.warning else c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TranslationBarStrip(
    tab: app.mbrowser.data.BrowserTabState,
    state: MBrowserUiState,
    onToggleOriginal: () -> Unit,
    onOpenTranslator: () -> Unit,
    onAbortTranslation: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val langLabel = translationLanguageLabel(tab.targetLanguage)
    val prog = state.translationProgress
    val busy = state.isTranslating || prog.active
    val workers = prog.activeTextWorkers + prog.activeImageWorkers

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(c.surface),
    ) {
        if (busy) {
            MBrowserProgressBar(
                progress = prog.overallFraction,
                height = 3.dp,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenTranslator)
                .padding(start = 15.dp, end = 4.dp, top = 4.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = MBrowserIcons.Lang,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                val titleText = when {
                    busy -> {
                        val pct = if (prog.overallFraction != null) " · ${prog.percent}%" else ""
                        "${state.translationStage?.label ?: prog.stage.label}$pct"
                    }
                    tab.translationShowingOriginal -> "Оригинал"
                    else -> "Перевод на странице"
                }
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detailLine = remember(busy, prog, langLabel, workers) {
                    if (busy) {
                        buildList {
                            if (prog.totalTextBlocks > 0) {
                                add("Текст ${prog.completedTextBlocks}/${prog.totalTextBlocks}")
                            }
                            if (prog.totalImages > 0) {
                                val imgExtra = if (prog.activeImageWorkers > 0) " (${prog.activeImageWorkers} в работе)" else ""
                                add("Фото ${prog.completedImages}/${prog.totalImages}$imgExtra")
                            }
                            if (workers > 1) add("Потоков: $workers")
                            add("→ $langLabel")
                        }.joinToString(" · ")
                    } else {
                        val modeLabel = state.translationSettings.effectivePipelineMode().shortLabel
                        buildList {
                            add("$modeLabel · Язык → $langLabel")
                            if (prog.completedTextBlocks > 0) add("Текст: ${prog.completedTextBlocks}")
                            if (prog.completedImages > 0) add("Фото: ${prog.completedImages}")
                        }.joinToString(" · ")
                    }
                }
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tab.translationUsesGoogle && !tab.translationShowingOriginal) GoogleTranslationAttribution()
            }
            if (busy) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Stop,
                    contentDescription = "Остановить перевод",
                    onClick = onAbortTranslation,
                    tint = c.error,
                )
            } else {
                MBrowserTextButton(
                    label = if (tab.translationShowingOriginal) "Перевод" else "Оригинал",
                    onClick = onToggleOriginal,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = "Параметры перевода",
                onClick = onOpenTranslator,
            )
            MBrowserIconButton(
                icon = MBrowserIcons.Collapse,
                contentDescription = "Свернуть плашку перевода",
                onClick = onHide,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
private fun BottomBrowserDock(
    state: MBrowserUiState,
    isOffline: Boolean,
    isLoading: Boolean,
    pageProgress: StateFlow<Int>,
    overlayKeyboard: Boolean,
    onOpenAddressEditor: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onReloadOrStop: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenMenu: () -> Unit,
    onToggleTranslationOriginal: () -> Unit,
    onOpenTranslator: () -> Unit,
    onAbortTranslation: () -> Unit,
    onHideTranslationBar: () -> Unit,
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val newTab = state.showNewTabHome
    val showTranslationBar = !newTab &&
        (tab.translationMode != TranslationMode.OFF || state.isTranslating || state.translationProgress.active) &&
        !state.customization.translationBarHidden

    val hostLabel = remember(tab.url, newTab, isOffline) {
        when {
            newTab -> ""
            isOffline -> "Офлайн-копия · ${tab.title}"
            else -> runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        }
    }

    val tabCount = remember(state.tabs, tab.incognito) {
        if (tab.incognito) state.tabs.count { it.incognito } else state.tabs.count { !it.incognito }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface)
            .navBarBottomUnlessIme(overlayKeyboard)
    ) {
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        if (showTranslationBar) {
            TranslationBarStrip(
                tab = tab,
                state = state,
                onToggleOriginal = onToggleTranslationOriginal,
                onOpenTranslator = onOpenTranslator,
                onAbortTranslation = onAbortTranslation,
                onHide = onHideTranslationBar,
            )
        }

        if (!newTab) DockProgressBar(pageProgress)

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val dockHPad = if (maxWidth < 345.dp) 8.dp else 12.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 584.dp)
                    .align(Alignment.Center)
                    .padding(start = dockHPad, end = dockHPad, top = 6.dp),
            ) {
                // .address-shell (48dp min height, 16dp radius, surfaceQuiet bg, refined outline)
                val shellShape = RoundedCornerShape(16.dp)
                val shellBorderColor = if (c.isHighContrast) c.controlOutline else c.divider
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MBrowserTokens.TouchTarget)
                        .clip(shellShape)
                        .background(c.surfaceQuiet)
                        .border(c.controlBorderWidth, shellBorderColor, shellShape),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (newTab) {
                        Box(
                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (tab.incognito) MBrowserIcons.Private else MBrowserIcons.Search,
                                contentDescription = null,
                                tint = if (tab.incognito) c.privateInk else c.inkSecondary,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    } else {
                        val insecureSite = !isOffline && (
                            !tab.isConnectionSecure ||
                                tab.url.startsWith("http://", true) ||
                                !tab.insecureConnectionWarning.isNullOrBlank()
                        )
                        MBrowserIconButton(
                            icon = when {
                                tab.incognito -> MBrowserIcons.Private
                                isOffline -> MBrowserIcons.Archive
                                insecureSite -> MBrowserIcons.Warning
                                else -> MBrowserIcons.Site
                            },
                            contentDescription = "О сайте",
                            onClick = onOpenSiteInfo,
                            tint = when {
                                tab.incognito -> c.privateInk
                                insecureSite -> c.warning
                                else -> c.inkSecondary
                            },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MBrowserTokens.TouchTarget)
                            .clickable(onClick = onOpenAddressEditor),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = if (hostLabel.isBlank()) "Поиск или адрес" else hostLabel,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!newTab && !isOffline) {
                        MBrowserIconButton(
                            icon = if (isLoading) MBrowserIcons.Stop else MBrowserIcons.Refresh,
                            contentDescription = if (isLoading) "Остановить" else "Обновить",
                            onClick = onReloadOrStop,
                            tint = c.ink,
                        )
                    }
                }

                // .dock-actions (5 equal-width 48dp circular targets)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val canNavigateBack = tab.canGoBack || !newTab
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Back,
                            contentDescription = "Назад",
                            enabled = canNavigateBack,
                            onClick = onBack,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Forward,
                            contentDescription = "Вперёд",
                            enabled = tab.canGoForward,
                            onClick = onForward,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(MBrowserTokens.TouchTarget)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .clickable(onClick = onOpenTabs),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 19.dp)
                                    .height(18.dp)
                                    .border(1.5.dp, c.ink, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 3.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "$tabCount",
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                    color = c.ink,
                                )
                            }
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Agent,
                            contentDescription = "Ассистент",
                            onClick = onOpenAgent,
                            tint = c.ink,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.More,
                            contentDescription = "Меню браузера",
                            onClick = onOpenMenu,
                            tint = c.ink,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NewTabHomeSurface(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    bottomContentPadding: Dp = 0.dp,
) {
    val c = MBrowserColors
    val cust = state.customization
    val pinnedBookmarks = remember(state.bookmarks) { state.bookmarks.filter { it.pinnedOnNewTab } }

    val customBackground = cust.homeBackgroundType != HomeBackgroundType.THEME_SURFACE
    val baseBgColor = when (cust.homeBackgroundType) {
        HomeBackgroundType.CUSTOM_COLOR -> parseHexColor(cust.homeBackgroundColorHex, c.canvas)
        else -> c.canvas
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val wallpaperPixels = with(androidx.compose.ui.platform.LocalDensity.current) {
        maxOf(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx()
    }
    val backgroundPath = cust.homeBackgroundImagePath.takeIf {
        cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE && cust.homeWallpaperPreset == "Своё изображение"
    }
    val bgBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, backgroundPath, wallpaperPixels) {
        value = loadSampledBitmap(wallpaperPixels, path = backgroundPath)?.asImageBitmap()
    }
    val imageAlignment = when (cust.homeWallpaperPosition) {
        "Сверху" -> Alignment.TopCenter
        "Снизу" -> Alignment.BottomCenter
        else -> Alignment.Center
    }

    val panelHidden = cust.homeTextPanelStyle == "Скрыта"
    val panelAlpha = cust.homeTextPanelOpacity.coerceIn(0, 100) / 100f
    val lightPanelBase = if (c.isHighContrast) MBrowserTokens.LightHcCanvas else MBrowserTokens.LightCanvas
    val darkPanelBase = if (c.isHighContrast) MBrowserTokens.DarkHcCanvas else MBrowserTokens.DarkCanvas
    val panelBg = when {
        panelHidden -> Color.Transparent
        !customBackground && cust.homeTextPanelStyle == "Из темы" -> Color.Transparent
        cust.homeTextPanelStyle == "Светлая" -> lightPanelBase.copy(alpha = panelAlpha)
        cust.homeTextPanelStyle == "Тёмная" -> darkPanelBase.copy(alpha = panelAlpha)
        else -> c.canvas.copy(alpha = panelAlpha)
    }
    val panelInk = when {
        !panelHidden && cust.homeTextPanelStyle == "Светлая" -> if (c.isHighContrast) MBrowserTokens.LightHcInk else MBrowserTokens.LightInk
        !panelHidden && cust.homeTextPanelStyle == "Тёмная" -> if (c.isHighContrast) MBrowserTokens.DarkHcInk else MBrowserTokens.DarkInk
        else -> c.ink
    }
    val panelMuted = when {
        !panelHidden && cust.homeTextPanelStyle == "Светлая" ->
            if (c.isHighContrast) MBrowserTokens.LightHcInkSecondary else MBrowserTokens.LightInkSecondary
        !panelHidden && cust.homeTextPanelStyle == "Тёмная" ->
            if (c.isHighContrast) MBrowserTokens.DarkHcInkSecondary else MBrowserTokens.DarkInkSecondary
        else -> c.inkSecondary
    }
    val hasShownPanel = !panelHidden && (customBackground || cust.homeTextPanelStyle != "Из темы")

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(baseBgColor)
    ) {
        if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
            val wallpaper = bgBitmap
            if (wallpaper != null) {
                Image(
                    bitmap = wallpaper,
                    contentDescription = "Фон стартовой страницы",
                    contentScale = ContentScale.Crop,
                    alignment = imageAlignment,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BuiltInWallpaperCanvas(preset = cust.homeWallpaperPreset, isDark = c.isDark)
            }
            if (cust.homeBackgroundDimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = cust.homeBackgroundDimAlpha.coerceIn(0f, 1f)))
                )
            }
        }

        val outerHPad = if (maxWidth < 345.dp) 16.dp else if (maxWidth >= 580.dp) 32.dp else 20.dp

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(
                start = if (customBackground) 12.dp else 0.dp,
                top = if (customBackground) 12.dp else 0.dp,
                end = if (customBackground) 12.dp else 0.dp,
                bottom = (if (customBackground) 12.dp else 0.dp) + bottomContentPadding,
            ),
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(if (customBackground) MBrowserTokens.ControlShape else RoundedCornerShape(0.dp))
                        .background(panelBg)
                        .padding(horizontal = outerHPad, vertical = 18.dp),
                ) {
                    // .home-top: Brand mark + Profile link
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MBrowserMark(
                                modifier = Modifier.size(28.dp),
                                showContainer = !hasShownPanel,
                                strokeColor = if (hasShownPanel) panelInk else c.ink,
                                barColor = if (hasShownPanel) panelInk.copy(alpha = 0.72f) else c.accent,
                            )
                            Text(
                                text = "MBrowser",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = if (hasShownPanel) panelInk else c.accent,
                            )
                        }

                        val avatarBitmap by produceState<android.graphics.Bitmap?>(null, state.activeProfile.avatarPath) {
                            value = loadSampledBitmap(96, path = state.activeProfile.avatarPath)
                        }
                        val profileChipShape = RoundedCornerShape(999.dp)
                        val profileChipBg = if (hasShownPanel) panelInk.copy(alpha = 0.08f) else c.surface
                        Row(
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .clip(profileChipShape)
                                .background(profileChipBg)
                                .let {
                                    if (!hasShownPanel) it.border(c.controlBorderWidth, c.divider, profileChipShape) else it
                                }
                                .clickable { viewModel.chrome.navigateScreen(MBrowserScreen.PROFILES) }
                                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val loadedAvatar = avatarBitmap
                            if (loadedAvatar != null) {
                                Image(
                                    bitmap = loadedAvatar.asImageBitmap(),
                                    contentDescription = "Аватар профиля ${state.activeProfile.name}",
                                    modifier = Modifier.size(26.dp).clip(CircleShape),
                                    contentScale = ContentScale.Crop,
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(if (hasShownPanel) panelInk.copy(alpha = 0.16f) else c.accentQuiet),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = state.activeProfile.initials,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (hasShownPanel) panelInk else c.accent,
                                    )
                                }
                            }
                            Text(
                                text = state.activeProfile.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (hasShownPanel) panelInk else c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // .home-heading: Editorial Serif Title + optional pencil before first configuration
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 28.dp, bottom = 16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Новая вкладка",
                                style = MaterialTheme.typography.displaySmall,
                                color = panelInk,
                                modifier = Modifier.weight(1f),
                            )
                            if (!cust.homeConfigured) {
                                MBrowserIconButton(
                                    icon = MBrowserIcons.Pencil,
                                    contentDescription = "Настроить стартовую",
                                    tint = panelInk,
                                    onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.HOME_SETTINGS) },
                                )
                            }
                        }
                        if (cust.showHomeClockWidget) {
                            Spacer(Modifier.height(9.dp))
                            val nowText = remember {
                                SimpleDateFormat("HH:mm · EEEE, d MMMM", Locale("ru")).format(Date())
                            }
                            Text(
                                text = nowText,
                                style = MaterialTheme.typography.bodySmall,
                                color = panelMuted,
                            )
                        }
                    }

                    // .shortcut-row: 3-column rounded card with internal dividers
                    var homeItemActionTitle by remember { mutableStateOf<String?>(null) }
                    var homeItemActionDetail by remember { mutableStateOf<String?>(null) }
                    var homeItemOnOpen by remember { mutableStateOf<(() -> Unit)?>(null) }
                    var homeItemOnRemove by remember { mutableStateOf<(() -> Unit)?>(null) }

                    if (cust.showHomePinnedWidget && pinnedBookmarks.isNotEmpty()) {
                        Text(
                            text = "Закреплённые сайты",
                            style = MaterialTheme.typography.titleSmall,
                            color = panelInk,
                            modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                        )
                        val rows = pinnedBookmarks.take(6).chunked(3)
                        val shortcutBg = if (customBackground && panelHidden) c.surface.copy(alpha = 0.92f) else c.surface
                        val shortcutCardShape = RoundedCornerShape(16.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shortcutCardShape)
                                .background(shortcutBg)
                                .border(c.controlBorderWidth, c.divider, shortcutCardShape),
                        ) {
                            rows.forEachIndexed { rIdx, chunk ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min),
                                ) {
                                    for (colIdx in 0 until 3) {
                                        val bm = chunk.getOrNull(colIdx)
                                        if (bm != null) {
                                            val letter = bm.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "•"
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(4.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .combinedClickable(
                                                        onClick = { viewModel.tabs.navigateToInput(bm.url) },
                                                        onLongClick = {
                                                            homeItemActionTitle = bm.title
                                                            homeItemActionDetail = bm.url
                                                            homeItemOnOpen = { viewModel.tabs.navigateToInput(bm.url) }
                                                            homeItemOnRemove = { viewModel.library.unpinBookmarkFromHome(bm.id) }
                                                        },
                                                    )
                                                    .padding(horizontal = 6.dp, vertical = 10.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(RoundedCornerShape(11.dp))
                                                        .background(c.accentQuiet),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = letter,
                                                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                                                        color = c.accent,
                                                    )
                                                }
                                                Text(
                                                    text = bm.title,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (customBackground && panelHidden) c.ink else panelInk,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center,
                                                )
                                            }
                                        } else {
                                            Spacer(Modifier.weight(1f))
                                        }
                                        if (colIdx < 2) {
                                            VerticalDivider(
                                                modifier = Modifier.fillMaxHeight().padding(vertical = 8.dp),
                                                thickness = 1.dp,
                                                color = c.divider,
                                            )
                                        }
                                    }
                                }
                                if (rIdx < rows.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        thickness = 1.dp,
                                        color = c.divider,
                                    )
                                }
                            }
                        }
                    }

                    // .resume-card: "Продолжить чтение" (offline saved articles)
                    if (cust.showRecentOnNewTab && state.readingList.isNotEmpty()) {
                        Text(
                            text = "Продолжить чтение",
                            style = MaterialTheme.typography.titleSmall,
                            color = panelInk,
                            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.readingList.take(2).forEach { offlineItem ->
                                val resumeDetail = "Офлайн · прочитано ${offlineItem.savedScrollPct}%"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 70.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(c.surface)
                                        .border(c.controlBorderWidth, c.divider, RoundedCornerShape(16.dp))
                                        .combinedClickable(
                                            onClick = { viewModel.downloads.openOfflineReadingItemInBrowser(offlineItem) },
                                            onLongClick = {
                                                homeItemActionTitle = offlineItem.title
                                                homeItemActionDetail = offlineItem.url
                                                homeItemOnOpen = { viewModel.downloads.openOfflineReadingItemInBrowser(offlineItem) }
                                                homeItemOnRemove = {
                                                    viewModel.library.dismissContinueReadingItem(offlineId = offlineItem.id)
                                                }
                                            },
                                        )
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CoastThumbnail(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = offlineItem.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = resumeDetail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Icon(
                                        imageVector = MBrowserIcons.Next,
                                        contentDescription = null,
                                        tint = c.inkSecondary,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                            }
                        }
                    }

                    // Separate "Недавние вкладки" section (open tabs + recently closed tabs)
                    if (cust.showRecentOnNewTab) {
                        val openRecent = state.tabs.filter {
                            !it.incognito && it.url.startsWith("http", true) && it.id != state.activeTabId
                        }.take(3)
                        val closedRecent = state.closedTabs.filter {
                            !it.tab.incognito && it.tab.url.startsWith("http", true)
                        }.take(2)
                        if (openRecent.isNotEmpty() || closedRecent.isNotEmpty()) {
                            Text(
                                text = "Недавние вкладки",
                                style = MaterialTheme.typography.titleSmall,
                                color = panelInk,
                                modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(c.surface)
                                    .border(c.controlBorderWidth, c.divider, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 8.dp),
                            ) {
                                Column {
                                    openRecent.forEachIndexed { idx, recentTab ->
                                        val host = runCatching { Uri.parse(recentTab.url).host.orEmpty() }.getOrDefault("")
                                        RuleListRow(
                                            title = recentTab.title.ifBlank { host },
                                            detail = host.ifBlank { recentTab.url },
                                            leadingIcon = MBrowserIcons.Tabs,
                                            showBottomDivider = idx < openRecent.lastIndex || closedRecent.isNotEmpty(),
                                            onClick = { viewModel.tabs.selectTab(recentTab.id) },
                                            onLongClick = {
                                                homeItemActionTitle = recentTab.title.ifBlank { host }
                                                homeItemActionDetail = recentTab.url
                                                homeItemOnOpen = { viewModel.tabs.selectTab(recentTab.id) }
                                                homeItemOnRemove = { viewModel.library.dismissContinueReadingItem(tabId = recentTab.id) }
                                            },
                                        )
                                    }
                                    closedRecent.forEachIndexed { idx, rec ->
                                        val host = runCatching { Uri.parse(rec.tab.url).host.orEmpty() }.getOrDefault("")
                                        RuleListRow(
                                            title = rec.tab.title.ifBlank { host },
                                            detail = "Закрыта · ${host.ifBlank { rec.tab.url }}",
                                            leadingIcon = MBrowserIcons.History,
                                            showBottomDivider = idx < closedRecent.lastIndex,
                                            onClick = { viewModel.library.restoreClosedTabById(rec.tab.id) },
                                            onLongClick = {
                                                homeItemActionTitle = rec.tab.title.ifBlank { host }
                                                homeItemActionDetail = rec.tab.url
                                                homeItemOnOpen = { viewModel.library.restoreClosedTabById(rec.tab.id) }
                                                homeItemOnRemove = { viewModel.library.dismissClosedTabRecord(rec.tab.id) }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (homeItemActionTitle != null) {
                        MBrowserBottomSheet(
                            title = homeItemActionTitle.orEmpty(),
                            onDismiss = {
                                homeItemActionTitle = null
                                homeItemActionDetail = null
                                homeItemOnOpen = null
                                homeItemOnRemove = null
                            },
                        ) {
                            homeItemActionDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                                Text(detail, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 2)
                            }
                            MBrowserActionsRow {
                                MBrowserPrimaryButton(
                                    label = "Открыть",
                                    onClick = {
                                        val act = homeItemOnOpen
                                        homeItemActionTitle = null
                                        act?.invoke()
                                    },
                                )
                                MBrowserDangerButton(
                                    label = "Убрать",
                                    onClick = {
                                        val act = homeItemOnRemove
                                        homeItemActionTitle = null
                                        act?.invoke()
                                    },
                                )
                            }
                        }
                    }

                    // Optional Shield Row (disabled by default per DESIGN.md §9)
                    if (cust.showShieldStatsOnNewTab) {
                        Text(
                            text = "Защита",
                            style = MaterialTheme.typography.titleSmall,
                            color = panelInk,
                            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                        )
                        val shieldBg = if (customBackground && panelHidden) c.surface.copy(alpha = 0.92f) else c.surface
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MBrowserTokens.ControlShape)
                                .background(shieldBg)
                                .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape)
                                .padding(horizontal = 6.dp)
                        ) {
                            RuleListRow(
                                title = "Блокировка",
                                detail = "AdGuard и uBlock Origin · заблокировано ${state.adBlockConfig.totalBlockedCount}",
                                leadingIcon = MBrowserIcons.Shield,
                                showBottomDivider = false,
                                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoastThumbnail(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.background(Color(0xFF294B48))) {
        val land = Path().apply {
            moveTo(size.width * 0.62f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height)
            lineTo(size.width * 0.38f, size.height)
            lineTo(size.width * 0.44f, size.height * 0.72f)
            lineTo(size.width * 0.54f, size.height * 0.56f)
            lineTo(size.width * 0.62f, size.height * 0.36f)
            close()
        }
        drawPath(land, Color(0xFFA9BBB1).copy(alpha = 0.78f))
        for (i in 1..3) {
            drawCircle(
                color = Color(0xFFC6D9C7).copy(alpha = 0.25f),
                radius = size.minDimension * (0.28f * i),
                center = Offset(size.width * 0.19f, size.height * 1.02f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}

@Composable
fun BuiltInWallpaperCanvas(preset: String, isDark: Boolean) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        if (preset == "Контуры") {
            val stripes = listOf(
                Color(0xFF344F43),
                Color(0xFF4B6B57),
                Color(0xFF567661),
                Color(0xFF6A8573),
            )
            val band = 26.dp.toPx()
            var offset = -size.height
            var idx = 0
            while (offset < size.width + size.height) {
                val p = Path().apply {
                    moveTo(offset, 0f)
                    lineTo(offset + band, 0f)
                    lineTo(offset + band - size.height * 0.72f, size.height)
                    lineTo(offset - size.height * 0.72f, size.height)
                    close()
                }
                drawPath(p, stripes[idx % stripes.size])
                offset += band * 0.92f
                idx++
            }
        } else {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF355950), Color(0xFF86A196), Color(0xFFBBC6AC)),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                )
            )
            val origin = Offset(size.width * 0.14f, size.height * 0.86f)
            val maxR = size.maxDimension * 1.15f
            var r = 24.dp.toPx()
            while (r < maxR) {
                drawCircle(
                    color = Color(0xFFDEEDE0).copy(alpha = 0.38f),
                    radius = r,
                    center = origin,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                r += 22.dp.toPx()
            }
        }
    }
}

@Composable
private fun ReaderModeSurface(
    state: MBrowserUiState,
    onExitReader: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val prefs = state.readerPreferences
    val bg = when (prefs.theme) {
        ReaderTheme.PAPER -> Color(0xFFFDFCF8)
        ReaderTheme.SEPIA -> Color(0xFFF4EBDB)
        ReaderTheme.SLATE -> Color(0xFF283135)
        ReaderTheme.INK -> Color(0xFF1C1F1B)
    }
    val fg = when (prefs.theme) {
        ReaderTheme.PAPER, ReaderTheme.SEPIA -> Color(0xFF20251F)
        ReaderTheme.SLATE, ReaderTheme.INK -> Color(0xFFF3F2E9)
    }
    val muted = fg.copy(alpha = 0.78f)
    val font = when (prefs.fontFamily) {
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val fontSize = if (prefs.compactText) 16 else prefs.fontSizeSp
    val maxWidth = if (prefs.narrowColumn) 360.dp else 680.dp
    val article = state.readerArticle
    val title = article?.title?.takeIf { it.isNotBlank() } ?: state.activeTab.title
    val source = article?.url?.takeIf { it.isNotBlank() } ?: state.activeTab.url
    val blocks = article?.blocks ?: emptyList()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
    ) {
        MBrowserCompactTopBar(
            title = "Режим чтения",
            onBack = onExitReader,
            backgroundColor = bg,
            contentColor = fg,
            trailing = {
                MBrowserTextButton(
                    label = "Шрифт и фон",
                    onClick = onOpenSettings,
                    tint = fg,
                )
            }
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = runCatching { Uri.parse(source).host.orEmpty() }.getOrDefault("").ifBlank { source },
                    style = MaterialTheme.typography.labelMedium,
                    color = muted,
                )
                Text(
                    text = title,
                    fontFamily = when (prefs.fontFamily) {
                        "mono" -> FontFamily.Monospace
                        "sans" -> FontFamily.SansSerif
                        else -> FontFamily.Serif
                    },
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = (-0.8).sp,
                    color = fg,
                )
                HorizontalDivider(thickness = 1.dp, color = fg.copy(alpha = 0.16f))

                if (blocks.isEmpty()) {
                    Text(
                        text = "Текст статьи не найден на текущей странице. Откройте страницу со статьёй или сохранённую офлайн-копию.",
                        fontFamily = font,
                        fontSize = fontSize.sp,
                        lineHeight = (fontSize * 1.55f).sp,
                        color = muted,
                    )
                } else {
                    blocks.forEach { para ->
                        Text(
                            text = para,
                            fontFamily = font,
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.55f).sp,
                            color = fg,
                        )
                    }
                }
            }
        }
    }
}
