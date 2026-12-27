package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.PluginCapabilities
import app.mbrowser.rust.InstalledPluginDto
import app.mbrowser.rust.PluginAiCatalogDto
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle

@Composable
internal fun PluginPermissionAiWarnings(
    capabilities: List<String>,
    transportChecked: Boolean,
    allowApiKeyForwarding: Boolean,
    onToggleApiKeyForwarding: (Boolean) -> Unit,
) {
    val hasAiCaps = capabilities.any { it in PluginCapabilities.AI_CAPABILITIES }
    val hasTransport = PluginCapabilities.AI_TRANSPORT_CAPABILITY in capabilities
    if (!hasAiCaps && !hasTransport) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasAiCaps) {
            StatusBox(
                title = stringResource(R.string.plugins_ai_warn_title),
                detail = stringResource(R.string.plugins_ai_warn_detail),
                tone = SemanticTone.WARNING,
            )
        }
        if (hasTransport) {
            StatusBox(
                title = stringResource(R.string.plugins_ai_transport_warn_title),
                detail = stringResource(R.string.plugins_ai_transport_warn_detail),
                tone = SemanticTone.ERROR,
            )
            if (transportChecked) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusTag(
                        text = stringResource(R.string.plugins_ai_key_fwd_badge),
                        tone = SemanticTone.ERROR,
                    )
                }
                MBrowserToggleRow(
                    title = stringResource(R.string.plugins_ai_key_fwd_title),
                    subtitle = stringResource(R.string.plugins_ai_key_fwd_detail),
                    checked = allowApiKeyForwarding,
                    showBottomDivider = false,
                    onCheckedChange = onToggleApiKeyForwarding,
                )
            }
        }
    }
}

@Composable
internal fun PluginDetailAiWarningAndToggle(
    plugin: InstalledPluginDto,
    onToggleApiKeyForwarding: (Boolean) -> Unit,
) {
    val declaresTransport = PluginCapabilities.AI_TRANSPORT_CAPABILITY in plugin.declaredCapabilities
    val hasTransportGranted = PluginCapabilities.AI_TRANSPORT_CAPABILITY in plugin.grantedCapabilities
    val hasAiGranted = plugin.grantedCapabilities.any { it in PluginCapabilities.AI_CAPABILITIES }
    if (!hasAiGranted && !declaresTransport) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasTransportGranted) {
            StatusBox(
                title = stringResource(R.string.plugins_ai_transport_warn_title),
                detail = stringResource(R.string.plugins_ai_transport_warn_detail),
                tone = SemanticTone.ERROR,
            )
        } else if (hasAiGranted) {
            StatusBox(
                title = stringResource(R.string.plugins_ai_warn_title),
                detail = stringResource(R.string.plugins_ai_warn_detail),
                tone = SemanticTone.WARNING,
            )
        }
        if (declaresTransport && hasTransportGranted) {
            MBrowserToggleRow(
                title = stringResource(R.string.plugins_ai_key_fwd_title),
                subtitle = stringResource(R.string.plugins_ai_key_fwd_detail),
                checked = plugin.allowApiKeyForwarding,
                showBottomDivider = false,
                onCheckedChange = onToggleApiKeyForwarding,
            )
        }
    }
}

@Composable
internal fun ActiveAiPluginsBanner(
    installedPlugins: List<InstalledPluginDto>,
    isIncognito: Boolean,
    filterCaps: Set<String> = PluginCapabilities.AI_CAPABILITIES,
    onOpenPlugins: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val active = installedPlugins.filter { p ->
        p.enabled && !p.telemetry.faultDisabled &&
            (!isIncognito || p.allowIncognito) &&
            p.grantedCapabilities.any { it in filterCaps }
    }
    if (active.isEmpty()) return
    val hasTransport = active.any { PluginCapabilities.AI_TRANSPORT_CAPABILITY in it.grantedCapabilities }
    val names = active.joinToString(", ") { it.name }
    val detail = if (hasTransport) {
        stringResource(R.string.plugins_ai_active_transport_detail, names)
    } else {
        stringResource(R.string.plugins_ai_active_banner_detail, names)
    }
    val title = if (hasTransport) {
        stringResource(R.string.plugins_ai_active_transport_title)
    } else {
        stringResource(R.string.plugins_ai_active_banner_title)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusBox(
            title = title,
            detail = detail,
            tone = if (hasTransport) SemanticTone.ERROR else SemanticTone.WARNING,
        )
        if (onOpenPlugins != null) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.plugins_ai_manage_action),
                onClick = onOpenPlugins,
            )
        }
    }
}

@Composable
internal fun PluginAiCatalogSection(
    catalog: PluginAiCatalogDto,
    onDownloadLocalPack: (url: String, title: String, sha256: String) -> Unit,
    onOpenPlugins: () -> Unit,
) {
    val hasAny = catalog.providers.isNotEmpty() ||
        catalog.models.isNotEmpty() ||
        catalog.localLlmPacks.isNotEmpty()
    if (!hasAny) return
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubheadTitle(stringResource(R.string.plugins_ai_catalog_title))
        StatusBox(
            title = stringResource(R.string.plugins_ai_catalog_warn_title),
            detail = stringResource(R.string.plugins_ai_catalog_warn_detail),
            tone = SemanticTone.WARNING,
        )
        catalog.models.forEach { model ->
            val prov = catalog.providers.firstOrNull { it.id == model.providerId }
            HairlineCard {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = model.displayName.ifBlank { model.modelName },
                            style = MaterialTheme.typography.titleSmall,
                            color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        StatusTag(
                            text = stringResource(R.string.plugins_ai_tag),
                            tone = SemanticTone.WARNING,
                        )
                    }
                    Text(
                        text = "${prov?.name.orEmpty()} · ${model.modelName} · ${model.role.uppercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.inkSecondary,
                    )
                }
            }
        }
        catalog.localLlmPacks.forEach { pack ->
            HairlineCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = pack.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        StatusTag(
                            text = stringResource(R.string.plugins_ai_tag),
                            tone = SemanticTone.WARNING,
                        )
                    }
                    Text(
                        text = "${pack.fileName} · ${pack.sizeBytes / (1024L * 1024L)} MB · SHA-256",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.inkSecondary,
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.common_download),
                        onClick = { onDownloadLocalPack(pack.downloadUrl, pack.displayName, pack.sha256) },
                    )
                }
            }
        }
        MBrowserSecondaryButton(
            label = stringResource(R.string.plugins_ai_manage_action),
            onClick = onOpenPlugins,
        )
    }
}
