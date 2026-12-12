@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.mbrowser.engine.isValidProxyEndpoint
import app.mbrowser.engine.normalizedProxyPattern
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun PrivacyFingerprintTabContent(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val fp = state.fingerprintConfig
    var hwDraft by remember(fp.hardwareConcurrency) { mutableStateOf(fp.hardwareConcurrency.toString()) }
    var memDraft by remember(fp.deviceMemoryGb) { mutableStateOf(fp.deviceMemoryGb.toString()) }
    var screenWDraft by remember(fp.screenWidthOverride) {
        mutableStateOf(if (fp.screenWidthOverride > 0) fp.screenWidthOverride.toString() else "")
    }
    var screenHDraft by remember(fp.screenHeightOverride) {
        mutableStateOf(if (fp.screenHeightOverride > 0) fp.screenHeightOverride.toString() else "")
    }
    var dprDraft by remember(fp.devicePixelRatioOverride) {
        mutableStateOf(if (fp.devicePixelRatioOverride > 0.0) fp.devicePixelRatioOverride.toString() else "")
    }

    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow("Защита Canvas", checked = fp.canvasNoise) { v ->
        viewModel.privacy.updateFingerprint { copy(canvasNoise = v) }
    }
    MBrowserToggleRow("Защита Canvas getImageData/toBlob", checked = fp.spoofCanvasReadback) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofCanvasReadback = v) }
    }
    MBrowserToggleRow("Защита AudioContext", checked = fp.audioContextNoise) { v ->
        viewModel.privacy.updateFingerprint { copy(audioContextNoise = v) }
    }
    MBrowserToggleRow("Защита WebGL", checked = fp.webglSpoof) { v ->
        viewModel.privacy.updateFingerprint { copy(webglSpoof = v) }
    }
    MBrowserToggleRow("Защита WebGL2", checked = fp.spoofWebgl2) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofWebgl2 = v) }
    }
    MBrowserToggleRow("Ограничить перебор шрифтов", checked = fp.spoofFonts) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofFonts = v) }
    }
    MBrowserToggleRow(
        title = "Ограничить WebRTC",
        subtitle = "Проверяйте звонки после изменения",
        checked = fp.webrtcPolicy == "disable_non_proxied",
        onCheckedChange = { v ->
            viewModel.privacy.updateFingerprint {
                copy(webrtcPolicy = if (v) "disable_non_proxied" else "default")
            }
        },
    )
    MBrowserToggleRow("Скрывать Client Hints", checked = !fp.sendClientHints) { v ->
        viewModel.privacy.updateFingerprint { copy(sendClientHints = !v) }
    }
    MBrowserToggleRow("Заголовки DNT и Sec-GPC", checked = fp.sendDnt && fp.sendGpc) { v ->
        viewModel.privacy.updateFingerprint { copy(sendDnt = v, sendGpc = v) }
    }
    MBrowserToggleRow("Очищать сторонние cookie", checked = fp.blockThirdPartyCookies) { v ->
        viewModel.privacy.updateFingerprint { copy(blockThirdPartyCookies = v) }
    }

    SubheadTitle("Заголовки и данные устройства")
    val uaPresetOptions = listOf(
        "По умолчанию" to "default",
        "Chrome Mobile" to "chrome_mobile",
        "Desktop Linux" to "desktop_linux",
        "Свой" to "custom",
    )
    MBrowserSelectField(
        label = "Профиль User-Agent",
        options = uaPresetOptions.map { it.first },
        selected = uaPresetOptions.firstOrNull { it.second == fp.userAgentPreset }?.first ?: "По умолчанию",
        onSelect = { chosen ->
            val preset = uaPresetOptions.firstOrNull { it.first == chosen }?.second ?: "default"
            viewModel.privacy.updateFingerprint { copy(userAgentPreset = preset) }
        },
    )
    Spacer(Modifier.height(10.dp))
    val langOptions = listOf(
        "Как в системе" to "ru-RU,ru;q=0.9,en-US;q=0.7",
        "Русский" to "ru-RU,ru;q=0.9",
        "English" to "en-US,en;q=0.9",
    )
    MBrowserSelectField(
        label = "Язык",
        options = langOptions.map { it.first },
        selected = langOptions.firstOrNull { it.second == fp.acceptLanguage }?.first ?: "Как в системе",
        onSelect = { chosen ->
            val hdr = langOptions.firstOrNull { it.first == chosen }?.second ?: fp.acceptLanguage
            viewModel.privacy.updateFingerprint { copy(acceptLanguage = hdr) }
        },
    )
    Spacer(Modifier.height(10.dp))
    val refPolicies = listOf(
        "strict-origin",
        "no-referrer",
        "same-origin",
        "strict-origin-when-cross-origin",
    )
    MBrowserSelectField(
        label = "Политика Referrer",
        options = refPolicies,
        selected = fp.referrerPolicy.takeIf { it in refPolicies } ?: "strict-origin",
        onSelect = { policy -> viewModel.privacy.updateFingerprint { copy(referrerPolicy = policy) } },
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "User-Agent",
        value = fp.customUserAgent,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(customUserAgent = v) } },
        placeholder = "По умолчанию (GeckoView)",
        singleLine = false,
        minLines = 2,
        maxLines = 4,
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "WebGL Vendor / Renderer",
        value = fp.webglVendor,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(webglVendor = v) } },
        placeholder = "ARM Mali-G715 (Normalized)",
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "Платформа (navigator.platform)",
        value = fp.platformOverride,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(platformOverride = v) } },
        placeholder = "Например, Linux armv81 или Win32",
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "Часовой пояс",
        value = fp.timezoneOverride,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(timezoneOverride = v) } },
        placeholder = "Например, UTC или Europe/Moscow",
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = "Ядра CPU",
                value = hwDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    hwDraft = clean
                    clean.toIntOrNull()?.takeIf { it > 0 }?.let { n ->
                        viewModel.privacy.updateFingerprint { copy(hardwareConcurrency = n.coerceIn(1, 128)) }
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = "ОЗУ (ГБ)",
                value = memDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    memDraft = clean
                    clean.toIntOrNull()?.takeIf { it > 0 }?.let { gb ->
                        viewModel.privacy.updateFingerprint { copy(deviceMemoryGb = gb.coerceIn(1, 256)) }
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = "Ширина экрана (px)",
                value = screenWDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    screenWDraft = clean
                    val valInt = if (clean.isBlank()) 0 else (clean.toIntOrNull() ?: fp.screenWidthOverride)
                    viewModel.privacy.updateFingerprint { copy(screenWidthOverride = valInt.coerceAtLeast(0)) }
                },
                placeholder = "Авто",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = "Высота экрана (px)",
                value = screenHDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    screenHDraft = clean
                    val valInt = if (clean.isBlank()) 0 else (clean.toIntOrNull() ?: fp.screenHeightOverride)
                    viewModel.privacy.updateFingerprint { copy(screenHeightOverride = valInt.coerceAtLeast(0)) }
                },
                placeholder = "Авто",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "Масштаб пикселей (DPR, 0 = авто)",
        value = dprDraft,
        onValueChange = { raw ->
            val clean = raw.replace(',', '.').filter { it.isDigit() || it == '.' }
            dprDraft = clean
            val valDouble = if (clean.isBlank()) 0.0 else clean.toDoubleOrNull()
            if (valDouble != null && valDouble >= 0.0) {
                viewModel.privacy.updateFingerprint { copy(devicePixelRatioOverride = valDouble) }
            }
        },
        placeholder = "Авто",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "Дополнительные HTTP-заголовки (JSON)",
        value = fp.customHeadersJson,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(customHeadersJson = v) } },
        placeholder = """{"X-Example":"1"}""",
        singleLine = false,
        minLines = 2,
        maxLines = 4,
    )
}

