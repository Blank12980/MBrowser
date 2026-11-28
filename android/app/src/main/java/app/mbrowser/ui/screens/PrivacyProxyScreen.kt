package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyProxyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenSiteInfo: () -> Unit,
) {
    val c = MBrowserColors
    val subTabs = listOf("Блокировка", "Прокси", "Отпечаток", "Разрешения")
    val subTab = state.activePrivacyTab.coerceIn(0, subTabs.lastIndex)

    var newCustomRule by remember { mutableStateOf("") }
    var showAddProxy by remember { mutableStateOf(false) }
    var detailProxy by remember { mutableStateOf<ProxyProfile?>(null) }
    var newSitePattern by remember { mutableStateOf("") }
    var newSiteProxyId by remember { mutableStateOf(state.proxyProfiles.lastOrNull()?.id ?: "direct") }
    var proxyAllSub by remember { mutableStateOf(true) }

    val activeHost = remember(state.activeTab.url) {
        runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("google.com").ifBlank { "google.com" }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ActionTabRow(
            tabs = subTabs,
            selectedIndex = subTab,
            onSelect = { viewModel.selectPrivacyTab(it) },
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (subTab) {
                0 -> {
                    item { SubheadTitle("Источники правил") }
                    item {
                        MinimalToggleRow(
                            title = "AdGuard",
                            subtitle = "Реклама и трекеры",
                            checked = state.adBlockConfig.adGuardEnabled,
                            onCheckedChange = { v -> viewModel.updateAdBlock { copy(adGuardEnabled = v) } },
                        )
                    }
                    item {
                        MinimalToggleRow(
                            title = "uBlock Origin",
                            subtitle = "Дополнительные списки и EasyList RU",
                            checked = state.adBlockConfig.uBlockEnabled,
                            onCheckedChange = { v -> viewModel.updateAdBlock { copy(uBlockEnabled = v) } },
                        )
                    }
                    item {
                        MinimalToggleRow(
                            title = "Удалять метки из ссылок",
                            subtitle = "utm_source, fbclid, gclid и др.",
                            checked = state.adBlockConfig.stripTrackingParams,
                            onCheckedChange = { v -> viewModel.updateAdBlock { copy(stripTrackingParams = v) } },
                        )
                    }
                    item {
                        SubheadTitle("Пользовательское правило")
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = newCustomRule,
                                onValueChange = { newCustomRule = it },
                                placeholder = { Text("||tracker.example^") },
                                singleLine = true,
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { viewModel.addCustomAdBlockRule(newCustomRule); newCustomRule = "" },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Добавить") }
                        }
                    }
                    items(state.adBlockConfig.customRules) { rule ->
                        RuleListRow(title = rule, detail = "Добавлено вручную", leadingIcon = Icons.Outlined.FilterAlt)
                    }
                    item { SubheadTitle("Последние блокировки") }
                    if (state.blockedEvents.isEmpty()) {
                        item {
                            Text(
                                text = "События блокировки появятся при загрузке сайтов с трекерами.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        }
                    } else {
                        items(state.blockedEvents.take(20), key = { it.id }) { evt ->
                            RuleListRow(
                                title = evt.domain,
                                detail = "${evt.engine} · ${evt.rule}",
                                leadingIcon = Icons.Outlined.Shield,
                                trailing = { StatusPill("Заблокировано", SemanticTone.POSITIVE) },
                            )
                        }
                    }
                }

                1 -> {
                    item {
                        SubheadTitle("Профили")
                        Button(
                            onClick = { showAddProxy = true },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Добавить прокси")
                        }
                    }
                    items(state.proxyProfiles, key = { it.id }) { p ->
                        val tone = when (p.testStatus) {
                            "Проверен", "Прямой" -> SemanticTone.POSITIVE
                            "Ошибка" -> SemanticTone.ERROR
                            "Проверяется" -> SemanticTone.WARNING
                            else -> SemanticTone.NEUTRAL
                        }
                        val detail = buildString {
                            append(p.protocol.label)
                            if (p.protocol != ProxyProtocol.DIRECT) {
                                append(" · ${p.host}:${p.port}")
                                if (p.latencyMs > 0 && p.reachable) append(" · ${p.latencyMs} мс")
                            }
                            if (state.globalProxyId == p.id) append(" · Обычные")
                            if (state.incognitoDefaultProxyId == p.id) append(" · Инкогнито")
                        }
                        RuleListRow(
                            title = p.name,
                            detail = detail,
                            leadingIcon = Icons.Outlined.Route,
                            onClick = { detailProxy = p },
                            trailing = { StatusPill(p.testStatus, tone) },
                        )
                    }

                    item {
                        SubheadTitle("Маршруты по умолчанию")
                        Text("Обычные вкладки", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        state.proxyProfiles.forEach { p ->
                            RuleListRow(
                                title = p.name,
                                detail = p.protocol.label,
                                active = state.globalProxyId == p.id,
                                onClick = { viewModel.setGlobalProxy(p.id) },
                            )
                        }
                        SubheadTitle("Вкладки инкогнито")
                        state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }.forEach { p ->
                            RuleListRow(
                                title = p.name,
                                detail = "${p.protocol.label} · ${p.host}:${p.port}",
                                active = state.incognitoDefaultProxyId == p.id,
                                privateHighlight = true,
                                onClick = { viewModel.setIncognitoDefaultProxy(p.id) },
                            )
                        }
                    }

                    item {
                        SubheadTitle("Правила сайтов")
                        OutlinedTextField(
                            value = newSitePattern,
                            onValueChange = { newSitePattern = it },
                            label = { Text("Домен или маска") },
                            singleLine = true,
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        MinimalToggleRow(
                            title = "Для всех ресурсов сайта",
                            subtitle = "Изображения, запросы страницы и WebSocket",
                            checked = proxyAllSub,
                            onCheckedChange = { proxyAllSub = it },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }.forEach { p ->
                                FilterChip(
                                    selected = newSiteProxyId == p.id,
                                    onClick = { newSiteProxyId = p.id },
                                    label = { Text(p.name) },
                                )
                            }
                        }
                        Button(
                            enabled = newSitePattern.isNotBlank(),
                            onClick = {
                                viewModel.addSiteProxyRule(newSitePattern, newSiteProxyId, proxyAllSub)
                                newSitePattern = ""
                            },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Добавить правило сайта") }
                    }
                    items(state.siteProxyRules, key = { it.id }) { rule ->
                        val prof = state.proxyProfiles.firstOrNull { it.id == rule.proxyProfileId }
                        RuleListRow(
                            title = rule.domainPattern,
                            detail = "${prof?.name ?: rule.proxyProfileId} · ${if (rule.proxyAllSubresources) "все ресурсы сайта" else "только документ"}",
                            leadingIcon = Icons.Outlined.Public,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(checked = rule.enabled, onCheckedChange = { viewModel.toggleSiteProxyRule(rule.id) })
                                    IconButton(
                                        onClick = { viewModel.removeSiteProxyRule(rule.id) },
                                        modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                    ) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить правило", tint = c.inkSecondary)
                                    }
                                }
                            }
                        )
                    }
                }

                2 -> {
                    item {
                        val fp = state.fingerprintConfig
                        SubheadTitle("Защита отпечатка")
                        MinimalToggleRow("Защита Canvas", checked = fp.canvasNoise) { v -> viewModel.updateFingerprint { copy(canvasNoise = v) } }
                        MinimalToggleRow("Защита AudioContext", checked = fp.audioContextNoise) { v -> viewModel.updateFingerprint { copy(audioContextNoise = v) } }
                        MinimalToggleRow("Защита WebGL", checked = fp.webglSpoof) { v -> viewModel.updateFingerprint { copy(webglSpoof = v) } }
                        MinimalToggleRow("Ограничить WebRTC", subtitle = "Проверяйте звонки после изменения", checked = fp.webrtcPolicy == "disable_non_proxied") { v ->
                            viewModel.updateFingerprint { copy(webrtcPolicy = if (v) "disable_non_proxied" else "default") }
                        }
                        MinimalToggleRow("Скрывать Client Hints", checked = !fp.sendClientHints) { v -> viewModel.updateFingerprint { copy(sendClientHints = !v) } }
                        MinimalToggleRow("Заголовки DNT и Sec-GPC", checked = fp.sendDnt && fp.sendGpc) { v -> viewModel.updateFingerprint { copy(sendDnt = v, sendGpc = v) } }
                        MinimalToggleRow("Очищать сторонние cookie", checked = fp.blockThirdPartyCookies) { v -> viewModel.updateFingerprint { copy(blockThirdPartyCookies = v) } }
                        SubheadTitle("Заголовки и данные устройства")
                        OutlinedTextField(
                            value = fp.customUserAgent,
                            onValueChange = { v -> viewModel.updateFingerprint { copy(customUserAgent = v) } },
                            label = { Text("User-Agent") },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = fp.acceptLanguage,
                            onValueChange = { v -> viewModel.updateFingerprint { copy(acceptLanguage = v) } },
                            label = { Text("Язык (Accept-Language)") },
                            singleLine = true,
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                3 -> {
                    item {
                        val currentPerm = state.sitePermissions.firstOrNull { it.host == activeHost } ?: SitePermissionEntry(host = activeHost)
                        SubheadTitle("Разрешения: $activeHost")
                        MinimalToggleRow("Камера", checked = currentPerm.camera) { v -> viewModel.setSitePermission(activeHost) { copy(camera = v) } }
                        MinimalToggleRow("Микрофон", checked = currentPerm.microphone) { v -> viewModel.setSitePermission(activeHost) { copy(microphone = v) } }
                        MinimalToggleRow("Геолокация", checked = currentPerm.geolocation) { v -> viewModel.setSitePermission(activeHost) { copy(geolocation = v) } }
                        MinimalToggleRow("Уведомления", checked = currentPerm.notifications) { v -> viewModel.setSitePermission(activeHost) { copy(notifications = v) } }
                        MinimalToggleRow("Буфер обмена", checked = currentPerm.clipboard) { v -> viewModel.setSitePermission(activeHost) { copy(clipboard = v) } }
                    }
                    if (state.sitePermissions.isNotEmpty()) {
                        item { SubheadTitle("Все сайты с правилами") }
                        items(state.sitePermissions, key = { it.host }) { perm ->
                            RuleListRow(
                                title = perm.host,
                                detail = "Уведомления: ${if (perm.notifications) "да" else "запрашивать"} · Камера: ${if (perm.camera) "да" else "нет"}",
                                leadingIcon = Icons.Outlined.Public,
                                onClick = onOpenSiteInfo,
                            )
                        }
                    }
                }
            }
        }
    }

    detailProxy?.let { latestRef ->
        val p = state.proxyProfiles.firstOrNull { it.id == latestRef.id } ?: latestRef
        ModalBottomSheet(
            onDismissRequest = { detailProxy = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                SheetHeaderBar(title = "Профиль прокси", onClose = { detailProxy = null })
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${p.protocol.label} · ${p.host}:${p.port}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                    StatusBox(
                        title = p.testStatus,
                        detail = if (p.reachable && p.latencyMs > 0) "Ответ получен · ${p.latencyMs} мс" else "Проверка не выполнялась или узел недоступен",
                        tone = when (p.testStatus) {
                            "Проверен", "Прямой" -> SemanticTone.POSITIVE
                            "Ошибка" -> SemanticTone.ERROR
                            "Проверяется" -> SemanticTone.WARNING
                            else -> SemanticTone.NEUTRAL
                        },
                    )
                    Button(
                        onClick = { viewModel.testProxyProfile(p.id) },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Проверить") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.setGlobalProxy(p.id); detailProxy = null },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("По умолчанию") }
                        if (p.protocol != ProxyProtocol.DIRECT) {
                            OutlinedButton(
                                onClick = { viewModel.setIncognitoDefaultProxy(p.id); detailProxy = null },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Для инкогнито") }
                        }
                    }
                }
            }
        }
    }

    if (showAddProxy) {
        var name by remember { mutableStateOf("") }
        var proto by remember { mutableStateOf(ProxyProtocol.SOCKS5) }
        var host by remember { mutableStateOf("") }
        var port by remember { mutableStateOf("1080") }
        var user by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddProxy = false },
            title = { Text("Добавить прокси") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = proto == ProxyProtocol.SOCKS5, onClick = { proto = ProxyProtocol.SOCKS5; port = "1080" }, label = { Text("SOCKS5") })
                        FilterChip(selected = proto == ProxyProtocol.HTTP, onClick = { proto = ProxyProtocol.HTTP; port = "8080" }, label = { Text("HTTP") })
                    }
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("Сервер") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("Порт") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Логин") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Пароль") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                }
            },
            confirmButton = {
                Button(
                    enabled = host.isNotBlank(),
                    onClick = {
                        viewModel.addProxyProfile(name, proto, host, port.toIntOrNull() ?: 1080, user, pass, proto.name)
                        showAddProxy = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showAddProxy = false }) { Text("Отмена") } }
        )
    }
}
