@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MetricTileData
import app.mbrowser.ui.theme.MBrowserRichMetricGrid
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

internal fun LazyListScope.translationModelCatalogItems(
    store: TranslationModelStore,
    settings: TranslationSettings,
    installedIds: Set<String>,
    pendingIds: Set<String>,
    installedBytes: Long,
    installedMlKitLangs: Set<String>,
    transfers: Map<String, ModelTransferProgress>,
    catalogFilter: ModelCatalogFilter,
    onCatalogFilterChange: (ModelCatalogFilter) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    filteredPackages: List<TranslationModelPackage>,
    filteredMlKitCodes: List<String>,
    languageLabel: (String) -> String,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onRequestImportZip: (String) -> Unit,
) {
    item {
        CatalogMetricsAndWifiCard(installedIds.size, installedBytes, installedMlKitLangs.size, settings, viewModel)
    }
    item { CatalogFilterChipsRow(catalogFilter, onCatalogFilterChange) }
    item { CatalogSearchFieldCard(searchQuery, onSearchQueryChange) }
    item {
        CatalogBundleCheckItem(store, installedIds, settings.offlineOnly, viewModel)
    }
    if (filteredPackages.isNotEmpty()) {
        catalogPackageItems(store, filteredPackages, installedIds, pendingIds, transfers, settings, viewModel, onRequestImportZip)
    }
    if (filteredMlKitCodes.isNotEmpty()) {
        item {
            CatalogMlKitLanguagesBlock(
                filteredMlKitCodes = filteredMlKitCodes,
                installedMlKitLangs = installedMlKitLangs,
                transfers = transfers,
                online = !settings.offlineOnly,
                languageLabel = languageLabel,
                viewModel = viewModel,
                c = c,
            )
        }
    }
    if (filteredPackages.isEmpty() && filteredMlKitCodes.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Search,
                title = appStr(R.string.tr_nothing_found_title, "Nothing found"),
                detail = appStr(R.string.tr_nothing_found_sub, "Change your search query or pick a different model category."),
                actionLabel = appStr(R.string.help_reset_filter, "Reset filter"),
                onAction = {
                    onSearchQueryChange("")
                    onCatalogFilterChange(ModelCatalogFilter.ALL)
                },
            )
        }
    }
}

private fun LazyListScope.catalogPackageItems(
    store: TranslationModelStore,
    filteredPackages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    pendingIds: Set<String>,
    transfers: Map<String, ModelTransferProgress>,
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
    onRequestImportZip: (String) -> Unit,
) {
    item { SubheadTitle(appStr(R.string.tr_offline_packs_count, "Offline packs (%1\$d)", filteredPackages.size)) }
    items(filteredPackages, key = { it.id }) { pack ->
        val isInstalled = pack.id in installedIds
        TranslationPackageCard(
            pack = pack,
            installed = isInstalled,
            updateAvailable = !isInstalled && store.hasOlderVersion(pack),
            selected = settings.modelId == pack.id,
            transfer = transfers[pack.id],
            pending = pack.id in pendingIds,
            online = !settings.offlineOnly,
            onSelect = { viewModel.translation.updateTranslationSettings(settings.copy(modelId = pack.id)) },
            onDownload = { viewModel.translation.downloadTranslationModel(pack.id) },
            onPause = { viewModel.translation.pauseModelTransfer(pack.id) },
            onDelete = { viewModel.translation.deleteTranslationModel(pack.id) },
            onImport = { onRequestImportZip(pack.id) },
        )
    }
}

