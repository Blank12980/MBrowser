@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.NumericParamFieldWithWarning
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
fun StorageConcurrencyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val cfg = state.concurrencySettings
    val storage = state.deviceStorageBreakdown
    val totalMb = state.cacheTotalBytes / (1024.0 * 1024.0)
    var confirmClearCache by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.diagnostics.refreshDeviceStorageBreakdown()
        viewModel.diagnostics.refreshCacheStats()
    }

    var cacheLimitText by remember(cfg.maxCacheBudgetMb) { mutableStateOf(cfg.maxCacheBudgetMb.toString()) }
    var perSiteLimitText by remember(cfg.perSiteQuotaMb) { mutableStateOf(cfg.perSiteQuotaMb.toString()) }
    var ttlHoursText by remember(cfg.cacheTtlHours) { mutableStateOf(cfg.cacheTtlHours.toString()) }
    var autoSleepMinutesText by remember(cfg.autoSleepTabsMinutes) { mutableStateOf(cfg.autoSleepTabsMinutes.toString()) }
    var cacheLimitError by remember { mutableStateOf<String?>(null) }
    var dohText by remember(cfg.browserDohResolver) { mutableStateOf(cfg.browserDohResolver) }
    var dohError by remember { mutableStateOf(false) }

    var workersText by remember(cfg.maxParallelAiRequests) { mutableStateOf(cfg.maxParallelAiRequests.toString()) }
    var maxRetriesText by remember(cfg.maxRetries) { mutableStateOf(cfg.maxRetries.toString()) }
    var chunkMinText by remember(cfg.textChunkMinChars) { mutableStateOf(cfg.textChunkMinChars.toString()) }
    var chunkMaxText by remember(cfg.textChunkMaxChars) { mutableStateOf(cfg.textChunkMaxChars.toString()) }
    var chunkError by remember { mutableStateOf<String?>(null) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = stringResource(R.string.screen_storage),
                    lead = stringResource(R.string.settings_storage_sub),
                )
            }

            item {
                val activeLocale = LocalLocale.current.platformLocale
                MBrowserMetricGrid(
                    items = listOf(
                        stringResource(R.string.storage_site_cache_title) to String.format(
                            activeLocale,
                            stringResource(R.string.storage_mb_float),
                            totalMb,
                        ),
                        stringResource(R.string.storage_profile_limit) to stringResource(R.string.storage_mb_int, cfg.maxCacheBudgetMb),
                        stringResource(R.string.mem_tile_disk_free) to formatFileSizeRu(storage.deviceFreeBytes),
                        stringResource(R.string.storage_total_device) to formatFileSizeRu(storage.deviceTotalBytes),
                    ),
                )
                Spacer(Modifier.height(8.dp))
                SubheadTitle(stringResource(R.string.storage_breakdown_title))
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                RuleListRow(
                    title = stringResource(R.string.storage_rust_cache),
                    detail = formatFileSizeRu(storage.rustCacheBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = stringResource(R.string.storage_gecko_data),
                    detail = formatFileSizeRu(storage.geckoBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = stringResource(R.string.storage_offline_archives),
                    detail = formatFileSizeRu(storage.archivesBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = stringResource(R.string.lib_tab_downloads),
                    detail = formatFileSizeRu(storage.downloadsBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = stringResource(R.string.storage_ocr_models),
                    detail = formatFileSizeRu(storage.ocrModelsBytes),
                    showChevron = false,
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = stringResource(R.string.mem_clear_cache_btn),
                        onClick = { confirmClearCache = true },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.common_refresh),
                        onClick = {
                            viewModel.diagnostics.refreshCacheStats()
                            viewModel.diagnostics.refreshDeviceStorageBreakdown()
                        },
                    )
                }
            }

            item {
                SubheadTitle(stringResource(R.string.storage_dl_section))
                MBrowserSelectField(
                    label = stringResource(R.string.storage_parallel_conns),
                    options = listOf("1", "2", "4"),
                    selected = cfg.downloadConnections.toString(),
                    onSelect = { choice -> viewModel.privacy.updateConcurrency { copy(downloadConnections = choice.toInt()) } },
                )
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_models_unmetered),
                    subtitle = stringResource(R.string.storage_models_unmetered_sub),
                    checked = cfg.modelDownloadsUnmeteredOnly,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(modelDownloadsUnmeteredOnly = value) } },
                )
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_mobile_large_dl),
                    subtitle = stringResource(R.string.storage_mobile_large_dl_sub),
                    checked = cfg.downloadOverWifiAndMobile,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(downloadOverWifiAndMobile = value) } },
                )
            }

            item {
                SubheadTitle(stringResource(R.string.storage_http3_title))
                MBrowserToggleRow(
                    title = "HTTP/3",
                    subtitle = stringResource(R.string.storage_http3_sub),
                    checked = cfg.browserHttp3Experiment,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(browserHttp3Experiment = value) } },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.storage_doh_label),
                    value = dohText,
                    onValueChange = { dohText = it; dohError = false },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                if (dohError) Text(stringResource(R.string.storage_doh_err), color = c.error)
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = stringResource(R.string.storage_save_dns),
                        onClick = { dohError = !viewModel.privacy.updateBrowserDohResolver(dohText) },
                    )
                }
                Text(
                    stringResource(R.string.storage_network_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }

            item {
                SubheadTitle(stringResource(R.string.storage_cache_limits))
                MBrowserTextField(
                    label = stringResource(R.string.storage_total_limit_mb),
                    value = cacheLimitText,
                    onValueChange = { cacheLimitText = it.filter(Char::isDigit); cacheLimitError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.storage_site_limit_mb),
                    value = perSiteLimitText,
                    onValueChange = { perSiteLimitText = it.filter(Char::isDigit); cacheLimitError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = stringResource(R.string.storage_ttl_hours),
                            value = ttlHoursText,
                            onValueChange = { ttlHoursText = it.filter(Char::isDigit); cacheLimitError = null },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = stringResource(R.string.storage_tab_sleep_min),
                            value = autoSleepMinutesText,
                            onValueChange = { autoSleepMinutesText = it.filter(Char::isDigit); cacheLimitError = null },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                }
                cacheLimitError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.error,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                val invalidLimitsErr = stringResource(R.string.storage_limits_err)
                val siteGtTotalErr = stringResource(R.string.storage_site_gt_total_err)
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.storage_save_cache_limits),
                        onClick = {
                            val total = cacheLimitText.toIntOrNull()?.takeIf { it > 0 }
                            val perSite = perSiteLimitText.toIntOrNull()?.takeIf { it > 0 }
                            val ttl = ttlHoursText.toIntOrNull()?.takeIf { it > 0 }
                            val sleepMins = autoSleepMinutesText.toIntOrNull()?.takeIf { it > 0 }
                            when {
                                total == null || perSite == null -> cacheLimitError = invalidLimitsErr
                                ttl == null || sleepMins == null -> cacheLimitError = invalidLimitsErr
                                perSite > total -> cacheLimitError = siteGtTotalErr
                                else -> {
                                    cacheLimitError = null
                                    viewModel.privacy.updateConcurrency {
                                        copy(
                                            maxCacheBudgetMb = total,
                                            perSiteQuotaMb = perSite,
                                            cacheTtlHours = ttl,
                                            autoSleepTabsMinutes = sleepMins,
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }

            item { SubheadTitle(stringResource(R.string.storage_site_cache_title)) }
            if (state.siteStorageUsage.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.storage_site_cache_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            } else {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(state.siteStorageUsage, key = { it.host }) { site ->
                    RuleListRow(
                        title = site.host,
                        detail = stringResource(R.string.storage_site_cache_row, formatFileSizeRu(site.cacheBytes), site.entryCount),
                        leadingIcon = MBrowserIcons.Globe,
                        showChevron = false,
                        trailing = {
                            Row {
                                var confirmSiteClear by remember(site.host) { mutableStateOf<Triple<String, Boolean, Boolean>?>(null) }
                                MBrowserTextButton(
                                    label = stringResource(R.string.storage_chip_cache),
                                    onClick = { confirmSiteClear = Triple(site.host, false, true) },
                                )
                                MBrowserTextButton(
                                    label = stringResource(R.string.storage_chip_data),
                                    onClick = { confirmSiteClear = Triple(site.host, true, false) },
                                )
                                MBrowserDangerButton(
                                    label = stringResource(R.string.common_all),
                                    onClick = { confirmSiteClear = Triple(site.host, true, true) },
                                )
                                confirmSiteClear?.let { (host, clearData, clearCache) ->
                                    ConfirmDeleteDialog(
                                        title = stringResource(R.string.common_delete),
                                        detail = host,
                                        onConfirm = {
                                            viewModel.diagnostics.clearSiteCacheAndData(
                                                host, clearSiteData = clearData, clearCache = clearCache,
                                            )
                                        },
                                        onDismiss = { confirmSiteClear = null },
                                    )
                                }
                            }
                        },
                    )
                }
            }

            item {
                SubheadTitle(stringResource(R.string.storage_compression_title))
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_cache_images_default),
                    subtitle = stringResource(R.string.storage_cache_images_sub),
                    checked = state.customization.cacheSiteImagesByDefault,
                    onCheckedChange = { v -> viewModel.profiles.updateCustomization { copy(cacheSiteImagesByDefault = v) } },
                )
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_compress_images),
                    subtitle = stringResource(R.string.storage_compress_formats_sub),
                    checked = cfg.imageCompressionEnabled,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(imageCompressionEnabled = v) } },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = stringResource(R.string.storage_format_label),
                    options = listOf("WebP", "JPEG", "PNG"),
                    selected = cfg.imageCompressionFormat,
                    onSelect = { fmt -> viewModel.privacy.updateConcurrency { copy(imageCompressionFormat = fmt) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = stringResource(R.string.storage_quality_pct),
                    value = cfg.webpQuality,
                    recommendedLabel = "65 – 85%",
                    isOutOfRecommended = { it < 55 || it > 90 },
                    riskWarning = stringResource(R.string.storage_quality_hint),
                    onValueCommit = { v -> viewModel.privacy.updateConcurrency { copy(webpQuality = v) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = stringResource(R.string.storage_max_dim_px),
                    value = cfg.maxImageDimensionPx,
                    recommendedLabel = "1024 – 1600 px",
                    isOutOfRecommended = { it < 768 || it > 2048 },
                    riskWarning = stringResource(R.string.storage_max_dim_hint),
                    onValueCommit = { v -> viewModel.privacy.updateConcurrency { copy(maxImageDimensionPx = v) } },
                )
            }

            item {
                SubheadTitle(stringResource(R.string.storage_ai_processing))
                val parsedWorkers = workersText.toIntOrNull()
                val workersWarning = when {
                    parsedWorkers == null || parsedWorkers <= 0 -> stringResource(R.string.storage_positive_int_err)
                    parsedWorkers > 16 -> stringResource(R.string.storage_workers_high_warn)
                    parsedWorkers < 2 -> stringResource(R.string.storage_workers_low_warn)
                    else -> null
                }

                MBrowserTextField(
                    label = stringResource(R.string.storage_parallel_requests),
                    value = workersText,
                    onValueChange = { workersText = it.filter(Char::isDigit) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.storage_workers_rec),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                if (workersWarning != null) {
                    Spacer(Modifier.height(8.dp))
                    StatusBox(
                        title = stringResource(R.string.storage_out_of_range),
                        detail = workersWarning,
                        tone = SemanticTone.WARNING,
                    )
                }

                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.storage_max_retries),
                    value = maxRetriesText,
                    onValueChange = { maxRetriesText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.storage_min_chunk_chars),
                    value = chunkMinText,
                    onValueChange = { chunkMinText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.storage_max_chunk_chars),
                    value = chunkMaxText,
                    onValueChange = { chunkMaxText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    errorText = chunkError,
                )

                val validationErr = stringResource(R.string.storage_ai_validation_err)
                val minLeMaxErr = stringResource(R.string.storage_min_le_max_err)
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.storage_save_ai),
                        onClick = {
                            val w = workersText.toIntOrNull()?.takeIf { it > 0 }
                            val retries = maxRetriesText.toIntOrNull()?.takeIf { it in 0..5 }
                            val minC = chunkMinText.toIntOrNull()?.takeIf { it > 0 }
                            val maxC = chunkMaxText.toIntOrNull()?.takeIf { it > 0 }
                            when {
                                w == null || retries == null -> chunkError = validationErr
                                minC == null || maxC == null -> chunkError = validationErr
                                minC > maxC -> chunkError = minLeMaxErr
                                else -> {
                                    chunkError = null
                                    viewModel.privacy.updateConcurrency {
                                        copy(
                                            maxParallelAiRequests = w,
                                            maxRetries = retries,
                                            textChunkMinChars = minC,
                                            textChunkMaxChars = maxC,
                                        )
                                    }
                                }
                            }
                        },
                    )
                }

                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_use_fallback),
                    checked = cfg.enableFallbackModel,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(enableFallbackModel = v) } },
                )
                MBrowserToggleRow(
                    title = stringResource(R.string.storage_use_decision_gate),
                    checked = cfg.enableDecisionModelOptimization,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(enableDecisionModelOptimization = v) } },
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = stringResource(R.string.storage_reset_limits),
                        onClick = { viewModel.privacy.resetConcurrencyToRecommended() },
                    )
                }
            }
        }
    }

    if (confirmClearCache) {
        MBrowserBottomSheet(
            title = stringResource(R.string.mem_clear_cache_title),
            onDismiss = { confirmClearCache = false },
        ) {
            StatusBox(
                title = stringResource(R.string.storage_clear_cache_q),
                detail = String.format(
                    LocalLocale.current.platformLocale,
                    stringResource(R.string.storage_profile_cache_mb),
                    totalMb,
                ),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.mem_clear_cache_btn),
                    onClick = { viewModel.diagnostics.clearAllCache(); confirmClearCache = false },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { confirmClearCache = false })
            }
        }
    }
}
