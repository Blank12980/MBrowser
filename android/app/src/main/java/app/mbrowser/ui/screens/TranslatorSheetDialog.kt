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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val initialResultVersion = remember { state.translationResultVersion }
    LaunchedEffect(state.isTranslating, state.translationError, state.translationResultVersion, activeTab) {
        if (activeTab != TAB_PAGE) {
            translationStarted = state.isTranslating
        } else if (state.translationResultVersion != initialResultVersion && state.translationError == null) {
            onDismiss()
        } else if (state.isTranslating) {
            translationStarted = true
        } else if (translationStarted && state.translationError == null) {
            onDismiss()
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
        ?: "Другой код ($lang)"
    val handleSheetDismiss: () -> Unit = {
        if (!dubbingUi.saving) {
            if (dubbingUi.done) viewModel.dubbing.dismissInline()
            onDismiss()
        }
    }

    TranslatorSheetContainer(
        title = when {
            activeTab == TAB_PAGE && state.isTranslating -> "Идёт перевод"
            activeTab == TAB_PAGE && !state.translationError.isNullOrBlank() -> "Ошибка перевода"
            else -> "Перевод"
        },
        showSettingsAction = !(activeTab == TAB_PAGE && state.isTranslating),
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
                onDismiss = onDismiss,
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
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    MBrowserBottomSheet(
        title = title,
        onDismiss = onDismiss,
        extraHeaderActions = if (showSettingsAction) {
            {
                MBrowserIconButton(
                    icon = MBrowserIcons.Settings,
                    contentDescription = "Все настройки перевода",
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
                tabs = listOf("Страница", "Речь", "Текст и файлы"),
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
            title = "Страница не открыта",
            detail = "Откройте сайт для перевода страницы или выберите вкладку «Речь» либо «Текст и файлы».",
        )
        return
    }
    val c = MBrowserColors
    val tab = state.activeTab
    val isOffline = tab.isOffline
    val sourceUrl = tab.offlineSourceUrl ?: tab.url
    val sourceLabel = remember(sourceUrl, isOffline, tab.title) {
        val domain = if (isOffline && !sourceUrl.startsWith("http")) tab.title
        else Uri.parse(sourceUrl).host.orEmpty().ifBlank { tab.title }
        if (isOffline) "Офлайн-копия · $domain" else domain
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
            Text("Исходная страница", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
    }

    when {
        state.isTranslating -> TranslatorProgressBody(
            state = state,
            translationProgressFlow = viewModel.translationProgress,
            selectedLangLabel = selectedLangLabel,
        )
        !state.translationError.isNullOrBlank() -> {
            Text("Язык → $selectedLangLabel", style = MaterialTheme.typography.titleMedium, color = c.ink)
            StatusBox(
                title = "Перевод не завершён",
                detail = "${state.translationError}\nСтраница доступна. Язык и режим сохранены для повторной попытки.",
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
                MBrowserSecondaryButton("Остановить перевод", { viewModel.pageTranslation.abortTranslation() }, icon = MBrowserIcons.Stop)
                MBrowserTextButton("В фоне", onClick = onDismiss)
            }
            !state.translationError.isNullOrBlank() -> {
                MBrowserPrimaryButton("Повторить", onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) })
                MBrowserTextButton("Изменить параметры", onClick = { viewModel.pageTranslation.abortTranslation() })
            }
            else -> {
                val customUsesMlKit = pipelineMode == TranslationPipelineMode.CUSTOM && (
                    state.translationSettings.engine(false) == TranslationEngineKind.ML_KIT ||
                        (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                            state.translationSettings.engine(true) == TranslationEngineKind.ML_KIT)
                    )
                MBrowserPrimaryButton(
                    label = if (customUsesMlKit) "Перевести с помощью Google" else "Перевести страницу",
                    onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                )
                if (tab.translationMode != TranslationMode.OFF) {
                    MBrowserTextButton(
                        label = "Оригинал",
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
        Triple(TranslationMode.MODE_A_TEXT_CHUNKS, "Только текст", MBrowserIcons.Text),
        Triple(TranslationMode.MODE_B_TEXT_AND_BLOCKS, "С сохранением вёрстки", MBrowserIcons.Layout),
        Triple(TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, "Текст и изображения", MBrowserIcons.Image),
    )

    MBrowserSelectField(
        label = "Перевести на",
        options = TranslationLanguagePresets.map { it.second } + "Другой код",
        selected = if (TranslationLanguagePresets.any { it.first.equals(lang, true) }) selectedLangLabel else "Другой код",
        onSelect = { label ->
            val matched = TranslationLanguagePresets.firstOrNull { it.second == label }
            if (matched != null) onLangChange(matched.first)
            else if (TranslationLanguagePresets.any { it.first.equals(lang, true) }) onLangChange("fr")
        },
    )
    if (TranslationLanguagePresets.none { it.first.equals(lang, true) }) {
        MBrowserTextField(label = "Код языка (ISO)", value = lang, onValueChange = onLangChange, placeholder = "fr, es, zh")
    }

    Text("Способ перевода", style = MaterialTheme.typography.titleSmall, color = c.ink)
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
                if (active) Icon(MBrowserIcons.Check, "Выбрано", tint = c.accent, modifier = Modifier.size(16.dp))
            }
        }
    }
    Text(pipelineMode.subtitle, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)

    Text("Что перевести", style = MaterialTheme.typography.titleSmall, color = c.ink)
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
            title = "Ускорьте комиксы и изображения ($missingCoreCount/3)",
            detail = "Скачайте компактный набор (~42 МБ): INT8-детектор облачков, Tiny OCR и нейро-очистку MI-GAN.",
            tone = SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton("Скачать набор (~42 МБ)", onClick = { viewModel.translation.downloadRecommendedTranslationBundle() })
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
