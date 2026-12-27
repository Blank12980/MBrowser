package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.AddonPermissionPrompt
import app.mbrowser.engine.AmoAddonEntry
import app.mbrowser.engine.InstalledWebExtensionInfo
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.ExtensionsUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

private val LIST_TOP_PAD = 10.dp
private val LIST_BOTTOM_PAD = 28.dp
private val ITEM_GAP = 10.dp

@Composable
fun ExtensionsScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val extState by viewModel.extensions.extensionsState.collectAsStateWithLifecycle()
    var activeTab by remember { mutableIntStateOf(0) }
    var searchDraft by remember { mutableStateOf(extState.searchQuery) }
    var customXpiUrl by remember { mutableStateOf("") }
    var allowPrivateInstall by remember { mutableStateOf(false) }
    var customInstallSubmitted by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.extensions.refreshInstalled() }
    LaunchedEffect(extState.installingSlug, extState.statusMessage, extState.errorMessage) {
        if (customInstallSubmitted && extState.installingSlug == null) {
            if (extState.errorMessage == null && extState.statusMessage != null) {
                customXpiUrl = ""
            }
            customInstallSubmitted = false
        }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = LIST_TOP_PAD, bottom = LIST_BOTTOM_PAD),
            verticalArrangement = Arrangement.spacedBy(ITEM_GAP),
        ) {
            item {
                SectionIntroHeader(
                    stringResource(R.string.screen_extensions),
                    stringResource(R.string.ext_lead),
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf(
                        stringResource(R.string.ext_installed_tab, extState.installed.size),
                        stringResource(R.string.ext_amo_tab),
                    ),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }
            item { ExtensionsBannerBlock(extState) }

            if (activeTab == 0) {
                item {
                    HairlineCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.screen_plugins),
                                style = MaterialTheme.typography.titleMedium,
                                color = MBrowserColors.ink,
                            )
                            Text(
                                text = stringResource(R.string.settings_plugins_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MBrowserColors.inkSecondary,
                            )
                            MBrowserSecondaryButton(
                                label = stringResource(R.string.plugins_open_manager),
                                icon = MBrowserIcons.Settings,
                                onClick = { viewModel.chrome.navigateScreen(app.mbrowser.viewmodel.MBrowserScreen.PLUGINS) },
                            )
                        }
                    }
                }
                item {
                    ExtensionsCustomInstallCard(
                        customUrl = customXpiUrl,
                        allowPrivate = allowPrivateInstall,
                        busy = extState.installingSlug != null,
                        onCustomUrlChange = { customXpiUrl = it },
                        onAllowPrivateChange = { allowPrivateInstall = it },
                        onRefresh = { viewModel.extensions.refreshInstalled() },
                        onInstallUrl = {
                            customInstallSubmitted = true
                            viewModel.extensions.installCustomXpi(customXpiUrl, allowPrivateInstall)
                        },
                    )
                }
                if (extState.installed.isEmpty()) {
                    item {
                        StatusBox(
                            title = stringResource(R.string.ext_empty_title),
                            detail = stringResource(R.string.ext_empty_sub),
                            tone = SemanticTone.NEUTRAL,
                        )
                    }
                } else {
                    items(extState.installed, key = { it.id }) { info ->
                        InstalledExtensionCard(
                            info = info,
                            onToggleEnabled = { v -> viewModel.extensions.toggleEnabled(info.id, v) },
                            onTogglePrivate = { v -> viewModel.extensions.togglePrivateAllowed(info.id, v) },
                            onOpenOptions = { viewModel.extensions.openOptionsPage(info.optionsPageUrl) },
                            onUninstall = { viewModel.extensions.uninstall(info.id) },
                        )
                    }
                }
            } else {
                item {
                    AmoSearchHeaderCard(
                        queryDraft = searchDraft,
                        searching = extState.isSearchingAmo,
                        allowPrivate = allowPrivateInstall,
                        onQueryChange = { searchDraft = it },
                        onAllowPrivateChange = { allowPrivateInstall = it },
                        onSearch = { viewModel.extensions.searchAmo(searchDraft) },
                        onResetCurated = {
                            searchDraft = ""
                            viewModel.extensions.searchAmo("")
                        },
                    )
                }
                items(extState.catalog, key = { it.slug.ifBlank { it.guid } }) { entry ->
                    val alreadyInstalled = extState.installed.any {
                        it.id.equals(entry.guid, true) || it.name.equals(entry.name, true)
                    }
                    AmoCatalogCard(
                        entry = entry,
                        alreadyInstalled = alreadyInstalled,
                        installing = extState.installingSlug == entry.slug || extState.installingSlug == entry.guid,
                        busy = extState.installingSlug != null,
                        onInstall = { viewModel.extensions.installFromAmo(entry, allowPrivateInstall) },
                    )
                }
            }
        }
    }

    extState.pendingPermissionPrompt?.let { prompt ->
        AddonPermissionPromptSheet(
            prompt = prompt,
            onDismiss = { viewModel.extensions.respondToPermissionPrompt(allowed = false) },
            onConfirm = { allowPrivate ->
                viewModel.extensions.respondToPermissionPrompt(allowed = true, allowPrivate = allowPrivate)
            },
        )
    }
}

