@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.engine.domainMatchesPatternApex
import app.mbrowser.engine.isValidProxyEndpoint
import app.mbrowser.engine.normalizedProxyPattern
import app.mbrowser.engine.parseHttpOriginKey
import app.mbrowser.engine.proxySiteHost
import app.mbrowser.viewmodel.activeProxyRoute
import app.mbrowser.data.ReaderTheme
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.mbrowser.ui.theme.MBrowserTokens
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
    linkHost: String? = null,
    onApplied: () -> Unit = onDismiss,
) {
    val host = linkHost ?: remember(state.activeTab.url) { proxySiteHost(state.activeTab.url).orEmpty() }
    var domainPattern by remember(host) { mutableStateOf(host) }
    val existingProfiles = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
    val rule = state.siteProxyRules.firstOrNull { it.enabled && domainMatchesPatternApex(host, it.domainPattern) }
    val optionKeys = remember(existingProfiles) {
        listOf("__inherit__", "direct") + existingProfiles.map { it.id } + listOf("__new_socks5__", "__new_http__")
    }
    val initialKey = when (rule?.proxyProfileId) {
        null -> "__inherit__"
        "direct" -> "direct"
        else -> existingProfiles.firstOrNull { it.id == rule.proxyProfileId }?.id ?: "__missing__"
    }
    var selectedKey by remember(host, initialKey) { mutableStateOf(initialKey) }
    var customHost by remember { mutableStateOf("127.0.0.1") }
    var customPort by remember { mutableStateOf("1080") }
    var customUser by remember { mutableStateOf("") }
    var customPass by remember { mutableStateOf("") }
    var proxyAllSub by remember(host) { mutableStateOf(rule?.proxyAllSubresources ?: true) }
    val createProxy = selectedKey == "__new_socks5__" || selectedKey == "__new_http__"
    val port = customPort.toIntOrNull() ?: 0
    val validEndpoint = !createProxy || isValidProxyEndpoint(customHost, port)
    val validPattern = normalizedProxyPattern(domainPattern) != null
    val inheritLabel = stringResource(R.string.site_inherit)
    val directLabel = stringResource(R.string.proxy_route_direct_label)
    val newSocksLabel = stringResource(R.string.site_new_socks5)
    val newHttpLabel = stringResource(R.string.site_new_http)
    val missingLabel = stringResource(R.string.proxy_profile_missing)
    val routeLabel: (String) -> String = { key ->
        when (key) {
            "__inherit__" -> inheritLabel
            "direct" -> directLabel
            "__new_socks5__" -> newSocksLabel
            "__new_http__" -> newHttpLabel
            "__missing__" -> missingLabel
            else -> {
                val idx = existingProfiles.indexOfFirst { it.id == key }
                if (idx >= 0) "${idx + 1}. ${existingProfiles[idx].name}" else missingLabel
            }
        }
    }

    MBrowserBottomSheet(
        title = stringResource(R.string.menu_site_route),
        onDismiss = onDismiss,
        footer = {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_apply),
                    enabled = validPattern && validEndpoint && selectedKey in optionKeys,
                    onClick = {
                        val matchedProfile = existingProfiles.firstOrNull { it.id == selectedKey }
                        viewModel.privacy.proxyCurrentSite(
                            domainPattern = domainPattern,
                            proxyProfileId = if (selectedKey == "direct") "direct" else matchedProfile?.id,
                            newProtocol = when (selectedKey) {
                                "__new_socks5__" -> ProxyProtocol.SOCKS5
                                "__new_http__" -> ProxyProtocol.HTTP
                                "direct", "__inherit__" -> ProxyProtocol.DIRECT
                                else -> null
                            },
                            newHost = customHost,
                            newPort = port,
                            newUser = customUser,
                            newPass = customPass,
                            proxyAllSubresources = selectedKey == "direct" || proxyAllSub,
                            reloadCurrentPage = linkHost == null,
                        )
                        onApplied()
                    },
                )
            }
        },
    ) {
        MBrowserTextField(
            label = stringResource(R.string.proxy_domain_or_mask),
            value = domainPattern,
            onValueChange = { domainPattern = it },
            errorText = if (!validPattern) stringResource(R.string.site_domain_hint) else null,
        )
        MBrowserSelectField(
            label = stringResource(R.string.loader_route),
            options = optionKeys,
            selected = selectedKey,
            optionLabel = routeLabel,
            onSelect = { opt ->
                selectedKey = opt
                if (opt == "__new_socks5__") customPort = "1080"
                if (opt == "__new_http__") customPort = "8080"
            },
        )
        if (createProxy) {
            MBrowserTextField(label = stringResource(R.string.proxy_server_label), value = customHost, onValueChange = { customHost = it })
            MBrowserTextField(
                label = stringResource(R.string.proxy_port_label),
                value = customPort,
                onValueChange = { customPort = it },
                errorText = if (!validEndpoint) stringResource(R.string.site_host_port_err) else null,
            )
            MBrowserTextField(label = stringResource(R.string.opds_username_short), value = customUser, onValueChange = { customUser = it })
            MBrowserTextField(
                label = stringResource(R.string.prompt_password_label),
                value = customPass,
                onValueChange = { customPass = it },
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        if (createProxy || existingProfiles.any { it.id == selectedKey }) {
            MBrowserToggleRow(
                title = stringResource(R.string.proxy_all_site_resources),
                subtitle = stringResource(R.string.proxy_all_site_resources_sub),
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
    val originKey = remember(tab.url) { parseHttpOriginKey(tab.url).ifBlank { host } }
    val isOffline = tab.offlineEntryId != null || tab.url.startsWith("offline") || tab.url.startsWith("archive")
    val isHttp = tab.url.startsWith("http://", ignoreCase = true)
    val insecureConnection = !isOffline && (!tab.isConnectionSecure || isHttp || !tab.insecureConnectionWarning.isNullOrBlank())

    val proxyName = state.activeProxyRoute().label
    val perms = state.sitePermissions.firstOrNull { it.host.equals(originKey, ignoreCase = true) }
        ?: state.sitePermissions.firstOrNull { it.host.equals(host, ignoreCase = true) }
    var confirmClearSite by remember { mutableStateOf(false) }

    MBrowserBottomSheet(
        title = stringResource(if (confirmClearSite) R.string.site_clear_data_title else R.string.dock_site_info),
        onDismiss = onDismiss,
    ) {
        if (confirmClearSite) {
            StatusBox(
                title = stringResource(R.string.site_delete_data_q, host),
                detail = stringResource(R.string.site_delete_data_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.site_clear_data_btn),
                    onClick = {
                        if (host.isNotBlank()) viewModel.diagnostics.clearSiteCacheAndData(host, clearSiteData = true)
                        onDismiss()
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { confirmClearSite = false })
            }
        } else {
            Text(
                text = if (isOffline) tab.title else host.ifBlank { tab.url },
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier.testTag(MBrowserTestTags.SITE_INFO_SHEET),
            )
            StatusBox(
                title = stringResource(
                    when {
                        isOffline -> R.string.site_local_copy
                        insecureConnection -> R.string.tracker_connection_insecure
                        else -> R.string.site_https_secure
                    },
                ),
                detail = when {
                    isOffline -> stringResource(R.string.site_source_line, tab.url)
                    insecureConnection && !tab.insecureConnectionWarning.isNullOrBlank() ->
                        "${tab.insecureConnectionWarning}\n${stringResource(R.string.site_route_line, proxyName)}"
                    else -> stringResource(R.string.site_route_line, proxyName)
                },
                tone = if (insecureConnection) SemanticTone.WARNING else SemanticTone.NEUTRAL,
            )
            MBrowserRuleList {
                RuleListRow(
                    title = stringResource(R.string.menu_site_route),
                    detail = proxyName,
                    leadingIcon = MBrowserIcons.Route,
                    onClick = onOpenProxyCurrentSite,
                )
                val yesText = stringResource(R.string.common_yes).lowercase()
                val noText = stringResource(R.string.common_no).lowercase()
                RuleListRow(
                    title = stringResource(R.string.priv_site_permissions),
                    detail = if (perms != null) {
                        listOf(
                            stringResource(R.string.site_perm_notif_short, if (perms.notifications) yesText else noText),
                            stringResource(R.string.site_perm_geo_short, if (perms.geolocation) yesText else noText),
                            stringResource(R.string.site_perm_cam_short, if (perms.camera) yesText else noText),
                            stringResource(R.string.site_perm_mic_short, if (perms.microphone) yesText else noText),
                        ).joinToString(" · ")
                    } else stringResource(R.string.site_ask_on_access),
                    leadingIcon = MBrowserIcons.Settings,
                    showBottomDivider = host.isNotBlank(),
                    onClick = {
                        viewModel.chrome.selectPrivacyTab(3)
                        viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY)
                        onDismiss()
                    },
                )
                if (host.isNotBlank() && !isOffline) {
                    val zoomPct = viewModel.integrations.zoomForHost(host)
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .testTag(MBrowserTestTags.SITE_ZOOM_ROW),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.site_zoom_title),
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        val zoomOutDesc = stringResource(R.string.zoom_decrease_desc)
                        val zoomInDesc = stringResource(R.string.zoom_increase_desc)
                        MBrowserTextButton(
                            label = "−",
                            modifier = Modifier
                                .sizeIn(minWidth = MBrowserTokens.TouchTarget, minHeight = MBrowserTokens.TouchTarget)
                                .semantics { contentDescription = zoomOutDesc },
                            onClick = { viewModel.integrations.stepSiteZoom(host, -10) },
                        )
                        Text(
                            text = "$zoomPct%",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = c.ink,
                        )
                        MBrowserTextButton(
                            label = "+",
                            modifier = Modifier
                                .sizeIn(minWidth = MBrowserTokens.TouchTarget, minHeight = MBrowserTokens.TouchTarget)
                                .semantics { contentDescription = zoomInDesc },
                            onClick = { viewModel.integrations.stepSiteZoom(host, 10) },
                        )
                        if (zoomPct != 100) {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_reset),
                                onClick = { viewModel.integrations.resetSiteZoom(host) },
                            )
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                }
                if (host.isNotBlank() && !isOffline && !tab.incognito) {
                    val useCachedImages = viewModel.siteImageCache.isSiteCachedImagesEnabled(host)
                    val siteUsage = state.siteStorageUsage.firstOrNull { it.host.equals(host, ignoreCase = true) }
                    val cacheLabel = siteUsage?.takeIf { it.cacheBytes > 0 }?.let { " · ${formatFileSizeRu(it.cacheBytes)}" } ?: ""
                    val cacheSub = stringResource(
                        if (useCachedImages) R.string.site_img_cache_on_sub else R.string.site_img_cache_off_sub,
                    )
                    MBrowserToggleRow(
                        title = stringResource(R.string.site_use_cached_images),
                        subtitle = cacheSub + cacheLabel,
                        checked = useCachedImages,
                        onCheckedChange = { enabled -> viewModel.siteImageCache.setSiteUseCachedImages(host, enabled) },
                    )
                }
                if (host.isNotBlank()) {
                    RuleListRow(
                        title = stringResource(R.string.site_clear_data_btn),
                        detail = stringResource(R.string.site_cache_login_sub),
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
        ReaderTheme.PAPER to stringResource(R.string.reader_theme_paper),
        ReaderTheme.SEPIA to stringResource(R.string.reader_theme_sepia),
        ReaderTheme.SLATE to stringResource(R.string.reader_theme_slate),
        ReaderTheme.INK to stringResource(R.string.reader_theme_ink),
    )
    val fontLabels = listOf(
        "serif" to stringResource(R.string.reader_font_serif),
        "sans" to stringResource(R.string.reader_font_sans),
        "mono" to stringResource(R.string.reader_font_mono),
    )

    MBrowserBottomSheet(
        title = stringResource(R.string.menu_reader_settings),
        onDismiss = onDismiss,
    ) {
        MBrowserSelectField(
            label = stringResource(R.string.reader_bg_label),
            options = toneLabels.map { it.second },
            selected = toneLabels.firstOrNull { it.first == prefs.theme }?.second ?: toneLabels.first().second,
            onSelect = { label ->
                val theme = toneLabels.firstOrNull { it.second == label }?.first ?: ReaderTheme.PAPER
                viewModel.profiles.updateReaderPreferences { copy(theme = theme) }
            },
        )
        MBrowserSelectField(
            label = stringResource(R.string.reader_font_label),
            options = fontLabels.map { it.second },
            selected = fontLabels.firstOrNull { it.first == prefs.fontFamily }?.second ?: fontLabels.first().second,
            onSelect = { label ->
                val id = fontLabels.firstOrNull { it.second == label }?.first ?: "serif"
                viewModel.profiles.updateReaderPreferences { copy(fontFamily = id) }
            },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.reader_compact_font),
            checked = prefs.compactText,
            onCheckedChange = { v -> viewModel.profiles.updateReaderPreferences { copy(compactText = v) } },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.reader_narrow_column),
            checked = prefs.narrowColumn,
            onCheckedChange = { v -> viewModel.profiles.updateReaderPreferences { copy(narrowColumn = v) } },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(label = stringResource(R.string.common_done), onClick = onDismiss)
        }
    }
}
