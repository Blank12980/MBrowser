@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.TranslationMode
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

private const val STRIP_ENTER_MS = 340
private const val STRIP_FADE_IN_MS = 260
private const val STRIP_EXIT_MS = 300
private const val STRIP_FADE_OUT_MS = 200

@Composable
internal fun BrowserHeaderStrips(
    state: MBrowserUiState,
    activeTab: BrowserTabState,
    isOffline: Boolean,
    incogProxyName: String,
    offlineOriginalUrl: String?,
    offlineItem: ReadingListEntry?,
    viewModel: MBrowserViewModel,
    onOpenSiteInfo: () -> Unit,
) {
    val c = MBrowserColors
    val reducedMotion = LocalReducedMotion.current
    val stripShowEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val stripHideEasing = remember { CubicBezierEasing(0.4f, 0f, 0.2f, 1f) }

    AnimatedVisibility(
        visible = activeTab.incognito && !state.chromeHidden && !activeTab.readerMode && !isOffline,
        enter = expandVertically(tween(if (reducedMotion) 0 else STRIP_ENTER_MS, easing = stripShowEasing)) +
            fadeIn(tween(if (reducedMotion) 0 else STRIP_FADE_IN_MS)),
        exit = shrinkVertically(tween(if (reducedMotion) 0 else STRIP_EXIT_MS, easing = stripHideEasing)) +
            fadeOut(tween(if (reducedMotion) 0 else STRIP_FADE_OUT_MS)),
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(MBrowserIcons.Private, contentDescription = null, tint = c.privateInk, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.common_incognito), style = MaterialTheme.typography.bodySmall, color = c.privateInk)
            }
            Text(
                text = when {
                    activeTab.lastErrorIsProxy -> stringResource(R.string.strip_route_unavailable)
                    activeTab.incognitoProxyEnabled -> stringResource(R.string.strip_proxy_named, incogProxyName)
                    else -> stringResource(R.string.strip_direct)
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
        enter = expandVertically(tween(if (reducedMotion) 0 else STRIP_ENTER_MS, easing = stripShowEasing)) +
            fadeIn(tween(if (reducedMotion) 0 else STRIP_FADE_IN_MS)),
        exit = shrinkVertically(tween(if (reducedMotion) 0 else STRIP_EXIT_MS, easing = stripHideEasing)) +
            fadeOut(tween(if (reducedMotion) 0 else STRIP_FADE_OUT_MS)),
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
            Icon(MBrowserIcons.Warning, contentDescription = null, tint = c.warning, modifier = Modifier.size(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.tracker_connection_insecure),
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = activeTab.insecureConnectionWarning ?: stringResource(R.string.strip_insecure_sub),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (activeHost.isNotBlank()) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = stringResource(R.string.strip_hide_warning),
                    onClick = { viewModel.tabs.dismissInsecureWarningForHost(activeHost) },
                    tint = c.warning,
                )
            }
        }
    }

    val showOfflineView = isOffline && !state.showNewTabHome && state.missingOfflineEntry == null && !activeTab.readerMode
    if (showOfflineView) {
        MBrowserCompactTopBar(
            title = stringResource(R.string.strip_offline_copy),
            onBack = viewModel.tabs::browserBack,
            trailing = {
                MBrowserIconButton(
                    icon = MBrowserIcons.Agent,
                    contentDescription = stringResource(R.string.dock_assistant),
                    onClick = { viewModel.agent.openAgentSheet() },
                )
            },
        )
        val domain = remember(offlineOriginalUrl, activeTab.url) {
            val u = offlineOriginalUrl ?: activeTab.title
            runCatching { Uri.parse(u).host.orEmpty() }.getOrDefault("").ifBlank { u }
        }
        val locale = LocalLocale.current.platformLocale
        val savedTime = remember(offlineItem?.savedAtMs, locale) {
            offlineItem?.savedAtMs?.let { SimpleDateFormat("d MMMM, HH:mm", locale).format(Date(it)) }
        }
        val sizeLabel = offlineItem?.offlineSizeKb?.let { stringResource(R.string.size_kb_value, it) } ?: ""
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = listOfNotNull(
                    domain,
                    savedTime?.let { stringResource(R.string.strip_saved_at, it) },
                    sizeLabel.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
internal fun MissingOfflineStateView(
    entry: ReadingListEntry,
    onOpenOriginal: () -> Unit,
    onBack: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 20.dp, vertical = 24.dp),
        ) {
            EmptyStateView(
                icon = MBrowserIcons.Archive,
                title = stringResource(R.string.strip_copy_missing_title),
                detail = stringResource(R.string.strip_copy_missing_detail, entry.title),
                actionLabel = stringResource(R.string.strip_open_original),
                onAction = onOpenOriginal,
                secondaryActionLabel = stringResource(R.string.common_back),
                onSecondaryAction = onBack,
            )
        }
    }
}