@Composable
private fun AddonPermissionPromptSheet(
    prompt: AddonPermissionPrompt,
    onDismiss: () -> Unit,
    onConfirm: (allowPrivate: Boolean) -> Unit,
) {
    var allowPrivate by remember(prompt.id) { mutableStateOf(prompt.defaultAllowPrivate) }
    val permsText = (prompt.permissions + prompt.origins).distinct().joinToString("\n• ")
    MBrowserBottomSheet(
        title = stringResource(if (prompt.isUpdate) R.string.ext_perm_update_title else R.string.ext_perm_install_title),
        onDismiss = onDismiss,
        footer = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_deny),
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                MBrowserPrimaryButton(
                    label = stringResource(if (prompt.isUpdate) R.string.common_refresh else R.string.common_install),
                    modifier = Modifier.weight(1f),
                    onClick = { onConfirm(allowPrivate) },
                )
            }
        },
    ) {
        Text(
            text = "${prompt.extensionName} (${prompt.extensionId})",
            style = MaterialTheme.typography.titleSmall,
            color = MBrowserColors.ink,
        )
        if (!prompt.isUpdate && prompt.sourceUrl.isNotBlank()) {
            Text(
                text = prompt.sourceUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MBrowserColors.inkSecondary,
            )
        }
        StatusBox(
            title = stringResource(if (permsText.isEmpty()) R.string.ext_perm_none else R.string.ext_perm_requested),
            detail = if (permsText.isEmpty()) stringResource(R.string.ext_perm_base_sub) else "• $permsText",
            tone = if (prompt.origins.isNotEmpty() || prompt.permissions.isNotEmpty()) SemanticTone.WARNING else SemanticTone.NEUTRAL,
        )
        if (!prompt.isUpdate) {
            MBrowserToggleRow(
                title = stringResource(R.string.ext_allow_incognito_cap),
                checked = allowPrivate,
                onCheckedChange = { allowPrivate = it },
            )
        }
    }
}

@Composable
private fun ExtensionsBannerBlock(state: ExtensionsUiState) {
    when {
        state.errorMessage != null -> StatusBox(stringResource(R.string.ext_error_title), state.errorMessage, SemanticTone.ERROR)
        state.statusMessage != null -> StatusBox(stringResource(R.string.common_done), state.statusMessage, SemanticTone.POSITIVE)
    }
}

