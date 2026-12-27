package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.BundledPluginCatalogEntry
import app.mbrowser.rust.InstalledPluginDto
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.PluginsUiState

private val PLUGINS_TOP_PAD = 10.dp
private val PLUGINS_BOTTOM_PAD = 28.dp
private val PLUGINS_GAP = 10.dp

@Composable
fun PluginsScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val ui by viewModel.plugins.pluginsState.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var remoteUrl by rememberSaveable { mutableStateOf("") }
    var expectedSha by rememberSaveable { mutableStateOf("") }
    var pendingUninstall by remember { mutableStateOf<InstalledPluginDto?>(null) }

    val safPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.plugins.inspectLocalUri(uri)
    }

    LaunchedEffect(Unit) { viewModel.plugins.refresh() }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = PLUGINS_TOP_PAD, bottom = PLUGINS_BOTTOM_PAD),
            verticalArrangement = Arrangement.spacedBy(PLUGINS_GAP),
        ) {
            item {
                SectionIntroHeader(
                    stringResource(R.string.screen_plugins),
                    stringResource(R.string.plugins_lead),
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf(
                        stringResource(R.string.plugins_installed_tab, ui.installed.size),
                        stringResource(R.string.plugins_catalog_tab, ui.catalog.size),
                    ),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }
            item { PluginsStatusBanner(ui) }
            item {
                ActiveAiPluginsBanner(
                    installedPlugins = ui.installed,
                    isIncognito = false,
                )
            }

            if (activeTab == 0) {
                item {
                    PluginInstallSourcesCard(
                        remoteUrl = remoteUrl,
                        expectedSha = expectedSha,
                        busy = ui.isBusy,
                        onRemoteUrlChange = { remoteUrl = it },
                        onExpectedShaChange = { expectedSha = it },
                        onPickFile = { safPicker.launch(arrayOf("*/*")) },
                        onInstallUrl = {
                            viewModel.plugins.inspectRemoteUrl(remoteUrl, expectedSha.ifBlank { null })
                        },
                        onRefresh = { viewModel.plugins.refresh() },
                    )
                }
                if (ui.installed.isEmpty()) {
                    item {
                        StatusBox(
                            title = stringResource(R.string.plugins_empty_title),
                            detail = stringResource(R.string.plugins_empty_sub),
                            tone = SemanticTone.NEUTRAL,
                        )
                    }
                } else {
                    items(ui.installed, key = { it.id }) { plugin ->
                        InstalledPluginCard(
                            plugin = plugin,
                            onToggleEnabled = { viewModel.plugins.setEnabled(plugin.id, it) },
                            onConfigure = {
                                viewModel.plugins.openPluginDetail(plugin.id) {
                                    viewModel.chrome.navigateScreen(MBrowserScreen.PLUGIN_DETAIL)
                                }
                            },
                            onResetFaults = { viewModel.plugins.resetFaults(plugin.id) },
                            onUninstall = { pendingUninstall = plugin },
                        )
                    }
                }
            } else {
                items(ui.catalog, key = { it.id }) { entry ->
                    val installed = ui.installed.any { it.id == entry.id }
                    BundledPluginCatalogCard(
                        entry = entry,
                        installed = installed,
                        busy = ui.isBusy,
                        onInstall = { viewModel.plugins.inspectBundled(entry) },
                    )
                }
            }
        }
    }

    ui.pendingInstall?.let { pending ->
        val existing = pending.inspection.manifest?.let { m -> ui.installed.firstOrNull { it.id == m.id } }
        PluginPermissionSheet(
            pending = pending,
            previouslyGranted = existing?.grantedCapabilities?.toSet().orEmpty(),
            previouslyAllowIncognito = existing?.allowIncognito == true,
            previouslyAllowApiKeyForwarding = existing?.allowApiKeyForwarding == true,
            onDismiss = viewModel.plugins::dismissPendingInstall,
            onConfirm = viewModel.plugins::confirmInstall,
        )
    }
    pendingUninstall?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text(stringResource(R.string.plugins_uninstall_title)) },
            text = { Text(stringResource(R.string.plugins_uninstall_body, target.name)) },
            confirmButton = {
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = {
                        pendingUninstall = null
                        viewModel.plugins.uninstall(target.id)
                    },
                )
            },
            dismissButton = {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    onClick = { pendingUninstall = null },
                )
            },
        )
    }
}

@Composable
private fun PluginsStatusBanner(ui: PluginsUiState) {
    when {
        ui.errorMessage != null -> StatusBox(stringResource(R.string.ext_error_title), ui.errorMessage, SemanticTone.ERROR)
        ui.statusMessage != null -> StatusBox(stringResource(R.string.common_done), ui.statusMessage, SemanticTone.POSITIVE)
    }
}

