@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReaderTheme
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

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
        },
    ) {
        MBrowserTextField(label = "Домен или маска", value = domainPattern, onValueChange = { domainPattern = it })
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
    val insecureConnection = !isOffline && (!tab.isConnectionSecure || isHttp || !tab.insecureConnectionWarning.isNullOrBlank())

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
                MBrowserTextButton(label = "Отмена", onClick = { confirmClearSite = false })
            }
        } else {
            Text(
                text = if (isOffline) tab.title else host.ifBlank { tab.url },
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier.testTag(MBrowserTestTags.SITE_INFO_SHEET),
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
                        "Уведомления: ${if (perms.notifications) "да" else "нет"} · " +
                            "Гео: ${if (perms.geolocation) "да" else "нет"} · " +
                            "Камера: ${if (perms.camera) "да" else "нет"} · " +
                            "Мик: ${if (perms.microphone) "да" else "нет"}"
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
