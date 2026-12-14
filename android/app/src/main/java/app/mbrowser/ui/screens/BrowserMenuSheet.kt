@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.TranslationMode
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.pressScale
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.activeProxyRoute
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

val TranslationLanguagePresets = listOf(
    "ru" to "Русский",
    "en" to "Английский",
    "de" to "Немецкий",
    "fr" to "Французский",
    "es" to "Испанский",
    "ja" to "Японский",
    "zh" to "Китайский",
    "ko" to "Корейский",
)

fun translationLanguageLabel(code: String): String =
    TranslationLanguagePresets.firstOrNull { it.first.equals(code.trim(), true) }?.second
        ?: code.trim().uppercase()

internal data class BrowserMenuCallbacks(
    val onDismiss: () -> Unit = {},
    val onOpenProxyCurrentSite: () -> Unit = {},
    val onOpenTranslator: () -> Unit = {},
    val onOpenSiteInfo: () -> Unit = {},
    val onOpenReaderSettings: () -> Unit = {},
    val onCreateTab: () -> Unit = {},
    val onGoHome: () -> Unit = {},
    val onQuickProxyTileClick: () -> Unit = {},
    val onShareLink: () -> Unit = {},
    val onOpenSettingsHub: () -> Unit = {},
    val onOpenLibrary: () -> Unit = {},
    val onOpenIncognitoTabs: () -> Unit = {},
    val onOpenWebPdf: () -> Unit = {},
    val onToggleReaderMode: () -> Unit = {},
    val onSaveOffline: () -> Unit = {},
    val onArchivePage: () -> Unit = {},
    val onBookmarkPage: () -> Unit = {},
    val onCopyCleanLink: () -> Unit = {},
    val onToggleChromePin: () -> Unit = {},
    val onHideChrome: () -> Unit = {},
    val onCycleChromeRevealMode: () -> Unit = {},
    val onToggleDesktopMode: () -> Unit = {},
    val onToggleFreezeTab: () -> Unit = {},
    val onOpenFindInPage: () -> Unit = {},
    val onPrintPage: () -> Unit = {},
    val onSaveAsPdf: () -> Unit = {},
    val onOpenOcrSettings: () -> Unit = {},
    val onAddShortcut: () -> Unit = {},
    val onOpenInExternalBrowser: () -> Unit = {},
)

@Composable
fun BrowserMenuModalSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenProxyCurrentSite: () -> Unit,
    onOpenTranslator: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenReaderSettings: () -> Unit,
) {
    val tab = state.activeTab
    val dubbingUi by viewModel.dubbing.ui.collectAsStateWithLifecycle()
    val siteZoomPct = viewModel.integrations.zoomForHost(android.net.Uri.parse(tab.url).host.orEmpty())
    val callbacks = BrowserMenuCallbacks(
        onDismiss = onDismiss,
        onOpenProxyCurrentSite = onOpenProxyCurrentSite,
        onOpenTranslator = onOpenTranslator,
        onOpenSiteInfo = onOpenSiteInfo,
        onOpenReaderSettings = onOpenReaderSettings,
        onCreateTab = { viewModel.tabs.createTab(false); onDismiss() },
        onGoHome = { viewModel.tabs.goHome(); onDismiss() },
        onQuickProxyTileClick = {
            if (state.showNewTabHome) {
                if (!viewModel.privacy.toggleQuickProxyForActiveContext()) {
                    viewModel.chrome.selectPrivacyTab(1)
                    viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                }
                onDismiss()
            } else if (!viewModel.privacy.toggleQuickProxyForActiveContext()) {
                onOpenProxyCurrentSite()
            } else {
                onDismiss()
            }
        },
        onShareLink = {
            viewModel.geckoEngine.actions.shareLink(tab.title, RustBridge.cleanUrl(tab.url).cleanUrl)
            onDismiss()
        },
        onOpenSettingsHub = { viewModel.chrome.navigateScreen(MBrowserScreen.SETTINGS_HUB); onDismiss() },
        onOpenLibrary = { viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY); onDismiss() },
        onOpenIncognitoTabs = {
            viewModel.chrome.selectTabsCollection(1)
            viewModel.chrome.navigateScreen(MBrowserScreen.TABS)
            onDismiss()
        },
        onOpenWebPdf = { viewModel.docs.openActiveWebPdfInViewer(); onDismiss() },
        onToggleReaderMode = { viewModel.tabs.toggleReaderMode(); onDismiss() },
        onSaveOffline = { viewModel.downloads.saveActivePageToReadingList(); onDismiss() },
        onArchivePage = { viewModel.downloads.archiveActivePageInBackground(); onDismiss() },
        onBookmarkPage = {
            viewModel.library.addOrUpdateBookmark(tab.title, tab.url, "Общее", "", "", false)
            onDismiss()
        },
        onCopyCleanLink = {
            onDismiss()
            if (state.adBlockConfig.stripTrackingParams) {
                viewModel.privacy.openCleanLinkPreview(tab.url, tab.title)
            } else {
                viewModel.privacy.copyCleanLink(tab.url, stripTracking = false)
            }
        },
        onToggleChromePin = viewModel.chrome::toggleBrowserChromePin,
        onHideChrome = { viewModel.chrome.hideBrowserChrome(); onDismiss() },
        onCycleChromeRevealMode = viewModel.chrome::cycleChromeRevealMode,
        onToggleDesktopMode = { viewModel.tabs.toggleDesktopMode(); onDismiss() },
        onToggleFreezeTab = { viewModel.tabs.toggleFreezeActiveTab(); onDismiss() },
        onOpenFindInPage = { onDismiss(); viewModel.mediaFind.openFindInPage() },
        onPrintPage = { onDismiss(); viewModel.integrations.printActivePage() },
        onSaveAsPdf = { onDismiss(); viewModel.integrations.saveActivePageAsPdf() },
        onOpenOcrSettings = { onDismiss(); viewModel.profiles.openOcrSettings() },
        onAddShortcut = {
            viewModel.geckoEngine.actions.addHomeScreenShortcut(tab.title, tab.url, tab.profileId, tab.incognito)
            onDismiss()
        },
        onOpenInExternalBrowser = { viewModel.geckoEngine.actions.openInExternalBrowser(tab.url); onDismiss() },
    )
    BrowserMenuSheetContent(
        state = state,
        dubbingActive = dubbingUi.running || dubbingUi.done,
        siteZoomPct = siteZoomPct,
        callbacks = callbacks,
    )
}

