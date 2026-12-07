@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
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
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val appLogs by viewModel.appLogs.collectAsStateWithLifecycle()
    val latestNonUi = remember(appLogs) { appLogs.firstOrNull { it.source != "Интерфейс" } }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item { SectionIntroHeader("Для разработчиков") }
            item {
                MBrowserRuleList {
                    RuleListRow(
                        title = "Журнал приложения",
                        detail = "${appLogs.size} записей · дамп в TXT или JSON",
                        leadingIcon = MBrowserIcons.History,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_LOGS) },
                    )
                    RuleListRow(
                        title = "Стресс-тест",
                        detail = when {
                            state.stressRunning -> "Тест выполняется…"
                            state.stressResult != null -> if (state.stressResult.stoppedEarly) "Тест остановлен" else "Тест завершён"
                            else -> "Локальная нагрузка, замеры и отчёт"
                        },
                        leadingIcon = MBrowserIcons.Speed,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_STRESS) },
                    )
                    RuleListRow(
                        title = "Диагностика",
                        detail = "Сведения о сборке, снимок окружения и проверки",
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_DIAGNOSTICS) },
                    )
                }
            }
            latestNonUi?.let { ev ->
                item {
                    SubheadTitle("Последнее диагностическое событие")
                    MBrowserRuleList {
                        RuleListRow(
                            title = ev.message,
                            detail = "${ev.source} · #${ev.id}",
                            onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_LOGS) },
                            trailing = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StatusTag(
                                        text = ev.level,
                                        tone = when (ev.level) {
                                            "ERROR" -> SemanticTone.ERROR
                                            "WARN" -> SemanticTone.WARNING
                                            else -> SemanticTone.NEUTRAL
                                        }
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
            }
        }
    }
}

@Composable
fun DeveloperLogsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val appLogs by viewModel.appLogs.collectAsStateWithLifecycle()
    var levelFilter by remember { mutableStateOf("Все уровни") }
    var sourceFilter by remember { mutableStateOf("Все источники") }
    var query by remember { mutableStateOf("") }
    var expandedEventId by remember { mutableStateOf<String?>(null) }

    val levels = listOf("Все уровни", "INFO", "WARN", "ERROR")
    val sources = listOf(
        "Все источники",
        "Интерфейс",
        "Операции",
        "Обновления",
        "Бэкап",
        "Диагностика",
        "Стресс-тест",
        "Ошибки",
    )
    val timeFmt = remember { SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US) }

    val filtered = remember(appLogs, levelFilter, sourceFilter, query) {
        val q = query.trim().lowercase()
        appLogs.filter { ev ->
            val lOk = levelFilter == "Все уровни" || ev.level == levelFilter
            val sOk = sourceFilter == "Все источники" || ev.source == sourceFilter
            val qOk = q.isEmpty() ||
                ev.message.lowercase().contains(q) ||
                ev.source.lowercase().contains(q) ||
                ev.details.toString().lowercase().contains(q)
            lOk && sOk && qOk
        }
    }

    val exportTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val content = viewModel.diagnostics.exportAppLogsTxt(filtered)
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val content = viewModel.diagnostics.exportAppLogsJson(filtered)
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Журнал приложения",
                    lead = "События интерфейса, операций и диагностики",
                )
            }
            item {
                MBrowserSelectField(
                    label = "Уровень",
                    options = levels,
                    selected = levelFilter,
                    onSelect = { levelFilter = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = "Источник",
                    options = sources,
                    selected = sourceFilter,
                    onSelect = { sourceFilter = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Поиск по событиям",
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Операция, экран или событие",
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "В дамп входят показанные события. Журнал содержит до 500 записей текущей сессии.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserSecondaryButton(
                        label = "Сохранить TXT",
                        icon = MBrowserIcons.Download,
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportTxtLauncher.launch("mbrowser-app-logs.txt") },
                    )
                    MBrowserSecondaryButton(
                        label = "Сохранить JSON",
                        icon = MBrowserIcons.Download,
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportJsonLauncher.launch("mbrowser-app-logs.json") },
                    )
                    MBrowserDangerButton(
                        label = "Очистить",
                        enabled = appLogs.isNotEmpty(),
                        onClick = { viewModel.diagnostics.clearAppLogs() },
                    )
                }
                Text(
                    text = "Записей: ${filtered.size} из ${appLogs.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = MBrowserIcons.History,
                        title = "Событий нет",
                        detail = "Измените фильтры, чтобы увидеть другие записи.",
                    )
                }
            } else {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(filtered, key = { it.id }) { ev ->
                    val expanded = expandedEventId == ev.id
                    val tone = when (ev.level) {
                        "ERROR" -> SemanticTone.ERROR
                        "WARN" -> SemanticTone.WARNING
                        else -> SemanticTone.NEUTRAL
                    }
                    MBrowserControlledDisclosure(
                        title = ev.message,
                        subtitle = "${ev.source} · #${ev.id}",
                        expanded = expanded,
                        onToggle = { expandedEventId = if (expanded) null else ev.id },
                        badge = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatusTag(ev.level, tone)
                                Text(
                                    text = timeFmt.format(Date(ev.timestampMs)),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = c.inkSecondary,
                                )
                            }
                        }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.surfaceQuiet)
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            val eventJsonText = """
                                {
                                  "id": "${ev.id}",
                                  "level": "${ev.level}",
                                  "source": "${ev.source}",
                                  "details": ${ev.details}
                                }
                            """.trimIndent()
                            Text(
                                text = eventJsonText,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                ),
                                color = c.ink,
                            )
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
    onBack: () -> Unit,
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
            val report = viewModel.diagnostics.buildStressReportJson() ?: return@rememberLauncherForActivityResult
            context.contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray()) }
        }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Стресс-тест",
                    lead = "Локальная синтетическая нагрузка",
                )
            }
            item {
                MBrowserSelectField(
                    label = "Сценарий",
                    options = scenarios,
                    selected = selectedScenario,
                    enabled = !state.stressRunning,
                    onSelect = { selectedScenario = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = "Нагрузка",
                    options = loads,
                    selected = selectedLoad,
                    enabled = !state.stressRunning,
                    onSelect = { selectedLoad = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Число итераций",
                    value = roundsInput,
                    enabled = !state.stressRunning,
                    onValueChange = { roundsInput = it.filter(Char::isDigit) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Тест измеряет пропускную способность и задержки локальных движков Rust/JNI без обращения в сеть.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Запустить тест",
                        enabled = !state.stressRunning,
                        onClick = {
                            viewModel.diagnostics.startStressTest(selectedScenario, selectedLoad, roundsInput.toIntOrNull() ?: 40)
                        },
                    )
                    MBrowserSecondaryButton(
                        label = "Остановить",
                        icon = MBrowserIcons.Stop,
                        enabled = state.stressRunning,
                        onClick = { viewModel.diagnostics.stopStressTest() },
                    )
                    MBrowserTextButton(
                        label = "Сохранить отчёт",
                        icon = MBrowserIcons.Download,
                        enabled = !state.stressRunning && state.stressResult != null,
                        onClick = { exportLauncher.launch("mbrowser-stress-test.json") },
                    )
                }
            }

            if (state.stressRunning) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Тест выполняется", style = MaterialTheme.typography.titleMedium, color = c.ink)
                        Text(
                            text = "${(state.stressProgress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { state.stressProgress },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = c.accent,
                        trackColor = c.surfaceQuiet,
                    )
                }
            }

            state.stressResult?.let { res ->
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = if (res.stoppedEarly) "Тест остановлен" else "Тест завершён",
                            style = MaterialTheme.typography.titleMedium,
                            color = c.ink,
                        )
                        Text(
                            text = "${res.completedOps} опер.",
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    MBrowserMetricGrid(
                        items = listOf(
                            "Средняя задержка" to String.format(Locale("ru"), "%.2f мс", res.avgMs),
                            "95-й перцентиль" to String.format(Locale("ru"), "%.2f мс", res.p95Ms),
                            "Максимум" to String.format(Locale("ru"), "%.2f мс", res.maxMs),
                            "Длительность теста" to "${res.elapsedMs} мс",
                        )
                    )
                }
            }
        }
    }
}

