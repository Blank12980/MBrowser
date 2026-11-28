@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.mbrowser.data.*
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    val cleaned = remember(tab.url) { RustBridge.cleanUrl(tab.url) }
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
        // .menu-shortcuts: 4 circular 48dp icon buttons with bottom divider (matches pageMenu())
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (isHome) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Plus, "Новая вкладка", onClick = { viewModel.createTab(false); onDismiss() })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Bookmark, "Закладки", onClick = {
                        viewModel.selectLibraryTab(LibrarySubTab.BOOKMARKS)
                        viewModel.navigateScreen(MBrowserScreen.LIBRARY)
                        onDismiss()
                    })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.History, "История", onClick = {
                        viewModel.selectLibraryTab(LibrarySubTab.HISTORY)
                        viewModel.navigateScreen(MBrowserScreen.LIBRARY)
                        onDismiss()
                    })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Archive, "Офлайн", onClick = {
                        viewModel.selectLibraryTab(LibrarySubTab.READING_LIST)
                        viewModel.navigateScreen(MBrowserScreen.LIBRARY)
                        onDismiss()
                    })
                }
            } else {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Home, "Домой", onClick = { viewModel.openNewTabHome(); onDismiss() })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Bookmark, "Добавить закладку", onClick = {
                        viewModel.addOrUpdateBookmark(tab.title, tab.url, "Общее", "", "", false)
                        onDismiss()
                    })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Copy, "Копировать ссылку", onClick = {
                        viewModel.geckoEngine.copyToClipboard("Очищенная ссылка", cleaned.cleanUrl)
                        onDismiss()
                    })
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    MBrowserIconButton(MBrowserIcons.Share, "Поделиться ссылкой", onClick = {
                        viewModel.geckoEngine.shareLink(tab.title, cleaned.cleanUrl)
                        onDismiss()
                    })
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        // Page actions FIRST (AS-006)
        if (!isHome) {
            SubheadTitle("Эта страница")
            MBrowserRuleList {
                RuleListRow(
                    title = "Перевести страницу",
                    leadingIcon = MBrowserIcons.Lang,
                    onClick = onOpenTranslator,
                )
                RuleListRow(
                    title = if (tab.readerMode) "Выйти из режима чтения" else "Режим чтения",
                    leadingIcon = MBrowserIcons.Book,
                    onClick = { viewModel.toggleReaderMode(); onDismiss() },
                )
                RuleListRow(
                    title = "Сохранить офлайн",
                    detail = "Копия для чтения",
                    showChevron = false,
                    onClick = { viewModel.saveActivePageToReadingList(); onDismiss() },
                    trailing = {
                        Icon(MBrowserIcons.Archive, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(21.dp))
                    }
                )
                RuleListRow(
                    title = "Скачать архив сайта",
                    detail = "ZIP в загрузках",
                    showChevron = false,
                    onClick = { viewModel.archiveActivePageInBackground(); onDismiss() },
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
                            label = if (tab.desktopMode) "Мобильная версия" else "Версия для ПК",
                            icon = MBrowserIcons.Device,
                            onClick = { viewModel.toggleDesktopMode(); onDismiss() },
                        )
                        MBrowserTextButton(
                            label = if (tab.frozen) "Разморозить" else "Заморозить",
                            onClick = { viewModel.toggleFreezeActiveTab(); onDismiss() },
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
                            label = "Добавить ярлык",
                            onClick = { viewModel.geckoEngine.addHomeScreenShortcut(tab.title, tab.url); onDismiss() },
                        )
                        MBrowserTextButton(
                            label = "Открыть в другом браузере",
                            onClick = { viewModel.geckoEngine.openInExternalBrowser(tab.url); onDismiss() },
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
                onClick = { viewModel.navigateScreen(MBrowserScreen.LIBRARY); onDismiss() },
            )
            RuleListRow(
                title = "Настройки",
                leadingIcon = MBrowserIcons.Settings,
                onClick = { viewModel.navigateScreen(MBrowserScreen.SETTINGS_HUB); onDismiss() },
            )
            RuleListRow(
                title = "Инкогнито",
                leadingIcon = MBrowserIcons.Private,
                privateHighlight = true,
                showBottomDivider = false,
                onClick = {
                    viewModel.selectTabsCollection(1)
                    viewModel.navigateScreen(MBrowserScreen.TABS)
                    onDismiss()
                },
            )
        }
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
                        viewModel.proxyCurrentSite(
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
    var selectedMode by remember(tab.translationMode) {
        mutableStateOf(if (tab.translationMode == TranslationMode.OFF) TranslationMode.MODE_A_TEXT_CHUNKS else tab.translationMode)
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
        footer = {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                when {
                    state.isTranslating -> {
                        MBrowserSecondaryButton(
                            label = "Остановить перевод",
                            icon = MBrowserIcons.Stop,
                            onClick = { viewModel.abortTranslation() },
                        )
                    }
                    !state.translationError.isNullOrBlank() -> {
                        MBrowserPrimaryButton(
                            label = "Повторить",
                            onClick = { viewModel.runPageTranslation(selectedMode, lang) },
                        )
                        MBrowserTextButton(
                            label = "Изменить параметры",
                            onClick = { viewModel.abortTranslation() },
                        )
                    }
                    else -> {
                        MBrowserPrimaryButton(
                            label = "Перевести страницу",
                            onClick = { viewModel.runPageTranslation(selectedMode, lang) },
                        )
                        if (tab.translationMode != TranslationMode.OFF) {
                            MBrowserTextButton(
                                label = "Оригинал",
                                onClick = { viewModel.runPageTranslation(TranslationMode.OFF, lang); onDismiss() },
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
                Text(
                    text = "Язык → $selectedLangLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                )
                Text(
                    text = "${selectedMode.label}. Переводим текст. Готовый перевод появится на странице.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = c.accent,
                    trackColor = c.surfaceQuiet,
                )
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

                Text("Что перевести", style = MaterialTheme.typography.titleSmall, color = c.ink)
                modes.forEach { (mode, title, iconVec) ->
                    val checked = selectedMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (checked) c.accentQuiet else Color.Transparent)
                            .clickable { selectedMode = mode }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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

                Text(
                    text = if (selectedMode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN) {
                        "Провайдеру отправятся текст и изображения страницы."
                    } else {
                        "Провайдеру отправится текст страницы."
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
                        if (host.isNotBlank()) viewModel.clearSiteCacheAndData(host, clearSiteData = true)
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
                        "Уведомления: ${if (perms.notifications) "да" else "запрашивать"} · Камера: ${if (perms.camera) "да" else "нет"}"
                    } else "Уведомления · запрашивать",
                    leadingIcon = MBrowserIcons.Settings,
                    showBottomDivider = host.isNotBlank(),
                    onClick = {
                        viewModel.selectPrivacyTab(3)
                        viewModel.navigateScreen(MBrowserScreen.PRIVACY)
                        onDismiss()
                    },
                )
                if (host.isNotBlank() && !isOffline && !tab.incognito) {
                    val useCachedImages = state.siteCachedImageHosts.any { it.equals(host, ignoreCase = true) }
                    val siteUsage = state.siteStorageUsage.firstOrNull { it.host.equals(host, ignoreCase = true) }
                    val cacheLabel = siteUsage?.takeIf { it.cacheBytes > 0 }?.let { " · ${it.cacheBytes / 1024} КБ" } ?: ""
                    MBrowserToggleRow(
                        title = "Использовать кэшированные изображения",
                        subtitle = (if (useCachedImages) "Скачанные изображения подменяются из кэша" else "Изображения сайта сохраняются в кэш") + cacheLabel,
                        checked = useCachedImages,
                        onCheckedChange = { enabled -> viewModel.setSiteUseCachedImages(host, enabled) },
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
                viewModel.updateReaderPreferences { copy(theme = theme) }
            },
        )
        MBrowserSelectField(
            label = "Шрифт",
            options = fontLabels.map { it.second },
            selected = fontLabels.firstOrNull { it.first == prefs.fontFamily }?.second ?: "С засечками",
            onSelect = { label ->
                val id = fontLabels.firstOrNull { it.second == label }?.first ?: "serif"
                viewModel.updateReaderPreferences { copy(fontFamily = id) }
            },
        )
        MBrowserToggleRow(
            title = "Компактный шрифт",
            checked = prefs.compactText,
            onCheckedChange = { v -> viewModel.updateReaderPreferences { copy(compactText = v) } },
        )
        MBrowserToggleRow(
            title = "Узкая колонка",
            checked = prefs.narrowColumn,
            onCheckedChange = { v -> viewModel.updateReaderPreferences { copy(narrowColumn = v) } },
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

    MBrowserBottomSheet(
        title = if (downloadMode) "Скачать изображение" else "Изображение",
        onDismiss = { viewModel.dismissPointImageContext() },
    ) {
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
                    onClick = { viewModel.downloadPointImage(format, quality, resolvedMaxDim) },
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
                            var sample = 1
                            while (maxOf(options.outWidth, options.outHeight) / sample > 1600) sample *= 2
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
                        viewModel.setPointImageTargetLanguage(matched.first)
                    } else if (isPresetLanguage) {
                        customLangInput = "fr"
                        viewModel.setPointImageTargetLanguage("fr")
                    }
                },
            )
            if (!isPresetLanguage) {
                MBrowserTextField(
                    label = "Код языка (ISO)",
                    value = customLangInput,
                    onValueChange = {
                        customLangInput = it
                        viewModel.setPointImageTargetLanguage(it)
                    },
                    placeholder = "it, pt, uk, tr",
                )
            }
            if (contextState.isTranslating) {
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
                        onClick = { viewModel.showOriginalPointImage() },
                    )
                    RuleListRow(
                        title = "Повторить перевод",
                        detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                        leadingIcon = MBrowserIcons.Refresh,
                        onClick = {
                            if (!contextState.isTranslating) {
                                viewModel.pointTranslateImage(forceRegenerate = true, targetLanguage = contextState.targetLanguage)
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
                                viewModel.pointTranslateImage(forceRegenerate = false, targetLanguage = contextState.targetLanguage)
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
                                    viewModel.pointTranslateImage(forceRegenerate = true, targetLanguage = contextState.targetLanguage)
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
                            if (!contextState.isRefreshingImage) viewModel.refreshPointImageFromNetwork()
                        },
                    )
                }
                RuleListRow(
                    title = "Скачать изображение",
                    detail = "Выбрать формат, сжатие и разрешение",
                    leadingIcon = MBrowserIcons.Download,
                    onClick = { downloadMode = true },
                )
                RuleListRow(
                    title = "Поделиться изображением",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = { viewModel.sharePointImage() },
                )
                RuleListRow(
                    title = "Открыть изображение (blob)",
                    leadingIcon = MBrowserIcons.Image,
                    onClick = { viewModel.openPointImageAsBlob() },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке",
                    leadingIcon = MBrowserIcons.Plus,
                    onClick = { viewModel.openPointImageInNewTab(incognito = false) },
                )
                RuleListRow(
                    title = "Открыть в Инкогнито",
                    leadingIcon = MBrowserIcons.Private,
                    privateHighlight = true,
                    showBottomDivider = !contextState.linkUrl.isNullOrBlank(),
                    onClick = { viewModel.openPointImageInNewTab(incognito = true) },
                )
                if (!contextState.linkUrl.isNullOrBlank()) {
                    RuleListRow(
                        title = "Действия со ссылкой",
                        detail = contextState.linkUrl,
                        leadingIcon = MBrowserIcons.Globe,
                        showBottomDivider = false,
                        onClick = { viewModel.openLinkContextFromImage(contextState.linkUrl) },
                    )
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
        onDismiss = { viewModel.dismissPointLinkContext() },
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
                        onClick = { viewModel.shareQrBitmap(bmp, contextState.url) },
                    )
                    MBrowserSecondaryButton(
                        label = "Сохранить",
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.saveQrBitmapToDownloads(bmp, contextState.url) },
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
                    onClick = { viewModel.openPointLinkInCurrentTab(contextState.url) },
                )
                RuleListRow(
                    title = "Скопировать ссылку",
                    leadingIcon = MBrowserIcons.Copy,
                    onClick = { viewModel.copyPointLink(contextState.url) },
                )
                RuleListRow(
                    title = "Поделиться ссылкой",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = {
                        viewModel.sharePointLink(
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
                    onClick = { viewModel.openPointLinkInNewTab(contextState.url, incognito = false) },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке в режиме инкогнито",
                    leadingIcon = MBrowserIcons.Private,
                    privateHighlight = true,
                    showBottomDivider = false,
                    onClick = { viewModel.openPointLinkInNewTab(contextState.url, incognito = true) },
                )
            }
        }
    }
}

@Composable
fun PointTextDialog(
    textState: PointTextTranslationState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    LaunchedEffect(textState.originalText) {
        if (!textState.cached && textState.translatedText == null) {
            viewModel.translatePointText(forceRegenerate = false)
        }
    }
    MBrowserBottomSheet(
        title = "Перевод фрагмента",
        onDismiss = { viewModel.dismissPointText() },
    ) {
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

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accentQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text("Перевод", style = MaterialTheme.typography.bodySmall, color = c.accent)
            Text(
                text = textState.translatedText ?: "Выполняем перевод...",
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }

        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Копировать",
                onClick = {
                    val toCopy = textState.translatedText ?: textState.originalText
                    viewModel.geckoEngine.copyToClipboard("Перевод фрагмента", toCopy)
                    viewModel.dismissPointText()
                },
            )
            MBrowserTextButton(
                label = "В чат",
                onClick = {
                    viewModel.attachQuoteToAgent(textState.translatedText ?: textState.originalText)
                    viewModel.dismissPointText()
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
    MBrowserBottomSheet(
        title = "Расшифровка аудио",
        onDismiss = { viewModel.dismissAudioTranscript() },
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
                onClick = { viewModel.transcribeActiveAudio() },
            )
            if (audioState.transcript.isNotBlank()) {
                MBrowserSecondaryButton(
                    label = "Озвучить текст",
                    onClick = { viewModel.synthesizeTranscriptSpeech() },
                )
                MBrowserTextButton(
                    label = "В чат",
                    onClick = {
                        viewModel.attachQuoteToAgent(audioState.transcript)
                        viewModel.dismissAudioTranscript()
                    },
                )
            }
        }
    }
}