@Composable
internal fun BrowserMenuSheetContent(
    state: MBrowserUiState,
    dubbingActive: Boolean,
    siteZoomPct: Int,
    callbacks: BrowserMenuCallbacks,
) {
    val tab = state.activeTab
    val isHome = state.showNewTabHome
    val route = state.activeProxyRoute()
    val proxyActive = route.required
    val activeSiteProxyName = route.label
    val translateActive = (!isHome && (tab.translationMode != TranslationMode.OFF || state.isTranslating)) ||
        dubbingActive

    MBrowserBottomSheet(
        title = "Меню браузера",
        onDismiss = callbacks.onDismiss,
    ) {
        BrowserMenuQuickTilesRow(
            isHome = isHome,
            proxyActive = proxyActive,
            translateActive = translateActive,
            callbacks = callbacks,
        )

        if (!isHome) {
            BrowserMenuPageActionsSection(
                state = state,
                tab = tab,
                activeSiteProxyName = activeSiteProxyName,
                siteZoomPct = siteZoomPct,
                callbacks = callbacks,
            )
        }

        SubheadTitle("Перейти к")
        MBrowserRuleList(modifier = Modifier.testTag(MBrowserTestTags.BROWSER_MENU_SHEET)) {
            RuleListRow(
                title = "Библиотека",
                leadingIcon = MBrowserIcons.Bookmark,
                onClick = callbacks.onOpenLibrary,
            )
            RuleListRow(
                title = "Настройки",
                leadingIcon = MBrowserIcons.Settings,
                onClick = callbacks.onOpenSettingsHub,
            )
            RuleListRow(
                title = "Инкогнито",
                leadingIcon = MBrowserIcons.Private,
                privateHighlight = true,
                showBottomDivider = false,
                onClick = callbacks.onOpenIncognitoTabs,
            )
        }
    }
}

@Composable
private fun BrowserMenuQuickTilesRow(
    isHome: Boolean,
    proxyActive: Boolean,
    translateActive: Boolean,
    callbacks: BrowserMenuCallbacks,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isHome) {
            MenuQuickTile(
                icon = MBrowserIcons.Plus,
                label = "Новая",
                contentDescription = "Новая вкладка",
                modifier = Modifier.weight(1f),
                onClick = callbacks.onCreateTab,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = "Перевод",
                contentDescription = "Перевод",
                active = translateActive,
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = callbacks.onOpenTranslator,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = "Прокси",
                contentDescription = if (proxyActive) "Отключить прокси" else "Включить прокси",
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = callbacks.onQuickProxyTileClick,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Settings,
                label = "Настройки",
                contentDescription = "Настройки",
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_SETTINGS_TILE),
                onClick = callbacks.onOpenSettingsHub,
            )
        } else {
            MenuQuickTile(
                icon = MBrowserIcons.Home,
                label = "Домой",
                contentDescription = "Домой",
                modifier = Modifier.weight(1f),
                onClick = callbacks.onGoHome,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = "Перевод",
                contentDescription = "Перевод",
                active = translateActive,
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = callbacks.onOpenTranslator,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = "Прокси",
                contentDescription = if (proxyActive) "Отключить прокси" else "Включить прокси",
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = callbacks.onQuickProxyTileClick,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Share,
                label = "Ссылка",
                contentDescription = "Поделиться ссылкой",
                modifier = Modifier.weight(1f),
                onClick = callbacks.onShareLink,
            )
        }
    }
}

