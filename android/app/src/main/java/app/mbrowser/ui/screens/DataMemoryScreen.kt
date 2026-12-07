@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.StorageCategory
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.aiLogImageBytes
import app.mbrowser.data.deviceUsedBytes
import app.mbrowser.data.memoryShare
import app.mbrowser.data.reclaimableStorageBytes
import app.mbrowser.data.storageShare
import app.mbrowser.data.summarizeTabs
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRichMetricGrid
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSegmentedBar
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MetricTileData
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.analyticsChartColors
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** Очистки, которые нельзя отменить, поэтому перед выполнением нужно подтверждение. */
private enum class CleanupAction(val sheetTitle: String, val confirmLabel: String) {
    SITE_CACHE("Очистка кэша", "Очистить кэш"),
    TEMP_FILES("Временные файлы", "Удалить файлы"),
    TAB_SESSIONS("Состояния вкладок", "Удалить лишние"),
    AI_LOG("Журнал ИИ", "Очистить журнал"),
    APP_LOG("Журнал приложения", "Очистить журнал"),
}

private const val NOT_MEASURED = "—"

private fun sizeOrDash(measured: Boolean, bytes: Long): String =
    if (measured) formatFileSizeRu(bytes) else NOT_MEASURED

private fun sharePercentLabel(share: Float): String {
    val pct = (share * 100f).roundToInt()
    return when {
        share <= 0f -> "0%"
        pct == 0 -> "<1%"
        else -> "$pct%"
    }
}

