@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AiLogStatusHelper
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.engine.appStr
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

internal fun LazyListScope.aiStatsSummaryItems(
    periodLogs: List<AiRequestTelemetryDto>,
    c: MBrowserExtendedColors,
    onOpenLogs: () -> Unit,
) {
    item { AiStatsSummaryGridCard(periodLogs = periodLogs) }

    if (periodLogs.isNotEmpty()) {
        val localCache = appStr(R.string.stat_local_cache, "Local cache")
        aiStatsGroupedRows(
            "f",
            appStr(R.string.stat_by_features, "By feature"),
            periodLogs.groupBy { it.feature },
            c,
        )
        aiStatsGroupedRows(
            "p",
            appStr(R.string.stat_by_providers, "By provider"),
            periodLogs.groupBy { it.provider.ifBlank { localCache } },
            c,
        )
        aiStatsGroupedRows(
            "m",
            appStr(R.string.stat_by_models, "By model"),
            periodLogs.groupBy { it.modelName.ifBlank { localCache } },
            c,
        )
    }

    item {
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.stat_open_log),
                icon = MBrowserIcons.History,
                onClick = onOpenLogs,
            )
        }
    }
}

private fun LazyListScope.aiStatsGroupedRows(
    prefix: String,
    heading: String,
    groups: Map<String, List<AiRequestTelemetryDto>>,
    c: MBrowserExtendedColors,
) {
    val locale = Locale.getDefault()
    item {
        SubheadTitle(heading)
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
    items(groups.entries.toList(), key = { "$prefix-${it.key}" }) { (title, list) ->
        RuleListRow(
            title = title,
            detail = stringResource(R.string.stat_requests_count, list.size),
            showChevron = false,
            trailing = { StatusTag(String.format(locale, "%.5f $", list.sumOf { it.costUsd })) },
        )
    }
}

@Composable
internal fun AiStatsSummaryGridCard(periodLogs: List<AiRequestTelemetryDto>) {
    val c = MBrowserColors
    val locale = LocalLocale.current.platformLocale
    val totalCost = periodLogs.sumOf { it.costUsd }
    val totalSavings = periodLogs.sumOf { it.decisionSavingsUsd }
    val totalTokens = periodLogs.sumOf { it.totalTokens }
    val inTokens = periodLogs.sumOf { it.inputTokens }
    val cachedTokens = periodLogs.sumOf { it.cachedTokens }
    val outTokens = periodLogs.sumOf { it.outputTokens }
    val ttftList = periodLogs.filter { it.ttftMs > 0 }
    val avgTtft = if (ttftList.isEmpty()) null else ttftList.sumOf { it.ttftMs } / ttftList.size
    val tpsList = periodLogs.filter { it.tokensPerSec > 0 }
    val avgTps = if (tpsList.isEmpty()) null else tpsList.sumOf { it.tokensPerSec } / tpsList.size
    val durList = periodLogs.filter { it.totalDurationMs > 0 }
    val avgDur = if (durList.isEmpty()) null else durList.sumOf { it.totalDurationMs } / durList.size
    val errCount = periodLogs.count { AiLogStatusHelper.isError(it.status) }
    val cacheHitCount = periodLogs.count { AiLogStatusHelper.isCached(it.status) }
    val okCount = (periodLogs.size - errCount - cacheHitCount).coerceAtLeast(0)
    val hasAny = periodLogs.isNotEmpty()
    val tokPerSecFmt = stringResource(R.string.stat_tok_per_sec)

    MBrowserMetricGrid(
        labelFirst = true,
        items = listOf(
            stringResource(R.string.stat_requests_col) to "${periodLogs.size}",
            stringResource(R.string.stat_completed_col) to "$okCount",
            stringResource(R.string.stat_errors_col) to "$errCount",
            stringResource(R.string.stat_from_cache_col) to "$cacheHitCount",
            stringResource(R.string.stat_cost) to if (hasAny) String.format(locale, "%.4f $", totalCost) else "—",
            stringResource(R.string.stat_savings) to if (hasAny) String.format(locale, "%.4f $", totalSavings) else "—",
            stringResource(R.string.stat_input_tokens) to if (hasAny) "$inTokens" else "—",
            stringResource(R.string.stat_cached_tokens) to if (hasAny) "$cachedTokens" else "—",
            stringResource(R.string.stat_output_tokens) to if (hasAny) "$outTokens" else "—",
            stringResource(R.string.stat_total_tokens) to if (hasAny) "$totalTokens" else "—",
            stringResource(R.string.stat_avg_ttft) to (avgTtft?.let { stringResource(R.string.dev_metric_ms_int, it) } ?: "—"),
            stringResource(R.string.stat_avg_speed) to (avgTps?.let { String.format(locale, tokPerSecFmt, it) } ?: "—"),
            stringResource(R.string.stat_avg_total_time) to (
                avgDur?.let { stringResource(R.string.dev_metric_ms_int, it) } ?: "—"
                ),
        ),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = stringResource(R.string.stat_totals_footnote),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
    )
}

@Composable
fun AiLogOptionsSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility

    MBrowserBottomSheet(
        title = stringResource(R.string.stat_options_sheet_title),
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.stat_options_lead),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.stat_all_fields),
                onClick = { viewModel.aiModels.updateLogVisibility { AiLogVisibilityConfig.allFields() } },
            )
            MBrowserTextButton(
                label = stringResource(R.string.stat_metrics_only),
                onClick = { viewModel.aiModels.updateLogVisibility { AiLogVisibilityConfig.metricsOnly() } },
            )
        }

        SubheadTitle(stringResource(R.string.stat_req_info_section))
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow(stringResource(R.string.ai_provider_label), checked = vis.showProviderAndProxy) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProviderAndProxy = v) }
        }
        MBrowserToggleRow(stringResource(R.string.ag_model_label), checked = vis.showModel) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showModel = v) }
        }
        MBrowserToggleRow(stringResource(R.string.loader_route), checked = vis.showProxy) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProxy = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_cost), checked = vis.showCost) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCost = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_savings), checked = vis.showSavings) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showSavings = v) }
        }

        SubheadTitle(stringResource(R.string.stat_tokens_section))
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow(stringResource(R.string.stat_token_block), checked = vis.showTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTokens = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_input_tokens), checked = vis.showInputTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showInputTokens = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_cached_tokens_row), checked = vis.showCachedTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCachedTokens = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_output_tokens), checked = vis.showOutputTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showOutputTokens = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_all_tokens_row), checked = vis.showTotalTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTotalTokens = v) }
        }

        SubheadTitle(stringResource(R.string.stat_timing_section))
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow(stringResource(R.string.stat_ttft_row), checked = vis.showTtftAndSpeed) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTtftAndSpeed = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_total_duration), checked = vis.showDuration) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showDuration = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_stage_timings), checked = vis.showStageTimings) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showStageTimings = v) }
        }

        SubheadTitle(stringResource(R.string.stat_payload_section))
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow(stringResource(R.string.stat_prompt_blocks), checked = vis.showPromptTextBlocks) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showPromptTextBlocks = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_prompt_images_row), checked = vis.showPromptImages) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showPromptImages = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_provided_tools), checked = vis.showProvidedTools) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProvidedTools = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_model_response), checked = vis.showResponse) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showResponse = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_resp_images_row), checked = vis.showResponseImages) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showResponseImages = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_provider_reasoning), checked = vis.showReasoning) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showReasoning = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_called_tools), checked = vis.showCalledTools) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCalledTools = v) }
        }
        MBrowserToggleRow(stringResource(R.string.stat_tool_descriptions), checked = vis.showToolDescriptions) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showToolDescriptions = v) }
        }
        MBrowserToggleRow(
            title = stringResource(R.string.stat_error_message_row),
            checked = vis.showErrorMessages,
            showBottomDivider = false,
        ) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showErrorMessages = v) }
        }
    }
}
