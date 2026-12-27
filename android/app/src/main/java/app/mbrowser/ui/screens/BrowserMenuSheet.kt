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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.appStr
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

val TranslationLanguagePresets: List<Pair<String, String>>
    get() = listOf(
        "ru" to appStr(R.string.lang_name_ru, "Russian"),
        "en" to appStr(R.string.lang_name_en, "English"),
        "de" to appStr(R.string.lang_name_de, "German"),
        "fr" to appStr(R.string.lang_name_fr, "French"),
        "es" to appStr(R.string.lang_name_es, "Spanish"),
        "ja" to appStr(R.string.lang_name_ja, "Japanese"),
        "zh" to appStr(R.string.lang_name_zh, "Chinese"),
        "ko" to appStr(R.string.lang_name_ko, "Korean"),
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
    val pluginsUi by viewModel.plugins.pluginsState.collectAsStateWithLifecycle()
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
            viewModel.geckoEngine.actions.shareLink(tab.title, RustBridge.cleanUrl(tab.url, tab.incognito).cleanUrl)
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
            viewModel.library.addOrUpdateBookmark(
                tab.title,
                tab.url,
                appStr(R.string.bm_folder_general, "General"),
                "",
                "",
                false,
            )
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
        pluginMenuItems = pluginsUi.uiSnapshot.menuItems,
        onPluginMenuAction = { pid, aid ->
            onDismiss()
            viewModel.plugins.dispatchUiAction(pid, aid)
        },
    )
}

