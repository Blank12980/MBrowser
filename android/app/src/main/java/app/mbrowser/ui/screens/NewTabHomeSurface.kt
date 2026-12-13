@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class HomePanelPalette(
    val customBackground: Boolean,
    val panelHidden: Boolean,
    val hasShownPanel: Boolean,
    val baseBgColor: Color,
    val panelBg: Color,
    val panelInk: Color,
    val panelMuted: Color,
)

@Composable
private fun rememberHomePanelPalette(state: MBrowserUiState): HomePanelPalette {
    val c = MBrowserColors
    val cust = state.customization
    val customBackground = cust.homeBackgroundType != HomeBackgroundType.THEME_SURFACE
    val baseBgColor = if (cust.homeBackgroundType == HomeBackgroundType.CUSTOM_COLOR) {
        parseHexColor(cust.homeBackgroundColorHex, c.canvas)
    } else c.canvas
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
        !panelHidden && cust.homeTextPanelStyle == "Светлая" ->
            if (c.isHighContrast) MBrowserTokens.LightHcInk else MBrowserTokens.LightInk
        !panelHidden && cust.homeTextPanelStyle == "Тёмная" ->
            if (c.isHighContrast) MBrowserTokens.DarkHcInk else MBrowserTokens.DarkInk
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
    return HomePanelPalette(customBackground, panelHidden, hasShownPanel, baseBgColor, panelBg, panelInk, panelMuted)
}

@Composable
internal fun NewTabHomeSurface(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    bottomContentPadding: Dp = 0.dp,
) {
    val c = MBrowserColors
    val cust = state.customization
    val palette = rememberHomePanelPalette(state)
    val pinnedBookmarks = remember(state.bookmarks) { state.bookmarks.filter { it.pinnedOnNewTab } }
    val configuration = LocalConfiguration.current
    val wallpaperPixels = with(LocalDensity.current) { maxOf(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx() }
    val backgroundPath = cust.homeBackgroundImagePath.takeIf {
        cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE && cust.homeWallpaperPreset == "Своё изображение"
    }
    val bgBitmap by produceState<ImageBitmap?>(null, backgroundPath, wallpaperPixels) {
        value = loadSampledBitmap(wallpaperPixels, path = backgroundPath)?.asImageBitmap()
    }
    val imageAlignment = when (cust.homeWallpaperPosition) {
        "Сверху" -> Alignment.TopCenter
        "Снизу" -> Alignment.BottomCenter
        else -> Alignment.Center
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.NEW_TAB_HOME_SURFACE)
            .background(palette.baseBgColor),
    ) {
        if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
            val wallpaper = bgBitmap
            if (wallpaper != null) {
                Image(
                    bitmap = wallpaper,
                    contentDescription = "Фон стартовой страницы",
                    modifier = Modifier.fillMaxSize(),
                    alignment = imageAlignment,
                    contentScale = ContentScale.Crop,
                )
            } else {
                BuiltInWallpaperCanvas(preset = cust.homeWallpaperPreset, isDark = c.isDark)
            }
            if (cust.homeBackgroundDimAlpha > 0f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = cust.homeBackgroundDimAlpha.coerceIn(0f, 1f))))
            }
        }

        val outerHPad = if (maxWidth < 345.dp) 16.dp else if (maxWidth >= 580.dp) 32.dp else 20.dp
        val edgePad = if (palette.customBackground) 12.dp else 0.dp
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).align(Alignment.TopCenter),
            contentPadding = PaddingValues(start = edgePad, top = edgePad, end = edgePad, bottom = edgePad + bottomContentPadding),
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(if (palette.customBackground) MBrowserTokens.ControlShape else RoundedCornerShape(0.dp))
                        .background(palette.panelBg)
                        .padding(horizontal = outerHPad, vertical = 18.dp),
                ) {
                    HomeTopIdentityBar(
                        state = state,
                        palette = palette,
                        onOpenProfiles = { viewModel.chrome.navigateScreen(MBrowserScreen.PROFILES) },
                    )
                    HomeTitleHeading(
                        homeConfigured = cust.homeConfigured,
                        showClock = cust.showHomeClockWidget,
                        palette = palette,
                        onOpenHomeSettings = { viewModel.chrome.navigateScreen(MBrowserScreen.HOME_SETTINGS) },
                    )
                    HomeCardsBody(
                        state = state,
                        palette = palette,
                        pinnedBookmarks = pinnedBookmarks,
                        viewModel = viewModel,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTopIdentityBar(
    state: MBrowserUiState,
    palette: HomePanelPalette,
    onOpenProfiles: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserMark(
                modifier = Modifier.size(28.dp),
                showContainer = !palette.hasShownPanel,
                strokeColor = if (palette.hasShownPanel) palette.panelInk else c.ink,
                barColor = if (palette.hasShownPanel) palette.panelInk.copy(alpha = 0.72f) else c.accent,
            )
            Text(
                text = "MBrowser",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = if (palette.hasShownPanel) palette.panelInk else c.accent,
            )
        }

        val avatarBitmap by produceState<android.graphics.Bitmap?>(null, state.activeProfile.avatarPath) {
            value = loadSampledBitmap(96, path = state.activeProfile.avatarPath)
        }
        val profileChipShape = RoundedCornerShape(999.dp)
        val profileChipBg = if (palette.hasShownPanel) palette.panelInk.copy(alpha = 0.08f) else c.surface
        Row(
            modifier = Modifier
                .heightIn(min = 44.dp)
                .clip(profileChipShape)
                .background(profileChipBg)
                .let { if (!palette.hasShownPanel) it.border(c.controlBorderWidth, c.divider, profileChipShape) else it }
                .clickable(onClick = onOpenProfiles)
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
                        .background(if (palette.hasShownPanel) palette.panelInk.copy(alpha = 0.16f) else c.accentQuiet),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = state.activeProfile.initials,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (palette.hasShownPanel) palette.panelInk else c.accent,
                    )
                }
            }
            Text(
                text = state.activeProfile.name,
                style = MaterialTheme.typography.labelLarge,
                color = if (palette.hasShownPanel) palette.panelInk else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomeTitleHeading(
    homeConfigured: Boolean,
    showClock: Boolean,
    palette: HomePanelPalette,
    onOpenHomeSettings: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Новая вкладка",
                style = MaterialTheme.typography.displaySmall,
                color = palette.panelInk,
                modifier = Modifier.weight(1f),
            )
            if (!homeConfigured) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Pencil,
                    contentDescription = "Настроить стартовую",
                    tint = palette.panelInk,
                    onClick = onOpenHomeSettings,
                    modifier = Modifier.testTag(MBrowserTestTags.HOME_CUSTOMIZE_BUTTON),
                )
            }
        }
        if (showClock) {
            Spacer(Modifier.height(9.dp))
            val nowText = remember { SimpleDateFormat("HH:mm · EEEE, d MMMM", Locale.forLanguageTag("ru")).format(Date()) }
            Text(text = nowText, style = MaterialTheme.typography.bodySmall, color = palette.panelMuted)
        }
    }
}

