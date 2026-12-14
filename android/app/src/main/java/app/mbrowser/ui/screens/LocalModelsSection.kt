@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.LocalLlmSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

internal fun LazyListScope.localModelsTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onConfigureEntry: (LocalLlmEntry) -> Unit,
    onOpenImportSheet: () -> Unit,
) {
    item(key = "local-llm-header") {
        LocalLlmActionsBar(viewModel = viewModel, onOpenImportSheet = onOpenImportSheet)
    }

    item(key = "local-llm-installed-title") {
        Spacer(Modifier.height(6.dp))
        SubheadTitle(appStr(R.string.llm_installed_section, "Installed models"))
    }

    item(key = "local-llm-installed-list") {
        InstalledLocalLlmsBlock(
            state = state,
            viewModel = viewModel,
            c = c,
            onConfigureEntry = onConfigureEntry,
        )
    }

    item(key = "local-llm-catalog-title") {
        Spacer(Modifier.height(10.dp))
        SubheadTitle(appStr(R.string.llm_catalog_section, "Local LLM catalog"))
    }

    item(key = "local-llm-catalog-list") {
        CatalogLocalLlmsBlock(viewModel = viewModel, c = c)
    }
}

@Composable
private fun LocalLlmActionsBar(
    viewModel: MBrowserViewModel,
    onOpenImportSheet: () -> Unit,
) {
    val activeImports by viewModel.translation.localLlms.transfers.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.llm_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = app.mbrowser.ui.theme.MBrowserColors.inkSecondary,
        )
        activeImports.values.forEach { progress ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ModelDownloadProgressTelemetry(progress)
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    onClick = { viewModel.translation.localLlms.cancelTransfer(progress.packageId) },
                )
            }
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.llm_add_gguf_url),
                icon = MBrowserIcons.Plus,
                onClick = onOpenImportSheet,
            )
        }
    }
}

@Composable
private fun InstalledLocalLlmsBlock(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onConfigureEntry: (LocalLlmEntry) -> Unit,
) {
    val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val localRev by viewModel.translation.localLlms.revision.collectAsStateWithLifecycle()
    val installed = remember(catalogRev, localRev) {
        viewModel.translation.localLlms.installedModels()
    }
    if (installed.isEmpty()) {
        EmptyStateView(
            icon = MBrowserIcons.Agent,
            title = stringResource(R.string.llm_none_installed_title),
            detail = stringResource(R.string.llm_none_installed_sub),
        )
        return
    }
    MBrowserRuleList {
        installed.forEachIndexed { idx, entry ->
            val selected = state.agentSelectedModelId == entry.routingId ||
                (state.agentSelectedModelId == entry.id)
            val sourceTag = when (entry.source) {
                LocalLlmSource.CATALOG -> stringResource(R.string.llm_tag_catalog)
                LocalLlmSource.IMPORTED -> stringResource(R.string.llm_tag_gguf_file)
                LocalLlmSource.DOWNLOADED -> "HTTPS"
            }
            val meta = listOfNotNull(
                formatFileSizeRu(entry.sizeBytes),
                entry.architecture.takeIf { it.isNotBlank() },
                entry.parameterLabel.takeIf { it.isNotBlank() },
                "ctx ${entry.config.ctxSize}",
                sourceTag,
            ).joinToString(" · ")
            RuleListRow(
                title = entry.displayName,
                detail = meta,
                active = selected,
                leadingIcon = MBrowserIcons.Agent,
                showBottomDivider = idx < installed.lastIndex,
                onClick = { onConfigureEntry(entry) },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Settings,
                            contentDescription = stringResource(R.string.llm_settings_desc),
                            onClick = { onConfigureEntry(entry) },
                        )
                        Switch(
                            checked = entry.enabled,
                            onCheckedChange = { viewModel.translation.localLlms.toggleEnabled(entry.id) },
                        )
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = stringResource(R.string.llm_delete_desc),
                            onClick = { viewModel.translation.localLlms.deleteModel(entry.id) },
                        )
                    }
                },
            )
            if (idx < installed.lastIndex) HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
    }
}

@Composable
private fun CatalogLocalLlmsBlock(
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
) {
    val active by viewModel.translation.modelDownloads.collectAsStateWithLifecycle()
    val revision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val packages = remember { viewModel.translation.localLlms.catalogPackages() }
    val store = viewModel.translation.translationModels
    val notInstalled = remember(revision, packages) {
        packages.filterNot(store::installed)
    }
    if (notInstalled.isEmpty()) {
        Text(
            text = stringResource(R.string.llm_all_catalog_installed),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        notInstalled.forEach { pack ->
            CatalogLocalLlmCard(
                pack = pack,
                transfer = active[pack.id],
                pending = remember(revision) { store.hasPendingDownload(pack) },
                viewModel = viewModel,
            )
        }
    }
}

@Composable
private fun CatalogLocalLlmCard(
    pack: TranslationModelPackage,
    transfer: app.mbrowser.engine.translation.ModelTransferProgress?,
    pending: Boolean,
    viewModel: MBrowserViewModel,
) {
    MBrowserRuleList {
        RuleListRow(
            title = pack.displayTitle,
            detail = "${formatFileSizeRu(pack.bytes)} · ${pack.licenseLabel}\n${pack.subtitle}",
            showChevron = false,
            showBottomDivider = false,
            trailing = {
                if (transfer != null) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.common_pause),
                        onClick = { viewModel.translation.pauseModelTransfer(pack.id) },
                    )
                } else {
                    MBrowserPrimaryButton(
                        label = stringResource(if (pending) R.string.common_resume else R.string.common_download),
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.translation.downloadTranslationModel(pack.id) },
                    )
                }
            },
        )
    }
    if (transfer != null) {
        ModelDownloadProgressTelemetry(transfer)
    }
}
