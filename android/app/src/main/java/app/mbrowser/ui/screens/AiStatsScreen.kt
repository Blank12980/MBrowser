@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AiLogStatusFilter
import app.mbrowser.data.AiLogStatusHelper
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.data.AiStatsPeriod
import app.mbrowser.engine.appStr
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

private const val MS_PER_HOUR = 3_600_000L

private fun filterLogsByPeriod(logs: List<AiRequestTelemetryDto>, period: AiStatsPeriod): List<AiRequestTelemetryDto> {
    val hours = period.hours ?: return logs
    val cutoff = System.currentTimeMillis() - hours * MS_PER_HOUR
    return logs.filter { it.timestampMs >= cutoff }
}

private fun periodLabel(period: AiStatsPeriod): String = when (period) {
    AiStatsPeriod.ALL_TIME -> appStr(R.string.stat_period_all, "All time")
    AiStatsPeriod.LAST_24H -> appStr(R.string.stat_period_24h, "24 hours")
    AiStatsPeriod.LAST_7D -> appStr(R.string.stat_period_7d, "7 days")
    AiStatsPeriod.LAST_30D -> appStr(R.string.stat_period_30d, "30 days")
}

private fun statusFilterLabel(filter: AiLogStatusFilter): String = when (filter) {
    AiLogStatusFilter.ALL -> appStr(R.string.stat_status_all, "All statuses")
    AiLogStatusFilter.OK -> appStr(R.string.common_done, "Done")
    AiLogStatusFilter.ERROR -> appStr(R.string.common_error, "Error")
}

@Composable
fun AiStatsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenLogOptions: () -> Unit,
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var period by remember { mutableStateOf(AiStatsPeriod.ALL_TIME) }
    var statusFilter by remember { mutableStateOf(AiLogStatusFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var confirmClearLogs by remember { mutableStateOf(false) }

    val periods = AiStatsPeriod.entries
    val periodLogs = remember(state.visibleAiLogs, period) { filterLogsByPeriod(state.visibleAiLogs, period) }
    val c = MBrowserColors

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = stringResource(R.string.stat_log_fields_btn),
                onClick = onOpenLogOptions,
            )
        },
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.AI_STATS_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = stringResource(if (tabIndex == 0) R.string.stat_screen_title else R.string.stat_log_screen_title),
                    lead = stringResource(R.string.stat_profile_named, state.activeProfile.name),
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf(
                        stringResource(R.string.stat_tab_summary),
                        stringResource(R.string.stat_tab_log),
                    ),
                    selectedIndex = tabIndex,
                    onSelect = { tabIndex = it },
                )
            }
            item {
                MBrowserSelectField(
                    label = stringResource(R.string.stat_period_label),
                    options = periods,
                    selected = period,
                    optionLabel = ::periodLabel,
                    onSelect = { period = it },
                )
            }

            if (tabIndex == 0) {
                aiStatsSummaryItems(
                    periodLogs = periodLogs,
                    c = c,
                    onOpenLogs = { tabIndex = 1 },
                )
            } else {
                aiStatsLogItems(
                    state = state,
                    viewModel = viewModel,
                    c = c,
                    periodLogs = periodLogs,
                    query = query,
                    onQueryChange = { query = it },
                    statusFilter = statusFilter,
                    onStatusFilterChange = { statusFilter = it },
                    onConfirmClearLogs = { confirmClearLogs = true },
                )
            }
        }
    }

    if (confirmClearLogs) {
        MBrowserBottomSheet(
            title = stringResource(R.string.stat_clear_logs_sheet),
            onDismiss = { confirmClearLogs = false },
        ) {
            StatusBox(
                title = stringResource(R.string.stat_clear_confirm_title),
                detail = stringResource(R.string.stat_clear_confirm_sub, state.activeProfile.name, state.visibleAiLogs.size),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.mem_clear_log_btn),
                    onClick = {
                        viewModel.aiModels.clearAiLogs()
                        confirmClearLogs = false
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { confirmClearLogs = false })
            }
        }
    }
}

