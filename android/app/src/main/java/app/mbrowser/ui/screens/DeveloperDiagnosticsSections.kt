@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.data.StressLoadLevel
import app.mbrowser.data.StressScenario
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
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
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
fun DeveloperStressScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scenarios = listOf(
        StressScenario.MIXED,
        StressScenario.ADBLOCK,
        StressScenario.CLEAN_URL,
        StressScenario.BENCHMARK,
    )
    val loads = StressLoadLevel.entries

    var selectedScenario by remember { mutableStateOf(scenarios[0]) }
    var selectedLoad by remember { mutableStateOf(loads[0]) }
    var roundsInput by remember { mutableStateOf("40") }

    val scenarioLabels = mapOf(
        StressScenario.MIXED to stringResource(R.string.dev_stress_mixed),
        StressScenario.ADBLOCK to stringResource(R.string.dev_stress_adblock),
        StressScenario.CLEAN_URL to stringResource(R.string.dev_stress_clean_url),
        StressScenario.BENCHMARK to stringResource(R.string.dev_stress_benchmark),
        StressScenario.CACHE_INDEX to stringResource(R.string.dev_stress_cache_index),
    )
    val highLoadLabel = stringResource(R.string.dev_stress_load_high)
    val normalLoadLabel = stringResource(R.string.dev_stress_load_normal)

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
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
                    title = stringResource(R.string.screen_developer_stress),
                    lead = stringResource(R.string.dev_stress_lead),
                )
            }
            item {
                MBrowserSelectField(
                    label = stringResource(R.string.dev_stress_scenario_label),
                    options = scenarios,
                    selected = selectedScenario,
                    enabled = !state.stressRunning,
                    optionLabel = { s -> scenarioLabels[s].orEmpty() },
                    onSelect = { selectedScenario = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = stringResource(R.string.dev_stress_load_label),
                    options = loads,
                    selected = selectedLoad,
                    enabled = !state.stressRunning,
                    optionLabel = { l -> if (l == StressLoadLevel.HIGH) highLoadLabel else normalLoadLabel },
                    onSelect = { selectedLoad = it },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = stringResource(R.string.dev_stress_rounds),
                    value = roundsInput,
                    enabled = !state.stressRunning,
                    onValueChange = { roundsInput = it.filter(Char::isDigit) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.dev_stress_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.dev_stress_start),
                        enabled = !state.stressRunning,
                        onClick = {
                            viewModel.diagnostics.startStressTest(
                                selectedScenario.wireKey,
                                selectedLoad.wireKey,
                                roundsInput.toIntOrNull() ?: 40,
                            )
                        },
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.common_stop),
                        icon = MBrowserIcons.Stop,
                        enabled = state.stressRunning,
                        onClick = { viewModel.diagnostics.stopStressTest() },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.dev_stress_save_report),
                        icon = MBrowserIcons.Download,
                        enabled = !state.stressRunning && state.stressResult != null,
                        onClick = { exportLauncher.launch("mbrowser-stress-test.json") },
                    )
                }
            }

            if (state.stressRunning) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.dev_stress_running_card), style = MaterialTheme.typography.titleMedium, color = c.ink)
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
                            text = stringResource(
                                if (res.stoppedEarly) R.string.diag_test_stopped else R.string.diag_test_finished,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = c.ink,
                        )
                        Text(
                            text = stringResource(R.string.dev_stress_ops_count, res.completedOps),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val msFmt = stringResource(R.string.dev_metric_ms_float)
                    val locale = LocalLocale.current.platformLocale
                    MBrowserMetricGrid(
                        items = listOf(
                            stringResource(R.string.dev_metric_avg) to String.format(locale, msFmt, res.avgMs),
                            stringResource(R.string.dev_metric_p95) to String.format(locale, msFmt, res.p95Ms),
                            stringResource(R.string.dev_metric_max) to String.format(locale, msFmt, res.maxMs),
                            stringResource(R.string.dev_metric_duration) to stringResource(R.string.dev_metric_ms_int, res.elapsedMs),
                        ),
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
        ActivityResultContracts.CreateDocument("application/json"),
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
                    title = stringResource(R.string.diag_category),
                    lead = stringResource(R.string.dev_diag_lead),
                )
            }
            item {
                SubheadTitle(stringResource(R.string.dev_diag_build_section))
                MBrowserRuleList {
                    RuleListRow(stringResource(R.string.dev_diag_app_version), BuildConfig.VERSION_NAME)
                    RuleListRow("GeckoView", "161.0.20261118180411")
                    RuleListRow(
                        stringResource(R.string.dev_diag_rust_core),
                        stringResource(if (RustBridge.isNativeLoaded) R.string.diag_rust_loaded else R.string.diag_kotlin_fallback),
                    )
                    RuleListRow("Android API", "SDK ${Build.VERSION.SDK_INT} · ${Build.MODEL}")
                    RuleListRow(stringResource(R.string.dev_diag_supported_abis), Build.SUPPORTED_ABIS.joinToString(", "))
                }
            }
            item {
                SubheadTitle(stringResource(R.string.dev_diag_env_section))
                MBrowserRuleList {
                    RuleListRow(stringResource(R.string.agent_setting_theme), state.customization.theme.label)
                    RuleListRow(
                        stringResource(R.string.dev_diag_reduced_motion),
                        stringResource(if (reducedMotion) R.string.dev_diag_enabled else R.string.dev_diag_disabled),
                    )
                    RuleListRow(stringResource(R.string.dev_diag_tabs_events), "${state.tabs.size} / ${appLogs.size}")
                }
            }
            item {
                SubheadTitle(stringResource(R.string.dev_diag_self_check))
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.dev_diag_run_checks),
                        onClick = { viewModel.diagnostics.runDiagnosticsChecks() },
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.dev_diag_save_snapshot),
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
                                text = stringResource(if (chk.passed) R.string.dev_diag_passed else R.string.common_error),
                                tone = if (chk.passed) SemanticTone.POSITIVE else SemanticTone.ERROR,
                            )
                        },
                    )
                }
            }
        }
    }
}
