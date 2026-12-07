@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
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
                    val logsByProvider = periodLogs.groupBy { it.provider.ifBlank { "Локальный кэш" } }.entries.toList()
                    items(logsByProvider, key = { "p-${it.key}" }) { (prov, list) ->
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
                    val logsByModel = periodLogs.groupBy { it.modelName.ifBlank { "Локальный кэш" } }.entries.toList()
                    items(logsByModel, key = { "m-${it.key}" }) { (mod, list) ->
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
                        val totalImages = (if (vis.showPromptImages) log.promptImages.size else 0) +
                            (if (vis.showResponseImages) log.responseImages.size else 0)
                        val metricParts = listOfNotNull(
                            if (vis.showTokens && vis.showTotalTokens) "${log.totalTokens} ток." else null,
                            if (vis.showCost) String.format(Locale("ru"), "%.5f $", log.costUsd) else null,
                            if (vis.showDuration && log.totalDurationMs > 0) "${log.totalDurationMs} мс" else null,
                            if (totalImages > 0) "изобр.: $totalImages" else null,
                        ).joinToString(" · ")

                        RuleListRow(
                            title = log.feature,
                            detail = if (metricParts.isNotBlank()) "$infoParts\n$metricParts" else infoParts,
                            onClick = { viewModel.chrome.openAiRequestDetail(log.id) },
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
                    onClick = { viewModel.aiModels.clearAiLogs(); confirmClearLogs = false },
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
        var showStages by remember(log.id) { mutableStateOf(true) }
        var showTexts by remember(log.id) { mutableStateOf(false) }
        var showImages by remember(log.id) { mutableStateOf(log.promptImages.isNotEmpty()) }
        var showProvidedTools by remember(log.id) { mutableStateOf(false) }
        var showResponse by remember(log.id) { mutableStateOf(false) }
        var showResponseImages by remember(log.id) { mutableStateOf(log.responseImages.isNotEmpty()) }
        var showReasoning by remember(log.id) { mutableStateOf(false) }
        var showCalledTools by remember(log.id) { mutableStateOf(false) }
        val allLogImages = remember(log.id, log.redacted, vis.showPromptImages, vis.showResponseImages) {
            if (log.redacted) emptyList()
            else buildList {
                if (vis.showPromptImages) addAll(log.promptImages)
                if (vis.showResponseImages) addAll(log.responseImages)
            }
        }
        var inspectedImageIndex by remember(log.id) { mutableStateOf<Int?>(null) }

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
                    val promptCount = log.promptTextBlocks.size
                    MBrowserControlledDisclosure(
                        title = "Текстовые блоки промпта" + if (promptCount > 0) " · $promptCount" else "",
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
                            log.promptImages.forEachIndexed { idx, imgRef ->
                                val viewerIdx = allLogImages.indexOfFirst { it === imgRef }.takeIf { it >= 0 } ?: idx
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImageIndex = viewerIdx },
                                    onDownload = {
                                        viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl)
                                    },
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

            val canShowResponseImages = !log.redacted && vis.showResponseImages
            if (canShowResponseImages && (log.responseImages.isNotEmpty() || log.role == "image_generate")) {
                item {
                    MBrowserControlledDisclosure(
                        title = "Полученные изображения" + if (log.responseImages.isNotEmpty()) " · ${log.responseImages.size}" else "",
                        expanded = showResponseImages,
                        onToggle = { showResponseImages = !showResponseImages },
                    ) {
                        if (log.responseImages.isEmpty()) {
                            Text("Модель не вернула изображение.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            log.responseImages.forEachIndexed { idx, imgRef ->
                                val baseOffset = if (vis.showPromptImages) log.promptImages.size else 0
                                val viewerIdx = (baseOffset + idx).coerceIn(0, (allLogImages.size - 1).coerceAtLeast(0))
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImageIndex = viewerIdx },
                                    onDownload = {
                                        viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl)
                                    },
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

        inspectedImageIndex?.let { startIdx ->
            if (allLogImages.isNotEmpty()) {
                AiLogImageFullscreenViewer(
                    images = allLogImages,
                    currentIndex = startIdx.coerceIn(0, allLogImages.lastIndex),
                    onSelectIndex = { inspectedImageIndex = it },
                    onDownload = { imgRef -> viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl) },
                    onShare = { imgRef -> viewModel.pointText.shareDataUrlImage(imgRef.label, imgRef.dataUrl) },
                    onDecodeBytes = { imgRef -> viewModel.pointText.decodeImageDataUrlOrBase64(imgRef.dataUrl) },
                    onEditAndOcr = { imgRef ->
                        val decoded = viewModel.pointText.decodeImageDataUrlOrBase64(imgRef.dataUrl)
                        if (decoded != null) {
                            inspectedImageIndex = null
                            viewModel.docs.openLocalMedia(
                                app.mbrowser.engine.LocalMediaSource(
                                    title = imgRef.label.ifBlank { "Изображение ИИ" },
                                    bytes = decoded.first,
                                    mimeType = decoded.second,
                                )
                            )
                        }
                    },
                    onDismiss = { inspectedImageIndex = null },
                )
            }
        }
    }
}

private data class DecodedLogBitmap(
    val bitmap: Bitmap,
    val originalWidth: Int,
    val originalHeight: Int,
    val mimeType: String,
)

private const val EXTREME_ASPECT_THRESHOLD = 2.2f
private const val MAX_EXTREME_SHORT_SIDE = 1600
private const val EXTREME_SAMPLE_PIXELS = 4_000_000
private const val MAX_DECODED_PIXELS = 8_000_000

private suspend fun decodeLogBitmap(dataUrl: String, maxShortSide: Int = 1024): DecodedLogBitmap? =
    withContext(Dispatchers.Default) {
        runCatching {
            val trimmed = dataUrl.trim()
            val header = trimmed.substringBefore("base64,", "")
            val b64 = if (trimmed.contains("base64,")) trimmed.substringAfter("base64,") else trimmed
            if (b64.isBlank()) return@runCatching null
            val bytes = Base64.decode(b64.trim(), Base64.DEFAULT)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val w = options.outWidth
            val h = options.outHeight
            if (w <= 0 || h <= 0) return@runCatching null
            val mime = header.removePrefix("data:").substringBefore(';').trim()
                .takeIf { it.startsWith("image/") } ?: options.outMimeType ?: "image/png"
            val longSide = maxOf(w, h)
            val shortSide = minOf(w, h).coerceAtLeast(1)
            val aspect = longSide.toFloat() / shortSide.toFloat()
            var sample = 1
            if (aspect > EXTREME_ASPECT_THRESHOLD) {
                while (shortSide / sample > maxShortSide.coerceAtMost(MAX_EXTREME_SHORT_SIDE) &&
                    (w / sample) * (h / sample) > EXTREME_SAMPLE_PIXELS
                ) {
                    sample *= 2
                }
                while ((w / sample) * (h / sample) > MAX_DECODED_PIXELS) {
                    sample *= 2
                }
            } else {
                while (longSide / sample > maxShortSide) sample *= 2
            }
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@runCatching null
            DecodedLogBitmap(bmp, w, h, mime)
        }.getOrNull()
    }

@Composable
private fun LogImagePreviewItem(
    imgRef: PromptImageRefDto,
    onInspect: () -> Unit,
    onDownload: () -> Unit,
) {
    val c = MBrowserColors
    val state by produceState<Result<DecodedLogBitmap>?>(null, imgRef.dataUrl) {
        value = null
        val decoded = decodeLogBitmap(imgRef.dataUrl, maxShortSide = 1024)
        value = if (decoded != null) Result.success(decoded) else Result.failure(IllegalStateException("decode failed"))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(12.dp))
            .clickable(onClick = onInspect)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val info = state?.getOrNull()
            val meta = if (info != null) {
                val fmt = info.mimeType.substringAfter('/').uppercase(Locale.US)
                "${info.originalWidth}×${info.originalHeight} · $fmt · " + String.format(Locale("ru"), "%.1f КБ", imgRef.compressedKb)
            } else {
                String.format(Locale("ru"), "%.1f КБ", imgRef.compressedKb)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = imgRef.label.ifBlank { "Изображение" },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.inkSecondary,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Download,
                contentDescription = "Скачать изображение",
                onClick = onDownload,
            )
        }
        when {
            state == null -> {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            }
            state?.isSuccess == true -> {
                val decoded = state!!.getOrThrow()
                Image(
                    bitmap = decoded.bitmap.asImageBitmap(),
                    contentDescription = imgRef.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 220.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            else -> {
                Text(
                    text = if (imgRef.dataUrl.isBlank()) {
                        "Изображение удалено из журнала, чтобы освободить память"
                    } else {
                        "Предпросмотр недоступен (нажмите для открытия или скачивания)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun AiLogImageFullscreenViewer(
    images: List<PromptImageRefDto>,
    currentIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onDownload: (PromptImageRefDto) -> Unit,
    onShare: (PromptImageRefDto) -> Unit,
    onDecodeBytes: (PromptImageRefDto) -> Pair<ByteArray, String>?,
    onEditAndOcr: (PromptImageRefDto) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val imgRef = images[currentIndex]
    val decodedState by produceState<Result<DecodedLogBitmap>?>(null, imgRef.dataUrl) {
        value = null
        val decoded = decodeLogBitmap(imgRef.dataUrl, maxShortSide = 2048)
        value = if (decoded != null) Result.success(decoded) else Result.failure(IllegalStateException("decode failed"))
    }

    var scale by remember(currentIndex) { mutableFloatStateOf(1f) }
    var panOffset by remember(currentIndex) { mutableStateOf(Offset.Zero) }
    var saveStatus by remember(currentIndex) { mutableStateOf<String?>(null) }

    val decodedInfo = decodedState?.getOrNull()
    val mimeGuess = decodedInfo?.mimeType ?: "image/png"
    val extGuess = when {
        mimeGuess.contains("jpeg", true) || mimeGuess.contains("jpg", true) -> "jpg"
        mimeGuess.contains("webp", true) -> "webp"
        else -> "png"
    }
    val saveAsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeGuess)) { uri ->
        if (uri != null) {
            val pair = onDecodeBytes(imgRef)
            if (pair != null) {
                val ok = runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(pair.first) }
                }.isSuccess
                saveStatus = if (ok) "Файл сохранён" else "Ошибка сохранения файла"
            } else {
                saveStatus = "Не удалось декодировать изображение"
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.canvas)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            MBrowserCompactTopBar(
                title = imgRef.label.ifBlank { "Изображение" },
                onBack = onDismiss,
                trailing = {
                    if (images.size > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Back,
                            contentDescription = "Предыдущее изображение",
                            enabled = currentIndex > 0,
                            onClick = { onSelectIndex(currentIndex - 1) },
                        )
                        Text(
                            text = "${currentIndex + 1}/${images.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        MBrowserIconButton(
                            icon = MBrowserIcons.Next,
                            contentDescription = "Следующее изображение",
                            enabled = currentIndex + 1 < images.size,
                            onClick = { onSelectIndex(currentIndex + 1) },
                        )
                    }
                },
            )
            if (decodedInfo != null) {
                val fmt = decodedInfo.mimeType.substringAfter('/').uppercase(Locale.US)
                Text(
                    text = "${decodedInfo.originalWidth}×${decodedInfo.originalHeight} · $fmt · " +
                        String.format(Locale("ru"), "%.1f КБ", imgRef.compressedKb),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(c.surfaceQuiet)
                    .pointerInput(currentIndex) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.1f) {
                                    scale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    scale = 2.4f
                                }
                            }
                        )
                    }
                    .pointerInput(currentIndex) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 6f)
                            scale = nextScale
                            panOffset = if (nextScale <= 1.01f) Offset.Zero else panOffset + pan
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    decodedState == null -> {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                            color = c.accent,
                        )
                    }
                    decodedInfo != null -> {
                        val isTall = decodedInfo.originalHeight > decodedInfo.originalWidth * 2
                        val modifierZoom = Modifier
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = panOffset.x
                                translationY = panOffset.y
                            }
                        if (isTall && scale <= 1.05f) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Image(
                                    bitmap = decodedInfo.bitmap.asImageBitmap(),
                                    contentDescription = imgRef.label,
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        } else {
                            Image(
                                bitmap = decodedInfo.bitmap.asImageBitmap(),
                                contentDescription = imgRef.label,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                                    .then(modifierZoom),
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = "Не удалось декодировать изображение.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.error,
                        )
                    }
                }
                if (scale > 1.05f) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.surface.copy(alpha = 0.92f))
                            .border(1.dp, c.divider, RoundedCornerShape(16.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MBrowserTextButton("${(scale * 100).toInt()}%", onClick = {
                            scale = 1f
                            panOffset = Offset.Zero
                        })
                    }
                }
            }
            saveStatus?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.accent,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserPrimaryButton(
                    label = "Скачать",
                    icon = MBrowserIcons.Download,
                    onClick = { onDownload(imgRef) },
                )
                MBrowserSecondaryButton(
                    label = "Редактор / OCR",
                    icon = MBrowserIcons.TextScan,
                    onClick = { onEditAndOcr(imgRef) },
                )
                MBrowserSecondaryButton(
                    label = "Сохранить как…",
                    onClick = {
                        val clean = imgRef.label.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "ai_image" }
                        saveAsLauncher.launch("$clean.$extGuess")
                    },
                )
                MBrowserTextButton(
                    label = "Поделиться",
                    onClick = { onShare(imgRef) },
                )
                MBrowserTextButton(
                    label = "Закрыть",
                    onClick = onDismiss,
                )
            }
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
        MBrowserToggleRow("Модель", checked = vis.showModel) { v -> viewModel.aiModels.updateLogVisibility { copy(showModel = v) } }
        MBrowserToggleRow("Маршрут", checked = vis.showProxy) { v -> viewModel.aiModels.updateLogVisibility { copy(showProxy = v) } }
        MBrowserToggleRow("Стоимость", checked = vis.showCost) { v -> viewModel.aiModels.updateLogVisibility { copy(showCost = v) } }
        MBrowserToggleRow("Экономия", checked = vis.showSavings) { v -> viewModel.aiModels.updateLogVisibility { copy(showSavings = v) } }

        SubheadTitle("Токены")
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        MBrowserToggleRow("Блок токенов", checked = vis.showTokens) { v -> viewModel.aiModels.updateLogVisibility { copy(showTokens = v) } }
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
        MBrowserToggleRow("Сообщение об ошибке", checked = vis.showErrorMessages, showBottomDivider = false) { v ->
            viewModel.aiModels.updateLogVisibility { copy(showErrorMessages = v) }
        }
    }
}
