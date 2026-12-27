package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import app.mbrowser.R
import app.mbrowser.data.PluginCapabilities
import app.mbrowser.data.PluginCapabilityRisk
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.viewmodel.PendingPluginInstall
import app.mbrowser.viewmodel.PluginCommandExecutor

@Composable
fun PluginPermissionSheet(
    pending: PendingPluginInstall,
    previouslyGranted: Set<String> = emptySet(),
    previouslyAllowIncognito: Boolean = false,
    previouslyAllowApiKeyForwarding: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (grantedCaps: List<String>, allowIncognito: Boolean, allowApiKeyForwarding: Boolean) -> Unit,
) {
    val manifest = pending.inspection.manifest
    if (manifest == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val escalated = pending.inspection.escalatedCapabilities
    val capStates = remember(pending.inspection.packageSha256, pending.inspection.isUpdate, previouslyGranted) {
        mutableStateMapOf<String, Boolean>().apply {
            manifest.capabilities.forEach { cap ->
                val defaultChecked = if (pending.inspection.isUpdate) {
                    val isNewHighRisk = cap in escalated &&
                        PluginCapabilities.describe(cap).risk == PluginCapabilityRisk.HIGH
                    cap in previouslyGranted && !isNewHighRisk
                } else {
                    true
                }
                put(cap, defaultChecked)
            }
        }
    }
    var allowIncognito by remember(pending.inspection.packageSha256, pending.inspection.isUpdate) {
        mutableStateOf(if (pending.inspection.isUpdate) previouslyAllowIncognito else false)
    }
    var allowApiKeyForwarding by remember(pending.inspection.packageSha256, pending.inspection.isUpdate) {
        mutableStateOf(if (pending.inspection.isUpdate) previouslyAllowApiKeyForwarding else false)
    }
    val hasHighRisk = PluginCommandExecutor.hasHighRiskCap(manifest.capabilities)

    MBrowserBottomSheet(
        title = stringResource(
            if (pending.inspection.isUpdate) R.string.plugins_perm_update_title else R.string.plugins_perm_install_title,
        ),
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
                    label = stringResource(
                        if (pending.inspection.isUpdate) R.string.common_refresh else R.string.common_install,
                    ),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val granted = capStates.filterValues { it }.keys.toList()
                        val fwd = allowApiKeyForwarding &&
                            capStates[PluginCapabilities.AI_TRANSPORT_CAPABILITY] == true
                        onConfirm(granted, allowIncognito, fwd)
                    },
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "${manifest.name} v${manifest.version}",
                style = MaterialTheme.typography.titleMedium,
                color = MBrowserColors.ink,
            )
            Text(
                text = "${manifest.id} · ${pending.sourceLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MBrowserColors.inkSecondary,
            )
            Text(
                text = stringResource(R.string.plugins_sha256_prefix, pending.inspection.packageSha256.take(24)),
                style = MaterialTheme.typography.labelSmall,
                color = MBrowserColors.inkSecondary,
            )
            if (escalated.isNotEmpty()) {
                StatusBox(
                    title = stringResource(R.string.plugins_escalation_title),
                    detail = escalated.joinToString(", ") { PluginCapabilities.describe(it).label },
                    tone = SemanticTone.WARNING,
                )
            }
            if (hasHighRisk) {
                StatusBox(
                    title = stringResource(R.string.plugins_high_risk_title),
                    detail = stringResource(R.string.plugins_high_risk_detail),
                    tone = SemanticTone.WARNING,
                )
            }
            PluginPermissionAiWarnings(
                capabilities = manifest.capabilities,
                transportChecked = capStates[PluginCapabilities.AI_TRANSPORT_CAPABILITY] == true,
                allowApiKeyForwarding = allowApiKeyForwarding,
                onToggleApiKeyForwarding = { allowApiKeyForwarding = it },
            )
            MBrowserRuleList {
                manifest.capabilities.forEachIndexed { idx, wireId ->
                    val meta = PluginCapabilities.describe(wireId)
                    val tone = when (meta.risk) {
                        PluginCapabilityRisk.HIGH -> SemanticTone.ERROR
                        PluginCapabilityRisk.ELEVATED -> SemanticTone.WARNING
                        PluginCapabilityRisk.STANDARD -> SemanticTone.NEUTRAL
                    }
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusTag(text = meta.risk.label, tone = tone)
                        if (wireId in escalated) {
                            StatusTag(
                                text = stringResource(R.string.plugins_escalation_title),
                                tone = SemanticTone.WARNING,
                            )
                        }
                    }
                    MBrowserToggleRow(
                        title = meta.label,
                        subtitle = meta.detail,
                        checked = capStates[wireId] == true,
                        showBottomDivider = idx < manifest.capabilities.lastIndex,
                        onCheckedChange = { capStates[wireId] = it },
                    )
                }
            }
            MBrowserRuleList {
                MBrowserToggleRow(
                    title = stringResource(R.string.ext_allow_incognito_cap),
                    subtitle = stringResource(R.string.plugins_incognito_default_off),
                    checked = allowIncognito,
                    showBottomDivider = false,
                    onCheckedChange = { allowIncognito = it },
                )
            }
        }
    }
}
