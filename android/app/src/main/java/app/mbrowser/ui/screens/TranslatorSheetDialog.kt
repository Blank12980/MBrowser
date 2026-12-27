@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val TAB_PAGE = 0
private const val TAB_SPEECH = 1
private const val TAB_TEXT_FILES = 2

internal fun defaultTranslatorTabIndex(showNewTabHome: Boolean, dubbingActive: Boolean): Int =
    if (dubbingActive || showNewTabHome) TAB_SPEECH else TAB_PAGE

@Composable
fun TranslatorSheetDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenTranslationSettings: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
    },
    onOpenModelCatalog: () -> Unit = {
        onDismiss()
        viewModel.downloads.openModelCatalogFromNotification()
    },
    onOpenAiModels: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
    },
) {
    val tab = state.activeTab
    val dubbingUi by viewModel.dubbing.ui.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable {
        mutableIntStateOf(
            defaultTranslatorTabIndex(
                showNewTabHome = state.showNewTabHome,
                dubbingActive = dubbingUi.running || dubbingUi.done,
            ),
        )
    }
    var translationStarted by remember { mutableStateOf(false) }
    var quickInputText by rememberSaveable { mutableStateOf("") }
    var quickTranslatedText by rememberSaveable { mutableStateOf<String?>(null) }
    var quickTranslatedLang by rememberSaveable { mutableStateOf(tab.targetLanguage) }
    val initialResultVersion = remember { state.translationResultVersion }
    val handleSheetDismiss: () -> Unit = {
        if (!dubbingUi.saving) {
            if (dubbingUi.done) viewModel.dubbing.dismissInline()
            onDismiss()
        }
    }
    LaunchedEffect(state.isTranslating, state.translationError, state.translationResultVersion, activeTab, dubbingUi.saving) {
        if (activeTab != TAB_PAGE || dubbingUi.saving) {
            translationStarted = state.isTranslating
        } else if (state.translationResultVersion != initialResultVersion && state.translationError == null) {
            handleSheetDismiss()
        } else if (state.isTranslating) {
            translationStarted = true
        } else if (translationStarted && state.translationError == null) {
            handleSheetDismiss()
        } else {
            translationStarted = false
        }
    }
    var lang by remember(tab.targetLanguage) { mutableStateOf(tab.targetLanguage) }
    val pipelineMode = state.translationSettings.effectivePipelineMode()
    var selectedMode by remember(tab.translationMode, pipelineMode) {
        mutableStateOf(
            if (tab.translationMode != TranslationMode.OFF) tab.translationMode
            else if (pipelineMode == TranslationPipelineMode.CUSTOM) TranslationMode.MODE_A_TEXT_CHUNKS
            else TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN,
        )
    }
    val selectedLangLabel = TranslationLanguagePresets.firstOrNull { it.first.equals(lang, true) }?.second
        ?: stringResource(R.string.tr_other_code_named, lang)

    TranslatorSheetContainer(
        title = stringResource(
            when {
                activeTab == TAB_PAGE && state.isTranslating -> R.string.tr_sheet_translating
                activeTab == TAB_PAGE && !state.translationError.isNullOrBlank() -> R.string.pt_translation_error
                else -> R.string.tr_sheet_title
            },
        ),
        showSettingsAction = !(activeTab == TAB_PAGE && state.isTranslating),
        dismissible = !dubbingUi.saving,
        activeTab = activeTab,
        onSelectTab = { activeTab = it },
        onOpenTranslationSettings = onOpenTranslationSettings,
        onDismiss = handleSheetDismiss,
        footer = if (activeTab == TAB_PAGE && !state.showNewTabHome) {
            {
                TranslatorSheetFooter(
                    state = state,
                    pipelineMode = pipelineMode,
                    selectedMode = selectedMode,
                    lang = lang,
                    onDismiss = handleSheetDismiss,
                    viewModel = viewModel,
                )
            }
        } else null,
    ) {
        when (activeTab) {
            TAB_PAGE -> TranslatorPageTabContent(
                state = state,
                viewModel = viewModel,
                lang = lang,
                onLangChange = { lang = it },
                selectedLangLabel = selectedLangLabel,
                pipelineMode = pipelineMode,
                selectedMode = selectedMode,
                onModeSelect = { selectedMode = it },
                onOpenAiModels = onOpenAiModels,
                onOpenModelCatalog = onOpenModelCatalog,
            )
            TAB_SPEECH -> {
                LaunchedEffect(Unit) { viewModel.dubbing.prepareInline() }
                DubbingPanelContent(
                    state = state,
                    viewModel = viewModel,
                    onDismissHost = onDismiss,
                    inlineMode = true,
                )
            }
            else -> TranslatorQuickTextAndFilesTab(
                state = state,
                viewModel = viewModel,
                lang = lang,
                onLangChange = { lang = it },
                onDismiss = handleSheetDismiss,
                inputText = quickInputText,
                onInputTextChange = { quickInputText = it },
                translatedText = quickTranslatedText,
                onTranslatedTextChange = { quickTranslatedText = it },
                translatedLang = quickTranslatedLang,
                onTranslatedLangChange = { quickTranslatedLang = it },
            )
        }
    }
}