@Composable
fun DataMemoryScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val chartColors = remember(c) { analyticsChartColors(c) }
    val report = state.dataMemory
    val memory = report.memory
    val tabs = remember(state.tabs, state.activeTabId) { summarizeTabs(state.tabs, state.activeTabId) }
    val aiImageBytes = remember(state.aiLogs) { aiLogImageBytes(state.aiLogs) }
    val appLogs by viewModel.appLogs.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<CleanupAction?>(null) }
    val measuredAt = remember(report.memoryMeasuredAtMs) {
        if (report.memoryMeasuredAtMs > 0L) {
            DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(report.memoryMeasuredAtMs))
        } else {
            null
        }
    }
    val autoSleepMinutes = state.concurrencySettings.autoSleepTabsMinutes.coerceAtLeast(1)
    val reclaimableBytes = remember(report) { reclaimableStorageBytes(report) }

    // Замер при каждом входе в раздел, в том числе при возврате назад.
    LaunchedEffect(Unit) { viewModel.diagnostics.refreshDataMemory() }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Refresh,
                contentDescription = "Обновить замер",
                onClick = viewModel.diagnostics::refreshDataMemory,
            )
        },
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 32.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Данные и память",
                    lead = "Аналитика хранилища, оперативной памяти процессов и вкладок. Значения измеряются при открытии раздела.",
                )
            }

            item {
                val diskShareCaption = if (report.storageMeasured && report.deviceTotalBytes > 0L) {
                    "${sharePercentLabel(storageShare(report.appBytes, report.deviceTotalBytes))} от диска"
                } else null
                val diskTotalCaption = if (report.storageMeasured && report.deviceTotalBytes > 0L) {
                    "из ${formatFileSizeRu(report.deviceTotalBytes)}"
                } else null
                val processCaption = if (report.memoryMeasured) {
                    "процессов: ${1 + memory.engineProcessCount}"
                } else null
                val tabCaption = if (tabs.releasable > 0) {
                    "выгрузить: ${tabs.releasable}"
                } else {
                    "оптимизировано"
                }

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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusTag(
                        text = measuredAt?.let { "Замер: $it" } ?: "Идёт замер…",
                        tone = if (measuredAt != null) SemanticTone.NEUTRAL else SemanticTone.POSITIVE,
                    )
                    if (report.storageMeasured && reclaimableBytes > 0L) {
                        StatusTag(
                            text = "К очистке: ${formatFileSizeRu(reclaimableBytes)}",
                            tone = SemanticTone.POSITIVE,
                        )
                    }
                }
            }

            // Section 1: RAM & Process Analytics
            item {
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
                            Text(NOT_MEASURED, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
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
                            Text(
                                text = formatFileSizeRu(memory.appBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                            )
                        }
                        MBrowserSegmentedBar(
                            segments = listOf(
                                ifaceShare to chartColors[0],
                                engineShare to chartColors[1],
                            ),
                            height = 10.dp,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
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
                        val nativeShare = memoryShare(memory.nativeHeapBytes, nativeBase)
                        MemoryGaugeRow(
                            title = "Нативная куча (C++ / Rust)",
                            valueText = formatFileSizeRu(memory.nativeHeapBytes),
                            progress = nativeShare,
                            barColor = chartColors[4],
                        )

                        val sysUsed = (memory.systemTotalBytes - memory.systemAvailableBytes).coerceAtLeast(0L)
                        val sysUsedShare = memoryShare(sysUsed, memory.systemTotalBytes)
                        MemoryGaugeRow(
                            title = "Память устройства (RAM)",
                            valueText = "Свободно ${formatFileSizeRu(memory.systemAvailableBytes)} из " +
                                formatFileSizeRu(memory.systemTotalBytes),
                            progress = sysUsedShare,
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

            // Section 2: Tab Memory Analytics
            item {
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
                        Icon(
                            imageVector = MBrowserIcons.Next,
                            contentDescription = "Открыть лимиты",
                            tint = c.inkSecondary,
                            modifier = Modifier.size(20.dp),
                        )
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

            // Section 3: Storage Breakdown Analytics
            item {
                SubheadTitle("Хранилище")
                AnalyticsCard {
                    if (!report.storageMeasured) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Идёт замер хранилища", style = MaterialTheme.typography.titleMedium, color = c.ink)
                            Text(NOT_MEASURED, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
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
                                segments = listOf(
                                    appDiskShare to chartColors[0],
                                    otherDiskShare to c.inkSecondary.copy(alpha = 0.35f),
                                ),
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
                            Text(
                                text = formatFileSizeRu(report.appBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                            )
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

            // Section 4: Cleanup Actions
            item {
                SubheadTitle("Очистка")
                val cacheBytes = report.bytesOf(StorageCategoryId.SITE_CACHE)
                val tempBytes = report.bytesOf(StorageCategoryId.TEMP_FILES)
                val sessionBytes = report.bytesOf(StorageCategoryId.TAB_SESSIONS)
                MBrowserRuleList {
                    RuleListRow(
                        title = "Кэш сайтов и страниц",
                        detail = "${sizeOrDash(report.storageMeasured, cacheBytes)} · вход на сайты сохраняется",
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(label = "Очистить", onClick = { pending = CleanupAction.SITE_CACHE })
                        },
                    )
                    RuleListRow(
                        title = "Временные файлы",
                        detail = "${sizeOrDash(report.storageMeasured, tempBytes)} · удаляются файлы старше часа",
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = "Удалить",
                                enabled = !report.storageMeasured || tempBytes > 0L,
                                onClick = { pending = CleanupAction.TEMP_FILES },
                            )
                        },
                    )
                    RuleListRow(
                        title = "Лишние состояния вкладок",
                        detail = "${sizeOrDash(report.storageMeasured, sessionBytes)} всего · остаются открытые и недавно закрытые",
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = "Удалить",
                                enabled = !report.storageMeasured || sessionBytes > 0L,
                                onClick = { pending = CleanupAction.TAB_SESSIONS },
                            )
                        },
                    )
                    RuleListRow(
                        title = "Журнал ИИ",
                        detail = "Записей: ${state.aiLogs.size} · изображения ${formatFileSizeRu(aiImageBytes)}",
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = "Очистить",
                                enabled = state.aiLogs.isNotEmpty(),
                                onClick = { pending = CleanupAction.AI_LOG },
                            )
                        },
                    )
                    RuleListRow(
                        title = "Журнал приложения",
                        detail = "Записей: ${appLogs.size}",
                        showChevron = false,
                        showBottomDivider = false,
                        trailing = {
                            MBrowserTextButton(
                                label = "Очистить",
                                enabled = appLogs.isNotEmpty(),
                                onClick = { pending = CleanupAction.APP_LOG },
                            )
                        },
                    )
                }
            }

            // Section 5: Related Screens
            item {
                SubheadTitle("Связанные разделы")
                MBrowserRuleList {
                    RuleListRow(
                        title = "Лимиты и потоки",
                        detail = "Пределы кэша, сжатие и параллельные запросы",
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) },
                    )
                    RuleListRow(
                        title = "Перевод страниц",
                        detail = "Модели перевода и OCR: ${sizeOrDash(report.storageMeasured, report.bytesOf(StorageCategoryId.MODELS))}",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Библиотека",
                        detail = "Загрузки и офлайн-копии: " +
                            sizeOrDash(
                                report.storageMeasured,
                                report.bytesOf(StorageCategoryId.DOWNLOADS) + report.bytesOf(StorageCategoryId.OFFLINE_PAGES),
                            ),
                        leadingIcon = MBrowserIcons.Book,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY) },
                    )
                    RuleListRow(
                        title = "Статистика и журнал ИИ",
                        detail = "Запросов в профиле: ${state.aiLogs.size}",
                        leadingIcon = MBrowserIcons.History,
                        showBottomDivider = false,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                    )
                }
            }
        }
    }

    pending?.let { action ->
        val detail = when (action) {
            CleanupAction.SITE_CACHE ->
                "Будут удалены кэш сайтов, кэш переводов и кэш страниц движка. Cookie, вход на сайты, закладки и загрузки останутся."
            CleanupAction.TEMP_FILES ->
                "Будут удалены файлы старше часа из каталогов разовых операций: отправка файлов, снимки и файлы для «Поделиться»."
            CleanupAction.TAB_SESSIONS ->
                "Будут удалены состояния вкладок, которых нет среди открытых и недавно закрытых. Открытые вкладки восстановятся как прежде."
            CleanupAction.AI_LOG ->
                "Записи журнала ИИ профиля и сохранённые в них изображения будут удалены. Статистика расхода строится по этим записям."
            CleanupAction.APP_LOG ->
                "Записи журнала приложения будут удалены. Файлы TXT и JSON, сохранённые ранее, останутся."
        }
        MBrowserBottomSheet(
            title = action.sheetTitle,
            onDismiss = { pending = null },
        ) {
            StatusBox(title = "Действие нельзя отменить", detail = detail, tone = SemanticTone.WARNING)
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = action.confirmLabel,
                    onClick = {
                        when (action) {
                            CleanupAction.SITE_CACHE -> viewModel.diagnostics.clearAllCache()
                            CleanupAction.TEMP_FILES -> viewModel.diagnostics.clearTemporaryFiles()
                            CleanupAction.TAB_SESSIONS -> viewModel.diagnostics.removeStaleTabSessionStates()
                            CleanupAction.AI_LOG -> viewModel.aiModels.clearAiLogs()
                            CleanupAction.APP_LOG -> viewModel.diagnostics.clearAppLogs()
                        }
                        pending = null
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = { pending = null })
            }
        }
    }
}

