package app.mbrowser.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeveloperHubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val latestNonUi = remember(state.appLogs) { state.appLogs.firstOrNull { it.source != "Интерфейс" } }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
        ) {
            item {
                RuleListRow(
                    title = "Журнал приложения",
                    detail = "${state.appLogs.size} записей · дамп в TXT или JSON",
                    leadingIcon = Icons.Outlined.History,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.DEVELOPER_LOGS) },
                )
            }
            item {
                RuleListRow(
                    title = "Стресс-тест",
                    detail = when {
                        state.stressRunning -> "Тест выполняется…"
                        state.stressResult != null -> "Последний прогон: ${state.stressResult.completedOps} операций"
                        else -> "Локальная нагрузка Rust/JNI, замеры и отчёт"
                    },
                    leadingIcon = Icons.Outlined.Speed,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.DEVELOPER_STRESS) },
                )
            }
            item {
                RuleListRow(
                    title = "Диагностика",
                    detail = "Сведения о сборке, снимок окружения и 4 проверки",
                    leadingIcon = Icons.Outlined.Build,
                    showBottomDivider = latestNonUi != null,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.DEVELOPER_DIAGNOSTICS) },
                )
            }
            latestNonUi?.let { ev ->
                item {
                    SubheadTitle("Последнее диагностическое событие")
                    RuleListRow(
                        title = ev.message,
                        detail = "${ev.source} · #${ev.id}",
                        showBottomDivider = false,
                        onClick = { viewModel.navigateScreen(MBrowserScreen.DEVELOPER_LOGS) },
                        trailing = {
                            StatusPill(
                                text = ev.level,
                                tone = when (ev.level) {
                                    "ERROR" -> SemanticTone.ERROR
                                    "WARN" -> SemanticTone.WARNING
                                    else -> SemanticTone.NEUTRAL
                                }
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun DeveloperLogsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    var levelFilter by remember { mutableStateOf("Все") }
    var sourceFilter by remember { mutableStateOf("Все источники") }
    var query by remember { mutableStateOf("") }
    var expandedEventId by remember { mutableStateOf<String?>(null) }

    val levels = listOf("Все", "INFO", "WARN", "ERROR")
    val sources = listOf("Все источники", "Интерфейс", "Операции", "Диагностика", "Стресс-тест", "Ошибки")
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val filtered = remember(state.appLogs, levelFilter, sourceFilter, query) {
        val q = query.trim().lowercase()
        state.appLogs.filter { ev ->
            val lOk = levelFilter == "Все" || ev.level == levelFilter
            val sOk = sourceFilter == "Все источники" || ev.source == sourceFilter
            val qOk = q.isEmpty() || ev.message.lowercase().contains(q) || ev.source.lowercase().contains(q) || ev.details.toString().lowercase().contains(q)
            lOk && sOk && qOk
        }
    }

    val exportTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val content = viewModel.exportAppLogsTxt(filtered)
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val content = viewModel.exportAppLogsJson(filtered)
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    levels.forEach { lvl ->
                        FilterChip(selected = levelFilter == lvl, onClick = { levelFilter = lvl }, label = { Text(lvl) })
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sources.forEach { src ->
                        FilterChip(selected = sourceFilter == src, onClick = { sourceFilter = src }, label = { Text(src) })
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Операция, экран или событие") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "В дамп входят показанные события (до 500 записей; без данных инкогнито и секретных ключей). Записей: ${filtered.size} из ${state.appLogs.size}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportTxtLauncher.launch("mbrowser-app-logs.txt") },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Сохранить TXT") }
                    OutlinedButton(
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportJsonLauncher.launch("mbrowser-app-logs.json") },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Сохранить JSON") }
                    TextButton(
                        enabled = state.appLogs.isNotEmpty(),
                        onClick = { viewModel.clearAppLogs() },
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Очистить", color = c.error) }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = Icons.Outlined.History,
                        title = "Событий нет",
                        detail = "Измените фильтры или выполните действие в браузере.",
                    )
                }
            } else {
                items(filtered, key = { it.id }) { ev ->
                    val expanded = expandedEventId == ev.id
                    val tone = when (ev.level) {
                        "ERROR" -> SemanticTone.ERROR
                        "WARN" -> SemanticTone.WARNING
                        else -> SemanticTone.NEUTRAL
                    }
                    RuleListRow(
                        title = ev.message,
                        detail = "${ev.source} · ${timeFmt.format(Date(ev.timestampMs))} · #${ev.id}",
                        onClick = { expandedEventId = if (expanded) null else ev.id },
                        trailing = { StatusPill(ev.level, tone) },
                    )
                    if (expanded && ev.details.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MBrowserTokens.ControlShape)
                                .background(c.surfaceQuiet)
                                .padding(10.dp)
                        ) {
                            Text(ev.details.toString(), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeveloperStressScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scenarios = listOf("Смешанный", "Фильтр AdGuard/uBlock", "Очистка ссылок", "Бенчмарк моделей")
    val loads = listOf("Обычная", "Высокая")

    var selectedScenario by remember { mutableStateOf(scenarios[0]) }
    var selectedLoad by remember { mutableStateOf(loads[0]) }
    var roundsInput by remember { mutableStateOf("40") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val report = viewModel.buildStressReportJson() ?: return@rememberLauncherForActivityResult
            context.contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray()) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SubheadTitle("Конфигурация теста")
                Text("Сценарий", style = MaterialTheme.typography.titleMedium)
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    scenarios.forEach { sc ->
                        FilterChip(selected = selectedScenario == sc, enabled = !state.stressRunning, onClick = { selectedScenario = sc }, label = { Text(sc) })
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Нагрузка", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    loads.forEach { ld ->
                        FilterChip(selected = selectedLoad == ld, enabled = !state.stressRunning, onClick = { selectedLoad = ld }, label = { Text(ld) })
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = roundsInput,
                    onValueChange = { roundsInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Число итераций (1–240)") },
                    enabled = !state.stressRunning,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Тест измеряет пропускную способность и задержки локальных движков Rust/JNI без обращения в сеть.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !state.stressRunning,
                        onClick = { viewModel.startStressTest(selectedScenario, selectedLoad, roundsInput.toIntOrNull() ?: 40) },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Запустить тест") }
                    OutlinedButton(
                        enabled = state.stressRunning,
                        onClick = { viewModel.stopStressTest() },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Остановить") }
                    TextButton(
                        enabled = !state.stressRunning && state.stressResult != null,
                        onClick = { exportLauncher.launch("mbrowser-stress-test.json") },
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Отчёт JSON") }
                }
            }

            if (state.stressRunning) {
                item {
                    StatusBox(title = "Тест выполняется", detail = "${(state.stressProgress * 100).toInt()}%", tone = SemanticTone.NEUTRAL)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { state.stressProgress },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = c.accent,
                        trackColor = c.divider,
                    )
                }
            }

            state.stressResult?.let { res ->
                item {
                    StatusBox(
                        title = if (res.stoppedEarly) "Тест остановлен" else "Тест завершён",
                        detail = "Операций: ${res.completedOps} · время: ${res.elapsedMs} мс · ошибок: ${res.errors}",
                        tone = if (res.errors > 0) SemanticTone.WARNING else SemanticTone.POSITIVE,
                    )
                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MBrowserTokens.ControlShape)
                            .background(c.surface)
                            .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("Средняя итерация", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                Text(String.format(Locale.US, "%.2f мс", res.avgMs), style = MaterialTheme.typography.titleMedium)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("95-й перцентиль", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                Text(String.format(Locale.US, "%.2f мс", res.p95Ms), style = MaterialTheme.typography.titleMedium)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Максимум", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                Text(String.format(Locale.US, "%.2f мс", res.maxMs), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeveloperDiagnosticsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val context = LocalContext.current
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val snap = viewModel.buildDiagnosticsSnapshotJson()
            context.contentResolver.openOutputStream(uri)?.use { it.write(snap.toByteArray()) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SubheadTitle("Сведения о сборке Android") }
            item { RuleListRow("Версия приложения", "1.0.0") }
            item { RuleListRow("GeckoView", "134.0.20250113121357") }
            item { RuleListRow("Ядро Rust JNI", if (RustBridge.isNativeLoaded) "libmbrowser_core загружена" else "Kotlin fallback") }
            item { RuleListRow("Android SDK / Устройство", "API ${Build.VERSION.SDK_INT} · ${Build.MODEL}") }
            item { RuleListRow("Поддерживаемые ABI", Build.SUPPORTED_ABIS.joinToString(", ")) }

            item {
                SubheadTitle("Самопроверка")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.runDiagnosticsChecks() },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Запустить проверки") }
                    OutlinedButton(
                        onClick = { exportLauncher.launch("mbrowser-diagnostics.json") },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Сохранить снимок") }
                }
            }

            items(state.diagnosticChecks, key = { it.id }) { chk ->
                RuleListRow(
                    title = chk.title,
                    detail = chk.detail,
                    trailing = {
                        StatusPill(
                            text = if (chk.passed) "Пройдено" else "Ошибка",
                            tone = if (chk.passed) SemanticTone.POSITIVE else SemanticTone.ERROR,
                        )
                    }
                )
            }
        }
    }
}
