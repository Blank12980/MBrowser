package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.PluginCapabilities
import app.mbrowser.rust.InstalledPluginDto
import app.mbrowser.rust.PluginSettingFieldDto
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.setAllowApiKeyForwarding
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

@Composable
fun PluginDetailScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val ui by viewModel.plugins.pluginsState.collectAsStateWithLifecycle()
    val plugin = ui.installed.firstOrNull { it.id == ui.selectedPluginId }
    if (plugin == null) {
        MBrowserSectionScaffold(onBack = onBack) { hPad ->
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = hPad, vertical = 20.dp)) {
                StatusBox(
                    title = stringResource(R.string.plugins_not_found_title),
                    detail = stringResource(R.string.plugins_not_found_sub),
                    tone = SemanticTone.WARNING,
                )
            }
        }
        return
    }

    LaunchedEffect(plugin.id) { viewModel.plugins.loadLogs(plugin.id) }

    val draftSettings = remember(plugin.id) {
        mutableStateMapOf<String, JsonElement>().apply {
            plugin.settingsSchema.forEach { f ->
                val cur = plugin.settings[f.key] ?: f.defaultValue
                if (cur != null) put(f.key, cur)
            }
        }
    }
    var priorityDraft by remember(plugin.id, plugin.priority) { mutableStateOf(plugin.priority.toString()) }
    var showUninstallDialog by remember(plugin.id) { mutableStateOf(false) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionIntroHeader(
                    plugin.name,
                    "${plugin.id} · v${plugin.version} · ${plugin.runtime.uppercase()}",
                )
            }
            val err = ui.errorMessage
            val status = ui.statusMessage
            if (err != null || status != null) {
                item {
                    if (err != null) {
                        StatusBox(stringResource(R.string.ext_error_title), err, SemanticTone.ERROR)
                    } else if (status != null) {
                        StatusBox(stringResource(R.string.common_done), status, SemanticTone.POSITIVE)
                    }
                }
            }
            item {
                PluginDetailAiWarningAndToggle(
                    plugin = plugin,
                    onToggleApiKeyForwarding = { viewModel.plugins.setAllowApiKeyForwarding(plugin.id, it) },
                )
            }
            item {
                PluginControlsCard(
                    plugin = plugin,
                    priorityDraft = priorityDraft,
                    onPriorityChange = { priorityDraft = it },
                    onApplyPriority = {
                        priorityDraft.toIntOrNull()?.let { p -> viewModel.plugins.setPriority(plugin.id, p) }
                    },
                    onToggleEnabled = { viewModel.plugins.setEnabled(plugin.id, it) },
                    onToggleIncognito = { viewModel.plugins.setAllowIncognito(plugin.id, it) },
                )
            }
            if (plugin.settingsSchema.isNotEmpty()) {
                item {
                    SubheadTitle(stringResource(R.string.common_settings))
                    HairlineCard {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            plugin.settingsSchema.forEach { field ->
                                DynamicPluginSettingField(
                                    field = field,
                                    value = draftSettings[field.key],
                                    onChange = { next -> draftSettings[field.key] = next },
                                    onAction = { actionId -> viewModel.plugins.dispatchUiAction(plugin.id, actionId) },
                                )
                            }
                            MBrowserPrimaryButton(
                                label = stringResource(R.string.plugins_save_settings),
                                onClick = { viewModel.plugins.updateSettings(plugin.id, JsonObject(draftSettings.toMap())) },
                            )
                        }
                    }
                }
            }
            item {
                SubheadTitle(stringResource(R.string.plugins_permissions_title))
                MBrowserRuleList {
                    plugin.declaredCapabilities.forEachIndexed { idx, cap ->
                        val meta = PluginCapabilities.describe(cap)
                        MBrowserToggleRow(
                            title = meta.label,
                            subtitle = "${meta.risk.label} · ${meta.detail}",
                            checked = cap in plugin.grantedCapabilities,
                            showBottomDivider = idx < plugin.declaredCapabilities.lastIndex,
                            onCheckedChange = { viewModel.plugins.toggleCapability(plugin.id, cap, it) },
                        )
                    }
                }
            }
            item {
                PluginDiagnosticsCard(
                    plugin = plugin,
                    onClearStorage = { viewModel.plugins.clearStorage(plugin.id) },
                    onResetFaults = { viewModel.plugins.resetFaults(plugin.id) },
                    onUninstall = { showUninstallDialog = true },
                )
            }
            if (ui.selectedLogs.isNotEmpty()) {
                item { SubheadTitle(stringResource(R.string.plugins_logs_title)) }
                val logsReversed = ui.selectedLogs.reversed()
                itemsIndexed(
                    logsReversed,
                    key = { idx, log -> "${log.timestampMs}-${log.level}-$idx" },
                ) { _, log ->
                    Text(
                        text = "[${log.level}] ${log.message}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (log.level == "ERROR") MBrowserColors.error else MBrowserColors.inkSecondary,
                    )
                }
            }
        }
    }
    if (showUninstallDialog) {
        AlertDialog(
            onDismissRequest = { showUninstallDialog = false },
            title = { Text(stringResource(R.string.plugins_uninstall_title)) },
            text = { Text(stringResource(R.string.plugins_uninstall_body, plugin.name)) },
            confirmButton = {
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = {
                        showUninstallDialog = false
                        viewModel.plugins.uninstall(plugin.id, onBack)
                    },
                )
            },
            dismissButton = {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    onClick = { showUninstallDialog = false },
                )
            },
        )
    }
}