@Composable
internal fun PrivacySitePermissionHostCard(
    activeHost: String,
    selectedHost: String,
    customHostDraft: String,
    onCustomHostChange: (String) -> Unit,
    onSelectHost: (String) -> Unit,
    onClearDraft: () -> Unit,
) {
    SubheadTitle("Выбор сайта для настройки")
    MBrowserTextField(
        label = "Домен сайта",
        value = customHostDraft,
        onValueChange = onCustomHostChange,
        placeholder = "example.com (текущий: $activeHost)",
    )
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = "Выбрать",
            enabled = customHostDraft.isNotBlank(),
            onClick = {
                val normalized = customHostDraft.trim()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .substringBefore('/')
                    .substringBefore(':')
                    .lowercase()
                if (normalized.isNotBlank()) {
                    onSelectHost(normalized)
                    onClearDraft()
                }
            },
        )
        if (selectedHost != activeHost) {
            MBrowserTextButton(
                label = "Текущий ($activeHost)",
                onClick = { onSelectHost(activeHost) },
            )
        }
    }
}

@Composable
internal fun PrivacySitePermissionTogglesCard(
    state: MBrowserUiState,
    selectedHost: String,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val currentPerm = state.sitePermissions.firstOrNull { it.host == selectedHost }
        ?: SitePermissionEntry(host = selectedHost)
    SubheadTitle("Разрешения: $selectedHost")
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow("Камера", checked = currentPerm.camera) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(camera = v) }
    }
    MBrowserToggleRow("Микрофон", checked = currentPerm.microphone) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(microphone = v) }
    }
    MBrowserToggleRow("Геолокация", checked = currentPerm.geolocation) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(geolocation = v) }
    }
    MBrowserToggleRow("Уведомления", checked = currentPerm.notifications) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(notifications = v) }
    }
    MBrowserToggleRow("Буфер обмена", checked = currentPerm.clipboard) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(clipboard = v) }
    }
    MBrowserActionsRow {
        MBrowserDangerButton(
            label = "Сбросить разрешения",
            onClick = { viewModel.privacy.resetSitePermissions(selectedHost) },
        )
    }
}

