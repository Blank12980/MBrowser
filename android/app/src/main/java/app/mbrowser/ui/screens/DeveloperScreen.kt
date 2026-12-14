@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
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
    val uiSource = stringResource(R.string.common_ui)
    val latestNonUi = remember(appLogs, uiSource) { appLogs.firstOrNull { it.source != uiSource } }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_developer_hub)) }
            item {
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.mem_app_log_title),
                        detail = stringResource(R.string.dev_logs_hub_sub, appLogs.size),
                        leadingIcon = MBrowserIcons.History,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_LOGS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_developer_stress),
                        detail = when {
                            state.stressRunning -> stringResource(R.string.dev_stress_running)
                            state.stressResult != null -> stringResource(
                                if (state.stressResult.stoppedEarly) R.string.diag_test_stopped else R.string.diag_test_finished,
                            )
                            else -> stringResource(R.string.dev_stress_hub_sub)
                        },
                        leadingIcon = MBrowserIcons.Speed,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_STRESS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.diag_category),
                        detail = stringResource(R.string.dev_diag_hub_sub),
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_DIAGNOSTICS) },
                    )
                }
            }
            latestNonUi?.let { ev ->
                item {
                    SubheadTitle(stringResource(R.string.dev_last_event_title))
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
                                        },
                                    )
                                    androidx.compose.material3.Icon(
                                        imageVector = MBrowserIcons.Next,
                                        contentDescription = null,
                                        tint = c.inkSecondary,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                            },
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
    var levelFilter by remember { mutableStateOf<String?>(null) }
    var sourceFilter by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var expandedEventId by remember { mutableStateOf<String?>(null) }

    val levels = listOf<String?>(null, "INFO", "WARN", "ERROR")
    val sources = listOf<String?>(
        null,
        stringResource(R.string.common_ui),
        stringResource(R.string.log_cat_operations),
        stringResource(R.string.updates_category),
        stringResource(R.string.common_backup),
        stringResource(R.string.diag_category),
        stringResource(R.string.diag_stress_test),
        stringResource(R.string.common_errors),
        stringResource(R.string.common_memory),
        stringResource(R.string.log_cat_local_models),
    )
    val allLevelsLabel = stringResource(R.string.dev_log_all_levels)
    val allSourcesLabel = stringResource(R.string.dev_log_all_sources)
    val timeFmt = remember { SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US) }

    val filtered = remember(appLogs, levelFilter, sourceFilter, query) {
        val q = query.trim().lowercase()
        appLogs.filter { ev ->
            val lOk = levelFilter == null || ev.level == levelFilter
            val sOk = sourceFilter == null || ev.source == sourceFilter
            val qOk = q.isEmpty() ||
                ev.message.lowercase().contains(q) ||
                ev.source.lowercase().contains(q) ||
                ev.details.toString().lowercase().contains(q)
            lOk && sOk && qOk
        }
    }

    val exportTxtLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            val content = viewModel.diagnostics.exportAppLogsTxt(filtered)
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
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
                    title = stringResource(R.string.mem_app_log_title),
                    lead = stringResource(R.string.dev_logs_lead),
                )
            }
            item {
                MBrowserSelectField(
                    label = stringResource(R.string.dev_log_level_label),
                    options = levels,
                    selected = levelFilter,
                    optionLabel = { it ?: allLevelsLabel },
                    onSelect = { levelFilter = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = stringResource(R.string.dev_log_source_label),
                    options = sources,
                    selected = sourceFilter,
                    optionLabel = { it ?: allSourcesLabel },
                    onSelect = { sourceFilter = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.dev_log_search_label),
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.dev_log_search_hint),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dev_log_dump_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.dev_save_txt),
                        icon = MBrowserIcons.Download,
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportTxtLauncher.launch("mbrowser-app-logs.txt") },
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.dev_save_json),
                        icon = MBrowserIcons.Download,
                        enabled = filtered.isNotEmpty(),
                        onClick = { exportJsonLauncher.launch("mbrowser-app-logs.json") },
                    )
                    MBrowserDangerButton(
                        label = stringResource(R.string.common_clear),
                        enabled = appLogs.isNotEmpty(),
                        onClick = { viewModel.diagnostics.clearAppLogs() },
                    )
                }
                Text(
                    text = stringResource(R.string.dev_entries_count, filtered.size, appLogs.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = MBrowserIcons.History,
                        title = stringResource(R.string.dev_no_events),
                        detail = stringResource(R.string.dev_no_events_sub),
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
                        },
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