@Composable
internal fun BrowserMenuSheetContent(
    state: MBrowserUiState,
    dubbingActive: Boolean,
    siteZoomPct: Int,
    callbacks: BrowserMenuCallbacks,
    pluginMenuItems: List<app.mbrowser.data.PluginUiMenuItem> = emptyList(),
    onPluginMenuAction: (String, String) -> Unit = { _, _ -> },
) {
    val tab = state.activeTab
    val isHome = state.showNewTabHome
    val route = state.activeProxyRoute()
    val proxyActive = route.required
    val activeSiteProxyName = route.label
    val translateActive = (!isHome && (tab.translationMode != TranslationMode.OFF || state.isTranslating)) ||
        dubbingActive

    MBrowserBottomSheet(
        title = stringResource(R.string.dock_browser_menu),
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

        PluginMenuContributionsSection(
            items = pluginMenuItems,
            onAction = onPluginMenuAction,
        )

        SubheadTitle(stringResource(R.string.menu_go_to))
        MBrowserRuleList(modifier = Modifier.testTag(MBrowserTestTags.BROWSER_MENU_SHEET)) {
            RuleListRow(
                title = stringResource(R.string.screen_library),
                leadingIcon = MBrowserIcons.Bookmark,
                onClick = callbacks.onOpenLibrary,
            )
            RuleListRow(
                title = stringResource(R.string.common_settings),
                leadingIcon = MBrowserIcons.Settings,
                onClick = callbacks.onOpenSettingsHub,
            )
            RuleListRow(
                title = stringResource(R.string.common_incognito),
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
                label = stringResource(R.string.menu_quick_new),
                contentDescription = stringResource(R.string.nav_new_tab),
                modifier = Modifier.weight(1f),
                onClick = callbacks.onCreateTab,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = stringResource(R.string.dock_translate),
                contentDescription = stringResource(R.string.dock_translate),
                active = translateActive,
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = callbacks.onOpenTranslator,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = stringResource(R.string.menu_quick_proxy),
                contentDescription = stringResource(
                    if (proxyActive) R.string.menu_disable_proxy else R.string.menu_enable_proxy,
                ),
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = callbacks.onQuickProxyTileClick,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Settings,
                label = stringResource(R.string.common_settings),
                contentDescription = stringResource(R.string.common_settings),
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_SETTINGS_TILE),
                onClick = callbacks.onOpenSettingsHub,
            )
        } else {
            MenuQuickTile(
                icon = MBrowserIcons.Home,
                label = stringResource(R.string.menu_quick_home),
                contentDescription = stringResource(R.string.menu_quick_home),
                modifier = Modifier.weight(1f),
                onClick = callbacks.onGoHome,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Lang,
                label = stringResource(R.string.dock_translate),
                contentDescription = stringResource(R.string.dock_translate),
                active = translateActive,
                modifier = Modifier.weight(1f).testTag(MBrowserTestTags.MENU_TRANSLATE_TILE),
                onClick = callbacks.onOpenTranslator,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Route,
                label = stringResource(R.string.menu_quick_proxy),
                contentDescription = stringResource(
                    if (proxyActive) R.string.menu_disable_proxy else R.string.menu_enable_proxy,
                ),
                active = proxyActive,
                modifier = Modifier.weight(1f),
                onClick = callbacks.onQuickProxyTileClick,
            )
            MenuQuickTile(
                icon = MBrowserIcons.Share,
                label = stringResource(R.string.common_link),
                contentDescription = stringResource(R.string.device_share_link),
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

    SubheadTitle(stringResource(R.string.menu_this_page))
    MBrowserRuleList {
        if (tab.isPdfPage || tab.url.lowercase().contains(".pdf")) {
            RuleListRow(
                title = stringResource(R.string.menu_open_pdf_viewer),
                detail = stringResource(R.string.menu_open_pdf_viewer_sub),
                leadingIcon = MBrowserIcons.TextScan,
                onClick = callbacks.onOpenWebPdf,
            )
        }
        RuleListRow(
            title = stringResource(if (tab.readerMode) R.string.menu_exit_reader_mode else R.string.menu_reader_mode),
            leadingIcon = MBrowserIcons.Book,
            onClick = callbacks.onToggleReaderMode,
        )
        RuleListRow(
            title = stringResource(R.string.menu_save_offline),
            detail = stringResource(R.string.menu_save_offline_sub),
            showChevron = false,
            onClick = callbacks.onSaveOffline,
            trailing = {
                Icon(MBrowserIcons.Archive, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = stringResource(R.string.menu_download_site_archive),
            detail = stringResource(R.string.menu_zip_in_downloads),
            showChevron = false,
            onClick = callbacks.onArchivePage,
            trailing = {
                Icon(MBrowserIcons.Download, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
            },
        )
        RuleListRow(
            title = stringResource(R.string.menu_site_route),
            detail = activeSiteProxyName,
            leadingIcon = MBrowserIcons.Route,
            onClick = callbacks.onOpenProxyCurrentSite,
        )
        MBrowserControlledDisclosure(
            title = stringResource(R.string.menu_more_page_actions),
            expanded = showMorePageActions,
            onToggle = { showMorePageActions = !showMorePageActions },
        ) {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                MBrowserTextButton(
                    label = stringResource(R.string.menu_add_bookmark),
                    icon = MBrowserIcons.Bookmark,
                    onClick = callbacks.onBookmarkPage,
                    modifier = Modifier.testTag(MBrowserTestTags.MENU_BOOKMARK_TILE),
                )
                MBrowserTextButton(
                    label = stringResource(R.string.menu_copy_link),
                    icon = MBrowserIcons.Copy,
                    onClick = callbacks.onCopyCleanLink,
                )
                if (!tab.readerMode && !tab.isOffline) {
                    MBrowserTextButton(
                        label = stringResource(
                            if (state.customization.chromePinned) R.string.menu_unpin_chrome else R.string.menu_pin_chrome,
                        ),
                        icon = if (state.customization.chromePinned) MBrowserIcons.Check else MBrowserIcons.Layout,
                        onClick = callbacks.onToggleChromePin,
                    )
                    if (!state.customization.chromePinned) {
                        MBrowserTextButton(
                            label = stringResource(R.string.menu_hide_chrome),
                            icon = MBrowserIcons.Collapse,
                            onClick = callbacks.onHideChrome,
                        )
                    }
                    MBrowserTextButton(
                        label = stringResource(R.string.menu_reveal_mode_btn, state.customization.chromeRevealMode.shortLabel),
                        onClick = callbacks.onCycleChromeRevealMode,
                    )
                }
                MBrowserTextButton(
                    label = stringResource(if (tab.desktopMode) R.string.menu_mobile_version else R.string.menu_desktop_version),
                    icon = MBrowserIcons.Device,
                    onClick = callbacks.onToggleDesktopMode,
                )
                MBrowserTextButton(
                    label = stringResource(if (tab.frozen) R.string.menu_unfreeze else R.string.menu_freeze),
                    onClick = callbacks.onToggleFreezeTab,
                )
                MBrowserTextButton(
                    label = stringResource(R.string.find_in_page),
                    icon = MBrowserIcons.Search,
                    onClick = callbacks.onOpenFindInPage,
                )
                MBrowserTextButton(
                    label = stringResource(R.string.menu_zoom_pct, siteZoomPct),
                    onClick = callbacks.onOpenSiteInfo,
                )
                MBrowserTextButton(
                    label = stringResource(R.string.menu_print_page),
                    icon = MBrowserIcons.File,
                    onClick = callbacks.onPrintPage,
                )
                MBrowserTextButton(
                    label = stringResource(R.string.menu_save_as_pdf),
                    icon = MBrowserIcons.Archive,
                    onClick = callbacks.onSaveAsPdf,
                )
                MBrowserTextButton(label = stringResource(R.string.dock_site_info), onClick = callbacks.onOpenSiteInfo)
                if (tab.readerMode) {
                    MBrowserTextButton(label = stringResource(R.string.menu_reader_settings), onClick = callbacks.onOpenReaderSettings)
                }
                MBrowserTextButton(
                    label = stringResource(R.string.menu_ocr_and_models),
                    onClick = callbacks.onOpenOcrSettings,
                )
                MBrowserTextButton(label = stringResource(R.string.menu_add_shortcut), onClick = callbacks.onAddShortcut)
                MBrowserTextButton(
                    label = stringResource(R.string.device_open_in_external_browser),
                    onClick = callbacks.onOpenInExternalBrowser,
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
    val activeStateLabel = stringResource(
        if (active) app.mbrowser.core.designsystem.R.string.toggle_state_on
        else app.mbrowser.core.designsystem.R.string.toggle_state_off,
    )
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
            .semantics {
                selected = active
                stateDescription = activeStateLabel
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
