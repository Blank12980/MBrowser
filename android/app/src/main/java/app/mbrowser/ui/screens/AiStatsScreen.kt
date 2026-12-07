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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AiLogVisibilityConfig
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
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HOURS_24 = 24L
private const val HOURS_7_DAYS = 168L
private const val HOURS_30_DAYS = 720L
private const val MS_PER_HOUR = 3_600_000L

private fun filterLogsByPeriod(logs: List<AiRequestTelemetryDto>, period: String): List<AiRequestTelemetryDto> {
    if (period == "Всё время") return logs
    val hours = when (period) {
        "24 часа" -> HOURS_24
        "7 дней" -> HOURS_7_DAYS
        "30 дней" -> HOURS_30_DAYS
        else -> return logs
    }
    val cutoff = System.currentTimeMillis() - hours * MS_PER_HOUR
    return logs.filter { it.timestampMs >= cutoff }
}

@Composable
fun AiStatsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenLogOptions: () -> Unit,
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var period by remember { mutableStateOf("Всё время") }
    var statusFilter by remember { mutableStateOf("Все статусы") }
    var query by remember { mutableStateOf("") }
    var confirmClearLogs by remember { mutableStateOf(false) }

    val periods = listOf("Всё время", "24 часа", "7 дней", "30 дней")
    val periodLogs = remember(state.aiLogs, period) { filterLogsByPeriod(state.aiLogs, period) }
    val c = MBrowserColors

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = "Поля журнала",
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
                    title = if (tabIndex == 0) "Статистика ИИ" else "Журнал запросов ИИ",
                    lead = "Профиль «${state.activeProfile.name}»",
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf("Сводка", "Журнал запросов"),
                    selectedIndex = tabIndex,
                    onSelect = { tabIndex = it },
                )
            }
            item {
                MBrowserSelectField(
                    label = "Период",
                    options = periods,
                    selected = period,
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
            title = "Очистка логов",
            onDismiss = { confirmClearLogs = false },
        ) {
            StatusBox(
                title = "Очистить журнал ИИ?",
                detail = "Будут удалены записи профиля «${state.activeProfile.name}». Записей: ${state.aiLogs.size}.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Очистить журнал",
                    onClick = {
                        viewModel.aiModels.clearAiLogs()
                        confirmClearLogs = false
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = { confirmClearLogs = false })
            }
        }
    }
}