@Composable
private fun CatalogMetricsAndWifiCard(
    installedCount: Int,
    installedBytes: Long,
    installedMlKitCount: Int,
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    MBrowserRichMetricGrid(
        items = listOf(
            MetricTileData(
                label = stringResource(R.string.tr_local_packs_label),
                value = "$installedCount",
                caption = if (installedBytes > 0L) {
                    formatFileSizeRu(installedBytes)
                } else stringResource(R.string.tr_not_downloaded_lower),
                icon = MBrowserIcons.Archive,
            ),
            MetricTileData(
                label = stringResource(R.string.tr_mlkit_langs_label),
                value = "$installedMlKitCount",
                caption = stringResource(if (settings.mlKitWifiOnly) R.string.tr_wifi_only_lower else R.string.tr_any_network_lower),
                icon = MBrowserIcons.Lang,
            ),
        ),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserRuleList {
        MBrowserToggleRow(
            title = stringResource(R.string.tr_mlkit_wifi_title),
            subtitle = stringResource(R.string.tr_mlkit_wifi_sub),
            checked = settings.mlKitWifiOnly,
            showBottomDivider = false,
            onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(mlKitWifiOnly = it)) },
        )
    }
}

@Composable
private fun CatalogFilterChipsRow(
    catalogFilter: ModelCatalogFilter,
    onCatalogFilterChange: (ModelCatalogFilter) -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModelCatalogFilter.entries.forEach { f ->
            val selected = catalogFilter == f
            val shape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(shape)
                    .background(if (selected) c.accentQuiet else c.surface)
                    .border(
                        width = if (selected) 1.5.dp else c.controlBorderWidth,
                        color = if (selected) c.accent else c.divider,
                        shape = shape,
                    )
                    .clickable { onCatalogFilterChange(f) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = f.labelRes?.let { stringResource(it) } ?: "Google ML Kit",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) c.accent else c.ink,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun CatalogSearchFieldCard(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
) {
    val c = MBrowserColors
    MBrowserTextField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        placeholder = stringResource(R.string.tr_search_model_label),
        leading = {
            Icon(
                imageVector = MBrowserIcons.Search,
                contentDescription = null,
                tint = c.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        },
        trailing = if (searchQuery.isNotEmpty()) {
            {
                MBrowserIconButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = stringResource(R.string.tr_clear_search_desc),
                    onClick = { onSearchQueryChange("") },
                )
            }
        } else null,
    )
}

@Composable
private fun CatalogBundleCheckItem(
    store: TranslationModelStore,
    installedIds: Set<String>,
    offlineOnly: Boolean,
    viewModel: MBrowserViewModel,
) {
    val coreIds = remember(store) { store.recommendedCorePackageIds() }
    val missingCore = remember(coreIds, installedIds) { coreIds.count { it !in installedIds } }
    if (missingCore > 0) {
        RecommendedCoreBundleBanner(
            missingCount = missingCore,
            totalCount = coreIds.size,
            offlineOnly = offlineOnly,
            onDownload = viewModel.translation::downloadRecommendedTranslationBundle,
        )
    }
}

@Composable
private fun CatalogMlKitLanguagesBlock(
    filteredMlKitCodes: List<String>,
    installedMlKitLangs: Set<String>,
    transfers: Map<String, ModelTransferProgress>,
    online: Boolean,
    languageLabel: (String) -> String,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
) {
    SubheadTitle(stringResource(R.string.tr_mlkit_count, filteredMlKitCodes.size))
    Text(
        text = stringResource(R.string.tr_mlkit_pivot_note),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    MBrowserRuleList {
        filteredMlKitCodes.forEachIndexed { idx, code ->
            val langName = languageLabel(code)
            val isInstalled = code in installedMlKitLangs
            val activeTransfer = transfers["mlkit:$code"]
            MlKitLanguageRow(
                code = code,
                displayName = langName,
                installed = isInstalled,
                transfer = activeTransfer,
                online = online,
                showDivider = idx < filteredMlKitCodes.lastIndex,
                onDownload = { viewModel.translation.downloadMlKitLanguage(code, langName) },
                onDelete = { viewModel.translation.deleteMlKitLanguage(code, langName) },
            )
        }
    }
}

@Composable
private fun TranslationPackageCard(
    pack: TranslationModelPackage,
    installed: Boolean,
    updateAvailable: Boolean,
    selected: Boolean,
    transfer: ModelTransferProgress?,
    pending: Boolean,
    online: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onImport: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    val highlighted = transfer != null || selected
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) c.accentQuiet.copy(alpha = 0.45f) else c.surface)
            .border(
                width = if (highlighted) 1.5.dp else c.controlBorderWidth,
                color = if (highlighted) c.accent else c.divider,
                shape = shape,
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(text = pack.displayTitle, style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(text = pack.subtitle, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            Spacer(Modifier.size(8.dp))
            when {
                transfer != null -> StatusTag(
                    transfer.percent?.let { "$it%" } ?: stringResource(R.string.tr_status_downloading),
                    SemanticTone.NEUTRAL,
                )
                selected && installed -> StatusTag(stringResource(R.string.tr_status_selected), SemanticTone.POSITIVE)
                installed -> StatusTag(stringResource(R.string.tr_status_installed), SemanticTone.POSITIVE)
                pending -> StatusTag(stringResource(R.string.tr_status_paused), SemanticTone.NEUTRAL)
                updateAvailable -> StatusTag(stringResource(R.string.tr_status_updating), SemanticTone.WARNING)
                else -> StatusTag(pack.category.label, SemanticTone.NEUTRAL)
            }
        }
        Text(
            text = stringResource(R.string.tr_pack_spec, formatFileSizeRu(pack.bytes), pack.licenseLabel, pack.files.size),
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
        )
        if (transfer != null) {
            ModelDownloadProgressTelemetry(transfer = transfer)
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserSecondaryButton(
                    label = stringResource(if (transfer.isImport) R.string.common_stop else R.string.common_pause),
                    onClick = onPause,
                )
            }
        } else {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                if (installed) {
                    if (pack.runtime in setOf("tflite", "marian")) {
                        if (selected) {
                            MBrowserSecondaryButton(
                                label = stringResource(R.string.tr_status_selected),
                                icon = MBrowserIcons.Check,
                                enabled = false,
                                onClick = {},
                            )
                        } else {
                            MBrowserPrimaryButton(label = stringResource(R.string.tr_select_btn), onClick = onSelect)
                        }
                    }
                    MBrowserDangerButton(label = stringResource(R.string.common_delete), icon = MBrowserIcons.Trash, onClick = onDelete)
                } else {
                    MBrowserPrimaryButton(
                        label = stringResource(
                            when {
                                pending -> R.string.common_resume
                                updateAvailable -> R.string.common_refresh
                                else -> R.string.common_download
                            },
                        ),
                        icon = MBrowserIcons.Download,
                        enabled = online,
                        onClick = onDownload,
                    )
                    val importText = stringResource(
                        if (pack.archiveUrl?.endsWith(".tar.bz2") == true) R.string.tr_import_tar_zip else R.string.tr_import_zip,
                    )
                    MBrowserSecondaryButton(label = importText, icon = MBrowserIcons.File, onClick = onImport)
                }
            }
        }
    }
}

