@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun filterLogsByPeriod(logs: List<AiRequestTelemetryDto>, period: String): List<AiRequestTelemetryDto> {
    if (period == "Всё время") return logs
    val hours = when (period) {
        "24 часа" -> 24L
        "7 дней" -> 168L
        "30 дней" -> 720L
        else -> return logs
    }
    val cutoff = System.currentTimeMillis() - hours * 3600_000L
    return logs.filter { it.timestampMs >= cutoff }
}

private fun formatUsd(v: Double): String = String.format(Locale("ru"), "%.6f $", v).trimEnd('0').trimEnd(',', '.')
    .let { if (it.endsWith("$")) it else "$it $" }
    .let { String.format(Locale("ru"), "$%.5f", v) }

@Composable
fun AiStatsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenLogOptions: () -> Unit,
) {
    val c = MBrowserColors
    var tabIndex by remember { mutableIntStateOf(0) } // 0 = Сводка, 1 = Журнал запросов
    var period by remember { mutableStateOf("Всё время") }
    var statusFilter by remember { mutableStateOf("Все статусы") }
    var query by remember { mutableStateOf("") }
    var confirmClearLogs by remember { mutableStateOf(false) }

    val periods = listOf("Всё время", "24 часа", "7 дней", "30 дней")
    val statuses = listOf("Все статусы", "Готово", "Ошибка")

    val periodLogs = remember(state.aiLogs, period) { filterLogsByPeriod(state.aiLogs, period) }
    val vis = state.logVisibility
    val timeFmt = remember { SimpleDateFormat("dd.MM · HH:mm", Locale.US) }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = "Поля журнала",
                onClick = onOpenLogOptions,
            )
        }
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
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

                item {
                    val hasAny = periodLogs.isNotEmpty()
                    MBrowserMetricGrid(
                        labelFirst = true,
                        items = listOf(
                            "Запросов" to "${periodLogs.size}",
                            "Завершено" to "$okCount",
                            "Ошибок" to "$errCount",
                            "Из локального кэша" to "$cacheHitCount",
                            "Расход" to if (hasAny) String.format(Locale("ru"), "%.4f $", totalCost) else "—",
                            "Экономия" to if (hasAny) String.format(Locale("ru"), "%.4f $", totalSavings) else "—",
                            "Входные токены" to if (hasAny) "$inTokens" else "—",
                            "Из них из кэша" to if (hasAny) "$cachedTokens" else "—",
                            "Выходные токены" to if (hasAny) "$outTokens" else "—",
                            "Всего токенов" to if (hasAny) "$totalTokens" else "—",
                            "Средний TTFT" to (avgTtft?.let { "$it мс" } ?: "—"),
                            "Средняя скорость" to (avgTps?.let { String.format(Locale("ru"), "%.1f ток/с", it) } ?: "—"),
                            "Среднее полное время" to (avgDur?.let { "$it мс" } ?: "—"),
                        )
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Суммы и средние рассчитаны по доступным измерениям. Расход включает оценки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }

                if (periodLogs.isNotEmpty()) {
                    item {
                        SubheadTitle("По функциям")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(periodLogs.groupBy { it.feature }.entries.toList(), key = { "f-${it.key}" }) { (feat, list) ->
                        RuleListRow(
                            title = feat,
                            detail = "Запросов: ${list.size}",
                            showChevron = false,
                            trailing = { StatusTag(String.format(Locale("ru"), "%.5f $", list.sumOf { it.costUsd })) },
                        )
                    }
                    item {
                        SubheadTitle("По провайдерам")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(periodLogs.groupBy { it.provider.ifBlank { "Локальный кэш" } }.entries.toList(), key = { "p-${it.key}" }) { (prov, list) ->
                        RuleListRow(
                            title = prov,
                            detail = "Запросов: ${list.size}",
                            showChevron = false,
                            trailing = { StatusTag(String.format(Locale("ru"), "%.5f $", list.sumOf { it.costUsd })) },
                        )
                    }
                    item {
                        SubheadTitle("По моделям")
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(periodLogs.groupBy { it.modelName.ifBlank { "Локальный кэш" } }.entries.toList(), key = { "m-${it.key}" }) { (mod, list) ->
                        RuleListRow(
                            title = mod,
                            detail = "Запросов: ${list.size}",
                            showChevron = false,
                            trailing = { StatusTag(String.format(Locale("ru"), "%.5f $", list.sumOf { it.costUsd })) },
                        )
                    }
                }

                item {
                    MBrowserActionsRow {
                        MBrowserPrimaryButton(
                            label = "Открыть журнал",
                            icon = MBrowserIcons.History,
                            onClick = { tabIndex = 1 },
                        )
                    }
                }
            } else {
                item {
                    MBrowserTextField(
                        label = "Поиск по журналу",
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "Операция, модель, провайдер, ID",
                    )
                    Spacer(Modifier.height(10.dp))
                    MBrowserSelectField(
                        label = "Статус",
                        options = statuses,
                        selected = statusFilter,
                        onSelect = { statusFilter = it },
                    )
                }

                val q = query.trim().lowercase()
                val filtered = periodLogs.filter { log ->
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
                        val isErr = log.status.equals("error", true) || log.status == "Ошибка"
                        val infoParts = listOfNotNull(
                            timeFmt.format(Date(log.timestampMs)),
                            if (vis.showProviderAndProxy && log.provider.isNotBlank()) log.provider else null,
                            if (vis.showModel && log.modelName.isNotBlank()) log.modelName else null,
                        ).joinToString(" · ")
                        val metricParts = listOfNotNull(
                            if (vis.showTokens && vis.showTotalTokens) "${log.totalTokens} ток." else null,
                            if (vis.showCost) String.format(Locale("ru"), "%.5f $", log.costUsd) else null,
                            if (vis.showDuration && log.totalDurationMs > 0) "${log.totalDurationMs} мс" else null,
                            if (vis.showResponseImages && log.responseImages.isNotEmpty()) "изобр.: ${log.responseImages.size}" else null,
                        ).joinToString(" · ")

                        RuleListRow(
                            title = log.feature,
                            detail = if (metricParts.isNotBlank()) "$infoParts\n$metricParts" else infoParts,
                            onClick = { viewModel.openAiRequestDetail(log.id) },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StatusTag(
                                        text = if (isErr) "Ошибка" else "Готово",
                                        tone = if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE,
                                    )
                                    androidx.compose.material3.Icon(
                                        imageVector = MBrowserIcons.Next,
                                        contentDescription = null,
                                        tint = c.inkSecondary,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                            }
                        )
                    }
                }

                if (state.aiLogs.isNotEmpty()) {
                    item {
                        MBrowserActionsRow {
                            MBrowserDangerButton(
                                label = "Очистить журнал",
                                onClick = { confirmClearLogs = true },
                            )
                        }
                    }
                }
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
                    onClick = { viewModel.clearAiLogs(); confirmClearLogs = false },
                )
                MBrowserTextButton(label = "Отмена", onClick = { confirmClearLogs = false })
            }
        }
    }
}

