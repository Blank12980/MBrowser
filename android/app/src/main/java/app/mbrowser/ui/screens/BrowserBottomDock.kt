package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.MBrowserUiState
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun TranslationBarStripHost(
    tab: BrowserTabState,
    state: MBrowserUiState,
    translationProgress: StateFlow<TranslationProgressState>,
    onToggleOriginal: () -> Unit,
    onOpenTranslator: () -> Unit,
    onAbortTranslation: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val prog by translationProgress.collectAsStateWithLifecycle()
    val visible = tab.translationMode != TranslationMode.OFF || state.isTranslating || prog.active
    if (!visible) return
    TranslationBarStrip(
        tab = tab,
        state = state,
        prog = prog,
        onToggleOriginal = onToggleOriginal,
        onOpenTranslator = onOpenTranslator,
        onAbortTranslation = onAbortTranslation,
        onHide = onHide,
        modifier = modifier,
    )
}

@Composable
internal fun TranslationBarStrip(
    tab: BrowserTabState,
    state: MBrowserUiState,
    prog: TranslationProgressState,
    onToggleOriginal: () -> Unit,
    onOpenTranslator: () -> Unit,
    onAbortTranslation: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val langLabel = translationLanguageLabel(tab.targetLanguage)
    val busy = state.isTranslating || prog.active
    val workers = prog.activeTextWorkers + prog.activeImageWorkers

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(MBrowserTestTags.TRANSLATION_BAR_STRIP)
            .background(c.surface),
    ) {
        if (busy) {
            MBrowserProgressBar(progress = prog.overallFraction, height = 3.dp)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenTranslator)
                .padding(start = 15.dp, end = 4.dp, top = 4.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(MBrowserIcons.Lang, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                val titleText = when {
                    busy -> {
                        val pct = if (prog.overallFraction != null) " · ${prog.percent}%" else ""
                        "${state.translationStage?.label ?: prog.stage.label}$pct"
                    }
                    tab.translationShowingOriginal -> stringResource(R.string.dock_original)
                    else -> stringResource(R.string.dock_page_translated)
                }
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val detailLine = if (busy) {
                    buildList {
                        if (prog.totalTextBlocks > 0) {
                            add(stringResource(R.string.dock_text_progress, prog.completedTextBlocks, prog.totalTextBlocks))
                        }
                        if (prog.totalImages > 0) {
                            val imgExtra = if (prog.activeImageWorkers > 0) {
                                stringResource(R.string.dock_active_workers_suffix, prog.activeImageWorkers)
                            } else {
                                ""
                            }
                            add(stringResource(R.string.dock_photos_progress, prog.completedImages, prog.totalImages, imgExtra))
                        }
                        if (workers > 1) add(stringResource(R.string.dock_threads_count, workers))
                        add("→ $langLabel")
                    }.joinToString(" · ")
                } else {
                    val modeLabel = state.translationSettings.effectivePipelineMode().shortLabel
                    buildList {
                        add(stringResource(R.string.dock_mode_lang_summary, modeLabel, langLabel))
                        if (prog.completedTextBlocks > 0) add(stringResource(R.string.dock_text_count, prog.completedTextBlocks))
                        if (prog.completedImages > 0) add(stringResource(R.string.dock_photos_count, prog.completedImages))
                    }.joinToString(" · ")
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
                    contentDescription = stringResource(R.string.dock_stop_translation),
                    onClick = onAbortTranslation,
                    tint = c.error,
                )
            } else {
                MBrowserTextButton(
                    label = stringResource(if (tab.translationShowingOriginal) R.string.dock_translate else R.string.dock_original),
                    onClick = onToggleOriginal,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = stringResource(R.string.dock_translation_settings),
                onClick = onOpenTranslator,
            )
            MBrowserIconButton(
                icon = MBrowserIcons.Collapse,
                contentDescription = stringResource(R.string.dock_collapse_translation_bar),
                onClick = onHide,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
internal fun BottomBrowserDock(
    state: MBrowserUiState,
    isOffline: Boolean,
    isLoading: Boolean,
    pageProgress: StateFlow<Int>,
    translationProgress: StateFlow<TranslationProgressState>,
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

    val offlineCopyLabel = stringResource(R.string.dock_offline_copy_title, tab.title)
    val hostLabel = remember(tab.url, newTab, isOffline, offlineCopyLabel) {
        when {
            newTab -> ""
            isOffline -> offlineCopyLabel
            else -> runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        }
    }
    val tabCount = remember(state.tabs, tab.incognito) {
        if (tab.incognito) state.tabs.count { it.incognito } else state.tabs.count { !it.incognito }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MBrowserTestTags.BOTTOM_DOCK)
            .background(c.surface)
            .navBarBottomUnlessIme(overlayKeyboard),
    ) {
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        if (!newTab && !state.customization.translationBarHidden) {
            TranslationBarStripHost(
                tab = tab,
                state = state,
                translationProgress = translationProgress,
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
                DockAddressShell(
                    tab = tab,
                    newTab = newTab,
                    isOffline = isOffline,
                    isLoading = isLoading,
                    hostLabel = hostLabel,
                    onOpenSiteInfo = onOpenSiteInfo,
                    onOpenAddressEditor = onOpenAddressEditor,
                    onReloadOrStop = onReloadOrStop,
                )

                DockActionButtonsRow(
                    canGoBack = tab.canGoBack || !newTab,
                    canGoForward = tab.canGoForward,
                    tabCount = tabCount,
                    onBack = onBack,
                    onForward = onForward,
                    onOpenTabs = onOpenTabs,
                    onOpenAgent = onOpenAgent,
                    onOpenMenu = onOpenMenu,
                )
            }
        }
    }
}

@Composable
private fun DockAddressShell(
    tab: BrowserTabState,
    newTab: Boolean,
    isOffline: Boolean,
    isLoading: Boolean,
    hostLabel: String,
    onOpenSiteInfo: () -> Unit,
    onOpenAddressEditor: () -> Unit,
    onReloadOrStop: () -> Unit,
) {
    val c = MBrowserColors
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
            Box(modifier = Modifier.size(MBrowserTokens.TouchTarget), contentAlignment = Alignment.Center) {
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
                contentDescription = stringResource(R.string.dock_site_info),
                onClick = onOpenSiteInfo,
                tint = when {
                    tab.incognito -> c.privateInk
                    insecureSite -> c.warning
                    else -> c.inkSecondary
                },
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_SITE_INFO_BUTTON),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = MBrowserTokens.TouchTarget)
                .testTag(MBrowserTestTags.DOCK_ADDRESS_PILL)
                .clickable(onClick = onOpenAddressEditor),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = if (hostLabel.isBlank()) stringResource(R.string.addr_search_or_url) else hostLabel,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!newTab && !isOffline) {
            MBrowserIconButton(
                icon = if (isLoading) MBrowserIcons.Stop else MBrowserIcons.Refresh,
                contentDescription = stringResource(if (isLoading) R.string.common_stop else R.string.common_refresh),
                onClick = onReloadOrStop,
                tint = c.ink,
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_RELOAD_OR_STOP_BUTTON),
            )
        }
    }
}

@Composable
private fun DockActionButtonsRow(
    canGoBack: Boolean,
    canGoForward: Boolean,
    tabCount: Int,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            MBrowserIconButton(
                icon = MBrowserIcons.Back,
                contentDescription = stringResource(R.string.common_back),
                enabled = canGoBack,
                onClick = onBack,
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_BACK_BUTTON),
            )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            MBrowserIconButton(
                icon = MBrowserIcons.Forward,
                contentDescription = stringResource(R.string.dock_forward),
                enabled = canGoForward,
                onClick = onForward,
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_FORWARD_BUTTON),
            )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(MBrowserTokens.TouchTarget)
                    .testTag(MBrowserTestTags.DOCK_TABS_BUTTON)
                    .clip(CircleShape)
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
                contentDescription = stringResource(R.string.dock_assistant),
                onClick = onOpenAgent,
                tint = c.ink,
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_AGENT_BUTTON),
            )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            MBrowserIconButton(
                icon = MBrowserIcons.More,
                contentDescription = stringResource(R.string.dock_browser_menu),
                onClick = onOpenMenu,
                tint = c.ink,
                modifier = Modifier.testTag(MBrowserTestTags.DOCK_MENU_BUTTON),
            )
        }
    }
}