@Composable
private fun BrowserMenuPageActionsSection(
    state: MBrowserUiState,
    tab: BrowserTabState,
    activeSiteProxyName: String,
    siteZoomPct: Int,
    callbacks: BrowserMenuCallbacks,
) {
    val c = MBrowserColors
    var showMorePageActions by remember { mutableStateOf(false) }

    SubheadTitle("Эта страница")
    MBrowserRuleList {
        if (tab.isPdfPage || tab.url.lowercase().contains(".pdf")) {
            RuleListRow(
                title = "Открыть PDF в просмотрщике",
                detail = "Выделение текста, OCR, аннотации",
                leadingIcon = MBrowserIcons.TextScan,
                onClick = callbacks.onOpenWebPdf,
            )
        }
        RuleListRow(
            title = if (tab.readerMode) "Выйти из режима чтения" else "Режим чтения",
            leadingIcon = MBrowserIcons.Book,
            onClick = callbacks.onToggleReaderMode,
        )
        RuleListRow(
            title = "Сохранить офлайн",
            detail = "Копия для чтения",
            showChevron = false,
            onClick = callbacks.onSaveOffline,
            trailing = {
                Icon(MBrowserIcons.Archive, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = "Скачать архив сайта",
            detail = "ZIP в загрузках",
            showChevron = false,
            onClick = callbacks.onArchivePage,
            trailing = {
                Icon(MBrowserIcons.Download, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = "Маршрут сайта",
            detail = activeSiteProxyName,
            leadingIcon = MBrowserIcons.Route,
            onClick = callbacks.onOpenProxyCurrentSite,
        )
        MBrowserControlledDisclosure(
            title = "Другие действия со страницей",
            expanded = showMorePageActions,
            onToggle = { showMorePageActions = !showMorePageActions },
        ) {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                MBrowserTextButton(
                    label = "В закладки",
                    icon = MBrowserIcons.Bookmark,
                    onClick = callbacks.onBookmarkPage,
                    modifier = Modifier.testTag(MBrowserTestTags.MENU_BOOKMARK_TILE),
                )
                MBrowserTextButton(
                    label = "Копировать ссылку",
                    icon = MBrowserIcons.Copy,
                    onClick = callbacks.onCopyCleanLink,
                )
                if (!tab.readerMode && !tab.isOffline) {
                    MBrowserTextButton(
                        label = if (state.customization.chromePinned) "Открепить шапку" else "Закрепить шапку",
                        icon = if (state.customization.chromePinned) MBrowserIcons.Check else MBrowserIcons.Layout,
                        onClick = callbacks.onToggleChromePin,
                    )
                    if (!state.customization.chromePinned) {
                        MBrowserTextButton(
                            label = "Скрыть шапку",
                            icon = MBrowserIcons.Collapse,
                            onClick = callbacks.onHideChrome,
                        )
                    }
                    MBrowserTextButton(
                        label = "Возврат: ${state.customization.chromeRevealMode.shortLabel}",
                        onClick = callbacks.onCycleChromeRevealMode,
                    )
                }
                MBrowserTextButton(
                    label = if (tab.desktopMode) "Мобильная версия" else "Версия для ПК",
                    icon = MBrowserIcons.Device,
                    onClick = callbacks.onToggleDesktopMode,
                )
                MBrowserTextButton(
                    label = if (tab.frozen) "Разморозить" else "Заморозить",
                    onClick = callbacks.onToggleFreezeTab,
                )
                MBrowserTextButton(
                    label = "Найти на странице",
                    icon = MBrowserIcons.Search,
                    onClick = callbacks.onOpenFindInPage,
                )
                MBrowserTextButton(
                    label = "Масштаб: $siteZoomPct%",
                    onClick = callbacks.onOpenSiteInfo,
                )
                MBrowserTextButton(
                    label = "Печать страницы",
                    icon = MBrowserIcons.File,
                    onClick = callbacks.onPrintPage,
                )
                MBrowserTextButton(
                    label = "Сохранить как PDF",
                    icon = MBrowserIcons.Archive,
                    onClick = callbacks.onSaveAsPdf,
                )
                MBrowserTextButton(label = "О сайте", onClick = callbacks.onOpenSiteInfo)
                if (tab.readerMode) {
                    MBrowserTextButton(label = "Настройки чтения", onClick = callbacks.onOpenReaderSettings)
                }
                MBrowserTextButton(
                    label = "OCR и модели текста",
                    onClick = callbacks.onOpenOcrSettings,
                )
                MBrowserTextButton(label = "Добавить ярлык", onClick = callbacks.onAddShortcut)
                MBrowserTextButton(label = "Открыть в другом браузере", onClick = callbacks.onOpenInExternalBrowser)
            }
        }
    }
}

@Composable
private fun MenuQuickTile(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(14.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val bg = if (active) c.accentQuiet else c.surfaceQuiet
    val fg = if (active) c.accent else c.ink
    Column(
        modifier = modifier
            .pressScale(interactionSource, enabled = true, pressedScale = 0.96f)
            .heightIn(min = 60.dp)
            .clip(shape)
            .background(bg)
            .let {
                if (active) it.border(1.dp, c.accent, shape)
                else if (c.isHighContrast) it.border(c.controlBorderWidth, c.divider, shape)
                else it
            }
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(21.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = FontFamily.SansSerif,
                fontSize = 11.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
