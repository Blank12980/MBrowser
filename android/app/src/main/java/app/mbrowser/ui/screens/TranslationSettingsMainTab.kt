package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun LazyListScope.translationMainTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    settings: TranslationSettings,
    visibleBar: Boolean,
    installedModelsCount: Int,
    installedMlKitCount: Int,
    engines: List<TranslationEngineKind>,
    sourceLanguageOptions: List<Pair<String, String>>,
    selectedSourceLabel: String,
    scope: CoroutineScope,
    testingApi: Boolean,
    apiTestResult: Pair<Boolean, String>?,
    onTestingApiChange: (Boolean) -> Unit,
    onApiTestResult: (Pair<Boolean, String>?) -> Unit,
    onOpenModelsTab: () -> Unit,
) {
    item {
        TranslationMainOverviewBlock(
            settings = settings,
            visibleBar = visibleBar,
            installedModelsCount = installedModelsCount,
            installedMlKitCount = installedMlKitCount,
            viewModel = viewModel,
            onOpenModelsTab = onOpenModelsTab,
        )
    }
    item {
        TranslationEnginesAndLanguagesBlock(
            settings = settings,
            engines = engines,
            sourceLanguageOptions = sourceLanguageOptions,
            selectedSourceLabel = selectedSourceLabel,
            viewModel = viewModel,
        )
    }
    item {
        SubheadTitle(stringResource(R.string.tr_ops_models_title))
        TranslationOperationModelsSection(
            state = state,
            viewModel = viewModel,
            selectedMode = null,
            onOpenAiModels = { viewModel.chrome.navigateScreen(MBrowserScreen.MODELS) },
            onOpenModelCatalog = onOpenModelsTab,
        )
    }
    item {
        TranslationBarAndApiBlock(
            settings = settings,
            visibleBar = visibleBar,
            viewModel = viewModel,
            scope = scope,
            testingApi = testingApi,
            apiTestResult = apiTestResult,
            onTestingApiChange = onTestingApiChange,
            onApiTestResult = onApiTestResult,
        )
    }
}

@Composable
private fun TranslationMainOverviewBlock(
    settings: TranslationSettings,
    visibleBar: Boolean,
    installedModelsCount: Int,
    installedMlKitCount: Int,
    viewModel: MBrowserViewModel,
    onOpenModelsTab: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TranslationSummaryBanner(
            settings = settings,
            visibleBar = visibleBar,
            installedModels = installedModelsCount,
            installedLanguages = installedMlKitCount,
            onOpenModels = onOpenModelsTab,
        )
        PipelineModeSelectorSection(
            activeMode = settings.effectivePipelineMode(),
            onSelect = viewModel.translation::setTranslationPipelineMode,
        )
        SubheadTitle(stringResource(R.string.tr_content_profile_label))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TranslationContentProfile.entries.forEach { profile ->
                val selected = settings.contentProfile == profile
                val profileIcon = when (profile) {
                    TranslationContentProfile.WEB -> MBrowserIcons.Globe
                    TranslationContentProfile.BOOKS -> MBrowserIcons.Book
                    TranslationContentProfile.DOCUMENTS -> MBrowserIcons.File
                    TranslationContentProfile.COMICS -> MBrowserIcons.Layers
                    TranslationContentProfile.MANHWA -> MBrowserIcons.Image
                }
                ContentProfileChip(
                    label = profile.label,
                    icon = profileIcon,
                    selected = selected,
                    onClick = { viewModel.translation.updateTranslationSettings(settings.withProfile(profile)) },
                )
            }
        }
    }
}