@Composable
private fun PluginControlsCard(
    plugin: InstalledPluginDto,
    priorityDraft: String,
    onPriorityChange: (String) -> Unit,
    onApplyPriority: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleIncognito: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.dev_diag_enabled),
                checked = plugin.enabled,
                onCheckedChange = onToggleEnabled,
            )
            MBrowserToggleRow(
                title = stringResource(R.string.ext_allow_incognito_cap),
                checked = plugin.allowIncognito,
                showBottomDivider = false,
                onCheckedChange = onToggleIncognito,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserTextField(
                value = priorityDraft,
                onValueChange = onPriorityChange,
                label = stringResource(R.string.plugins_priority_label),
                modifier = Modifier.weight(1f),
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.common_apply),
                onClick = onApplyPriority,
            )
        }
    }
}

@Composable
private fun DynamicPluginSettingField(
    field: PluginSettingFieldDto,
    value: JsonElement?,
    onChange: (JsonElement) -> Unit,
    onAction: (String) -> Unit,
) {
    val label = localizedPluginText(field.label, field.labelRu)
    val desc = localizedPluginText(field.description, field.descriptionRu)
    when (field.kind) {
        "toggle" -> MBrowserToggleRow(
            title = label,
            subtitle = desc.ifBlank { null },
            checked = (value as? JsonPrimitive)?.booleanOrNull == true,
            showBottomDivider = false,
            onCheckedChange = { onChange(JsonPrimitive(it)) },
        )
        "action_button" -> MBrowserSecondaryButton(
            label = label,
            onClick = { onAction((field.defaultValue as? JsonPrimitive)?.contentOrNull ?: field.key) },
        )
        "select" -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.ink)
            val selected = (value as? JsonPrimitive)?.contentOrNull.orEmpty()
            MBrowserRuleList {
                field.options.forEachIndexed { idx, opt ->
                    val isSelected = opt.value == selected
                    RuleListRow(
                        title = localizedPluginText(opt.label, opt.labelRu),
                        trailing = if (isSelected) {
                            { StatusTag(text = "✓", tone = SemanticTone.POSITIVE) }
                        } else null,
                        showBottomDivider = idx < field.options.lastIndex,
                        onClick = { onChange(JsonPrimitive(opt.value)) },
                    )
                }
            }
        }
        "number" -> {
            val raw = (value as? JsonPrimitive)?.doubleOrNull?.let { d ->
                if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()
            } ?: (value as? JsonPrimitive)?.contentOrNull.orEmpty()
            MBrowserTextField(
                value = raw,
                onValueChange = { txt ->
                    val parsed = txt.trim().toDoubleOrNull()
                    if (parsed != null) {
                        val min = field.min ?: Double.NEGATIVE_INFINITY
                        val max = field.max ?: Double.POSITIVE_INFINITY
                        onChange(JsonPrimitive(parsed.coerceIn(min, max)))
                    } else if (txt.isBlank()) {
                        onChange(JsonPrimitive(field.min ?: 0.0))
                    }
                },
                label = label,
                placeholder = desc,
                singleLine = true,
            )
        }
        else -> MBrowserTextField(
            value = (value as? JsonPrimitive)?.contentOrNull.orEmpty(),
            onValueChange = { onChange(JsonPrimitive(it)) },
            label = label,
            placeholder = desc,
            singleLine = field.kind != "multiline_text",
        )
    }
}

@Composable
private fun PluginDiagnosticsCard(
    plugin: InstalledPluginDto,
    onClearStorage: () -> Unit,
    onResetFaults: () -> Unit,
    onUninstall: () -> Unit,
) {
    val t = plugin.telemetry
    val avgUs = if (t.invocations > 0L) t.totalDurationUs / t.invocations else 0L
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubheadTitle(stringResource(R.string.plugins_diagnostics_title))
        StatusBox(
            title = stringResource(R.string.plugins_telemetry_summary, t.invocations, avgUs, t.faultCount),
            detail = t.lastError ?: stringResource(R.string.plugins_fuel_summary, t.totalFuel),
            tone = if (t.faultDisabled) SemanticTone.ERROR else SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.plugins_clear_kv),
                onClick = onClearStorage,
            )
            if (t.faultDisabled || t.faultCount > 0L) {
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