@Composable
fun AiRequestDetailScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenLogOptions: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility
    val log = state.aiLogs.firstOrNull { it.id == state.selectedAiLogId } ?: state.aiLogs.firstOrNull()
    val timeFmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US) }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = "Поля журнала",
                onClick = onOpenLogOptions,
            )
        }
    ) { hPad ->
        if (log == null) {
            Box(Modifier.fillMaxSize().padding(horizontal = hPad)) {
                EmptyStateView(
                    icon = MBrowserIcons.History,
                    title = "Записей нет",
                    detail = "Откройте журнал, чтобы увидеть сохранённые запросы.",
                    actionLabel = "Назад",
                    onAction = onBack,
                )
            }
            return@MBrowserSectionScaffold
        }

        val isErr = log.status.equals("error", true) || log.status == "Ошибка"
        var showStages by remember { mutableStateOf(true) }
        var showTexts by remember { mutableStateOf(false) }
        var showImages by remember { mutableStateOf(false) }
        var showProvidedTools by remember { mutableStateOf(false) }
        var showResponse by remember { mutableStateOf(false) }
        var showResponseImages by remember(log.id) { mutableStateOf(log.responseImages.isNotEmpty()) }
        var showReasoning by remember { mutableStateOf(false) }
        var showCalledTools by remember { mutableStateOf(false) }
        var inspectedImage by remember { mutableStateOf<PromptImageRefDto?>(null) }

        val visibleMetrics = buildList {
            if (vis.showProviderAndProxy) add("Провайдер" to log.provider.ifBlank { "—" })
            if (vis.showModel) add("Модель" to log.modelName.ifBlank { "—" })
            if (vis.showProxy) add("Маршрут" to log.proxyUsed.ifBlank { "—" })
            if (vis.showCost) add("Стоимость" to String.format(Locale("ru"), "%.6f $", log.costUsd))
            if (vis.showSavings) add("Экономия" to String.format(Locale("ru"), "%.6f $", log.decisionSavingsUsd))
            if (vis.showTokens && vis.showInputTokens) add("Входные" to "${log.inputTokens}")
            if (vis.showTokens && vis.showCachedTokens) add("Кэшированные" to "${log.cachedTokens}")
            if (vis.showTokens && vis.showOutputTokens) add("Выходные" to "${log.outputTokens}")
            if (vis.showTokens && vis.showTotalTokens) add("Общие токены" to "${log.totalTokens}")
            if (vis.showTtftAndSpeed) {
                add("До первого токена (TTFT)" to if (log.ttftMs > 0) "${log.ttftMs} мс" else "—")
                add("Средняя скорость" to if (log.tokensPerSec > 0) String.format(Locale("ru"), "%.1f ток/с", log.tokensPerSec) else "—")
            }
            if (vis.showDuration) add("Полное время ответа" to if (log.totalDurationMs > 0) "${log.totalDurationMs} мс" else "—")
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = log.feature,
                    lead = log.provider.ifBlank { "Локальный кэш" },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusTag(if (isErr) "Ошибка" else "Готово", if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE)
                    Text(
                        text = "${log.id} · ${timeFmt.format(Date(log.timestampMs))}",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                }
            }

            if (log.redacted) {
                item {
                    Text("Данные запроса и ответа: ${app.mbrowser.rust.PRIVATE_AI_PAYLOAD}", color = c.inkSecondary)
                }
            }

            if (vis.showErrorMessages && !log.errorMessage.isNullOrBlank()) {
                item {
                    StatusBox(title = "Ошибка запроса", detail = log.errorMessage, tone = SemanticTone.ERROR)
                }
            }

            if (visibleMetrics.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        visibleMetrics.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                pair.forEach { (label, valStr) ->
                                    Column(
                                        modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(label, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                        Text(
                                            text = valStr,
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp),
                                            color = c.ink,
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                        }
                    }
                }
            }

            if (vis.showStageTimings && log.stageTimings.isNotEmpty()) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Время по стадиям",
                        expanded = showStages,
                        onToggle = { showStages = !showStages },
                    ) {
                        val maxMs = log.stageTimings.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            log.stageTimings.forEach { st ->
                                val ratio = (st.durationMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(st.stage, style = MaterialTheme.typography.bodySmall, color = c.ink)
                                        Text("${st.durationMs} мс", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(c.surfaceQuiet)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(ratio)
                                                .fillMaxHeight()
                                                .background(c.accent)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (vis.showPromptTextBlocks) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Текстовые блоки промпта" + if (log.promptTextBlocks.isNotEmpty()) " · ${log.promptTextBlocks.size}" else "",
                        expanded = showTexts,
                        onToggle = { showTexts = !showTexts },
                    ) {
                        if (log.promptTextBlocks.isEmpty()) {
                            Text("Текстовые блоки отсутствуют.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.promptTextBlocks.forEachIndexed { idx, blk ->
                                PromptTextBlockBox(label = "${idx + 1} · Блок", content = blk)
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showPromptImages) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Изображения в промпте" + if (log.promptImages.isNotEmpty()) " · ${log.promptImages.size}" else "",
                        expanded = showImages,
                        onToggle = { showImages = !showImages },
                    ) {
                        if (log.promptImages.isEmpty()) {
                            Text("Изображений в этом запросе не было.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.promptImages.forEach { imgRef ->
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImage = imgRef },
                                )
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showProvidedTools) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Переданные инструменты",
                        expanded = showProvidedTools,
                        onToggle = { showProvidedTools = !showProvidedTools },
                    ) {
                        if (log.providedTools.isEmpty()) {
                            Text("Список пуст для этого запроса.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.providedTools.forEach { t ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.surfaceQuiet)
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                ) {
                                    Text(t.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                                    if (vis.showToolDescriptions) {
                                        Text(t.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (vis.showResponse) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Ответ модели",
                        expanded = showResponse,
                        onToggle = { showResponse = !showResponse },
                    ) {
                        if (log.responsePreview.isBlank()) {
                            Text("Ответ отсутствует.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            PromptTextBlockBox(label = "Ответ", content = log.responsePreview)
                        }
                    }
                }
            }

            if (vis.showResponseImages && (log.responseImages.isNotEmpty() || log.role == "image_generate")) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Полученные изображения" + if (log.responseImages.isNotEmpty()) " · ${log.responseImages.size}" else "",
                        expanded = showResponseImages,
                        onToggle = { showResponseImages = !showResponseImages },
                    ) {
                        if (log.responseImages.isEmpty()) {
                            Text("Модель не вернула изображение.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.responseImages.forEach { imgRef ->
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImage = imgRef },
                                )
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showReasoning) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Reasoning от провайдера",
                        expanded = showReasoning,
                        onToggle = { showReasoning = !showReasoning },
                    ) {
                        if (log.reasoningBlock.isBlank()) {
                            Text("Провайдер не передал reasoning.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            PromptTextBlockBox(label = "Данные провайдера", content = log.reasoningBlock)
                        }
                    }
                }
            }

            if (!log.redacted && vis.showCalledTools) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Вызванные инструменты",
                        expanded = showCalledTools,
                        onToggle = { showCalledTools = !showCalledTools },
                    ) {
                        if (log.calledTools.isEmpty()) {
                            Text("Список пуст для этого запроса.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.calledTools.forEach { ct ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.surfaceQuiet)
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(ct.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                                    if (vis.showToolDescriptions && ct.description.isNotBlank()) {
                                        Text(ct.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                    }
                                    PromptTextBlockBox(label = "Аргументы", content = ct.argumentsJson)
                                    PromptTextBlockBox(label = "Результат", content = ct.resultSummary)
                                }
                            }
                        }
                    }
                }
            }
        }

        inspectedImage?.let { imgRef ->
            val bmp by produceState<Bitmap?>(null, imgRef.dataUrl) {
                value = decodeLogBitmap(imgRef.dataUrl, maxDim = 2048)
            }
            MBrowserBottomSheet(
                title = imgRef.label.ifBlank { "Изображение" },
                onDismiss = { inspectedImage = null },
            ) {
                Text(
                    text = String.format(Locale("ru"), "Размер: %.1f КБ", imgRef.compressedKb),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                bmp?.let { image ->
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = imgRef.label,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                } ?: Text(
                    text = "Не удалось декодировать изображение.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(label = "Закрыть", onClick = { inspectedImage = null })
                }
            }
        }
    }
}