@Composable
private fun HomeCardsBody(
    state: MBrowserUiState,
    palette: HomePanelPalette,
    pinnedBookmarks: List<BookmarkEntry>,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cust = state.customization
    var homeItemActionTitle by remember { mutableStateOf<String?>(null) }
    var homeItemActionDetail by remember { mutableStateOf<String?>(null) }
    var homeItemOnOpen by remember { mutableStateOf<(() -> Unit)?>(null) }
    var homeItemOnRemove by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun showItemSheet(title: String, detail: String, onOpen: () -> Unit, onRemove: () -> Unit) {
        homeItemActionTitle = title
        homeItemActionDetail = detail
        homeItemOnOpen = onOpen
        homeItemOnRemove = onRemove
    }

    if (cust.showHomePinnedWidget && pinnedBookmarks.isNotEmpty()) {
        HomePinnedSitesGrid(
            pinnedBookmarks = pinnedBookmarks,
            palette = palette,
            onOpen = viewModel.tabs::navigateToInput,
            onLongPress = { bm ->
                showItemSheet(
                    bm.title,
                    bm.url,
                    { viewModel.tabs.navigateToInput(bm.url) },
                    { viewModel.library.unpinBookmarkFromHome(bm.id) },
                )
            },
        )
    }

    if (cust.showRecentOnNewTab && state.readingList.isNotEmpty()) {
        Text(
            text = "Продолжить чтение",
            style = MaterialTheme.typography.titleSmall,
            color = palette.panelInk,
            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.readingList.take(2).forEach { offlineItem ->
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
                                showItemSheet(
                                    offlineItem.title,
                                    offlineItem.url,
                                    { viewModel.downloads.openOfflineReadingItemInBrowser(offlineItem) },
                                    { viewModel.library.dismissContinueReadingItem(offlineId = offlineItem.id) },
                                )
                            },
                        )
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CoastThumbnail(modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = offlineItem.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Офлайн · прочитано ${offlineItem.savedScrollPct}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(MBrowserIcons.Next, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
                }
            }
        }
    }

    if (cust.showRecentOnNewTab) {
        HomeRecentTabsSection(state = state, palette = palette, viewModel = viewModel, onLongPress = ::showItemSheet)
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
                MBrowserPrimaryButton("Открыть", onClick = { val act = homeItemOnOpen; homeItemActionTitle = null; act?.invoke() })
                MBrowserDangerButton("Убрать", onClick = { val act = homeItemOnRemove; homeItemActionTitle = null; act?.invoke() })
            }
        }
    }

    if (cust.showShieldStatsOnNewTab) {
        Text(
            text = "Защита",
            style = MaterialTheme.typography.titleSmall,
            color = palette.panelInk,
            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
        )
        val shieldBg = if (palette.customBackground && palette.panelHidden) c.surface.copy(alpha = 0.92f) else c.surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MBrowserTokens.ControlShape)
                .background(shieldBg)
                .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape)
                .padding(horizontal = 6.dp),
        ) {
            val blockedCount by viewModel.totalBlockedCount.collectAsStateWithLifecycle()
            RuleListRow(
                title = "Блокировка",
                detail = "AdGuard и uBlock Origin · заблокировано $blockedCount",
                leadingIcon = MBrowserIcons.Shield,
                showBottomDivider = false,
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY) },
            )
        }
    }
}

