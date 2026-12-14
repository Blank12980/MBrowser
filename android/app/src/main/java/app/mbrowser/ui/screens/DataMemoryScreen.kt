@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.aiLogImageBytes
import app.mbrowser.data.reclaimableStorageBytes
import app.mbrowser.data.summarizeTabs
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.analyticsChartColors
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.DateFormat
import java.util.Date

private enum class CleanupAction(
    @StringRes val sheetTitleRes: Int,
    @StringRes val confirmLabelRes: Int,
    @StringRes val detailRes: Int,
) {
    SITE_CACHE(R.string.mem_clear_cache_title, R.string.mem_clear_cache_btn, R.string.mem_confirm_cache_detail),
    TEMP_FILES(R.string.mem_temp_files_title, R.string.mem_delete_files_btn, R.string.mem_confirm_temp_detail),
    TAB_SESSIONS(R.string.mem_tab_states_title, R.string.mem_delete_stale_btn, R.string.mem_confirm_states_detail),
    AI_LOG(R.string.mem_ai_log_title, R.string.mem_clear_log_btn, R.string.mem_confirm_ai_log_detail),
    APP_LOG(R.string.mem_app_log_title, R.string.mem_clear_log_btn, R.string.mem_confirm_app_log_detail),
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
        } else null
    }
    val autoSleepMinutes = state.concurrencySettings.autoSleepTabsMinutes.coerceAtLeast(1)
    val reclaimableBytes = remember(report) { reclaimableStorageBytes(report) }

    LaunchedEffect(Unit) { viewModel.diagnostics.refreshDataMemory() }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Refresh,
                contentDescription = stringResource(R.string.mem_refresh_stats_desc),
                onClick = viewModel.diagnostics::refreshDataMemory,
            )
        },
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.DATA_MEMORY_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 32.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = stringResource(R.string.screen_data_memory),
                    lead = stringResource(R.string.mem_lead),
                )
            }
            item {
                DataMemoryOverviewSection(
                    report = report,
                    memory = memory,
                    tabs = tabs,
                    measuredAt = measuredAt,
                    reclaimableBytes = reclaimableBytes,
                )
            }
            item {
                DataMemoryRamSection(report = report, memory = memory, chartColors = chartColors)
            }
            item {
                DataMemoryTabsSection(
                    state = state,
                    tabs = tabs,
                    autoSleepMinutes = autoSleepMinutes,
                    chartColors = chartColors,
                    viewModel = viewModel,
                )
            }
            item {
                DataMemoryStorageSection(
                    state = state,
                    report = report,
                    reclaimableBytes = reclaimableBytes,
                    chartColors = chartColors,
                    viewModel = viewModel,
                )
            }
            item {
                SubheadTitle(stringResource(R.string.mem_cleanup_section))
                val cacheBytes = report.bytesOf(StorageCategoryId.SITE_CACHE)
                val tempBytes = report.bytesOf(StorageCategoryId.TEMP_FILES)
                val sessionBytes = report.bytesOf(StorageCategoryId.TAB_SESSIONS)
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.mem_site_cache_title),
                        detail = stringResource(R.string.mem_site_cache_sub, sizeOrDash(report.storageMeasured, cacheBytes)),
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_clear),
                                onClick = { pending = CleanupAction.SITE_CACHE },
                            )
                        },
                    )
                    RuleListRow(
                        title = stringResource(R.string.mem_temp_files_title),
                        detail = stringResource(R.string.mem_temp_files_sub, sizeOrDash(report.storageMeasured, tempBytes)),
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_delete),
                                enabled = !report.storageMeasured || tempBytes > 0L,
                                onClick = { pending = CleanupAction.TEMP_FILES },
                            )
                        },
                    )
                    RuleListRow(
                        title = stringResource(R.string.mem_stale_states_title),
                        detail = stringResource(
                            R.string.mem_stale_states_sub_prefix,
                            sizeOrDash(report.storageMeasured, sessionBytes),
                        ) + stringResource(R.string.mem_stale_states_sub_tail),
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_delete),
                                enabled = !report.storageMeasured || sessionBytes > 0L,
                                onClick = { pending = CleanupAction.TAB_SESSIONS },
                            )
                        },
                    )
                    RuleListRow(
                        title = stringResource(R.string.mem_ai_log_title),
                        detail = stringResource(R.string.mem_ai_log_sub, state.aiLogs.size, formatFileSizeRu(aiImageBytes)),
                        showChevron = false,
                        trailing = {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_clear),
                                enabled = state.aiLogs.isNotEmpty(),
                                onClick = { pending = CleanupAction.AI_LOG },
                            )
                        },
                    )
                    RuleListRow(
                        title = stringResource(R.string.mem_app_log_title),
                        detail = stringResource(R.string.mem_app_log_sub, appLogs.size),
                        showChevron = false,
                        showBottomDivider = false,
                        trailing = {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_clear),
                                enabled = appLogs.isNotEmpty(),
                                onClick = { pending = CleanupAction.APP_LOG },
                            )
                        },
                    )
                }
            }
            item {
                SubheadTitle(stringResource(R.string.mem_related_section))
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.screen_storage),
                        detail = stringResource(R.string.settings_storage_sub),
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_translation_settings),
                        detail = stringResource(R.string.mem_models_ocr_prefix) +
                            sizeOrDash(report.storageMeasured, report.bytesOf(StorageCategoryId.MODELS)),
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_library),
                        detail = stringResource(R.string.mem_downloads_offline_prefix) +
                            sizeOrDash(
                                report.storageMeasured,
                                report.bytesOf(StorageCategoryId.DOWNLOADS) +
                                    report.bytesOf(StorageCategoryId.OFFLINE_PAGES),
                            ),
                        leadingIcon = MBrowserIcons.Book,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.mem_ai_stats_title),
                        detail = stringResource(R.string.mem_ai_stats_sub, state.aiLogs.size),
                        leadingIcon = MBrowserIcons.History,
                        showBottomDivider = false,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                    )
                }
            }
        }
    }

    pending?.let { action ->
        MBrowserBottomSheet(title = stringResource(action.sheetTitleRes), onDismiss = { pending = null }) {
            StatusBox(
                title = stringResource(R.string.common_irreversible_action),
                detail = stringResource(action.detailRes),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(action.confirmLabelRes),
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
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { pending = null })
            }
        }
    }
}