private suspend fun decodeLogBitmap(dataUrl: String, maxDim: Int = 1024): Bitmap? =
    withContext(Dispatchers.Default) {
        runCatching {
            val b64 = dataUrl.substringAfter("base64,", "")
            if (b64.isBlank()) return@runCatching null
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > maxDim) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()
    }

@Composable
private fun LogImagePreviewItem(
    imgRef: PromptImageRefDto,
    onInspect: () -> Unit,
) {
    val c = MBrowserColors
    val bmp by produceState<Bitmap?>(null, imgRef.dataUrl) {
        value = decodeLogBitmap(imgRef.dataUrl, maxDim = 1024)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = String.format(Locale("ru"), "%s · %.1f КБ", imgRef.label, imgRef.compressedKb),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        bmp?.let { image ->
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = imgRef.label,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 200.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onInspect),
            )
        }
    }
}

@Composable
private fun PromptTextBlockBox(label: String, content: String) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(c.surfaceQuiet)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = c.ink,
        )
        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            ),
            color = c.ink,
        )
    }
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
                onClick = { viewModel.updateLogVisibility { AiLogVisibilityConfig.allFields() } },
            )
            MBrowserTextButton(
                label = "Только метрики",
                onClick = { viewModel.updateLogVisibility { AiLogVisibilityConfig.metricsOnly() } },
            )
        }

        SubheadTitle("Сведения о запросе")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Провайдер", checked = vis.showProviderAndProxy) { v -> viewModel.updateLogVisibility { copy(showProviderAndProxy = v) } }
        MBrowserToggleRow("Модель", checked = vis.showModel) { v -> viewModel.updateLogVisibility { copy(showModel = v) } }
        MBrowserToggleRow("Маршрут", checked = vis.showProxy) { v -> viewModel.updateLogVisibility { copy(showProxy = v) } }
        MBrowserToggleRow("Стоимость", checked = vis.showCost) { v -> viewModel.updateLogVisibility { copy(showCost = v) } }
        MBrowserToggleRow("Экономия", checked = vis.showSavings) { v -> viewModel.updateLogVisibility { copy(showSavings = v) } }

        SubheadTitle("Токены")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Блок токенов", checked = vis.showTokens) { v -> viewModel.updateLogVisibility { copy(showTokens = v) } }
        MBrowserToggleRow("Входные токены", checked = vis.showInputTokens) { v -> viewModel.updateLogVisibility { copy(showInputTokens = v) } }
        MBrowserToggleRow("Кэшированные токены", checked = vis.showCachedTokens) { v -> viewModel.updateLogVisibility { copy(showCachedTokens = v) } }
        MBrowserToggleRow("Выходные токены", checked = vis.showOutputTokens) { v -> viewModel.updateLogVisibility { copy(showOutputTokens = v) } }
        MBrowserToggleRow("Все токены", checked = vis.showTotalTokens) { v -> viewModel.updateLogVisibility { copy(showTotalTokens = v) } }

        SubheadTitle("Время")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Время до первого токена", checked = vis.showTtftAndSpeed) { v -> viewModel.updateLogVisibility { copy(showTtftAndSpeed = v) } }
        MBrowserToggleRow("Полное время ответа", checked = vis.showDuration) { v -> viewModel.updateLogVisibility { copy(showDuration = v) } }
        MBrowserToggleRow("Время по стадиям", checked = vis.showStageTimings) { v -> viewModel.updateLogVisibility { copy(showStageTimings = v) } }

        SubheadTitle("Содержимое запроса и ответа")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Текстовые блоки промпта", checked = vis.showPromptTextBlocks) { v -> viewModel.updateLogVisibility { copy(showPromptTextBlocks = v) } }
        MBrowserToggleRow("Изображения в промпте", checked = vis.showPromptImages) { v -> viewModel.updateLogVisibility { copy(showPromptImages = v) } }
        MBrowserToggleRow("Переданные инструменты", checked = vis.showProvidedTools) { v -> viewModel.updateLogVisibility { copy(showProvidedTools = v) } }
        MBrowserToggleRow("Ответ модели", checked = vis.showResponse) { v -> viewModel.updateLogVisibility { copy(showResponse = v) } }
        MBrowserToggleRow("Полученные изображения", checked = vis.showResponseImages) { v -> viewModel.updateLogVisibility { copy(showResponseImages = v) } }
        MBrowserToggleRow("Reasoning от провайдера", checked = vis.showReasoning) { v -> viewModel.updateLogVisibility { copy(showReasoning = v) } }
        MBrowserToggleRow("Вызванные инструменты", checked = vis.showCalledTools) { v -> viewModel.updateLogVisibility { copy(showCalledTools = v) } }
        MBrowserToggleRow("Описания инструментов", checked = vis.showToolDescriptions) { v -> viewModel.updateLogVisibility { copy(showToolDescriptions = v) } }
        MBrowserToggleRow("Сообщение об ошибке", checked = vis.showErrorMessages, showBottomDivider = false) { v ->
            viewModel.updateLogVisibility { copy(showErrorMessages = v) }
        }
    }
}