@Composable
private fun AnalyticsCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun LegendMetricColumn(
    dotColor: Color,
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MemoryGaugeRow(
    title: String,
    valueText: String,
    progress: Float,
    barColor: Color,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = c.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MBrowserProgressBar(
            progress = progress,
            height = 6.dp,
            color = barColor,
        )
    }
}

@Composable
private fun TabLegendChip(
    label: String,
    count: Int,
    dotColor: Color,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(c.surfaceQuiet)
            .border(0.75.dp, c.divider, shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Text(
            text = "$label: $count",
            style = MaterialTheme.typography.labelMedium,
            color = c.ink,
            maxLines = 1,
        )
    }
}

@Composable
private fun StorageAnalyticsRow(
    category: StorageCategory,
    share: Float,
    dotColor: Color,
    showDivider: Boolean,
    onClick: (() -> Unit)?,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .padding(vertical = 8.dp, horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = category.id.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${formatFileSizeRu(category.bytes)} · ${sharePercentLabel(share)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                    maxLines = 1,
                )
                if (onClick != null) {
                    Icon(
                        imageVector = MBrowserIcons.Next,
                        contentDescription = null,
                        tint = c.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            MBrowserProgressBar(
                progress = share,
                height = 4.dp,
                color = dotColor,
            )
            Text(
                text = category.id.detail,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
    }
}