@Composable
private fun HomePinnedSitesGrid(
    pinnedBookmarks: List<BookmarkEntry>,
    palette: HomePanelPalette,
    onOpen: (String) -> Unit,
    onLongPress: (BookmarkEntry) -> Unit,
) {
    val c = MBrowserColors
    Text(
        text = "Закреплённые сайты",
        style = MaterialTheme.typography.titleSmall,
        color = palette.panelInk,
        modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
    )
    val rows = pinnedBookmarks.take(6).chunked(3)
    val shortcutBg = if (palette.customBackground && palette.panelHidden) c.surface.copy(alpha = 0.92f) else c.surface
    val shortcutCardShape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shortcutCardShape)
            .background(shortcutBg)
            .border(c.controlBorderWidth, c.divider, shortcutCardShape),
    ) {
        rows.forEachIndexed { rIdx, chunk ->
            Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                for (colIdx in 0 until 3) {
                    val bm = chunk.getOrNull(colIdx)
                    if (bm != null) {
                        val letter = bm.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "•"
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(onClick = { onOpen(bm.url) }, onLongClick = { onLongPress(bm) })
                                .padding(horizontal = 6.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(c.accentQuiet),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(letter, style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp), color = c.accent)
                            }
                            Text(
                                text = bm.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (palette.customBackground && palette.panelHidden) c.ink else palette.panelInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (colIdx < 2) {
                        VerticalDivider(modifier = Modifier.fillMaxHeight().padding(vertical = 8.dp), thickness = 1.dp, color = c.divider)
                    }
                }
            }
            if (rIdx < rows.lastIndex) {
                HorizontalDivider(modifier = Modifier.padding(horizontal = 10.dp), thickness = 1.dp, color = c.divider)
            }
        }
    }
}

@Composable
private fun HomeRecentTabsSection(
    state: MBrowserUiState,
    palette: HomePanelPalette,
    viewModel: MBrowserViewModel,
    onLongPress: (String, String, () -> Unit, () -> Unit) -> Unit,
) {
    val c = MBrowserColors
    val openRecent = state.tabs.filter { !it.incognito && it.url.startsWith("http", true) && it.id != state.activeTabId }.take(3)
    val closedRecent = state.closedTabs.filter { !it.tab.incognito && it.tab.url.startsWith("http", true) }.take(2)
    if (openRecent.isEmpty() && closedRecent.isEmpty()) return
    Text(
        text = "Недавние вкладки",
        style = MaterialTheme.typography.titleSmall,
        color = palette.panelInk,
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
                        onLongPress(recentTab.title.ifBlank { host }, recentTab.url, { viewModel.tabs.selectTab(recentTab.id) }, {
                            viewModel.library.dismissContinueReadingItem(tabId = recentTab.id)
                        })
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
                        onLongPress(
                            rec.tab.title.ifBlank { host },
                            rec.tab.url,
                            { viewModel.library.restoreClosedTabById(rec.tab.id) },
                            { viewModel.library.dismissClosedTabRecord(rec.tab.id) },
                        )
                    },
                )
            }
        }
    }
}