@Composable
private fun MlKitLanguageRow(
    code: String,
    displayName: String,
    installed: Boolean,
    transfer: ModelTransferProgress?,
    online: Boolean,
    showDivider: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.surfaceQuiet)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = code.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (installed) c.accent else c.inkSecondary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = displayName, style = MaterialTheme.typography.titleMedium, color = c.ink)
                    Text(
                        text = when {
                            code == "en" -> stringResource(R.string.tr_bundled_system)
                            transfer != null -> transfer.phase.label
                            installed -> stringResource(R.string.tr_ready_offline_tr)
                            else -> stringResource(R.string.tr_not_downloaded_cap)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (installed) c.positive else c.inkSecondary,
                    )
                }
                when {
                    code == "en" -> StatusTag(stringResource(R.string.tr_bundled_short), SemanticTone.POSITIVE)
                    transfer != null -> Unit
                    installed -> MBrowserDangerButton(label = stringResource(R.string.common_delete), onClick = onDelete)
                    else -> MBrowserTextButton(
                        label = stringResource(R.string.common_download),
                        icon = MBrowserIcons.Download,
                        enabled = online,
                        onClick = onDownload,
                    )
                }
            }
            if (transfer != null) {
                ModelDownloadProgressTelemetry(transfer = transfer)
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 1.dp,
                color = c.divider,
            )
        }
    }
}
