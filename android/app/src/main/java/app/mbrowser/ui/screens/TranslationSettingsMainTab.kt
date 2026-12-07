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
import androidx.compose.ui.unit.dp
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
        SubheadTitle("Модели для операций")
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
        SubheadTitle("Профиль контента")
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
        TranslationEngineKind.LEGACY.label to "Стандартный встроенный переводчик страницы",
        TranslationEngineKind.ML_KIT.label to "Быстрый офлайн-перевод Google ML Kit на устройстве",
        TranslationEngineKind.MARIAN.label to "Локальные нейросети MarianMT / OPUS-MT без Google",
        TranslationEngineKind.NLLB.label to "Крупная многоязычная модель NLLB-200",
        TranslationEngineKind.HY_MT2.label to "Локальная модель Hy-MT2-1.8B GGUF через llama.cpp",
        TranslationEngineKind.LLM.label to "Перевод через выбранную нейросеть из раздела «Модели ИИ»",
    )
    SubheadTitle("Движки и языки")
    TranslationSettingsCard {
        MBrowserSelectField(
            label = "Перевод текста",
            options = engines.map { it.label },
            selected = settings.nativeEngine.label,
            optionSubtitles = engineSubtitles,
            onSelect = { label ->
                engines.firstOrNull { it.label == label }?.let { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(nativeEngine = chosen))
                }
            },
        )
        MBrowserSelectField(
            label = "Перевод на изображениях",
            options = engines.map { it.label },
            selected = settings.imageEngine.label,
            optionSubtitles = engineSubtitles,
            onSelect = { label ->
                engines.firstOrNull { it.label == label }?.let { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(imageEngine = chosen))
                }
            },
        )
        MBrowserSelectField(
            label = "Исходный язык",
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
                label = "Код языка NLLB",
                value = nllbCode,
                onValueChange = { nllbCode = it },
                placeholder = "Например, srp_Cyrl",
            )
            if (nllbCode.trim() != settings.sourceLanguage) {
                MBrowserPrimaryButton(
                    label = "Сохранить исходный язык",
                    onClick = {
                        viewModel.translation.updateTranslationSettings(settings.copy(sourceLanguage = nllbCode.trim()))
                    },
                )
            }
        }
        val batchOptions = listOf("Авто", "8", "16", "32")
        MBrowserSelectField(
            label = "Блоков в батче",
            options = batchOptions,
            selected = if (settings.batchItems == 0) "Авто" else settings.batchItems.toString(),
            onSelect = { chosen ->
                val count = if (chosen == "Авто") 0 else chosen.toIntOrNull() ?: 0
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
    SubheadTitle("Плашка и режим работы")
    MBrowserRuleList {
        MBrowserToggleRow(
            title = "Показывать плашку перевода",
            subtitle = "Быстрое переключение оригинала и перевода на странице",
            checked = visibleBar,
            onCheckedChange = { v -> viewModel.profiles.setTranslationBarVisible(v) },
        )
        MBrowserToggleRow(
            title = "Фоновая полировка Hy-MT2-1.8B",
            subtitle = "Мгновенный черновик сразу сменяется литературным переводом на устройстве",
            checked = settings.dualGearPolish,
            onCheckedChange = {
                viewModel.translation.updateTranslationSettings(settings.copy(dualGearPolish = it))
            },
        )
        MBrowserToggleRow(
            title = "Глоссарий имён и терминов серии",
            subtitle = "Сохраняет единые имена героев и терминов между главами",
            checked = settings.useSeriesGlossary,
            onCheckedChange = {
                viewModel.translation.updateTranslationSettings(settings.copy(useSeriesGlossary = it))
            },
        )
        val usesLlm = TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)
        MBrowserToggleRow(
            title = "Только офлайн",
            subtitle = "Использовать только скачанные языковые пакеты и модели",
            checked = settings.offlineOnly,
            showBottomDivider = usesLlm,
            onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(offlineOnly = it)) },
        )
        if (usesLlm) {
            MBrowserToggleRow(
                title = "JSON Schema",
                subtitle = "Включите, если провайдер поддерживает структурированный вывод",
                checked = settings.structuredOutput,
                showBottomDivider = false,
                onCheckedChange = {
                    viewModel.translation.updateTranslationSettings(settings.copy(structuredOutput = it))
                },
            )
        }
    }
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        MBrowserTextButton(label = "Очистить словари серий", onClick = viewModel.translation::clearSeriesGlossaries)
    }
    Text(
        text = "Скрытие плашки сохраняет перевод на текущей странице. Вернуть её можно здесь для всего профиля.",
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 6.dp),
    )
    if (TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)) {
        Spacer(Modifier.height(8.dp))
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserSecondaryButton(
                label = if (testingApi) "Проверяем API…" else "Проверить API перевода",
                enabled = !settings.offlineOnly && !testingApi,
                onClick = {
                    onTestingApiChange(true)
                    onApiTestResult(null)
                    scope.launch {
                        runCatching {
                            val sample = viewModel.translation.testTranslationApi(settings)
                            onApiTestResult(true to "Ответ API: $sample")
                        }.onFailure { failure ->
                            if (failure is CancellationException) throw failure
                            onApiTestResult(false to (failure.message ?: "Не удалось проверить API перевода"))
                        }
                        onTestingApiChange(false)
                    }
                },
            )
        }
        apiTestResult?.let { (ok, msg) ->
            Spacer(Modifier.height(8.dp))
            StatusBox(
                title = if (ok) "Подключение работает" else "Ошибка проверки API",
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
                text = if (settings.offlineOnly) "Офлайн" else "Онлайн + локально",
                tone = if (settings.offlineOnly) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
            )
        }
        Text(
            text = "Текст: ${settings.engine(false).label} · Изображения: ${settings.engine(true).label}",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Моделей: $installedModels · Языков ML Kit: $installedLanguages · " +
                    "Плашка ${if (visibleBar) "видна" else "скрыта"}",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                modifier = Modifier.weight(1f),
            )
            MBrowserTextButton(label = "Модели", onClick = onOpenModels)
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
    SubheadTitle("Способ перевода")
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
                            contentDescription = "Выбрано",
                            tint = c.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else null,
            )
        }
    }
}