@Composable
internal fun TranslatorSheetContainer(
    title: String,
    showSettingsAction: Boolean,
    activeTab: Int,
    onSelectTab: (Int) -> Unit,
    onOpenTranslationSettings: () -> Unit,
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    MBrowserBottomSheet(
        title = title,
        onDismiss = onDismiss,
        dismissible = dismissible,
        extraHeaderActions = if (showSettingsAction) {
            {
                MBrowserIconButton(
                    icon = MBrowserIcons.Settings,
                    contentDescription = stringResource(R.string.tr_all_settings_btn),
                    onClick = onOpenTranslationSettings,
                )
            }
        } else null,
        footer = footer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(MBrowserTestTags.TRANSLATOR_SHEET),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionTabRow(
                tabs = listOf(
                    stringResource(R.string.tr_tab_page),
                    stringResource(R.string.tr_tab_speech),
                    stringResource(R.string.tr_tab_text_files),
                ),
                selectedIndex = activeTab,
                onSelect = onSelectTab,
            )
            content()
        }
    }
}

@Composable
private fun TranslatorPageTabContent(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    lang: String,
    onLangChange: (String) -> Unit,
    selectedLangLabel: String,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
    onModeSelect: (TranslationMode) -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    if (state.showNewTabHome) {
        EmptyStateView(
            icon = MBrowserIcons.Globe,
            title = stringResource(R.string.tr_no_page_title),
            detail = stringResource(R.string.tr_no_page_sub),
        )
        return
    }
    val c = MBrowserColors
    val tab = state.activeTab
    val isOffline = tab.isOffline
    val sourceUrl = tab.offlineSourceUrl ?: tab.url
    val sourceDomain = remember(sourceUrl, isOffline, tab.title) {
        if (isOffline && !sourceUrl.startsWith("http")) tab.title
        else Uri.parse(sourceUrl).host.orEmpty().ifBlank { tab.title }
    }
    val sourceLabel = if (isOffline) {
        stringResource(R.string.tr_offline_copy_domain, sourceDomain)
    } else {
        sourceDomain
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(c.surfaceQuiet)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(if (isOffline) MBrowserIcons.Archive else MBrowserIcons.Globe, null, tint = c.accent, modifier = Modifier.size(21.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(sourceLabel, style = MaterialTheme.typography.titleMedium, color = c.ink)
            Text(stringResource(R.string.tr_source_page_fallback), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
    }

    when {
        state.isTranslating -> TranslatorProgressBody(
            state = state,
            translationProgressFlow = viewModel.translationProgress,
            selectedLangLabel = selectedLangLabel,
        )
        !state.translationError.isNullOrBlank() -> {
            Text(
                text = stringResource(R.string.pt_lang_arrow, selectedLangLabel),
                style = MaterialTheme.typography.titleMedium,
                color = c.ink,
            )
            StatusBox(
                title = stringResource(R.string.tr_incomplete_title),
                detail = stringResource(R.string.tr_incomplete_detail, state.translationError),
                tone = SemanticTone.ERROR,
            )
        }
        else -> TranslatorConfigBody(
            state = state,
            viewModel = viewModel,
            lang = lang,
            onLangChange = onLangChange,
            selectedLangLabel = selectedLangLabel,
            pipelineMode = pipelineMode,
            selectedMode = selectedMode,
            onModeSelect = onModeSelect,
            onOpenAiModels = onOpenAiModels,
            onOpenModelCatalog = onOpenModelCatalog,
        )
    }
}

@Composable
private fun TranslatorSheetFooter(
    state: MBrowserUiState,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
    lang: String,
    onDismiss: () -> Unit,
    viewModel: MBrowserViewModel,
) {
    val tab = state.activeTab
    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
        when {
            state.isTranslating -> {
                MBrowserSecondaryButton(
                    stringResource(R.string.tr_stop_translation),
                    { viewModel.pageTranslation.abortTranslation() },
                    icon = MBrowserIcons.Stop,
                )
                MBrowserTextButton(stringResource(R.string.tr_in_background), onClick = onDismiss)
            }
            !state.translationError.isNullOrBlank() -> {
                MBrowserPrimaryButton(
                    stringResource(R.string.common_retry),
                    onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                )
                MBrowserTextButton(
                    stringResource(R.string.tr_change_params),
                    onClick = { viewModel.pageTranslation.abortTranslation() },
                )
            }
            else -> {
                val customUsesMlKit = pipelineMode == TranslationPipelineMode.CUSTOM && (
                    state.translationSettings.engine(false) == TranslationEngineKind.ML_KIT ||
                        (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                            state.translationSettings.engine(true) == TranslationEngineKind.ML_KIT)
                    )
                MBrowserPrimaryButton(
                    label = stringResource(
                        if (customUsesMlKit) R.string.tr_translate_with_google else R.string.tr_translate_page_btn,
                    ),
                    onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                )
                if (tab.translationMode != TranslationMode.OFF) {
                    MBrowserTextButton(
                        label = stringResource(R.string.dock_original),
                        onClick = { viewModel.pageTranslation.runPageTranslation(TranslationMode.OFF, lang); onDismiss() },
                    )
                }
            }
        }
    }
}

@Composable
private fun TranslatorConfigBody(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    lang: String,
    onLangChange: (String) -> Unit,
    selectedLangLabel: String,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
    onModeSelect: (TranslationMode) -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val modes = listOf(
        Triple(TranslationMode.MODE_A_TEXT_CHUNKS, stringResource(R.string.tr_mode_text_only), MBrowserIcons.Text),
        Triple(TranslationMode.MODE_B_TEXT_AND_BLOCKS, stringResource(R.string.tr_mode_keep_layout), MBrowserIcons.Layout),
        Triple(TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, stringResource(R.string.tr_mode_text_images), MBrowserIcons.Image),
    )

    val isPresetLang = TranslationLanguagePresets.any { it.first.equals(lang, true) }
    val selectedLangCode = TranslationLanguagePresets.firstOrNull { it.first.equals(lang, true) }?.first ?: "__custom__"
    val otherCodeLabel = stringResource(R.string.pt_other_code)
    MBrowserSelectField(
        label = stringResource(R.string.tr_translate_to_label),
        options = TranslationLanguagePresets.map { it.first } + "__custom__",
        selected = selectedLangCode,
        optionLabel = { code -> if (code == "__custom__") otherCodeLabel else translationLanguageLabel(code) },
        onSelect = { code ->
            if (code != "__custom__") onLangChange(code)
            else if (isPresetLang) onLangChange("fr")
        },
    )
    if (!isPresetLang) {
        MBrowserTextField(
            label = stringResource(R.string.pt_lang_code_iso),
            value = lang,
            onValueChange = onLangChange,
            placeholder = "fr, es, zh",
        )
    }

    Text(stringResource(R.string.tr_mode_label), style = MaterialTheme.typography.titleSmall, color = c.ink)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            TranslationPipelineMode.HYBRID to MBrowserIcons.Agent,
            TranslationPipelineMode.OFFLINE to MBrowserIcons.Archive,
            TranslationPipelineMode.CUSTOM to MBrowserIcons.Settings,
        ).forEach { (pMode, iconVec) ->
            val active = pipelineMode == pMode
            val shape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .weight(if (pMode == TranslationPipelineMode.CUSTOM) 0.72f else 1f)
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(shape)
                    .background(if (active) c.accentQuiet else c.canvas)
                    .border(if (active) 1.5.dp else c.controlBorderWidth, if (active) c.accent else c.divider, shape)
                    .clickable { viewModel.translation.setTranslationPipelineMode(pMode) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(iconVec, null, tint = if (active) c.accent else c.inkSecondary, modifier = Modifier.size(18.dp))
                Text(
                    text = pMode.shortLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) c.accent else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (active) {
                    Icon(
                        MBrowserIcons.Check,
                        stringResource(R.string.prompt_selected),
                        tint = c.accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
    Text(pipelineMode.subtitle, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)

    Text(stringResource(R.string.tr_what_to_translate), style = MaterialTheme.typography.titleSmall, color = c.ink)
    modes.forEach { (mode, title, iconVec) ->
        val checked = selectedMode == mode
        val modeShape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .clip(modeShape)
                .background(if (checked) c.accentQuiet else c.canvas)
                .border(if (checked) 1.5.dp else c.controlBorderWidth, if (checked) c.accent else c.divider, modeShape)
                .clickable { onModeSelect(mode) }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(iconVec, null, tint = c.accent, modifier = Modifier.size(21.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(mode.detail, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            RadioButton(
                selected = checked,
                onClick = { onModeSelect(mode) },
                colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.controlOutline),
            )
        }
    }

    val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val missingCoreCount = remember(catalogRev, pipelineMode) {
        if (pipelineMode == TranslationPipelineMode.CUSTOM) 0
        else viewModel.translation.translationModels.recommendedCorePackageIds().count { id ->
            viewModel.translation.translationModels.installedPath(id) == null
        }
    }
    if (pipelineMode != TranslationPipelineMode.CUSTOM && missingCoreCount > 0 && !state.translationSettings.offlineOnly) {
        StatusBox(
            title = stringResource(R.string.tr_speed_up_pack_title, missingCoreCount),
            detail = stringResource(R.string.tr_speed_up_pack_sub),
            tone = SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton(
                stringResource(R.string.tr_download_pack_btn),
                onClick = { viewModel.translation.downloadRecommendedTranslationBundle() },
            )
        }
    }

    if (pipelineMode == TranslationPipelineMode.CUSTOM) {
        TranslatorCustomPipelineSection(
            state = state,
            viewModel = viewModel,
            selectedMode = selectedMode,
            onOpenAiModels = onOpenAiModels,
            onOpenModelCatalog = onOpenModelCatalog,
        )
    }

    Text(translatorPrivacySummary(state, pipelineMode, selectedMode), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
}