@Composable
private fun ExtensionsCustomInstallCard(
    customUrl: String,
    allowPrivate: Boolean,
    busy: Boolean,
    onCustomUrlChange: (String) -> Unit,
    onAllowPrivateChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onInstallUrl: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.ext_refresh_list),
                icon = MBrowserIcons.Refresh,
                onClick = onRefresh,
            )
        }
        SubheadTitle(stringResource(R.string.ext_install_https_title))
        MBrowserTextField(
            value = customUrl,
            onValueChange = onCustomUrlChange,
            label = stringResource(R.string.ext_xpi_url_label),
            placeholder = "https://addons.mozilla.org/.../addon.xpi",
            enabled = !busy,
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.ext_allow_incognito_lower),
                checked = allowPrivate,
                showBottomDivider = false,
                onCheckedChange = onAllowPrivateChange,
            )
        }
        MBrowserPrimaryButton(
            label = stringResource(if (busy) R.string.ext_installing else R.string.ext_install_from_xpi),
            icon = MBrowserIcons.Download,
            enabled = !busy && customUrl.isNotBlank(),
            onClick = onInstallUrl,
        )
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun InstalledExtensionCard(
    info: InstalledWebExtensionInfo,
    onToggleEnabled: (Boolean) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onOpenOptions: () -> Unit,
    onUninstall: () -> Unit,
) {
    val c = MBrowserColors
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${info.name}${if (info.version.isNotBlank()) " v${info.version}" else ""}",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                StatusTag(
                    text = stringResource(if (info.enabled) R.string.ext_status_active else R.string.ext_status_disabled),
                    tone = if (info.enabled) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
                )
            }
            if (info.description.isNotBlank()) {
                Text(info.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            Text(
                text = stringResource(R.string.ext_id_perms, info.id, info.permissions.size),
                style = MaterialTheme.typography.labelSmall,
                color = c.inkSecondary,
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            MBrowserToggleRow(
                title = stringResource(R.string.dev_diag_enabled),
                checked = info.enabled,
                onCheckedChange = onToggleEnabled,
            )
            MBrowserToggleRow(
                title = stringResource(R.string.ext_allow_incognito_cap),
                checked = info.allowedInPrivateBrowsing,
                showBottomDivider = false,
                onCheckedChange = onTogglePrivate,
            )
            MBrowserActionsRow {
                if (info.optionsPageUrl.isNotBlank()) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.common_settings),
                        icon = MBrowserIcons.Settings,
                        onClick = onOpenOptions,
                    )
                }
                var confirmUninstall by remember(info.id) { mutableStateOf(false) }
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = { confirmUninstall = true },
                )
                if (confirmUninstall) {
                    ConfirmDeleteDialog(
                        title = stringResource(R.string.common_delete),
                        detail = info.name,
                        onConfirm = onUninstall,
                        onDismiss = { confirmUninstall = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun AmoSearchHeaderCard(
    queryDraft: String,
    searching: Boolean,
    allowPrivate: Boolean,
    onQueryChange: (String) -> Unit,
    onAllowPrivateChange: (Boolean) -> Unit,
    onSearch: () -> Unit,
    onResetCurated: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserTextField(
            value = queryDraft,
            onValueChange = onQueryChange,
            label = stringResource(R.string.ext_amo_search_title),
            placeholder = "uBlock, Bitwarden, Dark Reader…",
            enabled = !searching,
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.ext_amo_allow_incog_install),
                checked = allowPrivate,
                showBottomDivider = false,
                onCheckedChange = onAllowPrivateChange,
            )
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(if (searching) R.string.ext_amo_searching else R.string.ext_amo_search_btn),
                icon = MBrowserIcons.Search,
                enabled = !searching,
                onClick = onSearch,
            )
            if (queryDraft.isNotBlank()) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.ext_amo_featured),
                    onClick = onResetCurated,
                )
            }
        }
    }
}

@Composable
private fun AmoCatalogCard(
    entry: AmoAddonEntry,
    alreadyInstalled: Boolean,
    installing: Boolean,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    val c = MBrowserColors
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (alreadyInstalled) {
                    StatusTag(stringResource(R.string.ext_amo_installed_badge), SemanticTone.POSITIVE)
                } else if (entry.category.isNotBlank()) {
                    StatusTag(entry.category, SemanticTone.NEUTRAL)
                }
            }
            if (entry.summary.isNotBlank()) {
                Text(entry.summary, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            val usersLabel = if (entry.usersCount > 0L) {
                stringResource(R.string.ext_amo_users_count, entry.usersCount.toString())
            } else null
            val meta = buildList {
                if (entry.version.isNotBlank()) add("v${entry.version}")
                if (entry.averageRating > 0.0) add(String.format(Locale.US, "★ %.1f", entry.averageRating))
                if (usersLabel != null) add(usersLabel)
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = MaterialTheme.typography.labelSmall, color = c.inkSecondary)
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = when {
                        installing -> stringResource(R.string.ext_installing)
                        alreadyInstalled -> stringResource(R.string.ext_amo_update_reinstall)
                        else -> stringResource(R.string.common_install)
                    },
                    icon = MBrowserIcons.Download,
                    enabled = !busy,
                    onClick = onInstall,
                )
            }
        }
    }
}
