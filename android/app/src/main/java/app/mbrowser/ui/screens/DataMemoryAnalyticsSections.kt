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
import androidx.compose.ui.unit.dp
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
        "${sharePercentLabel(storageShare(report.appBytes, report.deviceTotalBytes))} от диска"
    } else null
    val diskTotalCaption = if (report.storageMeasured && report.deviceTotalBytes > 0L) {
        "из ${formatFileSizeRu(report.deviceTotalBytes)}"
    } else null
    val processCaption = if (report.memoryMeasured) {
        "процессов: ${1 + memory.engineProcessCount}"
    } else null
    val tabCaption = if (tabs.releasable > 0) "выгрузить: ${tabs.releasable}" else "оптимизировано"

    MBrowserRichMetricGrid(
        items = listOf(
            MetricTileData(
                label = "Занято приложением",
                value = sizeOrDash(report.storageMeasured, report.appBytes),
                caption = diskShareCaption,
                icon = MBrowserIcons.Archive,
            ),
            MetricTileData(
                label = "Свободно на диске",
                value = sizeOrDash(report.storageMeasured && report.deviceTotalBytes > 0L, report.deviceFreeBytes),
                caption = diskTotalCaption,
                icon = MBrowserIcons.Device,
            ),
            MetricTileData(
                label = "Память (PSS)",
                value = sizeOrDash(report.memoryMeasured, memory.appBytes),
                caption = processCaption,
                icon = MBrowserIcons.Speed,
                tone = when {
                    memory.systemLowMemory || (report.memoryMeasured && memory.javaHeapNearLimit) -> SemanticTone.WARNING
                    else -> SemanticTone.NEUTRAL
                },
            ),
            MetricTileData(
                label = "Вкладки в памяти",
                value = "${tabs.live} из ${tabs.total}",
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
            text = measuredAt?.let { "Замер: $it" } ?: "Идёт замер…",
            tone = if (measuredAt != null) SemanticTone.NEUTRAL else SemanticTone.POSITIVE,
        )
        if (report.storageMeasured && reclaimableBytes > 0L) {
            StatusTag(text = "К очистке: ${formatFileSizeRu(reclaimableBytes)}", tone = SemanticTone.POSITIVE)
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
    SubheadTitle("Оперативная память")
    if (memory.systemLowMemory) {
        StatusBox(
            title = "Системе не хватает памяти",
            detail = "Android может закрывать фоновые процессы. Выгрузите фоновые вкладки, чтобы освободить память.",
            tone = SemanticTone.WARNING,
        )
        Spacer(Modifier.height(10.dp))
    } else if (report.memoryMeasured && memory.javaHeapNearLimit) {
        StatusBox(
            title = "Память интерфейса почти исчерпана",
            detail = "Управляемая куча заполнена более чем на 85%. Закройте лишние вкладки или очистите журналы.",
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
                Text("Замер памяти процессов", style = MaterialTheme.typography.titleMedium, color = c.ink)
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
                Text("Процессы (PSS)", style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(text = formatFileSizeRu(memory.appBytes), style = MaterialTheme.typography.labelMedium, color = c.ink)
            }
            MBrowserSegmentedBar(
                segments = listOf(ifaceShare to chartColors[0], engineShare to chartColors[1]),
                height = 10.dp,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendMetricColumn(
                    dotColor = chartColors[0],
                    title = "Интерфейс и ядро",
                    value = "${formatFileSizeRu(memory.interfaceBytes)} · ${sharePercentLabel(ifaceShare)}",
                    detail = "Основной процесс",
                    modifier = Modifier.weight(1f),
                )
                LegendMetricColumn(
                    dotColor = chartColors[1],
                    title = "Движок сайтов",
                    value = "${formatFileSizeRu(memory.engineBytes)} · ${sharePercentLabel(engineShare)}",
                    detail = "Процессов: ${memory.engineProcessCount}",
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            val javaFraction = memory.javaHeapFraction
            val usedJava = formatFileSizeRu(memory.javaUsedBytes)
            val maxJava = formatFileSizeRu(memory.javaMaxBytes)
            MemoryGaugeRow(
                title = "Управляемая куча (Java)",
                valueText = "$usedJava / $maxJava · ${sharePercentLabel(javaFraction)}",
                progress = javaFraction,
                barColor = if (memory.javaHeapNearLimit) c.warning else chartColors[2],
            )
            val nativeBase = memory.appBytes.coerceAtLeast(memory.nativeHeapBytes).coerceAtLeast(1L)
            MemoryGaugeRow(
                title = "Нативная куча (C++ / Rust)",
                valueText = formatFileSizeRu(memory.nativeHeapBytes),
                progress = memoryShare(memory.nativeHeapBytes, nativeBase),
                barColor = chartColors[4],
            )
            val sysUsed = (memory.systemTotalBytes - memory.systemAvailableBytes).coerceAtLeast(0L)
            MemoryGaugeRow(
                title = "Память устройства (RAM)",
                valueText = "Свободно ${formatFileSizeRu(memory.systemAvailableBytes)} из " +
                    formatFileSizeRu(memory.systemTotalBytes),
                progress = memoryShare(sysUsed, memory.systemTotalBytes),
                barColor = if (memory.systemLowMemory) c.warning else chartColors[3],
            )
        }
    }
    Text(
        text = "PSS — доля общей и собственной памяти, которую Android относит к каждому процессу.",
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
    SubheadTitle("Вкладки в памяти")
    AnalyticsCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Активность вкладок", style = MaterialTheme.typography.titleMedium, color = c.ink)
            StatusTag(
                text = "В памяти: ${tabs.live} из ${tabs.total}",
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
            TabLegendChip("Живые", tabs.live, chartColors[0])
            TabLegendChip("Спят", tabs.sleeping, c.inkSecondary)
            TabLegendChip("Закреплены", tabs.pinned, chartColors[1])
            TabLegendChip("Заморожены", tabs.frozen, chartColors[2])
            TabLegendChip("Инкогнито", tabs.incognito, chartColors[4])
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
                Text("Автосон фоновых вкладок", style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(
                    text = "Через $autoSleepMinutes мин без использования",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
            Icon(MBrowserIcons.Next, contentDescription = "Открыть лимиты", tint = c.inkSecondary, modifier = Modifier.size(20.dp))
        }
        MBrowserActionsRow(modifier = Modifier.padding(top = 2.dp, bottom = 0.dp)) {
            MBrowserPrimaryButton(
                label = if (tabs.releasable > 0) "Выгрузить фоновые (${tabs.releasable})" else "Выгрузить фоновые",
                enabled = tabs.releasable > 0,
                onClick = viewModel.diagnostics::releaseBackgroundTabMemory,
            )
            MBrowserSecondaryButton(
                label = "Обновить",
                icon = MBrowserIcons.Refresh,
                onClick = viewModel.diagnostics::refreshDataMemory,
            )
        }
        Text(
            text = if (tabs.releasable > 0) {
                "Выгруженные страницы загрузятся заново при открытии. Активная, закреплённые, замороженные и приватные вкладки остаются."
            } else {
                "Выгружать нечего: активная, закреплённые, замороженные, приватные и уже спящие вкладки защищены."
            },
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
    SubheadTitle("Хранилище")
    AnalyticsCard {
        if (!report.storageMeasured) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Идёт замер хранилища", style = MaterialTheme.typography.titleMedium, color = c.ink)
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
                    Text("Накопитель устройства", style = MaterialTheme.typography.titleMedium, color = c.ink)
                    Text(
                        text = "${formatFileSizeRu(report.deviceFreeBytes)} свободно",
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
                    text = "MBrowser: $appSizeText · Другое: $otherSizeText · Всего: $totalSizeText",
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
                Text("Категории MBrowser", style = MaterialTheme.typography.titleMedium, color = c.ink)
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
                    title = "Можно безопасно освободить ${formatFileSizeRu(reclaimableBytes)}",
                    detail = "Кэш сайтов и устаревшие временные файлы. Закладки, пароли и вкладки сохранятся.",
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
                title = "Данные по профилям",
                subtitle = "Профилей: ${report.profileBytes.size} · вкладки, закладки, история и кэш",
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
                            title = if (profileId == state.activeProfileId) "$profileName (активный)" else profileName,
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
        text = "Считаются данные всех профилей: каталоги данных и кэша приложения.",
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
}
