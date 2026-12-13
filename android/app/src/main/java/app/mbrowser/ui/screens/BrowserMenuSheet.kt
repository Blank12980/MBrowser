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
    val isHome = state.showNewTabHome
    val route = state.activeProxyRoute()
    val proxyActive = route.required
    val activeSiteProxyName = route.label

    MBrowserBottomSheet(
        title = "Меню браузера",
        onDismiss = onDismiss,
    ) {
        BrowserMenuQuickTilesRow(
            isHome = isHome,
            tab = tab,
            proxyActive = proxyActive,
            viewModel = viewModel,
            onDismiss = onDismiss,
            onOpenTranslator = onOpenTranslator,
            onOpenProxyCurrentSite = onOpenProxyCurrentSite,
        )

        if (!isHome) {
            BrowserMenuPageActionsSection(
                state = state,
                tab = tab,
                activeSiteProxyName = activeSiteProxyName,
                viewModel = viewModel,
                onDismiss = onDismiss,
                onOpenProxyCurrentSite = onOpenProxyCurrentSite,
                onOpenSiteInfo = onOpenSiteInfo,
                onOpenReaderSettings = onOpenReaderSettings,
            )
        }

        SubheadTitle("Перейти к")
        MBrowserRuleList(modifier = Modifier.testTag(MBrowserTestTags.BROWSER_MENU_SHEET)) {
            RuleListRow(
                title = "Перевод речи",
                leadingIcon = MBrowserIcons.Lang,
                onClick = { viewModel.dubbing.open(); onDismiss() },
            )
            RuleListRow(
                title = "Библиотека",
                leadingIcon = MBrowserIcons.Bookmark,
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY); onDismiss() },
            )
            RuleListRow(
                title = "Настройки",
                leadingIcon = MBrowserIcons.Settings,
                onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.SETTINGS_HUB); onDismiss() },
            )
            RuleListRow(
                title = "Инкогнито",
                leadingIcon = MBrowserIcons.Private,
                privateHighlight = true,
                showBottomDivider = false,
                onClick = {
                    viewModel.chrome.selectTabsCollection(1)
                    viewModel.chrome.navigateScreen(MBrowserScreen.TABS)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun BrowserMenuQuickTilesRow(
    isHome: Boolean,
    tab: BrowserTabState,
    proxyActive: Boolean,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenTranslator: () -> Unit,
    onOpenProxyCurrentSite: () -> Unit,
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
                onClick = { viewModel.tabs.createTab(false); onDismiss() },
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = "Перевод",
                contentDescription = "Перевод страницы",
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = {
                    viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
                    onDismiss()
                },
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = "Прокси",
                contentDescription = if (proxyActive) "Отключить прокси" else "Включить прокси",
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!viewModel.privacy.toggleQuickProxyForActiveContext()) {
                        viewModel.chrome.selectPrivacyTab(1)
                        viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                    }
                    onDismiss()
                },
            )
            MenuQuickTile(
                icon = MBrowserIcons.Settings,
                label = "Настройки",
                contentDescription = "Настройки",
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_SETTINGS_TILE),
                onClick = {
                    viewModel.chrome.navigateScreen(MBrowserScreen.SETTINGS_HUB)
                    onDismiss()
                },
            )
        } else {
            MenuQuickTile(
                icon = MBrowserIcons.Home,
                label = "Домой",
                contentDescription = "Домой",
                modifier = Modifier.weight(1f),
                onClick = { viewModel.tabs.goHome(); onDismiss() },
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = "Перевод",
                contentDescription = "Перевод страницы",
                active = tab.translationMode != TranslationMode.OFF,
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = onOpenTranslator,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = "Прокси",
                contentDescription = if (proxyActive) "Отключить прокси" else "Включить прокси",
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!viewModel.privacy.toggleQuickProxyForActiveContext()) {
                        onOpenProxyCurrentSite()
                    } else {
                        onDismiss()
                    }
                },
            )
            MenuQuickTile(
                icon = MBrowserIcons.Share,
                label = "Ссылка",
                contentDescription = "Поделиться ссылкой",
                modifier = Modifier.weight(1f),
                onClick = {
                    viewModel.geckoEngine.actions.shareLink(tab.title, RustBridge.cleanUrl(tab.url).cleanUrl)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun BrowserMenuPageActionsSection(
    state: MBrowserUiState,
    tab: BrowserTabState,
    activeSiteProxyName: String,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenProxyCurrentSite: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenReaderSettings: () -> Unit,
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
                onClick = { viewModel.docs.openActiveWebPdfInViewer(); onDismiss() },
            )
        }
        RuleListRow(
            title = if (tab.readerMode) "Выйти из режима чтения" else "Режим чтения",
            leadingIcon = MBrowserIcons.Book,
            onClick = { viewModel.tabs.toggleReaderMode(); onDismiss() },
        )
        RuleListRow(
            title = "Сохранить офлайн",
            detail = "Копия для чтения",
            showChevron = false,
            onClick = { viewModel.downloads.saveActivePageToReadingList(); onDismiss() },
            trailing = {
                Icon(MBrowserIcons.Archive, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = "Скачать архив сайта",
            detail = "ZIP в загрузках",
            showChevron = false,
            onClick = { viewModel.downloads.archiveActivePageInBackground(); onDismiss() },
            trailing = {
                Icon(MBrowserIcons.Download, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = "Маршрут сайта",
            detail = activeSiteProxyName,
            leadingIcon = MBrowserIcons.Route,
            onClick = onOpenProxyCurrentSite,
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
                    onClick = {
                        viewModel.library.addOrUpdateBookmark(tab.title, tab.url, "Общее", "", "", false)
                        onDismiss()
                    },
                    modifier = Modifier.testTag(MBrowserTestTags.MENU_BOOKMARK_TILE),
                )
                MBrowserTextButton(
                    label = "Копировать ссылку",
                    icon = MBrowserIcons.Copy,
                    onClick = {
                        onDismiss()
                        if (state.adBlockConfig.stripTrackingParams) {
                            viewModel.privacy.openCleanLinkPreview(tab.url, tab.title)
                        } else {
                            viewModel.privacy.copyCleanLink(tab.url, stripTracking = false)
                        }
                    },
                )
                if (!tab.readerMode && !tab.isOffline) {
                    MBrowserTextButton(
                        label = if (state.customization.chromePinned) "Открепить шапку" else "Закрепить шапку",
                        icon = if (state.customization.chromePinned) MBrowserIcons.Check else MBrowserIcons.Layout,
                        onClick = viewModel.chrome::toggleBrowserChromePin,
                    )
                    if (!state.customization.chromePinned) {
                        MBrowserTextButton(
                            label = "Скрыть шапку",
                            icon = MBrowserIcons.Collapse,
                            onClick = { viewModel.chrome.hideBrowserChrome(); onDismiss() },
                        )
                    }
                    MBrowserTextButton(
                        label = "Возврат: ${state.customization.chromeRevealMode.shortLabel}",
                        onClick = viewModel.chrome::cycleChromeRevealMode,
                    )
                }
                MBrowserTextButton(
                    label = if (tab.desktopMode) "Мобильная версия" else "Версия для ПК",
                    icon = MBrowserIcons.Device,
                    onClick = { viewModel.tabs.toggleDesktopMode(); onDismiss() },
                )
                MBrowserTextButton(
                    label = if (tab.frozen) "Разморозить" else "Заморозить",
                    onClick = { viewModel.tabs.toggleFreezeActiveTab(); onDismiss() },
                )
                MBrowserTextButton(
                    label = "Найти на странице",
                    icon = MBrowserIcons.Search,
                    onClick = {
                        onDismiss()
                        viewModel.mediaFind.openFindInPage()
                    },
                )
                val siteHost = android.net.Uri.parse(tab.url).host.orEmpty()
                val siteZoomPct = viewModel.integrations.zoomForHost(siteHost)
                MBrowserTextButton(
                    label = "Масштаб: $siteZoomPct%",
                    onClick = onOpenSiteInfo,
                )
                MBrowserTextButton(
                    label = "Печать страницы",
                    icon = MBrowserIcons.File,
                    onClick = {
                        onDismiss()
                        viewModel.integrations.printActivePage()
                    },
                )
                MBrowserTextButton(
                    label = "Сохранить как PDF",
                    icon = MBrowserIcons.Archive,
                    onClick = {
                        onDismiss()
                        viewModel.integrations.saveActivePageAsPdf()
                    },
                )
                MBrowserTextButton(label = "О сайте", onClick = onOpenSiteInfo)
                if (tab.readerMode) {
                    MBrowserTextButton(label = "Настройки чтения", onClick = onOpenReaderSettings)
                }
                MBrowserTextButton(
                    label = "OCR и модели текста",
                    onClick = { onDismiss(); viewModel.profiles.openOcrSettings() },
                )
                MBrowserTextButton(
                    label = "Добавить ярлык",
                    onClick = {
                        viewModel.geckoEngine.actions.addHomeScreenShortcut(
                            title = tab.title,
                            url = tab.url,
                            profileId = tab.profileId,
                            incognito = tab.incognito,
                        )
                        onDismiss()
                    },
                )
                MBrowserTextButton(
                    label = "Открыть в другом браузере",
                    onClick = { viewModel.geckoEngine.actions.openInExternalBrowser(tab.url); onDismiss() },
                )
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
