@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.TabMemorySummary
import app.mbrowser.data.deviceUsedBytes
import app.mbrowser.data.memoryShare
import app.mbrowser.data.storageShare
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRichMetricGrid
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSegmentedBar
import app.mbrowser.ui.theme.MetricTileData
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun DataMemoryOverviewSection(
    report: DataMemoryReport,
    memory: MemorySnapshot,
    tabs: TabMemorySummary,
    measuredAt: String?,
    reclaimableBytes: Long,
) {
    val diskShareCaption = if (report.storageMeasured && report.deviceTotalBytes > 0L) {
        stringResource(R.string.mem_disk_share, sharePercentLabel(storageShare(report.appBytes, report.deviceTotalBytes)))
    } else null
    val diskTotalCaption = if (report.storageMeasured && report.deviceTotalBytes > 0L) {
        stringResource(R.string.mem_of_total, formatFileSizeRu(report.deviceTotalBytes))
    } else null
    val processCaption = if (report.memoryMeasured) {
        stringResource(R.string.mem_processes_count, 1 + memory.engineProcessCount)
    } else null
    val tabCaption = if (tabs.releasable > 0) {
        stringResource(R.string.mem_releasable_count, tabs.releasable)
    } else stringResource(R.string.mem_optimized)

    MBrowserRichMetricGrid(
        items = listOf(
            MetricTileData(
                label = stringResource(R.string.mem_tile_app_used),
                value = sizeOrDash(report.storageMeasured, report.appBytes),
                caption = diskShareCaption,
                icon = MBrowserIcons.Archive,
            ),
            MetricTileData(
                label = stringResource(R.string.mem_tile_disk_free),
                value = sizeOrDash(report.storageMeasured && report.deviceTotalBytes > 0L, report.deviceFreeBytes),
                caption = diskTotalCaption,
                icon = MBrowserIcons.Device,
            ),
            MetricTileData(
                label = stringResource(R.string.mem_tile_pss),
                value = sizeOrDash(report.memoryMeasured, memory.appBytes),
                caption = processCaption,
                icon = MBrowserIcons.Speed,
                tone = when {
                    memory.systemLowMemory || (report.memoryMeasured && memory.javaHeapNearLimit) -> SemanticTone.WARNING
                    else -> SemanticTone.NEUTRAL
                },
            ),
            MetricTileData(
                label = stringResource(R.string.mem_tile_tabs),
                value = stringResource(R.string.mem_live_of_total, tabs.live, tabs.total),
                caption = tabCaption,
                icon = MBrowserIcons.Tabs,
            ),
        ),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusTag(
            text = measuredAt?.let { stringResource(R.string.mem_measured_at, it) } ?: stringResource(R.string.mem_measuring),
            tone = if (measuredAt != null) SemanticTone.NEUTRAL else SemanticTone.POSITIVE,
        )
        if (report.storageMeasured && reclaimableBytes > 0L) {
            StatusTag(
                text = stringResource(R.string.mem_reclaimable, formatFileSizeRu(reclaimableBytes)),
                tone = SemanticTone.POSITIVE,
            )
        }
    }
}

