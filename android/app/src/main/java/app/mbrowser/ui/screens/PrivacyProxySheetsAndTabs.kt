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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ProxyStatusKind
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
    var dprDraft by remember {
        mutableStateOf(if (fp.devicePixelRatioOverride > 0.0) fp.devicePixelRatioOverride.toString() else "")
    }

    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(stringResource(R.string.fp_canvas), checked = fp.canvasNoise) { v ->
        viewModel.privacy.updateFingerprint { copy(canvasNoise = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_canvas_sub), checked = fp.spoofCanvasReadback) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofCanvasReadback = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_audio), checked = fp.audioContextNoise) { v ->
        viewModel.privacy.updateFingerprint { copy(audioContextNoise = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_webgl), checked = fp.webglSpoof) { v ->
        viewModel.privacy.updateFingerprint { copy(webglSpoof = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_webgl2), checked = fp.spoofWebgl2) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofWebgl2 = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_fonts), checked = fp.spoofFonts) { v ->
        viewModel.privacy.updateFingerprint { copy(spoofFonts = v) }
    }
    MBrowserToggleRow(
        title = stringResource(R.string.fp_webrtc),
        subtitle = stringResource(R.string.fp_webrtc_sub),
        checked = fp.webrtcPolicy == "disable_non_proxied",
        onCheckedChange = { v ->
            viewModel.privacy.updateFingerprint {
                copy(webrtcPolicy = if (v) "disable_non_proxied" else "default")
            }
        },
    )
    MBrowserToggleRow(stringResource(R.string.fp_client_hints), checked = !fp.sendClientHints) { v ->
        viewModel.privacy.updateFingerprint { copy(sendClientHints = !v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_dnt_gpc), checked = fp.sendDnt && fp.sendGpc) { v ->
        viewModel.privacy.updateFingerprint { copy(sendDnt = v, sendGpc = v) }
    }
    MBrowserToggleRow(stringResource(R.string.fp_clear_3p_cookies), checked = fp.blockThirdPartyCookies) { v ->
        viewModel.privacy.updateFingerprint { copy(blockThirdPartyCookies = v) }
    }

    SubheadTitle(stringResource(R.string.fp_headers_device_title))
    val defaultText = stringResource(R.string.common_default)
    val customText = stringResource(R.string.fp_custom)
    val uaPresetOptions = listOf(
        defaultText to "default",
        "Chrome Mobile" to "chrome_mobile",
        "Desktop Linux" to "desktop_linux",
        customText to "custom",
    )
    MBrowserSelectField(
        label = stringResource(R.string.fp_ua_profile),
        options = uaPresetOptions.map { it.first },
        selected = uaPresetOptions.firstOrNull { it.second == fp.userAgentPreset }?.first ?: defaultText,
        onSelect = { chosen ->
            val preset = uaPresetOptions.firstOrNull { it.first == chosen }?.second ?: "default"
            viewModel.privacy.updateFingerprint { copy(userAgentPreset = preset) }
        },
    )
    Spacer(Modifier.height(10.dp))
    val followSysText = stringResource(R.string.fp_follow_system)
    val systemLangTag = androidx.compose.ui.platform.LocalLocale.current.platformLocale.toLanguageTag()
        .ifBlank { "en-US" }
    val systemLangPrimary = systemLangTag.substringBefore('-').ifBlank { "en" }
    val systemAcceptHeader = if (systemLangPrimary.equals("en", ignoreCase = true)) {
        "$systemLangTag,$systemLangPrimary;q=0.9"
    } else {
        "$systemLangTag,$systemLangPrimary;q=0.9,en-US;q=0.7"
    }
    val langOptions = listOf(
        followSysText to systemAcceptHeader,
        "Русский" to "ru-RU,ru;q=0.9",
        "English" to "en-US,en;q=0.9",
    )
    MBrowserSelectField(
        label = stringResource(R.string.fp_lang_label),
        options = langOptions.map { it.first },
        selected = langOptions.firstOrNull { it.second == fp.acceptLanguage }?.first ?: followSysText,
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
        label = stringResource(R.string.fp_referrer_policy),
        options = refPolicies,
        selected = fp.referrerPolicy.takeIf { it in refPolicies } ?: "strict-origin",
        onSelect = { policy -> viewModel.privacy.updateFingerprint { copy(referrerPolicy = policy) } },
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = "User-Agent",
        value = fp.customUserAgent,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(customUserAgent = v) } },
        placeholder = stringResource(R.string.fp_default_gecko),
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
        label = stringResource(R.string.fp_platform_label),
        value = fp.platformOverride,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(platformOverride = v) } },
        placeholder = stringResource(R.string.fp_platform_hint),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = stringResource(R.string.fp_timezone_label),
        value = fp.timezoneOverride,
        onValueChange = { v -> viewModel.privacy.updateFingerprint { copy(timezoneOverride = v) } },
        placeholder = stringResource(R.string.fp_timezone_hint),
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = stringResource(R.string.fp_cpu_cores),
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
                label = stringResource(R.string.fp_ram_gb),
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
    val autoLabel = stringResource(R.string.fp_auto)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = stringResource(R.string.fp_screen_width),
                value = screenWDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    screenWDraft = clean
                    val valInt = if (clean.isBlank()) 0 else (clean.toIntOrNull() ?: fp.screenWidthOverride)
                    viewModel.privacy.updateFingerprint { copy(screenWidthOverride = valInt.coerceAtLeast(0)) }
                },
                placeholder = autoLabel,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        Box(Modifier.weight(1f)) {
            MBrowserTextField(
                label = stringResource(R.string.fp_screen_height),
                value = screenHDraft,
                onValueChange = { raw ->
                    val clean = raw.filter(Char::isDigit)
                    screenHDraft = clean
                    val valInt = if (clean.isBlank()) 0 else (clean.toIntOrNull() ?: fp.screenHeightOverride)
                    viewModel.privacy.updateFingerprint { copy(screenHeightOverride = valInt.coerceAtLeast(0)) }
                },
                placeholder = autoLabel,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = stringResource(R.string.fp_dpr_label),
        value = dprDraft,
        onValueChange = { raw ->
            val clean = raw.replace(',', '.').filter { it.isDigit() || it == '.' }
            dprDraft = clean
            val valDouble = if (clean.isBlank()) 0.0 else clean.toDoubleOrNull()
            if (valDouble != null && valDouble >= 0.0) {
                viewModel.privacy.updateFingerprint { copy(devicePixelRatioOverride = valDouble) }
            }
        },
        placeholder = autoLabel,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserTextField(
        label = stringResource(R.string.fp_extra_headers_json),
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
    SubheadTitle(stringResource(R.string.perm_pick_site_title))
    MBrowserTextField(
        label = stringResource(R.string.perm_site_domain),
        value = customHostDraft,
        onValueChange = onCustomHostChange,
        placeholder = stringResource(R.string.perm_site_hint_cur, activeHost),
    )
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = stringResource(R.string.perm_select_btn),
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
                label = stringResource(R.string.perm_current_chip, activeHost),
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
    SubheadTitle(stringResource(R.string.perm_site_header, selectedHost))
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(stringResource(R.string.media_camera_short), checked = currentPerm.camera) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(camera = v) }
    }
    MBrowserToggleRow(stringResource(R.string.perm_microphone), checked = currentPerm.microphone) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(microphone = v) }
    }
    MBrowserToggleRow(stringResource(R.string.perm_geolocation_short), checked = currentPerm.geolocation) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(geolocation = v) }
    }
    MBrowserToggleRow(stringResource(R.string.perm_notifications_short), checked = currentPerm.notifications) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(notifications = v) }
    }
    MBrowserToggleRow(stringResource(R.string.perm_clipboard_short), checked = currentPerm.clipboard) { v ->
        viewModel.privacy.setSitePermission(selectedHost) { copy(clipboard = v) }
    }
    MBrowserActionsRow {
        MBrowserDangerButton(
            label = stringResource(R.string.perm_reset_site),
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
    MBrowserBottomSheet(title = stringResource(R.string.proxy_profile_title), onDismiss = onDismiss) {
        Text("${p.protocol.label} · ${p.host}:${p.port}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        StatusBox(
            title = p.testStatus,
            detail = if (p.reachable && p.latencyMs > 0) {
                stringResource(R.string.proxy_latency_ms, p.latencyMs)
            } else stringResource(R.string.proxy_not_checked),
            tone = when (ProxyStatusKind.fromStatus(p.testStatus)) {
                ProxyStatusKind.VERIFIED, ProxyStatusKind.DIRECT -> SemanticTone.POSITIVE
                ProxyStatusKind.ERROR -> SemanticTone.ERROR
                ProxyStatusKind.CHECKING -> SemanticTone.WARNING
                ProxyStatusKind.UNKNOWN -> SemanticTone.NEUTRAL
            },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.proxy_check_btn),
                onClick = { viewModel.privacy.testProxyProfile(p.id) },
            )
            MBrowserTextButton(
                label = stringResource(R.string.common_default),
                onClick = {
                    viewModel.privacy.setGlobalProxy(p.id)
                    onDismiss()
                },
            )
            if (p.protocol != ProxyProtocol.DIRECT) {
                MBrowserTextButton(
                    label = stringResource(R.string.proxy_for_incognito),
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

    MBrowserBottomSheet(title = stringResource(R.string.priv_add_proxy), onDismiss = onDismiss) {
        MBrowserSelectField(
            label = stringResource(R.string.proxy_protocol_label),
            options = listOf(ProxyProtocol.SOCKS5, ProxyProtocol.HTTP),
            selected = proto,
            optionLabel = { it.name },
            onSelect = { chosen ->
                proto = chosen
                port = if (proto == ProxyProtocol.HTTP) "8080" else "1080"
            },
        )
        MBrowserTextField(label = stringResource(R.string.search_name_label), value = name, onValueChange = { name = it })
        MBrowserTextField(
            label = stringResource(R.string.proxy_server_label),
            value = host,
            onValueChange = { host = it },
            placeholder = "proxy.example",
        )
        MBrowserTextField(
            label = stringResource(R.string.proxy_port_label),
            value = port,
            onValueChange = { port = it.filter(Char::isDigit) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        MBrowserTextField(label = stringResource(R.string.opds_username_short), value = user, onValueChange = { user = it })
        MBrowserTextField(
            label = stringResource(R.string.prompt_password_label),
            value = pass,
            onValueChange = { pass = it },
            visualTransformation = PasswordVisualTransformation(),
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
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
    var selectedProxyId by remember(incogProxies) {
        mutableStateOf(incogProxies.firstOrNull()?.id ?: "direct")
    }
    var proxyAllSub by remember { mutableStateOf(true) }
    val directLabel = stringResource(R.string.proxy_route_direct_label)

    MBrowserBottomSheet(title = stringResource(R.string.proxy_site_rule_title), onDismiss = onDismiss) {
        MBrowserTextField(
            label = stringResource(R.string.proxy_domain_or_mask),
            value = newSitePattern,
            onValueChange = { newSitePattern = it },
            placeholder = "atlas.example",
        )
        MBrowserSelectField(
            label = stringResource(R.string.loader_route),
            options = state.proxyProfiles.map { it.id },
            selected = selectedProxyId,
            optionLabel = { id ->
                state.proxyProfiles.firstOrNull { it.id == id }?.name ?: directLabel
            },
            onSelect = { selectedProxyId = it },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.proxy_all_site_resources),
            subtitle = stringResource(R.string.proxy_all_site_resources_sub),
            checked = proxyAllSub,
            onCheckedChange = { proxyAllSub = it },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_apply),
                enabled = normalizedProxyPattern(newSitePattern) != null,
                onClick = {
                    val pId = state.proxyProfiles.firstOrNull { it.id == selectedProxyId }?.id ?: "direct"
                    viewModel.privacy.addSiteProxyRule(newSitePattern, pId, proxyAllSub)
                    onDismiss()
                },
            )
        }
    }
}
