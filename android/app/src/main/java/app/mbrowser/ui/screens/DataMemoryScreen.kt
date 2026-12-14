@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

private enum class CleanupAction(val sheetTitle: String, val confirmLabel: String) {
    SITE_CACHE("Очистка кэша", "Очистить кэш"),
    TEMP_FILES("Временные файлы", "Удалить файлы"),
    TAB_SESSIONS("Состояния вкладок", "Удалить лишние"),
    AI_LOG("Журнал ИИ", "Очистить журнал"),
    APP_LOG("Журнал приложения", "Очистить журнал"),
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
                contentDescription = "Обновить замер",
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
                    title = "Данные и память",
                    lead = "Аналитика хранилища, оперативной памяти процессов и вкладок. Значения измеряются при открытии раздела.",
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
                        detail = "${sizeOrDash(report.storageMeasured, sessionBytes)} всего · " +
                            "остаются открытые и недавно закрытые",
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
                        title = "Перевод и распознавание",
                        detail = "Модели перевода и OCR: " +
                            sizeOrDash(report.storageMeasured, report.bytesOf(StorageCategoryId.MODELS)),
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Библиотека",
                        detail = "Загрузки и офлайн-копии: " +
                            sizeOrDash(
                                report.storageMeasured,
                                report.bytesOf(StorageCategoryId.DOWNLOADS) +
                                    report.bytesOf(StorageCategoryId.OFFLINE_PAGES),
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
                "Будут удалены файлы старше часа из каталогов разовых операций: " +
                    "отправка файлов, снимки и файлы для «Поделиться»."
            CleanupAction.TAB_SESSIONS ->
                "Будут удалены состояния вкладок, которых нет среди открытых и недавно закрытых. " +
                    "Открытые вкладки восстановятся как прежде."
            CleanupAction.AI_LOG ->
                "Записи журнала ИИ профиля и сохранённые в них изображения будут удалены. " +
                    "Статистика расхода строится по этим записям."
            CleanupAction.APP_LOG ->
                "Записи журнала приложения будут удалены. Файлы TXT и JSON, сохранённые ранее, останутся."
        }
        MBrowserBottomSheet(title = action.sheetTitle, onDismiss = { pending = null }) {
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
