package app.mbrowser.ui.screens

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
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

@Composable
fun AiStatsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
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

    Column(modifier = Modifier.fillMaxSize()) {
        ActionTabRow(
            tabs = listOf("Сводка", "Журнал запросов (${periodLogs.size})"),
            selectedIndex = tabIndex,
            onSelect = { tabIndex = it },
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            periods.forEach { p ->
                                FilterChip(selected = period == p, onClick = { period = p }, label = { Text(p) })
                            }
                        }
                        IconButton(
                            onClick = onOpenLogOptions,
                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.Tune, contentDescription = "Поля журнала ИИ", tint = c.ink)
                        }
                    }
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
                    val errCount = periodLogs.count { it.status.equals("error", true) || it.status == "Ошибка" }
                    val okCount = periodLogs.size - errCount

                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MBrowserTokens.ControlShape)
                                .background(c.surface)
                                .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                MetricCell("Запросов", "${periodLogs.size}", Modifier.weight(1f))
                                MetricCell("Завершено", "$okCount", Modifier.weight(1f))
                                MetricCell("Ошибок", "$errCount", Modifier.weight(1f))
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                MetricCell("Расход", String.format(Locale.US, "\$%.5f", totalCost), Modifier.weight(1f))
                                MetricCell("Экономия", String.format(Locale.US, "\$%.5f", totalSavings), Modifier.weight(1f))
                                MetricCell("Всего токенов", "$totalTokens", Modifier.weight(1f))
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                MetricCell("Вход / Кэш / Выход", "$inTokens / $cachedTokens / $outTokens", Modifier.weight(1.4f))
                                MetricCell("TTFT", avgTtft?.let { "$it мс" } ?: "—", Modifier.weight(0.8f))
                                MetricCell("Ток/с", avgTps?.let { String.format(Locale.US, "%.1f", it) } ?: "—", Modifier.weight(0.8f))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Суммы и средние рассчитаны по доступным измерениям профиля «${state.activeProfile.name}».",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    }

                    if (periodLogs.isNotEmpty()) {
                        item { SubheadTitle("По функциям") }
                        val byFeature = periodLogs.groupBy { it.feature }
                        items(byFeature.entries.toList(), key = { "f-${it.key}" }) { (feat, list) ->
                            RuleListRow(
                                title = feat,
                                detail = "Запросов: ${list.size}",
                                trailing = { StatusPill(String.format(Locale.US, "\$%.5f", list.sumOf { it.costUsd }), SemanticTone.NEUTRAL) },
                            )
                        }
                        item { SubheadTitle("По провайдерам") }
                        val byProvider = periodLogs.groupBy { it.provider.ifBlank { "Локальный кэш" } }
                        items(byProvider.entries.toList(), key = { "p-${it.key}" }) { (prov, list) ->
                            RuleListRow(
                                title = prov,
                                detail = "Запросов: ${list.size}",
                                trailing = { StatusPill(String.format(Locale.US, "\$%.5f", list.sumOf { it.costUsd }), SemanticTone.NEUTRAL) },
                            )
                        }
                        item { SubheadTitle("По моделям") }
                        val byModel = periodLogs.groupBy { it.modelName.ifBlank { "Автовыбор" } }
                        items(byModel.entries.toList(), key = { "m-${it.key}" }) { (mod, list) ->
                            RuleListRow(
                                title = mod,
                                detail = "Запросов: ${list.size}",
                                trailing = { StatusPill(String.format(Locale.US, "\$%.5f", list.sumOf { it.costUsd }), SemanticTone.NEUTRAL) },
                            )
                        }
                    }

                    item {
                        Button(
                            onClick = { tabIndex = 1 },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Открыть журнал")
                        }
                    }
                } else {
                    item {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Операция, модель, провайдер, ID") },
                            singleLine = true,
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                statuses.forEach { st ->
                                    FilterChip(selected = statusFilter == st, onClick = { statusFilter = st }, label = { Text(st) })
                                }
                            }
                            if (state.aiLogs.isNotEmpty()) {
                                TextButton(
                                    onClick = { confirmClearLogs = true },
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Очистить", color = c.error) }
                            }
                        }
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
                                icon = Icons.Outlined.History,
                                title = "Записей нет",
                                detail = "Запустите перевод, ассистента или расшифровку аудио — здесь появятся подробности каждого вызова.",
                            )
                        }
                    } else {
                        items(filtered, key = { it.id }) { log ->
                            val isErr = log.status.equals("error", true) || log.status == "Ошибка"
                            val infoParts = listOfNotNull(
                                timeFmt.format(Date(log.timestampMs)),
                                if (vis.showProviderAndProxy) log.provider else null,
                                if (vis.showModel) log.modelName else null,
                            ).joinToString(" · ")
                            val metricParts = listOfNotNull(
                                if (vis.showTokens && vis.showTotalTokens) "${log.totalTokens} ток." else null,
                                if (vis.showCost) String.format(Locale.US, "\$%.5f", log.costUsd) else null,
                                if (vis.showDuration && log.totalDurationMs > 0) "${log.totalDurationMs} мс" else null,
                            ).joinToString(" · ")

                            RuleListRow(
                                title = log.feature,
                                detail = if (metricParts.isNotBlank()) "$infoParts\n$metricParts" else infoParts,
                                leadingIcon = Icons.Outlined.AutoAwesome,
                                onClick = { viewModel.openAiRequestDetail(log.id) },
                                trailing = {
                                    StatusPill(
                                        text = if (isErr) "Ошибка" else "Готово",
                                        tone = if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE,
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClearLogs) {
        AlertDialog(
            onDismissRequest = { confirmClearLogs = false },
            title = { Text("Очистить журнал ИИ?") },
            text = {
                StatusBox(
                    title = "Будут удалены записи профиля «${state.activeProfile.name}».",
                    detail = "Записей: ${state.aiLogs.size}",
                    tone = SemanticTone.WARNING,
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.clearAiLogs(); confirmClearLogs = false },
                    colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Очистить журнал") }
            },
            dismissButton = { TextButton(onClick = { confirmClearLogs = false }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun MetricCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary)
        Text(value, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink)
    }
}

@Composable
fun AiRequestDetailScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenLogOptions: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility
    val log = state.aiLogs.firstOrNull { it.id == state.selectedAiLogId } ?: state.aiLogs.firstOrNull()
    val timeFmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US) }

    if (log == null) {
        EmptyStateView(
            icon = Icons.Outlined.History,
            title = "Запись не найдена",
            detail = "Вернитесь в журнал запросов.",
            actionLabel = "Назад",
            onAction = { viewModel.navigateBack() },
        )
        return
    }

    val isErr = log.status.equals("error", true) || log.status == "Ошибка"
    var showStages by remember { mutableStateOf(true) }
    var showTexts by remember { mutableStateOf(true) }
    var showImages by remember { mutableStateOf(true) }
    var showProvidedTools by remember { mutableStateOf(false) }
    var showResponse by remember { mutableStateOf(true) }
    var showReasoning by remember { mutableStateOf(false) }
    var showCalledTools by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(log.feature, style = MaterialTheme.typography.titleLarge, color = c.ink)
                        Text("${log.id} · ${timeFmt.format(Date(log.timestampMs))}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusPill(if (isErr) "Ошибка" else "Готово", if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE)
                        IconButton(onClick = onOpenLogOptions, modifier = Modifier.size(MBrowserTokens.TouchTarget)) {
                            Icon(Icons.Outlined.Tune, contentDescription = "Поля журнала", tint = c.ink)
                        }
                    }
                }
            }

            if (vis.showErrorMessages && !log.errorMessage.isNullOrBlank()) {
                item {
                    StatusBox(title = "Ошибка запроса", detail = log.errorMessage, tone = SemanticTone.ERROR)
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MBrowserTokens.ControlShape)
                        .background(c.surface)
                        .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (vis.showProviderAndProxy || vis.showModel || vis.showProxy) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (vis.showProviderAndProxy) MetricCell("Провайдер", log.provider.ifBlank { "—" }, Modifier.weight(1f))
                            if (vis.showModel) MetricCell("Модель", log.modelName.ifBlank { "—" }, Modifier.weight(1f))
                            if (vis.showProxy) MetricCell("Маршрут", log.proxyUsed.ifBlank { "—" }, Modifier.weight(1f))
                        }
                    }
                    if (vis.showCost || vis.showSavings) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (vis.showCost) MetricCell("Стоимость", String.format(Locale.US, "\$%.6f", log.costUsd), Modifier.weight(1f))
                            if (vis.showSavings) MetricCell("Экономия", String.format(Locale.US, "\$%.6f", log.decisionSavingsUsd), Modifier.weight(1f))
                        }
                    }
                    if (vis.showTokens) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (vis.showInputTokens) MetricCell("Входные", "${log.inputTokens}", Modifier.weight(1f))
                            if (vis.showCachedTokens) MetricCell("Кэш (во входных)", "${log.cachedTokens}", Modifier.weight(1f))
                            if (vis.showOutputTokens) MetricCell("Выходные", "${log.outputTokens}", Modifier.weight(1f))
                            if (vis.showTotalTokens) MetricCell("Всего", "${log.totalTokens}", Modifier.weight(1f))
                        }
                    }
                    if (vis.showTtftAndSpeed || vis.showDuration) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (vis.showTtftAndSpeed) {
                                MetricCell("TTFT", if (log.ttftMs > 0) "${log.ttftMs} мс" else "—", Modifier.weight(1f))
                                MetricCell("Скорость", if (log.tokensPerSec > 0) String.format(Locale.US, "%.1f ток/с", log.tokensPerSec) else "—", Modifier.weight(1f))
                            }
                            if (vis.showDuration) {
                                MetricCell("Полное время", if (log.totalDurationMs > 0) "${log.totalDurationMs} мс" else "—", Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            if (vis.showStageTimings && log.stageTimings.isNotEmpty()) {
                item {
                    CollapsibleSection(title = "Время по стадиям (${log.stageTimings.size})", expanded = showStages, onToggle = { showStages = !showStages }) {
                        val maxMs = log.stageTimings.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
                        log.stageTimings.forEach { st ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(st.stage, style = MaterialTheme.typography.bodySmall, color = c.ink)
                                    Text("${st.durationMs} мс", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                                }
                                LinearProgressIndicator(
                                    progress = { (st.durationMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(5.dp),
                                    color = c.accent,
                                    trackColor = c.divider,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }

            if (vis.showPromptTextBlocks && log.promptTextBlocks.isNotEmpty()) {
                item {
                    CollapsibleSection(title = "Текстовые блоки промпта · ${log.promptTextBlocks.size}", expanded = showTexts, onToggle = { showTexts = !showTexts }) {
                        log.promptTextBlocks.forEachIndexed { idx, blk ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MBrowserTokens.ControlShape)
                                    .background(c.surfaceQuiet)
                                    .padding(10.dp),
                            ) {
                                Text("Блок ${idx + 1}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                                Spacer(Modifier.height(2.dp))
                                Text(blk, style = MaterialTheme.typography.bodySmall, color = c.ink)
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }

            if (vis.showPromptImages && log.promptImages.isNotEmpty()) {
                item {
                    CollapsibleSection(title = "Изображения в промпте · ${log.promptImages.size}", expanded = showImages, onToggle = { showImages = !showImages }) {
                        log.promptImages.forEach { imgRef ->
                            Text(String.format(Locale.US, "%s (%.1f КБ)", imgRef.label, imgRef.compressedKb), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                            val b64 = imgRef.dataUrl.substringAfter("base64,", "")
                            val bmp = remember(b64) {
                                runCatching {
                                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                }.getOrNull()
                            }
                            bmp?.let {
                                Spacer(Modifier.height(4.dp))
                                Image(bitmap = it, contentDescription = imgRef.label, modifier = Modifier.height(120.dp).clip(MBrowserTokens.ControlShape))
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }

            if (vis.showProvidedTools && log.providedTools.isNotEmpty()) {
                item {
                    CollapsibleSection(title = "Переданные инструменты · ${log.providedTools.size}", expanded = showProvidedTools, onToggle = { showProvidedTools = !showProvidedTools }) {
                        log.providedTools.forEach { t ->
                            Text(t.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                            if (vis.showToolDescriptions) Text(t.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }

            if (vis.showResponse && log.responsePreview.isNotBlank()) {
                item {
                    CollapsibleSection(title = "Ответ модели", expanded = showResponse, onToggle = { showResponse = !showResponse }) {
                        Text(log.responsePreview, style = MaterialTheme.typography.bodySmall, color = c.ink)
                    }
                }
            }

            if (vis.showReasoning && log.reasoningBlock.isNotBlank()) {
                item {
                    CollapsibleSection(title = "Reasoning от провайдера", expanded = showReasoning, onToggle = { showReasoning = !showReasoning }) {
                        Text(log.reasoningBlock, style = MaterialTheme.typography.bodySmall, color = c.ink)
                    }
                }
            }

            if (vis.showCalledTools && log.calledTools.isNotEmpty()) {
                item {
                    CollapsibleSection(title = "Вызванные инструменты · ${log.calledTools.size}", expanded = showCalledTools, onToggle = { showCalledTools = !showCalledTools }) {
                        log.calledTools.forEach { ct ->
                            Text(ct.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                            if (vis.showToolDescriptions && ct.description.isNotBlank()) {
                                Text(ct.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                            }
                            Text("Аргументы: ${ct.argumentsJson}", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                            Text("Результат: ${ct.resultSummary}", style = MaterialTheme.typography.bodySmall, color = c.ink)
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        RuleListRow(
            title = title,
            leadingIcon = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            showBottomDivider = !expanded,
            onClick = onToggle,
        )
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                content = content,
            )
            HorizontalDivider(thickness = 1.dp, color = MBrowserColors.divider)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiLogOptionsSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
            SheetHeaderBar(title = "Поля журнала ИИ", onClose = onDismiss)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Настройки применяются к списку и деталям каждого запроса ИИ.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { viewModel.updateLogVisibility { AiLogVisibilityConfig.allFields() } },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Все поля") }
                    OutlinedButton(
                        onClick = { viewModel.updateLogVisibility { AiLogVisibilityConfig.metricsOnly() } },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Только метрики") }
                }

                SubheadTitle("Сведения о запросе")
                MinimalToggleRow("Провайдер", checked = vis.showProviderAndProxy) { v -> viewModel.updateLogVisibility { copy(showProviderAndProxy = v) } }
                MinimalToggleRow("Модель", checked = vis.showModel) { v -> viewModel.updateLogVisibility { copy(showModel = v) } }
                MinimalToggleRow("Маршрут (прокси)", checked = vis.showProxy) { v -> viewModel.updateLogVisibility { copy(showProxy = v) } }
                MinimalToggleRow("Стоимость", checked = vis.showCost) { v -> viewModel.updateLogVisibility { copy(showCost = v) } }
                MinimalToggleRow("Экономия Decision", checked = vis.showSavings) { v -> viewModel.updateLogVisibility { copy(showSavings = v) } }

                SubheadTitle("Токены")
                MinimalToggleRow("Показывать блок токенов", checked = vis.showTokens) { v -> viewModel.updateLogVisibility { copy(showTokens = v) } }
                MinimalToggleRow("Входные токены", checked = vis.showInputTokens) { v -> viewModel.updateLogVisibility { copy(showInputTokens = v) } }
                MinimalToggleRow("Кэшированные токены", checked = vis.showCachedTokens) { v -> viewModel.updateLogVisibility { copy(showCachedTokens = v) } }
                MinimalToggleRow("Выходные токены", checked = vis.showOutputTokens) { v -> viewModel.updateLogVisibility { copy(showOutputTokens = v) } }
                MinimalToggleRow("Общие токены", checked = vis.showTotalTokens) { v -> viewModel.updateLogVisibility { copy(showTotalTokens = v) } }

                SubheadTitle("Время")
                MinimalToggleRow("TTFT и скорость (ток/с)", checked = vis.showTtftAndSpeed) { v -> viewModel.updateLogVisibility { copy(showTtftAndSpeed = v) } }
                MinimalToggleRow("Полное время ответа", checked = vis.showDuration) { v -> viewModel.updateLogVisibility { copy(showDuration = v) } }
                MinimalToggleRow("Время по стадиям", checked = vis.showStageTimings) { v -> viewModel.updateLogVisibility { copy(showStageTimings = v) } }

                SubheadTitle("Содержимое запроса и ответа")
                MinimalToggleRow("Текстовые блоки промпта", checked = vis.showPromptTextBlocks) { v -> viewModel.updateLogVisibility { copy(showPromptTextBlocks = v) } }
                MinimalToggleRow("Изображения в промпте", checked = vis.showPromptImages) { v -> viewModel.updateLogVisibility { copy(showPromptImages = v) } }
                MinimalToggleRow("Переданные инструменты", checked = vis.showProvidedTools) { v -> viewModel.updateLogVisibility { copy(showProvidedTools = v) } }
                MinimalToggleRow("Ответ модели", checked = vis.showResponse) { v -> viewModel.updateLogVisibility { copy(showResponse = v) } }
                MinimalToggleRow("Reasoning от провайдера", checked = vis.showReasoning) { v -> viewModel.updateLogVisibility { copy(showReasoning = v) } }
                MinimalToggleRow("Вызванные инструменты", checked = vis.showCalledTools) { v -> viewModel.updateLogVisibility { copy(showCalledTools = v) } }
                MinimalToggleRow("Описания инструментов", checked = vis.showToolDescriptions) { v -> viewModel.updateLogVisibility { copy(showToolDescriptions = v) } }
                MinimalToggleRow("Сообщения об ошибках", checked = vis.showErrorMessages) { v -> viewModel.updateLogVisibility { copy(showErrorMessages = v) } }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}
