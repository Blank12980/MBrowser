@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.CleanLinkPreviewState
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.pressScale
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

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
    val c = MBrowserColors
    val tab = state.activeTab
    val isHome = state.showNewTabHome
    val host = remember(tab.url) { runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("") }
    val proxyActive = viewModel.privacy.isProxyActiveForCurrentContext(state)
    val activeSiteRule = state.siteProxyRules.firstOrNull {
        it.enabled && host.isNotBlank() &&
            (host.equals(it.domainPattern.removePrefix("*."), true) || host.endsWith("." + it.domainPattern.removePrefix("*."), true))
    }
    val activeSiteProxyName = activeSiteRule?.let { r ->
        state.proxyProfiles.firstOrNull { it.id == r.proxyProfileId }?.name
    } ?: if (tab.incognito && tab.incognitoProxyEnabled) {
        state.proxyProfiles.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name ?: "Инкогнито прокси"
    } else {
        state.proxyProfiles.firstOrNull { it.id == state.globalProxyId }?.name ?: "Прямой"
    }

    var showMorePageActions by remember { mutableStateOf(false) }

    MBrowserBottomSheet(
        title = "Меню браузера",
        onDismiss = onDismiss,
    ) {
        // Top 4 tactile quick-action tiles: Home/NewTab, Translate, Proxy On/Off, Share/Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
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
                    modifier = Modifier.weight(1f),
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
                    modifier = Modifier.weight(1f),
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
                    modifier = Modifier.weight(1f),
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

        // Page actions FIRST (AS-006)
        if (!isHome) {
            SubheadTitle("Эта страница")
            MBrowserRuleList {
                if (tab.isPdfPage || tab.url.lowercase().contains(".pdf")) {
                    RuleListRow(
                        title = "Открыть PDF в просмотрщике",
                        detail = "Выделение текста, OCR, аннотации",
                        leadingIcon = MBrowserIcons.TextScan,
                        onClick = {
                            viewModel.docs.openActiveWebPdfInViewer()
                            onDismiss()
                        },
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
                    }
                )
                RuleListRow(
                    title = "Скачать архив сайта",
                    detail = "ZIP в загрузках",
                    showChevron = false,
                    onClick = { viewModel.downloads.archiveActivePageInBackground(); onDismiss() },
                    trailing = {
                        Icon(MBrowserIcons.Download, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
                    }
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
                            label = "О сайте",
                            onClick = onOpenSiteInfo,
                        )
                        if (tab.readerMode) {
                            MBrowserTextButton(
                                label = "Настройки чтения",
                                onClick = onOpenReaderSettings,
                            )
                        }
                        MBrowserTextButton(
                            label = "OCR и модели текста",
                            onClick = {
                                onDismiss()
                                viewModel.profiles.openOcrSettings()
                            },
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

        // Destinations SECOND
        SubheadTitle("Перейти к")
        MBrowserRuleList {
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
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif,
                fontSize = 11.5.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ProxyCurrentSiteDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val host = remember(state.activeTab.url) {
        runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("")
            .removePrefix("www.")
            .removePrefix("m.")
    }
    var domainPattern by remember(host) { mutableStateOf(host) }

    val existingProfiles = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
    val routeOptions = listOf("Наследовать", "Прямой") + existingProfiles.map { it.name } + listOf("Новый SOCKS5", "Новый HTTP")
    val initialRoute = remember(host, state.siteProxyRules, existingProfiles) {
        val rule = state.siteProxyRules.firstOrNull {
            it.enabled && host.isNotBlank() &&
                (host.equals(it.domainPattern.removePrefix("*."), true) || host.endsWith("." + it.domainPattern.removePrefix("*."), true))
        }
        when {
            rule == null -> "Наследовать"
            rule.proxyProfileId == "direct" -> "Прямой"
            else -> existingProfiles.firstOrNull { it.id == rule.proxyProfileId }?.name ?: "Наследовать"
        }
    }
    var selectedRoute by remember(initialRoute) { mutableStateOf(initialRoute) }
    var customHost by remember { mutableStateOf("127.0.0.1") }
    var customPort by remember { mutableStateOf("1080") }
    var customUser by remember { mutableStateOf("") }
    var customPass by remember { mutableStateOf("") }
    var proxyAllSub by remember { mutableStateOf(true) }

    MBrowserBottomSheet(
        title = "Маршрут сайта",
        onDismiss = onDismiss,
        footer = {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = "Применить",
                    enabled = domainPattern.isNotBlank(),
                    onClick = {
                        val matchedProfile = existingProfiles.firstOrNull { it.name == selectedRoute }
                        viewModel.privacy.proxyCurrentSite(
                            domainPattern = domainPattern,
                            proxyProfileId = if (selectedRoute == "Прямой") "direct" else matchedProfile?.id,
                            newProtocol = when (selectedRoute) {
                                "Новый SOCKS5" -> ProxyProtocol.SOCKS5
                                "Новый HTTP" -> ProxyProtocol.HTTP
                                "Прямой", "Наследовать" -> ProxyProtocol.DIRECT
                                else -> null
                            },
                            newHost = customHost,
                            newPort = customPort.toIntOrNull() ?: 1080,
                            newUser = customUser,
                            newPass = customPass,
                            proxyAllSubresources = selectedRoute == "Прямой" || proxyAllSub,
                        )
                        onDismiss()
                    },
                )
            }
        }
    ) {
        MBrowserTextField(
            label = "Домен или маска",
            value = domainPattern,
            onValueChange = { domainPattern = it },
        )
        MBrowserSelectField(
            label = "Маршрут",
            options = routeOptions,
            selected = selectedRoute,
            onSelect = { opt ->
                selectedRoute = opt
                if (opt == "Новый SOCKS5") customPort = "1080"
                if (opt == "Новый HTTP") customPort = "8080"
            },
        )
        if (selectedRoute == "Новый SOCKS5" || selectedRoute == "Новый HTTP") {
            MBrowserTextField(label = "Сервер", value = customHost, onValueChange = { customHost = it })
            MBrowserTextField(label = "Порт", value = customPort, onValueChange = { customPort = it })
            MBrowserTextField(label = "Логин", value = customUser, onValueChange = { customUser = it })
            MBrowserTextField(label = "Пароль", value = customPass, onValueChange = { customPass = it })
        }
        if (selectedRoute != "Прямой" && selectedRoute != "Наследовать") {
            MBrowserToggleRow(
                title = "Для всех ресурсов сайта",
                subtitle = "Изображения, запросы страницы и WebSocket",
                checked = proxyAllSub,
                onCheckedChange = { proxyAllSub = it },
                showBottomDivider = false,
            )
        }
    }
}

@Composable
fun TranslatorSheetDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenTranslationSettings: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
    },
    onOpenModelCatalog: () -> Unit = {
        onDismiss()
        viewModel.downloads.openModelCatalogFromNotification()
    },
    onOpenAiModels: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
    },
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val isOffline = tab.isOffline
    val sourceUrl = tab.offlineSourceUrl ?: tab.url
    val sourceLabel = remember(sourceUrl, isOffline, tab.title) {
        val domain = if (isOffline && !sourceUrl.startsWith("http")) tab.title
        else Uri.parse(sourceUrl).host.orEmpty().ifBlank { tab.title }
        if (isOffline) "Офлайн-копия · $domain" else domain
    }
    var translationStarted by remember { mutableStateOf(false) }
    val initialResultVersion = remember { state.translationResultVersion }
    LaunchedEffect(state.isTranslating, state.translationError, state.translationResultVersion) {
        if (state.translationResultVersion != initialResultVersion && state.translationError == null) onDismiss()
        else if (state.isTranslating) translationStarted = true
        else if (translationStarted && state.translationError == null) onDismiss()
        else translationStarted = false
    }
    var lang by remember(tab.targetLanguage) { mutableStateOf(tab.targetLanguage) }
    val pipelineMode = state.translationSettings.effectivePipelineMode()
    var selectedMode by remember(tab.translationMode, pipelineMode) {
        mutableStateOf(
            if (tab.translationMode != TranslationMode.OFF) tab.translationMode
            else if (pipelineMode == TranslationPipelineMode.CUSTOM) TranslationMode.MODE_A_TEXT_CHUNKS
            else TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
        )
    }
    val languagePresets = TranslationLanguagePresets
    val selectedLangLabel = languagePresets.firstOrNull { it.first.equals(lang, true) }?.second ?: "Другой код ($lang)"
    val modes = listOf(
        Triple(TranslationMode.MODE_A_TEXT_CHUNKS, "Только текст", MBrowserIcons.Text),
        Triple(TranslationMode.MODE_B_TEXT_AND_BLOCKS, "С сохранением вёрстки", MBrowserIcons.Layout),
        Triple(TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, "Текст и изображения", MBrowserIcons.Image),
    )

    MBrowserBottomSheet(
        title = when {
            state.isTranslating -> "Идёт перевод"
            !state.translationError.isNullOrBlank() -> "Ошибка перевода"
            else -> "Перевод страницы"
        },
        onDismiss = onDismiss,
        extraHeaderActions = if (!state.isTranslating) {
            {
                MBrowserIconButton(
                    icon = MBrowserIcons.Settings,
                    contentDescription = "Все настройки перевода",
                    onClick = onOpenTranslationSettings,
                )
            }
        } else null,
        footer = {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                when {
                    state.isTranslating -> {
                        MBrowserSecondaryButton(
                            label = "Остановить перевод",
                            icon = MBrowserIcons.Stop,
                            onClick = { viewModel.pageTranslation.abortTranslation() },
                        )
                        MBrowserTextButton(
                            label = "В фоне",
                            onClick = onDismiss,
                        )
                    }
                    !state.translationError.isNullOrBlank() -> {
                        MBrowserPrimaryButton(
                            label = "Повторить",
                            onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                        )
                        MBrowserTextButton(
                            label = "Изменить параметры",
                            onClick = { viewModel.pageTranslation.abortTranslation() },
                        )
                    }
                    else -> {
                        val customUsesMlKit = pipelineMode == TranslationPipelineMode.CUSTOM && (
                            state.translationSettings.engine(false) == TranslationEngineKind.ML_KIT ||
                                (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                                    state.translationSettings.engine(true) == TranslationEngineKind.ML_KIT)
                            )
                        MBrowserPrimaryButton(
                            label = if (customUsesMlKit) "Перевести с помощью Google" else "Перевести страницу",
                            onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                        )
                        if (tab.translationMode != TranslationMode.OFF) {
                            MBrowserTextButton(
                                label = "Оригинал",
                                onClick = { viewModel.pageTranslation.runPageTranslation(TranslationMode.OFF, lang); onDismiss() },
                            )
                        }
                    }
                }
            }
        }
    ) {
        // .translation-source
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MBrowserTokens.ControlShape)
                .background(c.surfaceQuiet)
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(
                imageVector = if (isOffline) MBrowserIcons.Archive else MBrowserIcons.Globe,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(21.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(sourceLabel, style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text("Исходная страница", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
        }

        when {
            state.isTranslating -> {
                val prog = state.translationProgress
                var elapsedMs by remember(prog.startedAtMs) {
                    mutableLongStateOf(
                        if (prog.startedAtMs > 0L) (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L) else 0L
                    )
                }
                LaunchedEffect(prog.startedAtMs, state.isTranslating) {
                    while (state.isTranslating) {
                        elapsedMs = if (prog.startedAtMs > 0L) {
                            (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L)
                        } else 0L
                        delay(250L)
                    }
                }
                val elapsedStr = String.format(Locale.US, "%.1f с", elapsedMs / 1000.0)
                val totalWorkers = prog.activeTextWorkers + prog.activeImageWorkers

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Язык → $selectedLangLabel",
                        style = MaterialTheme.typography.titleMedium,
                        color = c.ink,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = elapsedStr,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = c.inkSecondary,
                        )
                        StatusTag(
                            text = if (prog.overallFraction != null) "${prog.percent}%" else "Подготовка",
                            tone = SemanticTone.NEUTRAL,
                        )
                    }
                }

                MBrowserProgressBar(
                    progress = prog.overallFraction,
                    height = 8.dp,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceQuiet)
                        .border(1.dp, c.divider, RoundedCornerShape(14.dp))
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.translationStage?.label ?: prog.stage.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = c.ink,
                    )
                    if (prog.currentDetail.isNotBlank()) {
                        Text(
                            text = prog.currentDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (prog.engineLabel.isNotBlank()) {
                            StatusTag(text = prog.engineLabel, tone = SemanticTone.NEUTRAL)
                        }
                        if (prog.imageEngineLabel.isNotBlank()) {
                            StatusTag(text = prog.imageEngineLabel, tone = SemanticTone.NEUTRAL)
                        }
                        if (totalWorkers > 0) {
                            StatusTag(
                                text = "Потоков: $totalWorkers",
                                tone = SemanticTone.POSITIVE,
                            )
                        }
                    }

                    if (prog.totalTextBlocks > 0) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Текст: ${prog.completedTextBlocks} / ${prog.totalTextBlocks} блоков",
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                            )
                            val batchNote = buildString {
                                if (prog.totalTextBatches > 0) {
                                    append("Пакеты ${prog.completedTextBatches}/${prog.totalTextBatches}")
                                }
                                if (prog.cachedTextBlocks > 0) {
                                    if (isNotEmpty()) append(" · ")
                                    append("кэш ${prog.cachedTextBlocks}")
                                }
                            }
                            if (batchNote.isNotBlank()) {
                                Text(
                                    text = batchNote,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = c.inkSecondary,
                                )
                            }
                        }
                        MBrowserProgressBar(
                            progress = prog.textFraction,
                            height = 5.dp,
                        )
                    }

                    if (prog.totalImages > 0) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Изображения: ${prog.completedImages} / ${prog.totalImages}",
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                            )
                            Text(
                                text = "В работе: ${prog.activeImageWorkers} · Очередь: ${prog.queuedImages}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = c.inkSecondary,
                            )
                        }
                        MBrowserProgressBar(
                            progress = prog.imageFraction,
                            height = 5.dp,
                        )
                        val extraImgDetails = buildList {
                            if (prog.cachedImages > 0) add("из кэша: ${prog.cachedImages}")
                            if (prog.noTextImages > 0) add("без текста: ${prog.noTextImages}")
                            if (prog.failedImages > 0) add("ошибок: ${prog.failedImages}")
                        }
                        if (extraImgDetails.isNotEmpty()) {
                            Text(
                                text = extraImgDetails.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (prog.failedImages > 0) c.warning else c.inkSecondary,
                            )
                        }
                    }
                }
            }

            !state.translationError.isNullOrBlank() -> {
                Text(
                    text = "Язык → $selectedLangLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                )
                StatusBox(
                    title = "Перевод не завершён",
                    detail = "${state.translationError}\nСтраница доступна. Язык и режим сохранены для повторной попытки.",
                    tone = SemanticTone.ERROR,
                )
            }

            else -> {
                MBrowserSelectField(
                    label = "Перевести на",
                    options = languagePresets.map { it.second } + "Другой код",
                    selected = if (languagePresets.any { it.first.equals(lang, true) }) selectedLangLabel else "Другой код",
                    onSelect = { label ->
                        val matched = languagePresets.firstOrNull { it.second == label }
                        if (matched != null) lang = matched.first
                        else if (languagePresets.any { it.first.equals(lang, true) }) lang = "fr"
                    },
                )
                if (languagePresets.none { it.first.equals(lang, true) }) {
                    MBrowserTextField(
                        label = "Код языка (ISO)",
                        value = lang,
                        onValueChange = { lang = it },
                        placeholder = "fr, es, zh",
                    )
                }

                Text("Способ перевода", style = MaterialTheme.typography.titleSmall, color = c.ink)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        TranslationPipelineMode.HYBRID to MBrowserIcons.Agent,
                        TranslationPipelineMode.OFFLINE to MBrowserIcons.Archive,
                        TranslationPipelineMode.CUSTOM to MBrowserIcons.Settings,
                    ).forEach { (pMode, iconVec) ->
                        val active = pipelineMode == pMode
                        val shape = RoundedCornerShape(14.dp)
                        val modeWeight = if (pMode == TranslationPipelineMode.CUSTOM) 0.72f else 1f
                        Row(
                            modifier = Modifier
                                .weight(modeWeight)
                                .heightIn(min = MBrowserTokens.TouchTarget)
                                .clip(shape)
                                .background(if (active) c.accentQuiet else c.canvas)
                                .border(
                                    width = if (active) 1.5.dp else c.controlBorderWidth,
                                    color = if (active) c.accent else c.divider,
                                    shape = shape,
                                )
                                .clickable { viewModel.translation.setTranslationPipelineMode(pMode) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = iconVec,
                                contentDescription = null,
                                tint = if (active) c.accent else c.inkSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = pMode.shortLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) c.accent else c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (active) {
                                Icon(
                                    imageVector = MBrowserIcons.Check,
                                    contentDescription = "Выбрано",
                                    tint = c.accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = pipelineMode.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )

                Text("Что перевести", style = MaterialTheme.typography.titleSmall, color = c.ink)
                modes.forEach { (mode, title, iconVec) ->
                    val checked = selectedMode == mode
                    val modeShape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp)
                            .clip(modeShape)
                            .background(if (checked) c.accentQuiet else c.canvas)
                            .border(
                                width = if (checked) 1.5.dp else c.controlBorderWidth,
                                color = if (checked) c.accent else c.divider,
                                shape = modeShape,
                            )
                            .clickable { selectedMode = mode }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(iconVec, contentDescription = null, tint = c.accent, modifier = Modifier.size(21.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                            Text(mode.detail, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        }
                        RadioButton(
                            selected = checked,
                            onClick = { selectedMode = mode },
                            colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.controlOutline),
                        )
                    }
                }

                val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
                val missingCoreCount = remember(catalogRev, pipelineMode) {
                    if (pipelineMode == TranslationPipelineMode.CUSTOM) 0
                    else viewModel.translation.translationModels.recommendedCorePackageIds().count { id ->
                        viewModel.translation.translationModels.installedPath(id) == null
                    }
                }
                if (pipelineMode != TranslationPipelineMode.CUSTOM && missingCoreCount > 0 && !state.translationSettings.offlineOnly) {
                    StatusBox(
                        title = "Ускорьте комиксы и изображения ($missingCoreCount/3)",
                        detail = "Скачайте компактный набор (~42 МБ): " +
                            "INT8-детектор облачков, Tiny OCR и нейро-очистку MI-GAN.",
                        tone = SemanticTone.NEUTRAL,
                    )
                    MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                        MBrowserSecondaryButton(
                            label = "Скачать набор (~42 МБ)",
                            onClick = { viewModel.translation.downloadRecommendedTranslationBundle() },
                        )
                    }
                }

                if (pipelineMode == TranslationPipelineMode.CUSTOM) {
                    MBrowserRuleList {
                        MBrowserToggleRow(
                            title = "Полностью офлайн",
                            subtitle = "Только модели на устройстве, без отправки данных и повторной загрузки из сети",
                            checked = state.translationSettings.offlineOnly,
                            showBottomDivider = false,
                            onCheckedChange = { offline ->
                                val cur = state.translationSettings
                                val nextTextEngine = if (offline && (cur.nativeEngine == TranslationEngineKind.LEGACY ||
                                    cur.nativeEngine == TranslationEngineKind.LLM)
                                ) {
                                    if (cur.effectiveMarianModelId(false).isNotBlank()) TranslationEngineKind.MARIAN
                                    else TranslationEngineKind.ML_KIT
                                } else cur.nativeEngine
                                val nextImgEngine = if (offline && (cur.imageEngine == TranslationEngineKind.LEGACY ||
                                    cur.imageEngine == TranslationEngineKind.LLM)
                                ) {
                                    if (cur.effectiveMarianModelId(true).isNotBlank()) TranslationEngineKind.MARIAN
                                    else TranslationEngineKind.ML_KIT
                                } else cur.imageEngine
                                val nextOcr = if (offline && cur.ocr == TranslationOcr.PADDLE_VL) {
                                    TranslationOcr.PADDLE
                                } else cur.ocr
                                viewModel.translation.updateTranslationSettings(
                                    cur.copy(
                                        offlineOnly = offline,
                                        nativeEngine = nextTextEngine,
                                        imageEngine = nextImgEngine,
                                        ocr = nextOcr,
                                    )
                                )
                            },
                        )
                    }

                    val packSource = remember(state.translationSettings.imageModelId, state.translationSettings.modelId) {
                        val mId = state.translationSettings.effectiveMarianModelId(images = true)
                        viewModel.translation.translationModels.packages.firstOrNull { it.id == mId }?.source.orEmpty()
                    }
                    val declaredSource = state.translationSettings.sourceLanguage.ifBlank { packSource }.lowercase()
                    val isNonJaSource = declaredSource.isNotBlank() &&
                        declaredSource != "und" &&
                        !declaredSource.startsWith("ja")
                    val warnManga = selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                        state.translationSettings.effectiveOcr() == TranslationOcr.MANGA &&
                        isNonJaSource
                    if (warnManga) {
                        StatusBox(
                            title = "Manga OCR работает только с японским текстом",
                            detail = "Для выбранного языка ($declaredSource) на изображениях будет автоматически " +
                                "использоваться латинский/многоязычный OCR (PaddleOCR или ML Kit) с сохранением детектора облачков.",
                            tone = SemanticTone.WARNING,
                        )
                    }

                    SubheadTitle("Модели для операций")
                    TranslationOperationModelsSection(
                        state = state,
                        viewModel = viewModel,
                        selectedMode = selectedMode,
                        onOpenAiModels = onOpenAiModels,
                        onOpenModelCatalog = onOpenModelCatalog,
                    )
                }

                val textEngine = state.translationSettings.engine(false)
                val imageEngine = state.translationSettings.engine(true)
                val effectiveOcr = state.translationSettings.effectiveOcr()
                val sendsText = pipelineMode == TranslationPipelineMode.HYBRID || (
                    pipelineMode == TranslationPipelineMode.CUSTOM && !state.translationSettings.offlineOnly && (
                        textEngine in setOf(TranslationEngineKind.LEGACY, TranslationEngineKind.LLM) ||
                            (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                                imageEngine == TranslationEngineKind.LLM)
                    )
                )
                val hybridWithImages =
                    pipelineMode == TranslationPipelineMode.HYBRID && selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS
                val sendsImages = hybridWithImages || (
                    pipelineMode == TranslationPipelineMode.CUSTOM && !state.translationSettings.offlineOnly &&
                        selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS && (
                        imageEngine == TranslationEngineKind.LEGACY || effectiveOcr == TranslationOcr.PADDLE_VL
                    )
                )
                Text(
                    text = when {
                        pipelineMode == TranslationPipelineMode.HYBRID && sendsImages ->
                            "Вырезки баблов в SoM-атласах и текст отправляются ИИ; разметка и очистка фона — на устройстве (авто-офлайн без ключа)."
                        pipelineMode == TranslationPipelineMode.OFFLINE ->
                            "Перевод выполняется полностью на устройстве без отправки текста или изображений в сеть."
                        sendsText && sendsImages -> "Провайдеру отправятся текст и изображения страницы."
                        sendsImages -> "Провайдеру отправятся изображения страницы, текст переводится на устройстве."
                        sendsText -> "Провайдеру отправится текст страницы."
                        else -> "Перевод выполняется локально на устройстве без отправки данных провайдеру."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }
}

@Composable
fun SiteInfoDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenProxyCurrentSite: () -> Unit,
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val host = remember(tab.url) { runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("") }
    val isOffline = tab.offlineEntryId != null || tab.url.startsWith("offline") || tab.url.startsWith("archive")
    val isHttp = tab.url.startsWith("http://", ignoreCase = true)
    val insecureConnection = !isOffline && (
        !tab.isConnectionSecure || isHttp || !tab.insecureConnectionWarning.isNullOrBlank()
    )

    val matchedRule = state.siteProxyRules.firstOrNull {
        it.enabled && host.isNotBlank() &&
            (host.equals(it.domainPattern.removePrefix("*."), true) || host.endsWith("." + it.domainPattern.removePrefix("*."), true))
    }
    val proxyName = matchedRule?.let { r -> state.proxyProfiles.firstOrNull { it.id == r.proxyProfileId }?.name }
        ?: if (tab.incognito && tab.incognitoProxyEnabled) {
            state.proxyProfiles.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name ?: "Инкогнито прокси"
        } else {
            state.proxyProfiles.firstOrNull { it.id == state.globalProxyId }?.name ?: "Прямой"
        }
    val perms = state.sitePermissions.firstOrNull { it.host.equals(host, ignoreCase = true) }
    var confirmClearSite by remember { mutableStateOf(false) }

    MBrowserBottomSheet(
        title = if (confirmClearSite) "Очистка данных сайта" else "О сайте",
        onDismiss = onDismiss,
    ) {
        if (confirmClearSite) {
            StatusBox(
                title = "Удалить данные $host?",
                detail = "Вход и настройки этого сайта будут сброшены.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Очистить данные сайта",
                    onClick = {
                        if (host.isNotBlank()) viewModel.diagnostics.clearSiteCacheAndData(host, clearSiteData = true)
                        onDismiss()
                    },
                )
                MBrowserTextButton(
                    label = "Отмена",
                    onClick = { confirmClearSite = false },
                )
            }
        } else {
            Text(
                text = if (isOffline) tab.title else host.ifBlank { tab.url },
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
            StatusBox(
                title = when {
                    isOffline -> "Локальная копия"
                    insecureConnection -> "Соединение не защищено"
                    else -> "HTTPS · соединение защищено"
                },
                detail = when {
                    isOffline -> "Источник · ${tab.url}"
                    insecureConnection && !tab.insecureConnectionWarning.isNullOrBlank() ->
                        "${tab.insecureConnectionWarning}\nМаршрут · $proxyName"
                    else -> "Маршрут · $proxyName"
                },
                tone = if (insecureConnection) SemanticTone.WARNING else SemanticTone.NEUTRAL,
            )
            MBrowserRuleList {
                RuleListRow(
                    title = "Маршрут сайта",
                    detail = proxyName,
                    leadingIcon = MBrowserIcons.Route,
                    onClick = onOpenProxyCurrentSite,
                )
                RuleListRow(
                    title = "Разрешения сайтов",
                    detail = if (perms != null) {
                        "Уведомления: ${if (perms.notifications) "да" else "нет"} · Гео: ${if (perms.geolocation) "да" else "нет"} · Камера: ${if (perms.camera) "да" else "нет"} · Мик: ${if (perms.microphone) "да" else "нет"}"
                    } else "Запрашивать при обращении",
                    leadingIcon = MBrowserIcons.Settings,
                    showBottomDivider = host.isNotBlank(),
                    onClick = {
                        viewModel.chrome.selectPrivacyTab(3)
                        viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                        onDismiss()
                    },
                )
                if (host.isNotBlank() && !isOffline && !tab.incognito) {
                    val useCachedImages = viewModel.siteImageCache.isSiteCachedImagesEnabled(host)
                    val siteUsage = state.siteStorageUsage.firstOrNull { it.host.equals(host, ignoreCase = true) }
                    val cacheLabel = siteUsage?.takeIf { it.cacheBytes > 0 }?.let { " · ${formatFileSizeRu(it.cacheBytes)}" } ?: ""
                    val cacheSub = if (useCachedImages) {
                        "Скачанные изображения подменяются из кэша"
                    } else {
                        "Кэширование изображений отключено"
                    }
                    MBrowserToggleRow(
                        title = "Использовать кэшированные изображения",
                        subtitle = cacheSub + cacheLabel,
                        checked = useCachedImages,
                        onCheckedChange = { enabled -> viewModel.siteImageCache.setSiteUseCachedImages(host, enabled) },
                    )
                }
                if (host.isNotBlank()) {
                    RuleListRow(
                        title = "Очистить данные сайта",
                        detail = "Кэш и данные входа",
                        leadingIcon = MBrowserIcons.Archive,
                        showBottomDivider = false,
                        onClick = { confirmClearSite = true },
                    )
                }
            }
        }
    }
}

@Composable
fun ReaderSettingsDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val prefs = state.readerPreferences
    val toneLabels = listOf(
        ReaderTheme.PAPER to "Бумага",
        ReaderTheme.SEPIA to "Сепия",
        ReaderTheme.SLATE to "Сланец",
        ReaderTheme.INK to "Чернила",
    )
    val fontLabels = listOf(
        "serif" to "С засечками",
        "sans" to "Без засечек",
        "mono" to "Моноширинный",
    )

    MBrowserBottomSheet(
        title = "Настройки чтения",
        onDismiss = onDismiss,
    ) {
        MBrowserSelectField(
            label = "Фон",
            options = toneLabels.map { it.second },
            selected = toneLabels.firstOrNull { it.first == prefs.theme }?.second ?: "Бумага",
            onSelect = { label ->
                val theme = toneLabels.firstOrNull { it.second == label }?.first ?: ReaderTheme.PAPER
                viewModel.profiles.updateReaderPreferences { copy(theme = theme) }
            },
        )
        MBrowserSelectField(
            label = "Шрифт",
            options = fontLabels.map { it.second },
            selected = fontLabels.firstOrNull { it.first == prefs.fontFamily }?.second ?: "С засечками",
            onSelect = { label ->
                val id = fontLabels.firstOrNull { it.second == label }?.first ?: "serif"
                viewModel.profiles.updateReaderPreferences { copy(fontFamily = id) }
            },
        )
        MBrowserToggleRow(
            title = "Компактный шрифт",
            checked = prefs.compactText,
            onCheckedChange = { v -> viewModel.profiles.updateReaderPreferences { copy(compactText = v) } },
        )
        MBrowserToggleRow(
            title = "Узкая колонка",
            checked = prefs.narrowColumn,
            onCheckedChange = { v -> viewModel.profiles.updateReaderPreferences { copy(narrowColumn = v) } },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(label = "Готово", onClick = onDismiss)
        }
    }
}