private fun LazyListScope.aiStatsSummaryItems(
    periodLogs: List<AiRequestTelemetryDto>,
    c: MBrowserExtendedColors,
    onOpenLogs: () -> Unit,
) {
    item { AiStatsSummaryGridCard(periodLogs = periodLogs) }

    if (periodLogs.isNotEmpty()) {
        aiStatsGroupedRows("f", "По функциям", periodLogs.groupBy { it.feature }, c)
        aiStatsGroupedRows("p", "По провайдерам", periodLogs.groupBy { it.provider.ifBlank { "Локальный кэш" } }, c)
        aiStatsGroupedRows("m", "По моделям", periodLogs.groupBy { it.modelName.ifBlank { "Локальный кэш" } }, c)
    }

    item {
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Открыть журнал",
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
    val ruLocale = Locale.forLanguageTag("ru")
    item {
        SubheadTitle(heading)
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
    items(groups.entries.toList(), key = { "$prefix-${it.key}" }) { (title, list) ->
        RuleListRow(
            title = title,
            detail = "Запросов: ${list.size}",
            showChevron = false,
            trailing = { StatusTag(String.format(ruLocale, "%.5f $", list.sumOf { it.costUsd })) },
        )
    }
}

@Composable
private fun AiStatsSummaryGridCard(periodLogs: List<AiRequestTelemetryDto>) {
    val c = MBrowserColors
    val ruLocale = Locale.forLanguageTag("ru")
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
    val errCount = periodLogs.count { it.status.equals("error", true) || it.status == "Ошибка" }
    val cacheHitCount = periodLogs.count { it.status.equals("cached", true) || it.status == "Из кэша" }
    val okCount = (periodLogs.size - errCount - cacheHitCount).coerceAtLeast(0)
    val hasAny = periodLogs.isNotEmpty()

    MBrowserMetricGrid(
        labelFirst = true,
        items = listOf(
            "Запросов" to "${periodLogs.size}",
            "Завершено" to "$okCount",
            "Ошибок" to "$errCount",
            "Из локального кэша" to "$cacheHitCount",
            "Расход" to if (hasAny) String.format(ruLocale, "%.4f $", totalCost) else "—",
            "Экономия" to if (hasAny) String.format(ruLocale, "%.4f $", totalSavings) else "—",
            "Входные токены" to if (hasAny) "$inTokens" else "—",
            "Из них из кэша" to if (hasAny) "$cachedTokens" else "—",
            "Выходные токены" to if (hasAny) "$outTokens" else "—",
            "Всего токенов" to if (hasAny) "$totalTokens" else "—",
            "Средний TTFT" to (avgTtft?.let { "$it мс" } ?: "—"),
            "Средняя скорость" to (avgTps?.let { String.format(ruLocale, "%.1f ток/с", it) } ?: "—"),
            "Среднее полное время" to (avgDur?.let { "$it мс" } ?: "—"),
        ),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "Суммы и средние рассчитаны по доступным измерениям. Расход включает оценки.",
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
    )
}

private fun filterAiLogRows(
    logs: List<AiRequestTelemetryDto>,
    query: String,
    statusFilter: String,
): List<AiRequestTelemetryDto> {
    val q = query.trim().lowercase()
    return logs.filter { log ->
        val isErr = log.status.equals("error", true) || log.status == "Ошибка"
        val matchStatus = when (statusFilter) {
            "Готово" -> !isErr
            "Ошибка" -> isErr
            else -> true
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
    statusFilter: String,
    onStatusFilterChange: (String) -> Unit,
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
                title = "Записей нет",
                detail = "Измените фильтр или запустите перевод либо ассистента.",
            )
        }
    } else {
        item {
            Text("Найдено: ${filtered.size}", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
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

    if (state.aiLogs.isNotEmpty()) {
        item {
            MBrowserActionsRow {
                MBrowserDangerButton(label = "Очистить журнал", onClick = onConfirmClearLogs)
            }
        }
    }
}

@Composable
private fun AiStatsLogFilterCard(
    query: String,
    onQueryChange: (String) -> Unit,
    statusFilter: String,
    onStatusFilterChange: (String) -> Unit,
) {
    MBrowserTextField(
        label = "Поиск по журналу",
        value = query,
        onValueChange = onQueryChange,
        placeholder = "Операция, модель, провайдер, ID",
    )
    Spacer(Modifier.height(10.dp))
    MBrowserSelectField(
        label = "Статус",
        options = listOf("Все статусы", "Готово", "Ошибка"),
        selected = statusFilter,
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
    val ruLocale = Locale.forLanguageTag("ru")
    val isErr = log.status.equals("error", true) || log.status == "Ошибка"
    val infoParts = listOfNotNull(
        timeFmt.format(Date(log.timestampMs)),
        if (vis.showProviderAndProxy && log.provider.isNotBlank()) log.provider else null,
        if (vis.showModel && log.modelName.isNotBlank()) log.modelName else null,
    ).joinToString(" · ")
    val totalImages = (if (vis.showPromptImages) log.promptImages.size else 0) +
        (if (vis.showResponseImages) log.responseImages.size else 0)
    val metricParts = listOfNotNull(
        if (vis.showTokens && vis.showTotalTokens) "${log.totalTokens} ток." else null,
        if (vis.showCost) String.format(ruLocale, "%.5f $", log.costUsd) else null,
        if (vis.showDuration && log.totalDurationMs > 0) "${log.totalDurationMs} мс" else null,
        if (totalImages > 0) "изобр.: $totalImages" else null,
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
                    text = if (isErr) "Ошибка" else "Готово",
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

@Composable
fun AiLogOptionsSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility

    MBrowserBottomSheet(
        title = "Поля журнала ИИ",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Поля можно менять отдельно. Изменения применяются к журналу и деталям запроса.",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Все поля",
                onClick = { viewModel.aiModels.updateLogVisibility { AiLogVisibilityConfig.allFields() } },
            )
            MBrowserTextButton(
                label = "Только метрики",
                onClick = { viewModel.aiModels.updateLogVisibility { AiLogVisibilityConfig.metricsOnly() } },
            )
        }

        SubheadTitle("Сведения о запросе")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Провайдер", checked = vis.showProviderAndProxy) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProviderAndProxy = v) }
        }
        MBrowserToggleRow("Модель", checked = vis.showModel) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showModel = v) }
        }
        MBrowserToggleRow("Маршрут", checked = vis.showProxy) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProxy = v) }
        }
        MBrowserToggleRow("Стоимость", checked = vis.showCost) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCost = v) }
        }
        MBrowserToggleRow("Экономия", checked = vis.showSavings) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showSavings = v) }
        }

        SubheadTitle("Токены")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Блок токенов", checked = vis.showTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTokens = v) }
        }
        MBrowserToggleRow("Входные токены", checked = vis.showInputTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showInputTokens = v) }
        }
        MBrowserToggleRow("Кэшированные токены", checked = vis.showCachedTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCachedTokens = v) }
        }
        MBrowserToggleRow("Выходные токены", checked = vis.showOutputTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showOutputTokens = v) }
        }
        MBrowserToggleRow("Все токены", checked = vis.showTotalTokens) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTotalTokens = v) }
        }

        SubheadTitle("Время")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Время до первого токена", checked = vis.showTtftAndSpeed) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showTtftAndSpeed = v) }
        }
        MBrowserToggleRow("Полное время ответа", checked = vis.showDuration) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showDuration = v) }
        }
        MBrowserToggleRow("Время по стадиям", checked = vis.showStageTimings) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showStageTimings = v) }
        }

        SubheadTitle("Содержимое запроса и ответа")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Текстовые блоки промпта", checked = vis.showPromptTextBlocks) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showPromptTextBlocks = v) }
        }
        MBrowserToggleRow("Изображения в промпте", checked = vis.showPromptImages) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showPromptImages = v) }
        }
        MBrowserToggleRow("Переданные инструменты", checked = vis.showProvidedTools) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showProvidedTools = v) }
        }
        MBrowserToggleRow("Ответ модели", checked = vis.showResponse) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showResponse = v) }
        }
        MBrowserToggleRow("Полученные изображения", checked = vis.showResponseImages) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showResponseImages = v) }
        }
        MBrowserToggleRow("Reasoning от провайдера", checked = vis.showReasoning) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showReasoning = v) }
        }
        MBrowserToggleRow("Вызванные инструменты", checked = vis.showCalledTools) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showCalledTools = v) }
        }
        MBrowserToggleRow("Описания инструментов", checked = vis.showToolDescriptions) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showToolDescriptions = v) }
        }
        MBrowserToggleRow(
            title = "Сообщение об ошибке",
            checked = vis.showErrorMessages,
            showBottomDivider = false,
        ) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showErrorMessages = v) }
        }
    }
}