@Composable
private fun PluginInstallSourcesCard(
    remoteUrl: String,
    expectedSha: String,
    busy: Boolean,
    onRemoteUrlChange: (String) -> Unit,
    onExpectedShaChange: (String) -> Unit,
    onPickFile: () -> Unit,
    onInstallUrl: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.plugins_import_file),
                icon = MBrowserIcons.Archive,
                enabled = !busy,
                onClick = onPickFile,
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.ext_refresh_list),
                icon = MBrowserIcons.Refresh,
                enabled = !busy,
                onClick = onRefresh,
            )
        }
        SubheadTitle(stringResource(R.string.plugins_install_https_title))
        MBrowserTextField(
            value = remoteUrl,
            onValueChange = onRemoteUrlChange,
            label = stringResource(R.string.plugins_url_label),
            placeholder = "https://example.org/my-plugin.mbplugin",
            enabled = !busy,
        )
        MBrowserTextField(
            value = expectedSha,
            onValueChange = onExpectedShaChange,
            label = stringResource(R.string.plugins_sha256_label),
            placeholder = stringResource(R.string.plugins_sha256_placeholder),
            enabled = !busy,
        )
        MBrowserSecondaryButton(
            label = stringResource(R.string.plugins_download_verify),
            icon = MBrowserIcons.Download,
            enabled = !busy && remoteUrl.isNotBlank(),
            onClick = onInstallUrl,
        )
    }
}

@Composable
private fun InstalledPluginCard(
    plugin: InstalledPluginDto,
    onToggleEnabled: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    onResetFaults: () -> Unit,
    onUninstall: () -> Unit,
) {
    val c = MBrowserColors
    val desc = localizedPluginText(plugin.description, plugin.descriptionRu)
    val badgeTone = when {
        plugin.telemetry.faultDisabled -> SemanticTone.ERROR
        plugin.enabled -> SemanticTone.POSITIVE
        else -> SemanticTone.NEUTRAL
    }
    val badgeLabel = when {
        plugin.telemetry.faultDisabled -> stringResource(R.string.plugins_status_faulted)
        plugin.enabled -> stringResource(R.string.ext_status_active)
        else -> stringResource(R.string.ext_status_disabled)
    }
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${plugin.name} v${plugin.version}",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                StatusTag(
                    text = if (plugin.runtime == "native") "NATIVE" else "WASM",
                    tone = SemanticTone.NEUTRAL,
                )
                StatusTag(text = badgeLabel, tone = badgeTone)
            }
            if (desc.isNotBlank()) {
                Text(desc, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            Text(
                text = stringResource(
                    R.string.plugins_meta_line,
                    plugin.priority,
                    plugin.grantedCapabilities.size,
                    plugin.declaredCapabilities.size,
                    plugin.hooks.size,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = c.inkSecondary,
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            MBrowserToggleRow(
                title = stringResource(R.string.dev_diag_enabled),
                checked = plugin.enabled,
                showBottomDivider = false,
                onCheckedChange = onToggleEnabled,
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.plugins_configure),
                    icon = MBrowserIcons.Settings,
                    onClick = onConfigure,
                )
                if (plugin.telemetry.faultDisabled) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.plugins_reset_faults),
                        onClick = onResetFaults,
                    )
                }
                if (plugin.runtime != "native") {
                    MBrowserDangerButton(
                        label = stringResource(R.string.common_delete),
                        onClick = onUninstall,
                    )
                }
            }
        }
    }
}

@Composable
private fun BundledPluginCatalogCard(
    entry: BundledPluginCatalogEntry,
    installed: Boolean,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    val c = MBrowserColors
    val desc = localizedPluginText(entry.description, entry.descriptionRu)
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${entry.name} v${entry.version}",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                StatusTag(
                    text = stringResource(
                        if (installed) R.string.ext_amo_installed_badge else R.string.plugins_bundled_badge,
                    ),
                    tone = if (installed) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
                )
            }
            Text(desc, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            Text(
                text = stringResource(
                    R.string.plugins_catalog_meta,
                    entry.capabilities.size,
                    entry.hooks.size,
                    entry.sizeBytes / 1024L,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = c.inkSecondary,
            )
            MBrowserPrimaryButton(
                label = stringResource(if (installed) R.string.ext_amo_update_reinstall else R.string.common_install),
                icon = MBrowserIcons.Download,
                enabled = !busy,
                onClick = onInstall,
            )
        }
    }
}