@Composable
internal fun DataMemoryRamSection(
    report: DataMemoryReport,
    memory: MemorySnapshot,
    chartColors: List<Color>,
) {
    val c = MBrowserColors
    SubheadTitle(stringResource(R.string.mem_ram_section))
    if (memory.systemLowMemory) {
        StatusBox(
            title = stringResource(R.string.mem_low_system_title),
            detail = stringResource(R.string.mem_low_system_sub),
            tone = SemanticTone.WARNING,
        )
        Spacer(Modifier.height(10.dp))
    } else if (report.memoryMeasured && memory.javaHeapNearLimit) {
        StatusBox(
            title = stringResource(R.string.mem_high_heap_title),
            detail = stringResource(R.string.mem_high_heap_sub),
            tone = SemanticTone.WARNING,
        )
        Spacer(Modifier.height(10.dp))
    }

    AnalyticsCard {
        if (!report.memoryMeasured) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.mem_measuring_processes), style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(DATA_NOT_MEASURED, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            }
            MBrowserProgressBar(progress = null, height = 6.dp)
        } else {
            val ifaceShare = memoryShare(memory.interfaceBytes, memory.appBytes)
            val engineShare = memoryShare(memory.engineBytes, memory.appBytes)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.mem_processes_pss), style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(text = formatFileSizeRu(memory.appBytes), style = MaterialTheme.typography.labelMedium, color = c.ink)
            }
            MBrowserSegmentedBar(
                segments = listOf(ifaceShare to chartColors[0], engineShare to chartColors[1]),
                height = 10.dp,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendMetricColumn(
                    dotColor = chartColors[0],
                    title = stringResource(R.string.mem_proc_ui_core),
                    value = "${formatFileSizeRu(memory.interfaceBytes)} · ${sharePercentLabel(ifaceShare)}",
                    detail = stringResource(R.string.mem_proc_main),
                    modifier = Modifier.weight(1f),
                )
                LegendMetricColumn(
                    dotColor = chartColors[1],
                    title = stringResource(R.string.mem_proc_gecko),
                    value = "${formatFileSizeRu(memory.engineBytes)} · ${sharePercentLabel(engineShare)}",
                    detail = stringResource(R.string.mem_proc_engine_count, memory.engineProcessCount),
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            val javaFraction = memory.javaHeapFraction
            val usedJava = formatFileSizeRu(memory.javaUsedBytes)
            val maxJava = formatFileSizeRu(memory.javaMaxBytes)
            MemoryGaugeRow(
                title = stringResource(R.string.mem_proc_java_heap),
                valueText = "$usedJava / $maxJava · ${sharePercentLabel(javaFraction)}",
                progress = javaFraction,
                barColor = if (memory.javaHeapNearLimit) c.warning else chartColors[2],
            )
            val nativeBase = memory.appBytes.coerceAtLeast(memory.nativeHeapBytes).coerceAtLeast(1L)
            MemoryGaugeRow(
                title = stringResource(R.string.mem_proc_native_heap),
                valueText = formatFileSizeRu(memory.nativeHeapBytes),
                progress = memoryShare(memory.nativeHeapBytes, nativeBase),
                barColor = chartColors[4],
            )
            val sysUsed = (memory.systemTotalBytes - memory.systemAvailableBytes).coerceAtLeast(0L)
            MemoryGaugeRow(
                title = stringResource(R.string.mem_device_ram),
                valueText = stringResource(R.string.mem_free_of_prefix, formatFileSizeRu(memory.systemAvailableBytes)) +
                    formatFileSizeRu(memory.systemTotalBytes),
                progress = memoryShare(sysUsed, memory.systemTotalBytes),
                barColor = if (memory.systemLowMemory) c.warning else chartColors[3],
            )
        }
    }
    Text(
        text = stringResource(R.string.mem_pss_footnote),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
internal fun DataMemoryTabsSection(
    state: MBrowserUiState,
    tabs: TabMemorySummary,
    autoSleepMinutes: Int,
    chartColors: List<Color>,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    SubheadTitle(stringResource(R.string.mem_tile_tabs))
    AnalyticsCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.mem_tab_activity), style = MaterialTheme.typography.titleMedium, color = c.ink)
            StatusTag(
                text = stringResource(R.string.mem_tabs_in_mem_count, tabs.live, tabs.total),
                tone = if (tabs.releasable > 0) SemanticTone.NEUTRAL else SemanticTone.POSITIVE,
            )
        }

        val totalTabs = tabs.total.coerceAtLeast(1)
        val pinnedLive = state.tabs.count { !it.sleeping && it.pinned }
        val frozenLive = state.tabs.count { !it.sleeping && !it.pinned && it.frozen }
        val privateLive = state.tabs.count { !it.sleeping && !it.pinned && !it.frozen && it.incognito }
        val regularLive = (tabs.live - pinnedLive - frozenLive - privateLive).coerceAtLeast(0)

        MBrowserSegmentedBar(
            segments = listOf(
                (regularLive.toFloat() / totalTabs) to chartColors[0],
                (pinnedLive.toFloat() / totalTabs) to chartColors[1],
                (frozenLive.toFloat() / totalTabs) to chartColors[2],
                (privateLive.toFloat() / totalTabs) to chartColors[4],
                (tabs.sleeping.toFloat() / totalTabs) to c.divider,
            ),
            height = 9.dp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TabLegendChip(stringResource(R.string.mem_legend_live), tabs.live, chartColors[0])
            TabLegendChip(stringResource(R.string.mem_legend_sleeping), tabs.sleeping, c.inkSecondary)
            TabLegendChip(stringResource(R.string.mem_legend_pinned), tabs.pinned, chartColors[1])
            TabLegendChip(stringResource(R.string.mem_legend_frozen), tabs.frozen, chartColors[2])
            TabLegendChip(stringResource(R.string.common_incognito), tabs.incognito, chartColors[4])
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.mem_autosleep_title), style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(
                    text = stringResource(R.string.mem_autosleep_mins, autoSleepMinutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
            Icon(
                MBrowserIcons.Next,
                contentDescription = stringResource(R.string.mem_open_limits),
                tint = c.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        MBrowserActionsRow(modifier = Modifier.padding(top = 2.dp, bottom = 0.dp)) {
            MBrowserPrimaryButton(
                label = if (tabs.releasable > 0) {
                    stringResource(R.string.mem_unload_bg_count, tabs.releasable)
                } else stringResource(R.string.mem_unload_bg),
                enabled = tabs.releasable > 0,
                onClick = viewModel.diagnostics::releaseBackgroundTabMemory,
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.common_refresh),
                icon = MBrowserIcons.Refresh,
                onClick = viewModel.diagnostics::refreshDataMemory,
            )
        }
        Text(
            text = stringResource(if (tabs.releasable > 0) R.string.mem_unload_hint else R.string.mem_nothing_to_unload),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
}

@Composable
internal fun DataMemoryStorageSection(
    state: MBrowserUiState,
    report: DataMemoryReport,
    reclaimableBytes: Long,
    chartColors: List<Color>,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    SubheadTitle(stringResource(R.string.mem_storage_section))
    AnalyticsCard {
        if (!report.storageMeasured) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.mem_measuring_storage), style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(DATA_NOT_MEASURED, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            }
            MBrowserProgressBar(progress = null, height = 6.dp)
        } else {
            if (report.deviceTotalBytes > 0L) {
                val appDiskShare = storageShare(report.appBytes, report.deviceTotalBytes)
                val otherDiskBytes = (deviceUsedBytes(report) - report.appBytes).coerceAtLeast(0L)
                val otherDiskShare = storageShare(otherDiskBytes, report.deviceTotalBytes)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.mem_device_storage), style = MaterialTheme.typography.titleMedium, color = c.ink)
                    Text(
                        text = stringResource(R.string.mem_storage_free_val, formatFileSizeRu(report.deviceFreeBytes)),
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                }
                MBrowserSegmentedBar(
                    segments = listOf(appDiskShare to chartColors[0], otherDiskShare to c.inkSecondary.copy(alpha = 0.35f)),
                    height = 8.dp,
                )
                val appSizeText = formatFileSizeRu(report.appBytes)
                val otherSizeText = formatFileSizeRu(otherDiskBytes)
                val totalSizeText = formatFileSizeRu(report.deviceTotalBytes)
                Text(
                    text = stringResource(R.string.mem_storage_breakdown, appSizeText, otherSizeText, totalSizeText),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                HorizontalDivider(thickness = 1.dp, color = c.divider)
            }

            val visibleCategories = report.categories.filter { it.bytes > 0L || it.id == StorageCategoryId.OTHER }
            val colorByCategory = visibleCategories.mapIndexed { idx, cat ->
                val color = if (cat.id == StorageCategoryId.OTHER) {
                    chartColors.last()
                } else {
                    chartColors[idx % (chartColors.size - 1)]
                }
                cat.id to color
            }.toMap()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.mem_categories_title), style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(text = formatFileSizeRu(report.appBytes), style = MaterialTheme.typography.labelMedium, color = c.ink)
            }
            MBrowserSegmentedBar(
                segments = visibleCategories.map { cat ->
                    storageShare(cat.bytes, report.appBytes) to (colorByCategory[cat.id] ?: chartColors[0])
                },
                height = 10.dp,
            )
            if (reclaimableBytes > 0L) {
                StatusBox(
                    title = stringResource(R.string.mem_safe_free_title, formatFileSizeRu(reclaimableBytes)),
                    detail = stringResource(R.string.mem_safe_free_sub),
                    tone = SemanticTone.POSITIVE,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                visibleCategories.forEachIndexed { idx, category ->
                    val catColor = colorByCategory[category.id] ?: chartColors[0]
                    val share = storageShare(category.bytes, report.appBytes)
                    val onCategoryClick: (() -> Unit)? = when (category.id) {
                        StorageCategoryId.MODELS -> ({ viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) })
                        StorageCategoryId.DOWNLOADS, StorageCategoryId.OFFLINE_PAGES -> {
                            { viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY) }
                        }
                        StorageCategoryId.SITE_CACHE -> ({ viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) })
                        else -> null
                    }
                    StorageAnalyticsRow(
                        category = category,
                        share = share,
                        dotColor = catColor,
                        showDivider = idx < visibleCategories.lastIndex,
                        onClick = onCategoryClick,
                    )
                }
            }
        }
    }

    if (report.storageMeasured && report.profileBytes.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        MBrowserRuleList {
            MBrowserDisclosure(
                title = stringResource(R.string.mem_per_profile_title),
                subtitle = stringResource(R.string.mem_per_profile_sub, report.profileBytes.size),
            ) {
                val totalProfileSum = report.profileBytes.values.sum().coerceAtLeast(1L)
                val sortedProfiles = report.profileBytes.entries.sortedByDescending { it.value }
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    sortedProfiles.forEach { (profileId, bytes) ->
                        val profileName = state.profiles.firstOrNull { it.id == profileId }?.name ?: profileId
                        val share = storageShare(bytes, totalProfileSum)
                        MemoryGaugeRow(
                            title = if (profileId == state.activeProfileId) {
                                stringResource(R.string.mem_profile_active_suffix, profileName)
                            } else profileName,
                            valueText = "${formatFileSizeRu(bytes)} · ${sharePercentLabel(share)}",
                            progress = share,
                            barColor = if (profileId == state.activeProfileId) chartColors[0] else chartColors[1],
                        )
                    }
                }
            }
        }
    }
    Text(
        text = stringResource(R.string.mem_storage_footnote),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
}