@Composable
internal fun ProxyProfileDetailSheet(
    state: MBrowserUiState,
    latestRef: ProxyProfile,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val p = state.proxyProfiles.firstOrNull { it.id == latestRef.id } ?: latestRef
    MBrowserBottomSheet(title = "Профиль прокси", onDismiss = onDismiss) {
        Text("${p.protocol.label} · ${p.host}:${p.port}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        StatusBox(
            title = p.testStatus,
            detail = if (p.reachable && p.latencyMs > 0) "Ответ получен · ${p.latencyMs} мс" else "Проверка ещё не выполнялась",
            tone = when (p.testStatus) {
                "Проверен", "Прямой" -> SemanticTone.POSITIVE
                "Ошибка" -> SemanticTone.ERROR
                "Проверяется" -> SemanticTone.WARNING
                else -> SemanticTone.NEUTRAL
            },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(label = "Проверить", onClick = { viewModel.privacy.testProxyProfile(p.id) })
            MBrowserTextButton(
                label = "По умолчанию",
                onClick = {
                    viewModel.privacy.setGlobalProxy(p.id)
                    onDismiss()
                },
            )
            if (p.protocol != ProxyProtocol.DIRECT) {
                MBrowserTextButton(
                    label = "Для инкогнито",
                    onClick = {
                        viewModel.privacy.setIncognitoDefaultProxy(p.id)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
internal fun AddProxyProfileSheet(
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var proto by remember { mutableStateOf(ProxyProtocol.SOCKS5) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("1080") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }

    MBrowserBottomSheet(title = "Добавить прокси", onDismiss = onDismiss) {
        MBrowserSelectField(
            label = "Протокол",
            options = listOf("SOCKS5", "HTTP"),
            selected = proto.label,
            onSelect = { chosen ->
                proto = if (chosen == "HTTP") ProxyProtocol.HTTP else ProxyProtocol.SOCKS5
                port = if (proto == ProxyProtocol.HTTP) "8080" else "1080"
            },
        )
        MBrowserTextField(label = "Название", value = name, onValueChange = { name = it })
        MBrowserTextField(label = "Сервер", value = host, onValueChange = { host = it }, placeholder = "proxy.example")
        MBrowserTextField(label = "Порт", value = port, onValueChange = { port = it })
        MBrowserTextField(label = "Логин", value = user, onValueChange = { user = it })
        MBrowserTextField(
            label = "Пароль", value = pass, onValueChange = { pass = it },
            visualTransformation = PasswordVisualTransformation(),
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Сохранить",
                enabled = isValidProxyEndpoint(host, port.toIntOrNull() ?: 0),
                onClick = {
                    viewModel.privacy.addProxyProfile(name, proto, host, port.toInt(), user, pass, proto.name)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
internal fun AddSiteProxyRuleSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val incogProxies = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
    var newSitePattern by remember { mutableStateOf("") }
    var selectedProxyName by remember { mutableStateOf(incogProxies.firstOrNull()?.name ?: "Прямой") }
    var proxyAllSub by remember { mutableStateOf(true) }

    MBrowserBottomSheet(title = "Правило сайта", onDismiss = onDismiss) {
        MBrowserTextField(
            label = "Домен или маска",
            value = newSitePattern,
            onValueChange = { newSitePattern = it },
            placeholder = "atlas.example",
        )
        MBrowserSelectField(
            label = "Маршрут",
            options = state.proxyProfiles.map { it.name },
            selected = selectedProxyName,
            onSelect = { selectedProxyName = it },
        )
        MBrowserToggleRow(
            title = "Для всех ресурсов сайта",
            subtitle = "Изображения, запросы страницы и WebSocket",
            checked = proxyAllSub,
            onCheckedChange = { proxyAllSub = it },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Применить",
                enabled = normalizedProxyPattern(newSitePattern) != null,
                onClick = {
                    val pId = state.proxyProfiles.firstOrNull { it.name == selectedProxyName }?.id ?: "direct"
                    viewModel.privacy.addSiteProxyRule(newSitePattern, pId, proxyAllSub)
                    onDismiss()
                },
            )
        }
    }
}