@Composable
private fun TranslationEnginesAndLanguagesBlock(
    settings: TranslationSettings,
    engines: List<TranslationEngineKind>,
    sourceLanguageOptions: List<Pair<String, String>>,
    selectedSourceLabel: String,
    viewModel: MBrowserViewModel,
) {
    val engineSubtitles = mapOf(
        TranslationEngineKind.LEGACY to stringResource(R.string.tr_eng_builtin),
        TranslationEngineKind.ML_KIT to stringResource(R.string.tr_eng_mlkit),
        TranslationEngineKind.MARIAN to stringResource(R.string.tr_eng_marian),
        TranslationEngineKind.NLLB to stringResource(R.string.tr_eng_nllb),
        TranslationEngineKind.HY_MT2 to stringResource(R.string.tr_eng_hymt),
        TranslationEngineKind.LLM to stringResource(R.string.tr_eng_ai),
    )
    SubheadTitle(stringResource(R.string.tr_engines_langs_section))
    TranslationSettingsCard {
        MBrowserSelectField(
            label = stringResource(R.string.tr_op_text_title),
            options = engines,
            selected = settings.nativeEngine,
            optionLabel = { it.label },
            optionSubtitle = { engineSubtitles[it] },
            onSelect = { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(nativeEngine = chosen))
            },
        )
        MBrowserSelectField(
            label = stringResource(R.string.tr_op_img_title),
            options = engines,
            selected = settings.imageEngine,
            optionLabel = { it.label },
            optionSubtitle = { engineSubtitles[it] },
            onSelect = { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(imageEngine = chosen))
            },
        )
        MBrowserSelectField(
            label = stringResource(R.string.tr_source_lang_label),
            options = sourceLanguageOptions.map { it.first },
            selected = selectedSourceLabel,
            onSelect = { chosenLabel ->
                val code = sourceLanguageOptions.firstOrNull { it.first == chosenLabel }?.second ?: ""
                viewModel.translation.updateTranslationSettings(settings.copy(sourceLanguage = code))
            },
        )
        if (TranslationEngineKind.NLLB in listOf(settings.nativeEngine, settings.imageEngine)) {
            var nllbCode by remember(settings.sourceLanguage) { mutableStateOf(settings.sourceLanguage) }
            MBrowserTextField(
                label = stringResource(R.string.tr_nllb_lang_code),
                value = nllbCode,
                onValueChange = { nllbCode = it },
                placeholder = stringResource(R.string.tr_nllb_lang_hint),
            )
            if (nllbCode.trim() != settings.sourceLanguage) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.tr_save_source_lang),
                    onClick = {
                        viewModel.translation.updateTranslationSettings(settings.copy(sourceLanguage = nllbCode.trim()))
                    },
                )
            }
        }
        val batchOptions = listOf(0, 8, 16, 32)
        val autoLabel = stringResource(R.string.fp_auto)
        MBrowserSelectField(
            label = stringResource(R.string.tr_blocks_per_batch),
            options = batchOptions,
            selected = settings.batchItems,
            optionLabel = { count -> if (count == 0) autoLabel else count.toString() },
            onSelect = { count ->
                viewModel.translation.updateTranslationSettings(settings.copy(batchItems = count))
            },
        )
    }
}