@Composable
fun DeveloperDiagnosticsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    val appLogs by viewModel.appLogs.collectAsStateWithLifecycle()
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val snap = viewModel.diagnostics.buildDiagnosticsSnapshotJson()
            context.contentResolver.openOutputStream(uri)?.use { it.write(snap.toByteArray()) }
        }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Диагностика",
                    lead = "Сведения о сборке Android и локальные проверки",
                )
            }
            item {
                SubheadTitle("Сведения о проекте Android")
                MBrowserRuleList {
                    RuleListRow("Версия приложения", app.mbrowser.BuildConfig.VERSION_NAME)
                    RuleListRow("GeckoView", "161.0.20261118180411")
                    RuleListRow("Ядро Rust JNI", if (RustBridge.isNativeLoaded) "libmbrowser_core загружена" else "Kotlin fallback")
                    RuleListRow("Android API", "SDK ${Build.VERSION.SDK_INT} · ${Build.MODEL}")
                    RuleListRow("Поддерживаемые ABI", Build.SUPPORTED_ABIS.joinToString(", "))
                }
            }
            item {
                SubheadTitle("Локальное окружение")
                MBrowserRuleList {
                    RuleListRow("Тема интерфейса", state.customization.theme.label)
                    RuleListRow("Уменьшенное движение", if (reducedMotion) "Включено" else "Выключено")
                    RuleListRow("Вкладок / событий", "${state.tabs.size} / ${appLogs.size}")
                }
            }
            item {
                SubheadTitle("Самопроверка")
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Запустить проверки",
                        onClick = { viewModel.diagnostics.runDiagnosticsChecks() },
                    )
                    MBrowserSecondaryButton(
                        label = "Сохранить снимок",
                        icon = MBrowserIcons.Download,
                        onClick = { exportLauncher.launch("mbrowser-diagnostics.json") },
                    )
                }
            }
            if (state.diagnosticChecks.isNotEmpty()) {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(state.diagnosticChecks, key = { it.id }) { chk ->
                    RuleListRow(
                        title = chk.title,
                        detail = chk.detail,
                        showChevron = false,
                        trailing = {
                            StatusTag(
                                text = if (chk.passed) "Пройдено" else "Ошибка",
                                tone = if (chk.passed) SemanticTone.POSITIVE else SemanticTone.ERROR,
                            )
                        }
                    )
                }
            }
        }
    }
}
