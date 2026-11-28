package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.*
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@OptIn(ExperimentalMaterial3Api::class)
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
        ) {
            SheetHeaderBar(title = "Меню браузера", onClose = onDismiss)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                // Top 4-button shortcut strip matching pageMenu()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    if (isHome) {
                        MenuQuickAction(Icons.Outlined.Add, "Новая вкладка") { viewModel.createTab(false); onDismiss() }
                        MenuQuickAction(Icons.Outlined.BookmarkBorder, "Закладки") {
                            viewModel.selectLibraryTab(LibrarySubTab.BOOKMARKS)
                            viewModel.navigateScreen(MBrowserScreen.LIBRARY); onDismiss()
                        }
                        MenuQuickAction(Icons.Outlined.History, "История") {
                            viewModel.selectLibraryTab(LibrarySubTab.HISTORY)
                            viewModel.navigateScreen(MBrowserScreen.LIBRARY); onDismiss()
                        }
                        MenuQuickAction(Icons.Outlined.Archive, "Офлайн") {
                            viewModel.selectLibraryTab(LibrarySubTab.READING_LIST)
                            viewModel.navigateScreen(MBrowserScreen.LIBRARY); onDismiss()
                        }
                    } else {
                        MenuQuickAction(Icons.Outlined.Home, "Домой") { viewModel.openNewTabHome(); onDismiss() }
                        MenuQuickAction(Icons.Outlined.BookmarkAdd, "В закладки") {
                            viewModel.addOrUpdateBookmark(tab.title, tab.url, "Общее", "", "", false); onDismiss()
                        }
                        MenuQuickAction(Icons.Outlined.ContentCopy, "Копировать") {
                            viewModel.geckoEngine.copyToClipboard("Очищенная ссылка", cleaned.cleanUrl); onDismiss()
                        }
                        MenuQuickAction(Icons.Outlined.Share, "Поделиться") {
                            viewModel.geckoEngine.shareLink(tab.title, cleaned.cleanUrl); onDismiss()
                        }
                    }
                }

                // Page Actions FIRST (AS-006 hierarchy)
                if (!isHome) {
                    SubheadTitle("Эта страница")
                    RuleListRow(
                        title = "Перевести страницу",
                        leadingIcon = Icons.Outlined.Translate,
                        onClick = onOpenTranslator,
                    )
                    RuleListRow(
                        title = if (tab.readerMode) "Выйти из режима чтения" else "Режим чтения",
                        leadingIcon = Icons.Outlined.MenuBook,
                        onClick = { viewModel.toggleReaderMode(); onDismiss() },
                    )
                    RuleListRow(
                        title = "Сохранить офлайн",
                        detail = "Копия для чтения",
                        leadingIcon = Icons.Outlined.Archive,
                        onClick = { viewModel.saveActivePageToReadingList(); onDismiss() },
                    )
                    RuleListRow(
                        title = "Скачать архив сайта",
                        detail = "ZIP в загрузках",
                        leadingIcon = Icons.Outlined.Download,
                        onClick = { viewModel.archiveActivePageInBackground(); onDismiss() },
                    )
                    RuleListRow(
                        title = "Проксировать этот сайт",
                        detail = "$host · $activeSiteProxyName",
                        leadingIcon = Icons.Outlined.Route,
                        onClick = onOpenProxyCurrentSite,
                    )
                    RuleListRow(
                        title = "Другие действия со страницей",
                        detail = if (showMorePageActions) "Скрыть" else "Версия для ПК, заморозка, сведения о сайте",
                        leadingIcon = if (showMorePageActions) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        onClick = { showMorePageActions = !showMorePageActions },
                        showBottomDivider = !showMorePageActions,
                    )
                    if (showMorePageActions) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(c.surfaceQuiet)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            RuleListRow(
                                title = if (tab.desktopMode) "Мобильная версия" else "Версия для ПК",
                                leadingIcon = Icons.Outlined.Devices,
                                onClick = { viewModel.toggleDesktopMode(); onDismiss() },
                            )
                            RuleListRow(
                                title = if (tab.frozen) "Разморозить вкладку" else "Заморозить вкладку",
                                leadingIcon = Icons.Outlined.AcUnit,
                                onClick = { viewModel.toggleFreezeActiveTab(); onDismiss() },
                            )
                            RuleListRow(
                                title = "О сайте",
                                detail = "Соединение, маршрут и разрешения",
                                leadingIcon = Icons.Outlined.Info,
                                onClick = onOpenSiteInfo,
                            )
                            if (tab.readerMode) {
                                RuleListRow(
                                    title = "Настройки чтения",
                                    leadingIcon = Icons.Outlined.FormatSize,
                                    onClick = onOpenReaderSettings,
                                )
                            }
                            RuleListRow(
                                title = "Добавить ярлык",
                                leadingIcon = Icons.Outlined.AddToHomeScreen,
                                onClick = { viewModel.geckoEngine.addHomeScreenShortcut(tab.title, tab.url); onDismiss() },
                            )
                            RuleListRow(
                                title = "Открыть в другом браузере",
                                leadingIcon = Icons.Outlined.OpenInNew,
                                showBottomDivider = false,
                                onClick = { viewModel.geckoEngine.openInExternalBrowser(tab.url); onDismiss() },
                            )
                        }
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                }

                // Destinations SECOND
                SubheadTitle("Перейти к")
                RuleListRow(
                    title = "Вкладки (${state.tabs.size})",
                    leadingIcon = Icons.Outlined.Tab,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.TABS); onDismiss() },
                )
                RuleListRow(
                    title = "Библиотека",
                    detail = "Закладки, офлайн, история, загрузки, пароли",
                    leadingIcon = Icons.Outlined.Bookmarks,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.LIBRARY); onDismiss() },
                )
                RuleListRow(
                    title = "Инкогнито",
                    leadingIcon = Icons.Outlined.VisibilityOff,
                    privateHighlight = true,
                    onClick = { viewModel.createTab(incognito = true); onDismiss() },
                )
                RuleListRow(
                    title = "Приватность и прокси",
                    leadingIcon = Icons.Outlined.Shield,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.PRIVACY); onDismiss() },
                )
                RuleListRow(
                    title = "Настройки",
                    detail = "Профили, оформление, ИИ, справка",
                    leadingIcon = Icons.Outlined.Settings,
                    showBottomDivider = false,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.SETTINGS_HUB); onDismiss() },
                )
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun MenuQuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .widthIn(min = 68.dp)
            .heightIn(min = MBrowserTokens.TouchTarget)
            .clip(MBrowserTokens.ControlShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = c.ink, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProxyCurrentSiteDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val host = remember(state.activeTab.url) {
        runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("")
    }
    var domainPattern by remember(host) { mutableStateOf(if (host.isNotBlank()) host else "") }
    var selectedMode by remember { mutableStateOf("existing") } // "existing" | "socks5" | "http" | "direct"
    var selectedProfileId by remember {
        mutableStateOf(state.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT }?.id ?: "direct")
    }
    var customHost by remember { mutableStateOf("127.0.0.1") }
    var customPort by remember { mutableStateOf("1080") }
    var customUser by remember { mutableStateOf("") }
    var customPass by remember { mutableStateOf("") }
    var proxyAllSub by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Маршрут сайта", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = domainPattern,
                    onValueChange = { domainPattern = it },
                    label = { Text("Домен или маска") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Формат проксирования", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = selectedMode == "existing", onClick = { selectedMode = "existing" }, label = { Text("Профиль") })
                    FilterChip(selected = selectedMode == "socks5", onClick = { selectedMode = "socks5"; customPort = "1080" }, label = { Text("SOCKS5") })
                    FilterChip(selected = selectedMode == "http", onClick = { selectedMode = "http"; customPort = "8080" }, label = { Text("HTTP") })
                    FilterChip(selected = selectedMode == "direct", onClick = { selectedMode = "direct" }, label = { Text("Прямой") })
                }

                when (selectedMode) {
                    "existing" -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }.forEach { p ->
                                RuleListRow(
                                    title = p.name,
                                    detail = "${p.protocol.label} · ${p.host}:${p.port}",
                                    leadingIcon = Icons.Outlined.Route,
                                    active = selectedProfileId == p.id,
                                    onClick = { selectedProfileId = p.id },
                                )
                            }
                        }
                    }
                    "socks5", "http" -> {
                        OutlinedTextField(value = customHost, onValueChange = { customHost = it }, label = { Text("Сервер") }, singleLine = true, shape = MBrowserTokens.ControlShape, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = customPort, onValueChange = { customPort = it }, label = { Text("Порт") }, singleLine = true, shape = MBrowserTokens.ControlShape, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = customUser, onValueChange = { customUser = it }, label = { Text("Логин (необязательно)") }, singleLine = true, shape = MBrowserTokens.ControlShape, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = customPass, onValueChange = { customPass = it }, label = { Text("Пароль (необязательно)") }, singleLine = true, shape = MBrowserTokens.ControlShape, modifier = Modifier.fillMaxWidth())
                    }
                }

                if (selectedMode != "direct") {
                    MinimalToggleRow(
                        title = "Для всех ресурсов сайта",
                        subtitle = "Изображения, запросы страницы и WebSocket",
                        checked = proxyAllSub,
                        onCheckedChange = { proxyAllSub = it },
                    )
                }

                Button(
                    enabled = domainPattern.isNotBlank(),
                    onClick = {
                        viewModel.proxyCurrentSite(
                            domainPattern = domainPattern,
                            proxyProfileId = if (selectedMode == "existing") selectedProfileId else null,
                            newProtocol = when (selectedMode) {
                                "socks5" -> ProxyProtocol.SOCKS5
                                "http" -> ProxyProtocol.HTTP
                                "direct" -> ProxyProtocol.DIRECT
                                else -> null
                            },
                            newHost = customHost,
                            newPort = customPort.toIntOrNull() ?: 1080,
                            newUser = customUser,
                            newPass = customPass,
                            proxyAllSubresources = proxyAllSub,
                        )
                        onDismiss()
                    },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Text("Применить")
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslatorSheetDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val isOffline = tab.offlineEntryId != null || tab.url.startsWith("offline") || tab.url.startsWith("archive")
    val sourceLabel = remember(tab.url, isOffline) {
        val domain = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.title }
        if (isOffline) "Офлайн-копия · $domain" else domain
    }
    var lang by remember(tab.targetLanguage) { mutableStateOf(tab.targetLanguage) }
    var selectedMode by remember(tab.translationMode) {
        mutableStateOf(if (tab.translationMode == TranslationMode.OFF) TranslationMode.MODE_A_TEXT_CHUNKS else tab.translationMode)
    }
    val languages = listOf("ru" to "Русский", "en" to "English", "de" to "Deutsch", "ja" to "日本語")
    val modes = listOf(
        TranslationMode.MODE_A_TEXT_CHUNKS,
        TranslationMode.MODE_B_TEXT_AND_BLOCKS,
        TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Перевести страницу", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RuleListRow(
                    title = sourceLabel,
                    detail = "Исходная страница",
                    leadingIcon = if (isOffline) Icons.Outlined.Archive else Icons.Outlined.Public,
                )

                when {
                    state.isTranslating -> {
                        Text(
                            text = "Переводим текст на «$lang» (${selectedMode.label}). Готовый перевод появится на странице.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = c.accent,
                            trackColor = c.divider,
                        )
                        OutlinedButton(
                            onClick = { viewModel.abortTranslation() },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Остановить перевод") }
                    }

                    !state.translationError.isNullOrBlank() -> {
                        StatusBox(
                            title = "Провайдер не ответил",
                            detail = "${state.translationError}\nСтраница доступна. Язык и режим сохранены для повторной попытки.",
                            tone = SemanticTone.ERROR,
                        )
                        Button(
                            onClick = { viewModel.runPageTranslation(selectedMode, lang) },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Повторить") }
                    }

                    else -> {
                        Text("Перевести на", style = MaterialTheme.typography.titleMedium, color = c.ink)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            languages.forEach { (code, title) ->
                                FilterChip(
                                    selected = lang.equals(code, ignoreCase = true),
                                    onClick = { lang = code },
                                    label = { Text(title) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = lang,
                            onValueChange = { lang = it },
                            label = { Text("Или код языка (ru, en, de, ja, zh)") },
                            singleLine = true,
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Text("Что перевести", style = MaterialTheme.typography.titleMedium, color = c.ink)
                        modes.forEach { m ->
                            val isSelected = selectedMode == m
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MBrowserTokens.ControlShape)
                                    .background(if (isSelected) c.accentQuiet else c.surfaceQuiet)
                                    .border(
                                        1.dp,
                                        if (isSelected) c.accent else c.divider,
                                        MBrowserTokens.ControlShape,
                                    )
                                    .clickable { selectedMode = m }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(m.label, style = MaterialTheme.typography.titleMedium, color = c.ink)
                                    RadioButton(selected = isSelected, onClick = { selectedMode = m })
                                }
                                Text(m.detail, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                            }
                        }

                        Text(
                            text = if (selectedMode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN)
                                "Провайдеру отправятся текст и изображения страницы."
                            else
                                "Провайдеру отправится текст страницы.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )

                        Button(
                            onClick = { viewModel.runPageTranslation(selectedMode, lang) },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) {
                            Text("Перевести страницу")
                        }
                        if (tab.translationMode != TranslationMode.OFF) {
                            OutlinedButton(
                                onClick = { viewModel.runPageTranslation(TranslationMode.OFF, lang); onDismiss() },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Text("Показать оригинал страницы")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = if (confirmClearSite) "Очистка данных сайта" else "О сайте", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (confirmClearSite) {
                    StatusBox(
                        title = "Удалить данные $host?",
                        detail = "Вход, cookies, кэш и настройки этого сайта будут сброшены.",
                        tone = SemanticTone.WARNING,
                    )
                    Button(
                        onClick = {
                            if (host.isNotBlank()) viewModel.clearSiteCacheAndData(host, clearSiteData = true)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Очистить данные сайта") }
                    TextButton(
                        onClick = { confirmClearSite = false },
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Отмена") }
                } else {
                    Text(
                        text = if (isOffline) tab.title else host.ifBlank { tab.url },
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                    StatusBox(
                        title = when {
                            isOffline -> "Локальная копия"
                            isHttp -> "HTTP · соединение без шифрования"
                            else -> "HTTPS · соединение защищено"
                        },
                        detail = if (isOffline) "Источник · ${tab.url}" else "Маршрут · $proxyName",
                        tone = if (isHttp && !isOffline) SemanticTone.WARNING else SemanticTone.NEUTRAL,
                    )
                    RuleListRow(
                        title = "Маршрут сайта",
                        detail = proxyName,
                        leadingIcon = Icons.Outlined.Route,
                        onClick = onOpenProxyCurrentSite,
                    )
                    RuleListRow(
                        title = "Разрешения сайтов",
                        detail = if (perms != null) {
                            "Уведомления: ${if (perms.notifications) "да" else "запрашивать"} · Камера: ${if (perms.camera) "да" else "нет"}"
                        } else "Стандартные запросы",
                        leadingIcon = Icons.Outlined.Tune,
                        onClick = {
                            viewModel.selectPrivacyTab(3)
                            viewModel.navigateScreen(MBrowserScreen.PRIVACY)
                            onDismiss()
                        },
                    )
                    if (host.isNotBlank()) {
                        RuleListRow(
                            title = "Очистить данные сайта",
                            detail = "Кэш и данные входа",
                            leadingIcon = Icons.Outlined.DeleteOutline,
                            showBottomDivider = false,
                            onClick = { confirmClearSite = true },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingsDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val prefs = state.readerPreferences
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Вид чтения", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Фон", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderTheme.entries.forEach { t ->
                        FilterChip(
                            selected = prefs.theme == t,
                            onClick = { viewModel.updateReaderPreferences { copy(theme = t) } },
                            label = { Text(t.label) },
                        )
                    }
                }
                Text("Шрифт", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("serif" to "С засечками", "sans" to "Без засечек", "mono" to "Моноширинный").forEach { (id, label) ->
                        FilterChip(
                            selected = prefs.fontFamily == id,
                            onClick = { viewModel.updateReaderPreferences { copy(fontFamily = id) } },
                            label = { Text(label) },
                        )
                    }
                }
                MinimalToggleRow(
                    title = "Компактный шрифт",
                    checked = prefs.compactText,
                    onCheckedChange = { v -> viewModel.updateReaderPreferences { copy(compactText = v) } },
                )
                MinimalToggleRow(
                    title = "Узкая колонка",
                    checked = prefs.narrowColumn,
                    onCheckedChange = { v -> viewModel.updateReaderPreferences { copy(narrowColumn = v) } },
                )
                Button(
                    onClick = onDismiss,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                ) { Text("Готово") }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PointImageDialog(
    contextState: PointImageContextState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    ModalBottomSheet(
        onDismissRequest = { viewModel.dismissPointImageContext() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Перевод изображения", onClose = { viewModel.dismissPointImageContext() })
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(contextState.imageUrl, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 2)
                if (contextState.compressedBytes > 0) {
                    Text(
                        "Сжатие: ${contextState.originalBytes / 1024} КБ -> ${contextState.compressedBytes / 1024} КБ",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
                if (contextState.showingTranslated) {
                    Button(
                        onClick = { viewModel.showOriginalPointImage() },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Показать оригинал") }
                    OutlinedButton(
                        onClick = { viewModel.pointTranslateImage(forceRegenerate = true) },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Повторить перевод") }
                } else {
                    Button(
                        onClick = { viewModel.pointTranslateImage(forceRegenerate = false) },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text(if (contextState.hasCachedTranslation) "Показать перевод (из кэша)" else "Перевести изображение") }
                    if (contextState.hasCachedTranslation) {
                        OutlinedButton(
                            onClick = { viewModel.pointTranslateImage(forceRegenerate = true) },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Повторить перевод") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    ModalBottomSheet(
        onDismissRequest = { viewModel.dismissPointText() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Перевод фрагмента", onClose = { viewModel.dismissPointText() })
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MBrowserTokens.ControlShape)
                        .background(c.surfaceQuiet)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Оригинал", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                    Text(textState.originalText, style = MaterialTheme.typography.bodyMedium, color = c.ink)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MBrowserTokens.ControlShape)
                        .background(c.accentQuiet)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Перевод", style = MaterialTheme.typography.labelMedium, color = c.accent)
                    Text(
                        text = textState.translatedText ?: "Выполняем перевод...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.ink,
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val toCopy = textState.translatedText ?: textState.originalText
                            viewModel.geckoEngine.copyToClipboard("Перевод фрагмента", toCopy)
                            viewModel.dismissPointText()
                        },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Копировать") }
                    OutlinedButton(
                        onClick = {
                            viewModel.attachQuoteToAgent(textState.translatedText ?: textState.originalText)
                            viewModel.dismissPointText()
                        },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("В чат") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTranscriptDialog(
    audioState: AudioTranscriptState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    ModalBottomSheet(
        onDismissRequest = { viewModel.dismissAudioTranscript() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Расшифровка аудио", onClose = { viewModel.dismissAudioTranscript() })
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(audioState.title, style = MaterialTheme.typography.titleMedium)
                Text(audioState.audioUrl, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 2)
                if (audioState.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (audioState.transcript.isNotBlank()) {
                    StatusBox(title = "Расшифровка", detail = audioState.transcript, tone = SemanticTone.POSITIVE)
                }
                Button(
                    onClick = { viewModel.transcribeActiveAudio() },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                ) { Text("Распознать речь") }
                if (audioState.transcript.isNotBlank()) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.synthesizeTranscriptSpeech() },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Озвучить текст") }
                        OutlinedButton(
                            onClick = {
                                viewModel.attachQuoteToAgent(audioState.transcript)
                                viewModel.dismissAudioTranscript()
                            },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("В чат") }
                    }
                }
            }
        }
    }
}
