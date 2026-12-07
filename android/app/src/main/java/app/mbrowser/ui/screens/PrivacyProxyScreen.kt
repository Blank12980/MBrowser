@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun PrivacyProxyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenSiteInfo: () -> Unit,
) {
    val c = MBrowserColors
    val blockedEvents by viewModel.blockedEvents.collectAsStateWithLifecycle()
    val subTabs = listOf("Блокировка", "Прокси", "Отпечаток", "Разрешения", "Камера")
    val subTab = state.activePrivacyTab.coerceIn(0, subTabs.lastIndex)

    var newCustomRule by remember { mutableStateOf("") }
    var showAddProxy by remember { mutableStateOf(false) }
    var detailProxy by remember { mutableStateOf<ProxyProfile?>(null) }
    var showAddSiteRule by remember { mutableStateOf(false) }

    val activeHost = remember(state.activeTab.url) {
        runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("google.com").ifBlank { "google.com" }
    }
    var selectedPermissionHost by remember(activeHost) { mutableStateOf(activeHost) }
    var customHostDraft by remember { mutableStateOf("") }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item { SectionIntroHeader("Приватность") }
            item {
                ActionTabRow(
                    tabs = subTabs,
                    selectedIndex = subTab,
                    onSelect = { viewModel.chrome.selectPrivacyTab(it) },
                )
            }

            when (subTab) {
                0 -> {
                    item {
                        SubheadTitle("Источники правил")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        MBrowserToggleRow(
                            title = "AdGuard",
                            subtitle = "Реклама и трекеры",
                            checked = state.adBlockConfig.adGuardEnabled,
                            onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(adGuardEnabled = v) } },
                        )
                        MBrowserToggleRow(
                            title = "uBlock Origin",
                            subtitle = "Дополнительные списки и EasyList RU",
                            checked = state.adBlockConfig.uBlockEnabled,
                            onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(uBlockEnabled = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Удалять метки из ссылок",
                            checked = state.adBlockConfig.stripTrackingParams,
                            onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(stripTrackingParams = v) } },
                        )
                    }
                    item {
                        SubheadTitle("Пользовательское правило")
                        MBrowserTextField(
                            label = "Правило фильтра",
                            value = newCustomRule,
                            onValueChange = { newCustomRule = it },
                            placeholder = "||tracker.example^",
                        )
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = "Добавить",
                                enabled = newCustomRule.isNotBlank(),
                                onClick = { viewModel.privacy.addCustomAdBlockRule(newCustomRule); newCustomRule = "" },
                            )
                        }
                    }
                    if (state.adBlockConfig.customRules.isNotEmpty()) {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.adBlockConfig.customRules) { rule ->
                            RuleListRow(title = rule, detail = "Добавлено вручную")
                        }
                    }
                    item { SubheadTitle("Последние блокировки") }
                    if (blockedEvents.isEmpty()) {
                        item {
                            Text(
                                text = "События блокировки появятся при загрузке сайтов с трекерами.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(blockedEvents.take(20), key = { it.id }) { evt ->
                            RuleListRow(
                                title = evt.domain,
                                detail = "${evt.engine} · ${evt.rule}",
                                leadingIcon = MBrowserIcons.Shield,
                                trailing = { StatusTag("Заблокировано", SemanticTone.POSITIVE) },
                            )
                        }
                    }
                }

                1 -> {
                    item {
                        SubheadTitle("Профили")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(state.proxyProfiles, key = { it.id }) { p ->
                        val detail = buildString {
                            append(p.protocol.label)
                            if (p.protocol != ProxyProtocol.DIRECT) {
                                append(" · ${p.host}:${p.port}")
                            }
                            append(" · ${p.testStatus}")
                        }
                        RuleListRow(
                            title = p.name,
                            detail = detail,
                            leadingIcon = MBrowserIcons.Route,
                            onClick = { detailProxy = p },
                        )
                    }
                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = "Добавить прокси",
                                icon = MBrowserIcons.Plus,
                                onClick = { showAddProxy = true },
                            )
                        }
                    }

                    item {
                        SubheadTitle("Маршруты по умолчанию")
                        val allNames = state.proxyProfiles.map { it.name }
                        val currentGlobalName = state.proxyProfiles.firstOrNull { it.id == state.globalProxyId }?.name ?: "Прямой"
                        MBrowserSelectField(
                            label = "Обычные вкладки",
                            options = allNames,
                            selected = currentGlobalName,
                            onSelect = { chosen ->
                                state.proxyProfiles.firstOrNull { it.name == chosen }?.let { viewModel.privacy.setGlobalProxy(it.id) }
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                        val incogProxies = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
                        val currentIncogName = incogProxies.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name
                            ?: incogProxies.firstOrNull()?.name ?: "Север"
                        MBrowserSelectField(
                            label = "Вкладки инкогнито",
                            options = incogProxies.map { it.name },
                            selected = currentIncogName,
                            onSelect = { chosen ->
                                incogProxies.firstOrNull { it.name == chosen }?.let { viewModel.privacy.setIncognitoDefaultProxy(it.id) }
                            },
                        )
                    }

                    item {
                        SubheadTitle("Правила сайтов")
                        MBrowserActionsRow(modifier = Modifier.padding(top = 0.dp, bottom = 6.dp)) {
                            MBrowserSecondaryButton(
                                label = "Добавить правило сайта",
                                icon = MBrowserIcons.Plus,
                                onClick = { showAddSiteRule = true },
                            )
                        }
                    }
                    if (state.siteProxyRules.isNotEmpty()) {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.siteProxyRules, key = { it.id }) { rule ->
                            val prof = state.proxyProfiles.firstOrNull { it.id == rule.proxyProfileId }
                            val scopeLabel = if (rule.proxyAllSubresources) "все ресурсы сайта" else "только документ"
                            RuleListRow(
                                title = rule.domainPattern,
                                detail = "${prof?.name ?: rule.proxyProfileId} · $scopeLabel",
                                leadingIcon = MBrowserIcons.Globe,
                                showChevron = false,
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(checked = rule.enabled, onCheckedChange = { viewModel.privacy.toggleSiteProxyRule(rule.id) })
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = "Удалить правило",
                                            onClick = { viewModel.privacy.removeSiteProxyRule(rule.id) },
                                        )
                                    }
                                }
                            )
                        }
                    }
                }

                2 -> {
                    item {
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
                        MBrowserToggleRow(
                            title = "Защита Canvas",
                            checked = fp.canvasNoise,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(canvasNoise = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Защита Canvas getImageData/toBlob",
                            checked = fp.spoofCanvasReadback,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(spoofCanvasReadback = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Защита AudioContext",
                            checked = fp.audioContextNoise,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(audioContextNoise = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Защита WebGL",
                            checked = fp.webglSpoof,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(webglSpoof = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Защита WebGL2",
                            checked = fp.spoofWebgl2,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(spoofWebgl2 = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Ограничить перебор шрифтов",
                            checked = fp.spoofFonts,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(spoofFonts = v) } },
                        )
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
                        MBrowserToggleRow(
                            title = "Скрывать Client Hints",
                            checked = !fp.sendClientHints,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(sendClientHints = !v) } },
                        )
                        MBrowserToggleRow(
                            title = "Заголовки DNT и Sec-GPC",
                            checked = fp.sendDnt && fp.sendGpc,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(sendDnt = v, sendGpc = v) } },
                        )
                        MBrowserToggleRow(
                            title = "Очищать сторонние cookie",
                            checked = fp.blockThirdPartyCookies,
                            onCheckedChange = { v -> viewModel.privacy.updateFingerprint { copy(blockThirdPartyCookies = v) } },
                        )
                        SubheadTitle("Заголовки и данные устройства")
                        val uaPresetOptions = listOf(
                            "По умолчанию" to "default",
                            "Chrome Mobile" to "chrome_mobile",
                            "Desktop Linux" to "desktop_linux",
                            "Свой" to "custom",
                        )
                        val selectedUaPreset = uaPresetOptions.firstOrNull { it.second == fp.userAgentPreset }?.first ?: "По умолчанию"
                        MBrowserSelectField(
                            label = "Профиль User-Agent",
                            options = uaPresetOptions.map { it.first },
                            selected = selectedUaPreset,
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
                        val selectedLang = langOptions.firstOrNull { it.second == fp.acceptLanguage }?.first ?: "Как в системе"
                        MBrowserSelectField(
                            label = "Язык",
                            options = langOptions.map { it.first },
                            selected = selectedLang,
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
                }

                3 -> {
                    item {
                        SubheadTitle("Выбор сайта для настройки")
                        MBrowserTextField(
                            label = "Домен сайта",
                            value = customHostDraft,
                            onValueChange = { customHostDraft = it },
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
                                        selectedPermissionHost = normalized
                                        customHostDraft = ""
                                    }
                                },
                            )
                            if (selectedPermissionHost != activeHost) {
                                MBrowserTextButton(
                                    label = "Текущий ($activeHost)",
                                    onClick = { selectedPermissionHost = activeHost },
                                )
                            }
                        }
                    }
                    item {
                        val currentPerm = state.sitePermissions.firstOrNull { it.host == selectedPermissionHost }
                            ?: SitePermissionEntry(host = selectedPermissionHost)
                        SubheadTitle("Разрешения: $selectedPermissionHost")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        MBrowserToggleRow("Камера", checked = currentPerm.camera) { v ->
                            viewModel.privacy.setSitePermission(selectedPermissionHost) { copy(camera = v) }
                        }
                        MBrowserToggleRow("Микрофон", checked = currentPerm.microphone) { v ->
                            viewModel.privacy.setSitePermission(selectedPermissionHost) { copy(microphone = v) }
                        }
                        MBrowserToggleRow("Геолокация", checked = currentPerm.geolocation) { v ->
                            viewModel.privacy.setSitePermission(selectedPermissionHost) { copy(geolocation = v) }
                        }
                        MBrowserToggleRow("Уведомления", checked = currentPerm.notifications) { v ->
                            viewModel.privacy.setSitePermission(selectedPermissionHost) { copy(notifications = v) }
                        }
                        MBrowserToggleRow("Буфер обмена", checked = currentPerm.clipboard) { v ->
                            viewModel.privacy.setSitePermission(selectedPermissionHost) { copy(clipboard = v) }
                        }
                        MBrowserActionsRow {
                            MBrowserDangerButton(
                                label = "Сбросить разрешения",
                                onClick = { viewModel.privacy.resetSitePermissions(selectedPermissionHost) },
                            )
                        }
                    }
                    if (state.sitePermissions.isNotEmpty()) {
                        item {
                            SubheadTitle("Все сайты с правилами")
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                        }
                        items(state.sitePermissions, key = { it.host }) { perm ->
                            val yn = { b: Boolean -> if (b) "да" else "нет" }
                            val notifLabel = if (perm.notifications) "да" else "запрос"
                            RuleListRow(
                                title = perm.host,
                                detail = "Камера: ${yn(perm.camera)} · Микрофон: ${yn(perm.microphone)} · " +
                                    "Гео: ${yn(perm.geolocation)} · Увед.: $notifLabel · Буфер: ${yn(perm.clipboard)}",
                                leadingIcon = MBrowserIcons.Globe,
                                active = perm.host == selectedPermissionHost,
                                showChevron = false,
                                onClick = { selectedPermissionHost = perm.host },
                            )
                        }
                    }
                }

                else -> {
                    item {
                        SubheadTitle("Анонимная камера и метаданные")
                        CameraPrivacyEditorContent(
                            config = state.cameraPrivacyConfig,
                            onConfigChange = { updated -> viewModel.privacy.updateCameraPrivacy { updated } },
                            isIncognitoSession = false,
                        )
                    }
                }
            }
        }
    }

    detailProxy?.let { latestRef ->
        val p = state.proxyProfiles.firstOrNull { it.id == latestRef.id } ?: latestRef
        MBrowserBottomSheet(
            title = "Профиль прокси",
            onDismiss = { detailProxy = null },
        ) {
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
                MBrowserPrimaryButton(
                    label = "Проверить",
                    onClick = { viewModel.privacy.testProxyProfile(p.id) },
                )
                MBrowserTextButton(
                    label = "По умолчанию",
                    onClick = { viewModel.privacy.setGlobalProxy(p.id); detailProxy = null },
                )
                if (p.protocol != ProxyProtocol.DIRECT) {
                    MBrowserTextButton(
                        label = "Для инкогнито",
                        onClick = { viewModel.privacy.setIncognitoDefaultProxy(p.id); detailProxy = null },
                    )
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

        MBrowserBottomSheet(
            title = "Добавить прокси",
            onDismiss = { showAddProxy = false },
        ) {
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
            MBrowserTextField(label = "Пароль", value = pass, onValueChange = { pass = it })
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = host.isNotBlank(),
                    onClick = {
                        viewModel.privacy.addProxyProfile(name, proto, host, port.toIntOrNull() ?: 1080, user, pass, proto.name)
                        showAddProxy = false
                    },
                )
            }
        }
    }

    if (showAddSiteRule) {
        val incogProxies = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
        var newSitePattern by remember { mutableStateOf("") }
        var selectedProxyName by remember { mutableStateOf(incogProxies.firstOrNull()?.name ?: "Прямой") }
        var proxyAllSub by remember { mutableStateOf(true) }

        MBrowserBottomSheet(
            title = "Правило сайта",
            onDismiss = { showAddSiteRule = false },
        ) {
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
                    enabled = newSitePattern.isNotBlank(),
                    onClick = {
                        val pId = state.proxyProfiles.firstOrNull { it.name == selectedProxyName }?.id ?: "direct"
                        viewModel.privacy.addSiteProxyRule(newSitePattern, pId, proxyAllSub)
                        showAddSiteRule = false
                    },
                )
            }
        }
    }
}