@Composable
fun PointImageDialog(
    contextState: PointImageContextState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    var downloadMode by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf("WebP") }
    var quality by remember { mutableIntStateOf(85) }
    var resolutionLabel by remember { mutableStateOf("Оригинал") }
    val resolutionOptions = listOf("Оригинал", "2048 px", "1600 px", "1280 px", "800 px", "512 px")
    val resolvedMaxDim = when (resolutionLabel) {
        "2048 px" -> 2048
        "1600 px" -> 1600
        "1280 px" -> 1280
        "800 px" -> 800
        "512 px" -> 512
        else -> 0
    }
    var customLangInput by remember(contextState.contextId, contextState.targetLanguage) {
        mutableStateOf(contextState.targetLanguage)
    }
    val isPresetLanguage = TranslationLanguagePresets.any { it.first.equals(contextState.targetLanguage, true) }
    val selectedLangLabel = TranslationLanguagePresets
        .firstOrNull { it.first.equals(contextState.targetLanguage, true) }?.second ?: "Другой код"

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val liveImageStatus: ImageTranslationStatus? = remember(
        uiState.imageTranslationStatuses,
        contextState.imageId,
        contextState.imageUrl,
    ) {
        uiState.imageTranslationStatuses[contextState.imageId]
            ?: uiState.imageTranslationStatuses.values.firstOrNull {
                contextState.imageUrl.isNotBlank() && it.imageUrl == contextState.imageUrl
            }
    }

    MBrowserBottomSheet(
        title = if (downloadMode) "Скачать изображение" else "Изображение",
        onDismiss = { viewModel.pointActions.dismissPointImageContext() },
    ) {
        if (!downloadMode && (liveImageStatus != null || contextState.isTranslating)) {
            val status = liveImageStatus ?: ImageTranslationStatus(
                imageId = contextState.imageId,
                imageUrl = contextState.imageUrl,
                stage = ImageTranslationStage.TRANSLATING,
                progress = ImageTranslationStage.TRANSLATING.defaultProgress,
                detail = "Переводим на ${translationLanguageLabel(contextState.targetLanguage)}…",
            )
            ImageTranslationProgressCard(status = status)
        }
        Text(
            text = contextState.imageUrl,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 2,
        )

        if (downloadMode) {
            MBrowserSelectField(
                label = "Формат",
                options = listOf("WebP", "JPEG", "PNG", "Оригинал"),
                selected = format,
                onSelect = { format = it },
            )
            MBrowserSelectField(
                label = "Разрешение",
                options = resolutionOptions,
                selected = resolutionLabel,
                onSelect = { resolutionLabel = it },
            )
            if (format != "PNG" && format != "Оригинал") {
                Text(
                    text = "Качество сжатия: $quality%",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Slider(
                    value = quality.toFloat(),
                    onValueChange = { quality = it.toInt() },
                    valueRange = 10f..100f,
                    colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                )
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = if (contextState.isDownloading) "Сохранение..." else "Сохранить в загрузки",
                    icon = MBrowserIcons.Download,
                    enabled = !contextState.isDownloading,
                    onClick = { viewModel.pointActions.downloadPointImage(format, quality, resolvedMaxDim) },
                )
                MBrowserTextButton(
                    label = "Назад",
                    onClick = { downloadMode = false },
                )
            }
        } else {
            val preview = if (contextState.showingTranslated) contextState.cachedDataUrl else contextState.originalPreviewUrl
            val bitmap by produceState<Bitmap?>(null, preview) {
                value = preview?.let { url ->
                    withContext(Dispatchers.Default) {
                        runCatching {
                            val bytes = Base64.decode(url.substringAfter(','), Base64.DEFAULT)
                            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                            val w = options.outWidth
                            val h = options.outHeight
                            val longSide = maxOf(w, h)
                            val shortSide = minOf(w, h).coerceAtLeast(1)
                            var sample = 1
                            if (longSide > shortSide * 2.2f) {
                                while (shortSide / sample > 1400 && (w / sample) * (h / sample) > 6_000_000) sample *= 2
                            } else {
                                while (longSide / sample > 1600) sample *= 2
                            }
                            options.inJustDecodeBounds = false
                            options.inSampleSize = sample
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        }.getOrNull()
                    }
                }
            }
            bitmap?.let { image ->
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = if (contextState.showingTranslated) "Перевод изображения" else "Оригинал изображения",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)),
                )
                Text(
                    text = if (contextState.showingTranslated) {
                        "Перевод → ${translationLanguageLabel(contextState.translatedLanguage ?: contextState.targetLanguage)}"
                    } else {
                        "Оригинал"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (contextState.showingTranslated) c.accent else c.inkSecondary,
                )
            }
            if (contextState.showingTranslated && contextState.cachedDataUrl != null && !contextState.appliedToPage) {
                Text("Перевод доступен в предпросмотре", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            if (contextState.alt.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (contextState.showingTranslated) c.accentQuiet else c.surfaceQuiet)
                        .padding(12.dp)
                ) {
                    Text(contextState.alt, style = MaterialTheme.typography.bodyMedium, color = c.ink)
                }
            }
            MBrowserSelectField(
                label = "Язык перевода",
                options = TranslationLanguagePresets.map { it.second } + "Другой код",
                selected = selectedLangLabel,
                onSelect = { label ->
                    val matched = TranslationLanguagePresets.firstOrNull { it.second == label }
                    if (matched != null) {
                        customLangInput = matched.first
                        viewModel.pointActions.setPointImageTargetLanguage(matched.first)
                    } else if (isPresetLanguage) {
                        customLangInput = "fr"
                        viewModel.pointActions.setPointImageTargetLanguage("fr")
                    }
                },
            )
            if (!isPresetLanguage) {
                MBrowserTextField(
                    label = "Код языка (ISO)",
                    value = customLangInput,
                    onValueChange = {
                        customLangInput = it
                        viewModel.pointActions.setPointImageTargetLanguage(it)
                    },
                    placeholder = "it, pt, uk, tr",
                )
            }
            if (contextState.isTranslating && liveImageStatus == null) {
                StatusBox(
                    title = "Перевод изображения...",
                    detail = "Переводим на ${translationLanguageLabel(contextState.targetLanguage)}.",
                    tone = SemanticTone.NEUTRAL,
                )
            }
            if (contextState.isRefreshingImage) {
                StatusBox(
                    title = "Обновление изображения...",
                    detail = "Скачиваем свежую версию с сайта и обновляем кэш.",
                    tone = SemanticTone.NEUTRAL,
                )
            }
            if (!contextState.errorMessage.isNullOrBlank()) {
                StatusBox(
                    title = "Не удалось перевести изображение",
                    detail = contextState.errorMessage,
                    tone = SemanticTone.ERROR,
                )
            }
            if (contextState.compressedBytes > 0) {
                Text(
                    text = "Сжатие: ${contextState.originalBytes / 1024} КБ → ${contextState.compressedBytes / 1024} КБ",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }

            MBrowserRuleList {
                if (contextState.showingTranslated) {
                    RuleListRow(
                        title = "Показать оригинал",
                        leadingIcon = MBrowserIcons.Image,
                        onClick = { viewModel.pointActions.showOriginalPointImage() },
                    )
                    RuleListRow(
                        title = "Повторить перевод",
                        detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                        leadingIcon = MBrowserIcons.Refresh,
                        onClick = {
                            if (!contextState.isTranslating) {
                                viewModel.pointActions.pointTranslateImage(
                                    forceRegenerate = true,
                                    targetLanguage = contextState.targetLanguage,
                                )
                            }
                        },
                    )
                } else {
                    RuleListRow(
                        title = if (contextState.hasCachedTranslation) "Показать перевод (из кэша)" else "Перевести изображение",
                        detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = {
                            if (!contextState.isTranslating) {
                                viewModel.pointActions.pointTranslateImage(
                                    forceRegenerate = false,
                                    targetLanguage = contextState.targetLanguage,
                                )
                            }
                        },
                    )
                    if (contextState.hasCachedTranslation) {
                        RuleListRow(
                            title = "Повторить перевод",
                            detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                            leadingIcon = MBrowserIcons.Refresh,
                            onClick = {
                                if (!contextState.isTranslating) {
                                    viewModel.pointActions.pointTranslateImage(
                                        forceRegenerate = true,
                                        targetLanguage = contextState.targetLanguage,
                                    )
                                }
                            },
                        )
                    }
                }
                if (contextState.useCachedImagesEnabled || contextState.isCachedLocally) {
                    RuleListRow(
                        title = if (contextState.isRefreshingImage) "Обновление изображения..." else "Обновить изображение",
                        detail = "Скачать заново и обновить кэш",
                        leadingIcon = MBrowserIcons.Refresh,
                        onClick = {
                            if (!contextState.isRefreshingImage) viewModel.pointActions.refreshPointImageFromNetwork()
                        },
                    )
                }
                RuleListRow(
                    title = "Редактировать и текст (OCR)",
                    detail = "Выделить текст с фото, обрезать или разметить",
                    leadingIcon = MBrowserIcons.TextScan,
                    onClick = { viewModel.pointActions.openPointImageInEditor() },
                )
                RuleListRow(
                    title = "Скачать изображение",
                    detail = "Выбрать формат, сжатие и разрешение",
                    leadingIcon = MBrowserIcons.Download,
                    onClick = { downloadMode = true },
                )
                RuleListRow(
                    title = "Поделиться изображением",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = { viewModel.pointActions.sharePointImage() },
                )
                RuleListRow(
                    title = "Открыть изображение (blob)",
                    leadingIcon = MBrowserIcons.Image,
                    onClick = { viewModel.pointActions.openPointImageAsBlob() },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке",
                    leadingIcon = MBrowserIcons.Plus,
                    onClick = { viewModel.pointActions.openPointImageInNewTab(incognito = false) },
                )
                RuleListRow(
                    title = "Открыть в Инкогнито",
                    leadingIcon = MBrowserIcons.Private,
                    privateHighlight = true,
                    showBottomDivider = !contextState.linkUrl.isNullOrBlank(),
                    onClick = { viewModel.pointActions.openPointImageInNewTab(incognito = true) },
                )
                val linkUrl = contextState.linkUrl
                if (!linkUrl.isNullOrBlank()) {
                    RuleListRow(
                        title = "Действия со ссылкой",
                        detail = linkUrl,
                        leadingIcon = MBrowserIcons.Globe,
                        showBottomDivider = false,
                        onClick = { viewModel.pointActions.openLinkContextFromImage(linkUrl) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ImageTranslationProgressCard(status: ImageTranslationStatus) {
    val c = MBrowserColors
    val stage = status.stage
    val barColor = when (stage) {
        ImageTranslationStage.DONE -> c.positive
        ImageTranslationStage.FAILED -> c.error
        ImageTranslationStage.NO_TEXT -> c.inkSecondary
        else -> c.accent
    }
    val badgeTone = when (stage) {
        ImageTranslationStage.DONE -> SemanticTone.POSITIVE
        ImageTranslationStage.FAILED -> SemanticTone.ERROR
        ImageTranslationStage.NO_TEXT -> SemanticTone.NEUTRAL
        else -> SemanticTone.WARNING
    }
    val steps = listOf("Очередь", "Загрузка", "OCR", "Перевод", "Отрисовка", "Готово")
    val activeIdx = stage.stepIndex

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stage.label,
                style = MaterialTheme.typography.titleSmall,
                color = if (stage == ImageTranslationStage.FAILED) c.error else c.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            StatusTag(
                text = when (stage) {
                    ImageTranslationStage.DONE -> "Готово · 100%"
                    ImageTranslationStage.FAILED -> "Ошибка"
                    ImageTranslationStage.NO_TEXT -> "Без текста"
                    else -> "${status.progress.coerceIn(0, 100)}%"
                },
                tone = badgeTone,
            )
        }

        MBrowserProgressBar(
            progress = if (stage == ImageTranslationStage.FAILED) 0f else (status.progress / 100f).coerceIn(0f, 1f),
            height = 7.dp,
            color = barColor,
        )

        val detailText = buildString {
            if (status.detail.isNotBlank() && status.detail != stage.label) {
                append(status.detail)
            } else if (status.queuePosition > 0 && status.queueTotal > 0) {
                append("Изображение ${status.queuePosition} из ${status.queueTotal}")
            }
        }
        if (detailText.isNotBlank()) {
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
                color = if (stage == ImageTranslationStage.FAILED) c.error else c.inkSecondary,
            )
        }

        if (stage != ImageTranslationStage.FAILED && stage != ImageTranslationStage.NO_TEXT) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                steps.forEachIndexed { idx, label ->
                    val completed = activeIdx > idx || stage == ImageTranslationStage.DONE
                    val current = activeIdx == idx && stage != ImageTranslationStage.DONE
                    val chipBg = when {
                        current -> c.accent
                        completed -> c.accentQuiet
                        else -> c.surface
                    }
                    val chipFg = when {
                        current -> c.onAccent
                        completed -> c.accent
                        else -> c.inkSecondary
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(chipBg)
                            .border(
                                width = 0.75.dp,
                                color = if (current || completed) c.accent.copy(alpha = 0.45f) else c.divider,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (completed && !current) "✓ $label" else label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = chipFg,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PointLinkDialog(
    contextState: PointLinkContextState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    var showQr by remember(contextState.url) { mutableStateOf(false) }
    val qrBitmap by produceState<Bitmap?>(null, contextState.url, showQr) {
        value = if (showQr) {
            withContext(Dispatchers.Default) { generateQrBitmap(contextState.url) }
        } else null
    }

    MBrowserBottomSheet(
        title = if (showQr) "QR-код ссылки" else "Действия со ссылкой",
        onDismiss = { viewModel.pointActions.dismissPointLinkContext() },
    ) {
        val labelText = contextState.text.ifBlank { contextState.title }.trim()
        if (labelText.isNotBlank() && !showQr) {
            Text(
                text = labelText,
                style = MaterialTheme.typography.titleSmall,
                color = c.ink,
                maxLines = 2,
            )
        }
        Text(
            text = contextState.url,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 3,
        )

        if (showQr) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = qrBitmap
                if (bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(244.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "QR-код ссылки",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    CircularProgressIndicator(color = c.accent)
                }
            }

            MBrowserActionsRow {
                qrBitmap?.let { bmp ->
                    MBrowserPrimaryButton(
                        label = "Поделиться QR",
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.pointActions.shareQrBitmap(bmp, contextState.url) },
                    )
                    MBrowserSecondaryButton(
                        label = "Сохранить",
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.pointActions.saveQrBitmapToDownloads(bmp, contextState.url) },
                    )
                }
                MBrowserTextButton(
                    label = "Назад",
                    onClick = { showQr = false },
                )
            }
        } else {
            MBrowserRuleList {
                RuleListRow(
                    title = "Перейти по ссылке",
                    leadingIcon = MBrowserIcons.Globe,
                    onClick = { viewModel.pointActions.openPointLinkInCurrentTab(contextState.url) },
                )
                RuleListRow(
                    title = "Скопировать ссылку",
                    leadingIcon = MBrowserIcons.Copy,
                    onClick = {
                        val urlToOpen = contextState.url
                        val titleToOpen = contextState.text.ifBlank { contextState.title }
                        viewModel.pointActions.dismissPointLinkContext()
                        viewModel.privacy.openCleanLinkPreview(urlToOpen, titleToOpen)
                    },
                )
                RuleListRow(
                    title = "Поделиться ссылкой",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = {
                        viewModel.pointActions.sharePointLink(
                            title = contextState.text.ifBlank { contextState.title },
                            url = contextState.url,
                        )
                    },
                )
                RuleListRow(
                    title = "Сделать QR с этой ссылкой",
                    leadingIcon = MBrowserIcons.QrCode,
                    onClick = { showQr = true },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке",
                    leadingIcon = MBrowserIcons.Plus,
                    onClick = { viewModel.pointActions.openPointLinkInNewTab(contextState.url, incognito = false) },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке в режиме инкогнито",
                    leadingIcon = MBrowserIcons.Private,
                    privateHighlight = true,
                    showBottomDivider = false,
                    onClick = { viewModel.pointActions.openPointLinkInNewTab(contextState.url, incognito = true) },
                )
            }
        }
    }
}

@Composable
fun CleanLinkPreviewDialog(
    preview: app.mbrowser.data.CleanLinkPreviewState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = "Копирование ссылки",
        onDismiss = { viewModel.privacy.dismissCleanLinkPreview() },
    ) {
        if (preview.title.isNotBlank()) {
            Text(preview.title, style = MaterialTheme.typography.titleSmall, color = c.ink, maxLines = 2)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accentQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Очищенный адрес", style = MaterialTheme.typography.bodySmall, color = c.accent)
            Text(preview.cleanUrl, style = MaterialTheme.typography.labelMedium, color = c.ink)
        }
        if (preview.removedParams.isNotEmpty()) {
            StatusBox(
                title = "Удалено меток отслеживания: ${preview.removedParams.size}",
                detail = preview.removedParams.joinToString(", "),
                tone = SemanticTone.POSITIVE,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceQuiet)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("Исходный адрес", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                Text(preview.originalUrl, style = MaterialTheme.typography.labelSmall, color = c.inkSecondary, maxLines = 3)
            }
        } else {
            Text("Метки отслеживания не обнаружены", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Копировать очищенную",
                icon = MBrowserIcons.Copy,
                onClick = { viewModel.privacy.copyCleanLink(preview.originalUrl, stripTracking = true) },
            )
            if (preview.removedParams.isNotEmpty()) {
                MBrowserSecondaryButton(
                    label = "Копировать оригинал",
                    onClick = { viewModel.privacy.copyCleanLink(preview.originalUrl, stripTracking = false) },
                )
            }
            MBrowserTextButton(
                label = "Поделиться",
                icon = MBrowserIcons.Share,
                onClick = {
                    viewModel.geckoEngine.actions.shareLink(preview.title, preview.cleanUrl)
                    viewModel.privacy.dismissCleanLinkPreview()
                },
            )
        }
    }
}

@Composable
fun PointTextDialog(
    textState: PointTextTranslationState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    LaunchedEffect(textState.originalText, textState.targetLanguage) {
        val noCachedResult = !textState.cached && textState.translatedText == null
        if (noCachedResult && !textState.loading && textState.errorMessage == null) {
            viewModel.pointText.translatePointText(forceRegenerate = false)
        }
    }
    MBrowserBottomSheet(
        title = "Перевод фрагмента",
        onDismiss = { viewModel.pointText.dismissPointText() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TranslationLanguagePresets.forEach { (code, name) ->
                val selected = textState.targetLanguage.equals(code, ignoreCase = true)
                Surface(
                    shape = MBrowserTokens.ControlShape,
                    color = if (selected) c.accentQuiet else c.surfaceQuiet,
                    border = BorderStroke(1.dp, if (selected) c.accent else c.divider),
                    modifier = Modifier
                        .clip(MBrowserTokens.ControlShape)
                        .clickable { viewModel.pointText.setPointTextTargetLanguage(code) },
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) c.accent else c.inkSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.surfaceQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text("Оригинал", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            Text(textState.originalText, style = MaterialTheme.typography.bodyMedium, color = c.ink)
        }

        if (textState.loading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
        }
        textState.errorMessage?.let { err ->
            StatusBox(title = "Ошибка перевода", detail = err, tone = SemanticTone.ERROR)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accentQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Перевод (${translationLanguageLabel(textState.targetLanguage)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.accent,
                )
                if (textState.cached) {
                    Text("Из кэша", style = MaterialTheme.typography.labelSmall, color = c.positive)
                }
            }
            Text(
                text = textState.translatedText ?: if (textState.loading) "Выполняем перевод..." else "Нет перевода",
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }

        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Копировать",
                onClick = {
                    val toCopy = textState.translatedText ?: textState.originalText
                    viewModel.geckoEngine.actions.copyToClipboard("Перевод фрагмента", toCopy)
                    viewModel.pointText.dismissPointText()
                },
            )
            if (textState.translatedText != null) {
                MBrowserSecondaryButton(
                    label = if (textState.appliedInPage) "Вернуть оригинал" else "На страницу",
                    onClick = { viewModel.pointText.applyOrRestorePointTextInPage() },
                )
            }
            MBrowserTextButton(
                label = "Перегенерировать",
                icon = MBrowserIcons.Refresh,
                onClick = { viewModel.pointText.translatePointText(forceRegenerate = true) },
            )
            MBrowserTextButton(
                label = "В чат",
                onClick = {
                    viewModel.pointText.attachQuoteToAgent(textState.translatedText ?: textState.originalText)
                    viewModel.pointText.dismissPointText()
                },
            )
        }
    }
}

@Composable
fun AudioTranscriptDialog(
    audioState: AudioTranscriptState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val context = androidx.compose.ui.platform.LocalContext.current
    var isPlayingTts by remember { mutableStateOf(false) }
    val activePlayer = remember { mutableStateOf<android.media.MediaPlayer?>(null) }

    DisposableEffect(audioState.audioUrl) {
        onDispose {
            runCatching { activePlayer.value?.stop() }
            runCatching { activePlayer.value?.release() }
            activePlayer.value = null
            isPlayingTts = false
        }
    }

    MBrowserBottomSheet(
        title = "Расшифровка аудио",
        onDismiss = { viewModel.pointText.dismissAudioTranscript() },
    ) {
        Text(audioState.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
        Text(audioState.audioUrl, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 2)
        if (audioState.loading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
        }
        if (audioState.transcript.isNotBlank()) {
            StatusBox(title = "Расшифровка", detail = audioState.transcript, tone = SemanticTone.POSITIVE)
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Распознать речь",
                onClick = { viewModel.pointText.transcribeActiveAudio() },
            )
            if (audioState.transcript.isNotBlank()) {
                val ttsBtnLabel = when {
                    isPlayingTts -> "Остановить"
                    audioState.ttsAudioBase64 != null -> "Воспроизвести TTS"
                    else -> "Озвучить текст"
                }
                MBrowserSecondaryButton(
                    label = ttsBtnLabel,
                    onClick = {
                        val b64 = audioState.ttsAudioBase64
                        if (isPlayingTts) {
                            runCatching { activePlayer.value?.stop() }
                            runCatching { activePlayer.value?.release() }
                            activePlayer.value = null
                            isPlayingTts = false
                        } else if (!b64.isNullOrBlank()) {
                            runCatching {
                                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                val tmp = java.io.File(context.cacheDir, "tts_preview.mp3").apply { writeBytes(bytes) }
                                val mp = android.media.MediaPlayer().apply {
                                    setDataSource(tmp.absolutePath)
                                    prepare()
                                    setOnCompletionListener {
                                        isPlayingTts = false
                                        release()
                                        if (activePlayer.value === this) activePlayer.value = null
                                    }
                                    start()
                                }
                                activePlayer.value?.release()
                                activePlayer.value = mp
                                isPlayingTts = true
                            }
                        } else {
                            viewModel.pointText.synthesizeTranscriptSpeech()
                        }
                    },
                )
                MBrowserTextButton(
                    label = "В чат",
                    onClick = {
                        viewModel.pointText.attachQuoteToAgent(audioState.transcript)
                        viewModel.pointText.dismissAudioTranscript()
                    },
                )
            }
        }
    }
}