private fun filterAiLogRows(
    logs: List<AiRequestTelemetryDto>,
    query: String,
    statusFilter: AiLogStatusFilter,
): List<AiRequestTelemetryDto> {
    val q = query.trim().lowercase()
    return logs.filter { log ->
        val isErr = AiLogStatusHelper.isError(log.status)
        val matchStatus = when (statusFilter) {
            AiLogStatusFilter.OK -> !isErr
            AiLogStatusFilter.ERROR -> isErr
            AiLogStatusFilter.ALL -> true
        }
        val matchQuery = q.isEmpty() ||
            log.feature.lowercase().contains(q) ||
            log.modelName.lowercase().contains(q) ||
            log.provider.lowercase().contains(q) ||
            log.id.lowercase().contains(q)
        matchStatus && matchQuery
    }
}

private fun LazyListScope.aiStatsLogItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    periodLogs: List<AiRequestTelemetryDto>,
    query: String,
    onQueryChange: (String) -> Unit,
    statusFilter: AiLogStatusFilter,
    onStatusFilterChange: (AiLogStatusFilter) -> Unit,
    onConfirmClearLogs: () -> Unit,
) {
    val vis = state.logVisibility
    val timeFmt = SimpleDateFormat("dd.MM · HH:mm", Locale.US)

    item { AiStatsLogFilterCard(query, onQueryChange, statusFilter, onStatusFilterChange) }

    val filtered = filterAiLogRows(periodLogs, query, statusFilter)
    if (filtered.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.History,
                title = stringResource(R.string.stat_no_entries),
                detail = stringResource(R.string.stat_empty_filter_sub),
            )
        }
    } else {
        item {
            androidx.compose.material3.Text(
                stringResource(R.string.stat_found_count, filtered.size),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            Spacer(Modifier.height(4.dp))
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
        items(filtered, key = { it.id }) { log ->
            AiLogEntryRow(
                log = log,
                vis = vis,
                timeFmt = timeFmt,
                onClick = { viewModel.chrome.openAiRequestDetail(log.id) },
            )
        }
    }

    if (state.visibleAiLogs.isNotEmpty()) {
        item {
            MBrowserActionsRow {
                MBrowserDangerButton(label = stringResource(R.string.mem_clear_log_btn), onClick = onConfirmClearLogs)
            }
        }
    }
}

@Composable
private fun AiStatsLogFilterCard(
    query: String,
    onQueryChange: (String) -> Unit,
    statusFilter: AiLogStatusFilter,
    onStatusFilterChange: (AiLogStatusFilter) -> Unit,
) {
    MBrowserTextField(
        label = stringResource(R.string.stat_search_log_label),
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(R.string.stat_search_log_hint),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserSelectField(
        label = stringResource(R.string.stat_status_label),
        options = AiLogStatusFilter.entries,
        selected = statusFilter,
        optionLabel = ::statusFilterLabel,
        onSelect = onStatusFilterChange,
    )
}

@Composable
private fun AiLogEntryRow(
    log: AiRequestTelemetryDto,
    vis: AiLogVisibilityConfig,
    timeFmt: SimpleDateFormat,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val locale = LocalLocale.current.platformLocale
    val isErr = AiLogStatusHelper.isError(log.status)
    val infoParts = listOfNotNull(
        timeFmt.format(Date(log.timestampMs)),
        if (vis.showProviderAndProxy && log.provider.isNotBlank()) log.provider else null,
        if (vis.showModel && log.modelName.isNotBlank()) log.modelName else null,
    ).joinToString(" · ")
    val totalImages = (if (vis.showPromptImages) log.promptImages.size else 0) +
        (if (vis.showResponseImages) log.responseImages.size else 0)
    val metricParts = listOfNotNull(
        if (vis.showTokens && vis.showTotalTokens) stringResource(R.string.stat_tokens_short, log.totalTokens.toInt()) else null,
        if (vis.showCost) String.format(locale, "%.5f $", log.costUsd) else null,
        if (vis.showDuration && log.totalDurationMs > 0) stringResource(R.string.dev_metric_ms_int, log.totalDurationMs) else null,
        if (totalImages > 0) stringResource(R.string.stat_images_short, totalImages) else null,
    ).joinToString(" · ")

    RuleListRow(
        title = log.feature,
        detail = if (metricParts.isNotBlank()) "$infoParts\n$metricParts" else infoParts,
        onClick = onClick,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusTag(
                    text = stringResource(if (isErr) R.string.common_error else R.string.common_done),
                    tone = if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE,
                )
                Icon(
                    imageVector = MBrowserIcons.Next,
                    contentDescription = null,
                    tint = c.inkSecondary,
                    modifier = Modifier.size(21.dp),
                )
            }
        },
    )
}