@Composable
internal fun IncognitoNewTabStateView(visibleDockDp: Dp) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp + visibleDockDp),
        ) {
            EmptyStateView(
                icon = MBrowserIcons.Private,
                title = stringResource(R.string.strip_new_incognito_tab),
                detail = stringResource(R.string.strip_new_incognito_hint),
            )
        }
    }
}

@Composable
internal fun SleepingTabStateView(
    title: String,
    visibleDockDp: Dp,
    onResume: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 24.dp + visibleDockDp),
        ) {
            EmptyStateView(
                icon = MBrowserIcons.History,
                title = stringResource(R.string.strip_sleeping_tab),
                detail = stringResource(R.string.strip_sleeping_detail, title),
                actionLabel = stringResource(R.string.common_resume),
                onAction = onResume,
            )
        }
    }
}

@Composable
internal fun TabLoadErrorOverlay(
    activeTab: BrowserTabState,
    visibleDockDp: Dp,
    onRetry: () -> Unit,
    onOpenProxySettings: () -> Unit,
    onOpenCached: () -> Unit,
) {
    val c = MBrowserColors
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
                title = stringResource(if (isProxyErr) R.string.strip_route_unavailable else R.string.strip_page_load_failed),
                detail = if (isProxyErr) {
                    stringResource(R.string.strip_route_failed_detail, activeTab.lastLoadError.orEmpty())
                } else {
                    "$host · ${activeTab.lastLoadError}"
                },
                actionLabel = stringResource(R.string.common_retry),
                onAction = onRetry,
                secondaryActionLabel = stringResource(
                    if (isProxyErr || activeTab.incognito) R.string.strip_proxy_settings else R.string.strip_open_cache,
                ),
                onSecondaryAction = if (isProxyErr || activeTab.incognito) onOpenProxySettings else onOpenCached,
            )
        }
    }
}

@Composable
internal fun TextSelectionActionsBar(
    selection: ActiveTextSelection,
    visibleDockDp: Dp,
    overlayKeyboard: Boolean,
    onTranslate: () -> Unit,
    onAskAgent: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = visibleDockDp)
            .background(c.surface)
            .let { if (visibleDockDp == 0.dp) it.navBarBottomUnlessIme(overlayKeyboard) else it },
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
            MBrowserTextButton(label = stringResource(R.string.strip_translate_action), icon = MBrowserIcons.Lang, onClick = onTranslate)
            MBrowserTextButton(label = stringResource(R.string.strip_to_chat), onClick = onAskAgent)
            MBrowserTextButton(label = stringResource(R.string.common_copy), onClick = onCopy)
            if (selection.isEditable) {
                MBrowserTextButton(label = stringResource(R.string.addr_paste_short), onClick = onPaste)
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.strip_clear_selection),
                onClick = onClear,
            )
        }
    }
}

@Composable
internal fun OfflineFooterActions(
    state: MBrowserUiState,
    activeTab: BrowserTabState,
    offlineOriginalUrl: String?,
    offlineItem: ReadingListEntry?,
    overlayKeyboard: Boolean,
    viewModel: MBrowserViewModel,
    onOpenTranslator: () -> Unit,
) {
    val c = MBrowserColors
    val showOfflineTranslation = activeTab.translationMode != TranslationMode.OFF &&
        !state.customization.translationBarHidden
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface)
            .let { if (!showOfflineTranslation) it.navBarBottomUnlessIme(overlayKeyboard) else it },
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
                    label = stringResource(R.string.strip_translate_action),
                    icon = MBrowserIcons.Lang,
                    onClick = onOpenTranslator,
                )
                offlineOriginalUrl?.takeIf { it.startsWith("http") }?.let { origUrl ->
                    MBrowserTextButton(
                        label = stringResource(R.string.strip_open_original),
                        onClick = { viewModel.tabs.navigateToInput(origUrl) },
                    )
                }
            }
            (activeTab.offlineFilePath ?: offlineItem?.offlineHtmlPath)?.takeIf { it.isNotBlank() }?.let { path ->
                Text(
                    text = stringResource(R.string.strip_file_named, File(path).name),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
    }
    if (showOfflineTranslation) {
        TranslationBarStripHost(
            tab = activeTab,
            state = state,
            translationProgress = viewModel.translationProgress,
            onToggleOriginal = { viewModel.pageTranslation.toggleActiveTabTranslationOriginal() },
            onOpenTranslator = onOpenTranslator,
            onAbortTranslation = { viewModel.pageTranslation.abortTranslation() },
            onHide = { viewModel.profiles.hideTranslationBar() },
            modifier = Modifier.navBarBottomUnlessIme(overlayKeyboard),
        )
    }
}
