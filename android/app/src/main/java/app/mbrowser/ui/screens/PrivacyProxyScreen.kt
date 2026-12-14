@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val MAX_DISPLAYED_BLOCK_EVENTS = 20

@Composable
fun PrivacyProxyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenSiteInfo: () -> Unit,
) {
    val c = MBrowserColors
    val blockedEvents by viewModel.blockedEvents.collectAsStateWithLifecycle()
    val subTabs = listOf(
        stringResource(R.string.priv_tab_blocking),
        stringResource(R.string.priv_tab_proxy),
        stringResource(R.string.priv_tab_fingerprint),
        stringResource(R.string.priv_tab_permissions),
        stringResource(R.string.media_camera_short),
    )
    val subTab = state.activePrivacyTab.coerceIn(0, subTabs.lastIndex)

    var newCustomRule by remember { mutableStateOf("") }
    var showAddProxy by remember { mutableStateOf(false) }
    var detailProxy by remember { mutableStateOf<ProxyProfile?>(null) }
    var showAddSiteRule by remember { mutableStateOf(false) }

    val activeHost = remember(state.activeTab.url) {
        runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }
            .getOrDefault("google.com")
            .ifBlank { "google.com" }
    }
    var selectedPermissionHost by remember(activeHost) { mutableStateOf(activeHost) }
    var customHostDraft by remember { mutableStateOf("") }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.PRIVACY_PROXY_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_privacy)) }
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
                        PrivacyAdBlockSettingsCard(
                            state = state,
                            newCustomRule = newCustomRule,
                            onNewRuleChange = { newCustomRule = it },
                            onClearRuleDraft = { newCustomRule = "" },
                            viewModel = viewModel,
                        )
                    }
                    if (state.adBlockConfig.customRules.isNotEmpty()) {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.adBlockConfig.customRules) { rule ->
                            RuleListRow(
                                title = rule,
                                detail = stringResource(R.string.priv_added_manually),
                                showChevron = false,
                                trailing = {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = stringResource(R.string.priv_delete_rule),
                                        onClick = { viewModel.integrations.removeCustomAdBlockRule(rule) },
                                    )
                                },
                            )
                        }
                    }
                    item { SubheadTitle(stringResource(R.string.priv_recent_blocks)) }
                    if (blockedEvents.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.priv_blocks_empty_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        }
                    } else {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(blockedEvents.take(MAX_DISPLAYED_BLOCK_EVENTS), key = { it.id }) { evt ->
                            RuleListRow(
                                title = evt.domain,
                                detail = "${evt.engine} · ${evt.rule}",
                                leadingIcon = MBrowserIcons.Shield,
                                trailing = { StatusTag(stringResource(R.string.priv_blocked_label), SemanticTone.POSITIVE) },
                            )
                        }
                    }
                }

                1 -> {
                    item {
                        TorTransportCard(state = state, viewModel = viewModel)
                    }
                    item {
                        SubheadTitle(stringResource(R.string.screen_profiles))
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(state.proxyProfiles, key = { it.id }) { p ->
                        val detail = buildString {
                            append(p.protocol.label)
                            if (p.protocol != ProxyProtocol.DIRECT) append(" · ${p.host}:${p.port}")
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
                        PrivacyProxyDefaultsSection(
                            state = state,
                            viewModel = viewModel,
                            onOpenAddProxy = { showAddProxy = true },
                            onOpenAddSiteRule = { showAddSiteRule = true },
                        )
                    }
                    if (state.siteProxyRules.isNotEmpty()) {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(state.siteProxyRules, key = { it.id }) { rule ->
                            val prof = state.proxyProfiles.firstOrNull { it.id == rule.proxyProfileId }
                            val scopeLabel = stringResource(
                                if (rule.proxyAllSubresources) R.string.priv_scope_all_site else R.string.priv_scope_doc_only,
                            )
                            val profLabel = prof?.name ?: stringResource(R.string.proxy_profile_missing)
                            RuleListRow(
                                title = rule.domainPattern,
                                detail = "$profLabel · $scopeLabel",
                                leadingIcon = MBrowserIcons.Globe,
                                showChevron = false,
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(
                                            checked = rule.enabled,
                                            onCheckedChange = { viewModel.privacy.toggleSiteProxyRule(rule.id) },
                                        )
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = stringResource(R.string.priv_delete_rule),
                                            onClick = { viewModel.privacy.removeSiteProxyRule(rule.id) },
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                2 -> item { PrivacyFingerprintTabContent(state = state, viewModel = viewModel) }

                3 -> {
                    item {
                        PrivacySitePermissionHostCard(
                            activeHost = activeHost,
                            selectedHost = selectedPermissionHost,
                            customHostDraft = customHostDraft,
                            onCustomHostChange = { customHostDraft = it },
                            onSelectHost = { selectedPermissionHost = it },
                            onClearDraft = { customHostDraft = "" },
                        )
                    }
                    item {
                        PrivacySitePermissionTogglesCard(
                            state = state,
                            selectedHost = selectedPermissionHost,
                            viewModel = viewModel,
                        )
                    }
                    if (state.sitePermissions.isNotEmpty()) {
                        item {
                            SubheadTitle(stringResource(R.string.priv_all_sites_with_rules))
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                        }
                        items(state.sitePermissions, key = { it.host }) { perm ->
                            val yesText = stringResource(R.string.common_yes).lowercase()
                            val noText = stringResource(R.string.common_no).lowercase()
                            val yn = { b: Boolean -> if (b) yesText else noText }
                            val notifLabel = if (perm.notifications) yesText else stringResource(R.string.priv_ask_short)
                            RuleListRow(
                                title = perm.host,
                                detail = stringResource(
                                    R.string.priv_site_perms_summary,
                                    yn(perm.camera),
                                    yn(perm.microphone),
                                    yn(perm.geolocation),
                                    notifLabel,
                                    yn(perm.clipboard),
                                ),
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
                        SubheadTitle(stringResource(R.string.priv_anon_camera_meta))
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
        ProxyProfileDetailSheet(
            state = state,
            latestRef = latestRef,
            viewModel = viewModel,
            onDismiss = { detailProxy = null },
        )
    }

    if (showAddProxy) {
        AddProxyProfileSheet(
            viewModel = viewModel,
            onDismiss = { showAddProxy = false },
        )
    }

    if (showAddSiteRule) {
        AddSiteProxyRuleSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAddSiteRule = false },
        )
    }
}

@Composable
private fun PrivacyProxyDefaultsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenAddProxy: () -> Unit,
    onOpenAddSiteRule: () -> Unit,
) {
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = stringResource(R.string.priv_add_proxy),
            icon = MBrowserIcons.Plus,
            onClick = onOpenAddProxy,
        )
    }
    MBrowserToggleRow(
        title = "Kill Switch",
        subtitle = stringResource(R.string.priv_kill_switch_sub),
        checked = state.proxyKillSwitch,
        onCheckedChange = viewModel.privacy::setProxyKillSwitch,
    )
    SubheadTitle(stringResource(R.string.priv_default_routes))
    val allNames = state.proxyProfiles.map { it.name }
    val missingLabel = if (state.proxyKillSwitch) {
        stringResource(R.string.priv_missing_blocked)
    } else stringResource(R.string.proxy_route_direct_label)
    val currentGlobalName = state.proxyProfiles.firstOrNull { it.id == state.globalProxyId }?.name ?: missingLabel
    MBrowserSelectField(
        label = stringResource(R.string.priv_regular_tabs),
        options = allNames,
        selected = currentGlobalName,
        onSelect = { chosen ->
            state.proxyProfiles.firstOrNull { it.name == chosen }?.let { viewModel.privacy.setGlobalProxy(it.id) }
        },
    )
    Spacer(Modifier.height(10.dp))
    val incogProxies = state.proxyProfiles.filter { it.protocol != ProxyProtocol.DIRECT }
    val currentIncogName = incogProxies.firstOrNull { it.id == state.incognitoDefaultProxyId }?.name
        ?: if (state.incognitoDefaultProxyId == "direct") {
            stringResource(R.string.proxy_route_direct_label)
        } else missingLabel
    MBrowserSelectField(
        label = stringResource(R.string.priv_incognito_tabs),
        options = incogProxies.map { it.name },
        selected = currentIncogName,
        onSelect = { chosen ->
            incogProxies.firstOrNull { it.name == chosen }?.let { viewModel.privacy.setIncognitoDefaultProxy(it.id) }
        },
    )
    SubheadTitle(stringResource(R.string.priv_site_rules))
    MBrowserActionsRow(modifier = Modifier.padding(top = 0.dp, bottom = 6.dp)) {
        MBrowserSecondaryButton(
            label = stringResource(R.string.priv_add_site_rule),
            icon = MBrowserIcons.Plus,
            onClick = onOpenAddSiteRule,
        )
    }
}