@Composable
private fun TranslationBarAndApiBlock(
    settings: TranslationSettings,
    visibleBar: Boolean,
    viewModel: MBrowserViewModel,
    scope: CoroutineScope,
    testingApi: Boolean,
    apiTestResult: Pair<Boolean, String>?,
    onTestingApiChange: (Boolean) -> Unit,
    onApiTestResult: (Pair<Boolean, String>?) -> Unit,
) {
    val c = MBrowserColors
    SubheadTitle(stringResource(R.string.tr_bar_behavior_section))
    MBrowserRuleList {
        MBrowserToggleRow(
            title = stringResource(R.string.tr_show_bar_title),
            subtitle = stringResource(R.string.tr_show_bar_sub),
            checked = visibleBar,
            onCheckedChange = { v -> viewModel.profiles.setTranslationBarVisible(v) },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.tr_hymt_polish_title),
            subtitle = stringResource(R.string.tr_hymt_polish_sub),
            checked = settings.dualGearPolish,
            onCheckedChange = {
                viewModel.translation.updateTranslationSettings(settings.copy(dualGearPolish = it))
            },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.tr_glossary_title),
            subtitle = stringResource(R.string.tr_glossary_sub),
            checked = settings.useSeriesGlossary,
            onCheckedChange = {
                viewModel.translation.updateTranslationSettings(settings.copy(useSeriesGlossary = it))
            },
        )
        val usesLlm = TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)
        MBrowserToggleRow(
            title = stringResource(R.string.tr_offline_only_title),
            subtitle = stringResource(R.string.tr_offline_only_sub),
            checked = settings.offlineOnly,
            showBottomDivider = usesLlm,
            onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(offlineOnly = it)) },
        )
        if (usesLlm) {
            MBrowserToggleRow(
                title = "JSON Schema",
                subtitle = stringResource(R.string.tr_structured_output_sub),
                checked = settings.structuredOutput,
                showBottomDivider = false,
                onCheckedChange = {
                    viewModel.translation.updateTranslationSettings(settings.copy(structuredOutput = it))
                },
            )
        }
    }
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        MBrowserTextButton(label = stringResource(R.string.tr_clear_glossaries), onClick = viewModel.translation::clearSeriesGlossaries)
    }
    Text(
        text = stringResource(R.string.tr_hide_bar_note),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
    if (TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)) {
        Spacer(Modifier.height(8.dp))
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserSecondaryButton(
                label = stringResource(if (testingApi) R.string.tr_checking_api else R.string.tr_check_api_btn),
                enabled = !settings.offlineOnly && !testingApi,
                onClick = {
                    onTestingApiChange(true)
                    onApiTestResult(null)
                    scope.launch {
                        runCatching {
                            val sample = viewModel.translation.testTranslationApi(settings)
                            onApiTestResult(true to appStr(R.string.tr_api_reply, "API response: %1\$s", sample))
                        }.onFailure { failure ->
                            if (failure is CancellationException) throw failure
                            onApiTestResult(
                                false to (failure.message ?: appStr(
                                    R.string.tr_api_check_failed,
                                    "Could not verify translation API",
                                )),
                            )
                        }
                        onTestingApiChange(false)
                    }
                },
            )
        }
        apiTestResult?.let { (ok, msg) ->
            Spacer(Modifier.height(8.dp))
            StatusBox(
                title = stringResource(if (ok) R.string.tr_api_ok else R.string.tr_api_err),
                detail = msg,
                tone = if (ok) SemanticTone.POSITIVE else SemanticTone.ERROR,
            )
        }
    }
}

@Composable
internal fun TranslationSettingsCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun TranslationSummaryBanner(
    settings: TranslationSettings,
    visibleBar: Boolean,
    installedModels: Int,
    installedLanguages: Int,
    onOpenModels: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${settings.effectivePipelineMode().label} · ${settings.contentProfile.label}",
                style = MaterialTheme.typography.titleMedium,
                color = c.ink,
            )
            StatusTag(
                text = stringResource(if (settings.offlineOnly) R.string.tr_mode_offline else R.string.tr_mode_online_local),
                tone = if (settings.offlineOnly) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
            )
        }
        Text(
            text = stringResource(
                R.string.tr_engines_summary,
                settings.engine(false).label,
                settings.engine(true).label,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.tr_models_langs_bar_status,
                    installedModels,
                    installedLanguages,
                    stringResource(if (visibleBar) R.string.tr_bar_visible else R.string.tr_bar_hidden),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier.weight(1f),
            )
            MBrowserTextButton(label = stringResource(R.string.tr_models_btn_short), onClick = onOpenModels)
        }
    }
}

@Composable
private fun ContentProfileChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .heightIn(min = MBrowserTokens.TouchTarget)
            .clip(shape)
            .background(if (selected) c.accentQuiet else c.surface)
            .border(
                width = if (selected) 1.5.dp else c.controlBorderWidth,
                color = if (selected) c.accent else c.divider,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) c.accent else c.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = if (selected) c.accent else c.ink,
            maxLines = 1,
        )
    }
}

@Composable
private fun PipelineModeSelectorSection(
    activeMode: TranslationPipelineMode,
    onSelect: (TranslationPipelineMode) -> Unit,
) {
    val c = MBrowserColors
    SubheadTitle(stringResource(R.string.tr_mode_label))
    MBrowserRuleList {
        TranslationPipelineMode.entries.forEachIndexed { idx, mode ->
            val selected = activeMode == mode
            RuleListRow(
                title = mode.label,
                detail = mode.subtitle,
                active = selected,
                showBottomDivider = idx < TranslationPipelineMode.entries.lastIndex,
                showChevron = false,
                onClick = { onSelect(mode) },
                trailing = if (selected) {
                    {
                        Icon(
                            imageVector = MBrowserIcons.Check,
                            contentDescription = stringResource(R.string.prompt_selected),
                            tint = c.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else null,
            )
        }
    }
}
