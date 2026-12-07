@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.engine.formatTransferBytes
import app.mbrowser.engine.formatTransferTime
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.MlKitTranslation
import app.mbrowser.engine.translation.ModelPackageCategory
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRichMetricGrid
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.MetricTileData
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class ModelCatalogFilter(val label: String) {
    ALL("Все"),
    INSTALLED("Установленные"),
    TRANSLATION("Перевод"),
    OCR_VISION("OCR и графика"),
    ML_KIT("Google ML Kit"),
}

@Composable
internal fun TranslationSettingsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val settings = state.translationSettings
    val visibleBar = !state.customization.translationBarHidden
    val scope = rememberCoroutineScope()
    val store = viewModel.translation.translationModels
    val packages = remember(store) { store.packages.filter { it.category != ModelPackageCategory.OFFLINE_AGENT } }

    val downloads by viewModel.translation.modelDownloads.collectAsStateWithLifecycle()
    val imports by viewModel.translation.modelImports.collectAsStateWithLifecycle()
    val transfers = downloads + imports
    val catalogRevision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val catalogRequest by viewModel.downloads.modelCatalogOpenRequests.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var catalogFilter by rememberSaveable { mutableStateOf(ModelCatalogFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var importModelId by remember { mutableStateOf<String?>(null) }

    var installedIds by remember { mutableStateOf(emptySet<String>()) }
    var pendingIds by remember { mutableStateOf(emptySet<String>()) }
    var installedBytes by remember { mutableStateOf(0L) }
    var installedMlKitLangs by remember { mutableStateOf(emptySet<String>()) }
    var apiTestResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingApi by remember { mutableStateOf(false) }

    LaunchedEffect(catalogRequest) {
        if (catalogRequest != 0) {
            selectedTab = 2
            catalogFilter = ModelCatalogFilter.ALL
            searchQuery = ""
            viewModel.downloads.consumeModelCatalogOpenRequest(catalogRequest)
        }
    }

    LaunchedEffect(store, catalogRevision) {
        try {
            val (ids, bytes, pending) = withContext(Dispatchers.IO) {
                val installed = packages.filter(store::installed)
                Triple(installed.mapTo(mutableSetOf()) { it.id }, installed.sumOf { it.bytes },
                    packages.filter(store::hasPendingDownload).mapTo(mutableSetOf()) { it.id })
            }
            installedIds = ids
            installedBytes = bytes
            pendingIds = pending
            installedMlKitLangs = MlKitTranslation.installedLanguages()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            installedMlKitLangs = emptySet()
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = importModelId
        importModelId = null
        if (uri != null && id != null) {
            viewModel.translation.importTranslationModelZip(id, uri)
        }
    }

    val engines = remember {
        TranslationEngineKind.entries.filter { BuildConfig.DEBUG || it != TranslationEngineKind.NLLB }
    }
    val engineSubtitles = remember {
        mapOf(
            TranslationEngineKind.LEGACY.label to "Стандартный встроенный переводчик страницы",
            TranslationEngineKind.ML_KIT.label to "Быстрый офлайн-перевод Google ML Kit на устройстве",
            TranslationEngineKind.MARIAN.label to "Локальные нейросети MarianMT / OPUS-MT без Google",
            TranslationEngineKind.NLLB.label to "Крупная многоязычная модель NLLB-200",
            TranslationEngineKind.HY_MT2.label to "Локальная модель Hy-MT2-1.8B GGUF через llama.cpp",
            TranslationEngineKind.LLM.label to "Перевод через выбранную нейросеть из раздела «Модели ИИ»",
        )
    }
    val ocrSubtitles = remember {
        mapOf(
            TranslationOcr.PADDLE.label to "Быстрый локальный нейросетевой OCR для текста и схем",
            TranslationOcr.PADDLE_TINY.label to "Облегчённый Crop OCR без тяжелого полноэкранного DBNet",
            TranslationOcr.TESSERACT.label to "Классический офлайн-движок с набором языков .traineddata",
            TranslationOcr.ML_KIT.label to "Встроенное распознавание текста Google ML Kit",
            TranslationOcr.MANGA.label to "Специализированный OCR для японской манги",
            TranslationOcr.PADDLE_VL.label to "Удалённый сервер PaddleOCR-VL для сложных документов",
        )
    }
    val retouchSubtitles = remember {
        mapOf(
            TranslationRetouch.AUTO.label to "Подбирается автоматически под тип изображения",
            TranslationRetouch.OVERLAY.label to "Перекрывает исходный текст аккуратной подложкой",
            TranslationRetouch.FILL.label to "Заливает область текста преобладающим фоном",
            TranslationRetouch.TELEA.label to "Быстрая реставрация фона методом OpenCV Telea",
            TranslationRetouch.NAVIER_STOKES.label to "Плавное восстановление текстур OpenCV Navier–Stokes",
            TranslationRetouch.MIGAN.label to "Быстрая нейросетевая очистка фона MI-GAN на устройстве",
            TranslationRetouch.LAMA.label to "Нейросетевая очистка фона LaMa (требуется пакет модели)",
        )
    }
    val compositionSubtitles = remember {
        mapOf(
            TranslationComposition.PAGE_MODE.label to "Выбирается по режиму перевода страницы",
            TranslationComposition.OVERLAY.label to "Интерактивные подписи поверх изображения",
            TranslationComposition.BITMAP.label to "Впечённый перевод прямо в растровую картинку",
        )
    }

    val sourceLanguageCodes = remember { listOf("") + MlKitTranslation.allSupportedLanguageCodes() }
    val languageLabel: (String) -> String = remember {
        { code ->
            if (code.isEmpty()) "Авто"
            else Locale.forLanguageTag(code)
                .getDisplayLanguage(Locale.forLanguageTag("ru"))
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("ru")) else it.toString() }
        }
    }
    val sourceLanguageOptions = remember(sourceLanguageCodes) {
        sourceLanguageCodes.map { code -> languageLabel(code) to code }
    }
    val selectedSourceLabel = remember(settings.sourceLanguage) { languageLabel(settings.sourceLanguage) }

    val q = searchQuery.trim()
    val filteredPackages = remember(packages, installedIds, catalogFilter, q) {
        if (catalogFilter == ModelCatalogFilter.ML_KIT) {
            emptyList()
        } else {
            packages.filter { pack ->
                val matchesCategory = when (catalogFilter) {
                    ModelCatalogFilter.ALL -> true
                    ModelCatalogFilter.INSTALLED -> pack.id in installedIds
                    ModelCatalogFilter.TRANSLATION -> pack.category == ModelPackageCategory.TRANSLATION
                    ModelCatalogFilter.OCR_VISION -> pack.category != ModelPackageCategory.TRANSLATION
                    ModelCatalogFilter.ML_KIT -> false
                }
                val matchesQuery = q.isEmpty() ||
                    pack.displayTitle.contains(q, ignoreCase = true) ||
                    pack.subtitle.contains(q, ignoreCase = true) ||
                    pack.id.contains(q, ignoreCase = true)
                matchesCategory && matchesQuery
            }
        }
    }
    val filteredMlKitCodes = remember(sourceLanguageCodes, installedMlKitLangs, catalogFilter, q) {
        if (catalogFilter != ModelCatalogFilter.ALL && catalogFilter != ModelCatalogFilter.ML_KIT) {
            emptyList()
        } else {
            sourceLanguageCodes
                .filter { it.isNotEmpty() }
                .filter { code ->
                    q.isEmpty() ||
                        languageLabel(code).contains(q, ignoreCase = true) ||
                        code.contains(q, ignoreCase = true)
                }
                .sortedWith(
                    compareByDescending<String> { it == "en" || it in installedMlKitLangs }
                        .thenBy { languageLabel(it) }
                )
        }
    }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = if (selectedTab != 2 && transfers.isNotEmpty()) {
            {
                MBrowserTextButton(
                    label = "Загрузки (${transfers.size})",
                    onClick = { selectedTab = 2 },
                )
            }
        } else null,
    ) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Перевод страниц",
                    lead = "Движки перевода, распознавание изображений и офлайн-модели.",
                )
            }

            if (selectedTab != 2) {
                items(transfers.values.toList(), key = { "transfer-${it.packageId}" }) { transfer ->
                    ModelDownloadProgressCard(
                        transfer = transfer,
                        onPause = if (transfer.packageId.startsWith("mlkit:")) null
                            else ({ viewModel.translation.pauseModelTransfer(transfer.packageId) }),
                        onOpenCatalog = { selectedTab = 2 },
                    )
                }
            }

            item {
                ActionTabRow(
                    tabs = listOf("Основные", "Изображения", "Модели (${installedIds.size})"),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }

            when (selectedTab) {
                0 -> {
                    item {
                        TranslationSummaryBanner(
                            settings = settings,
                            visibleBar = visibleBar,
                            installedModels = installedIds.size,
                            installedLanguages = installedMlKitLangs.size,
                            onOpenModels = { selectedTab = 2 },
                        )
                    }

                    item {
                        PipelineModeSelectorSection(
                            activeMode = settings.effectivePipelineMode(),
                            onSelect = viewModel.translation::setTranslationPipelineMode,
                        )
                    }

                    item {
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

                    item {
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

                    item {
                        SubheadTitle("Модели для операций")
                        TranslationOperationModelsSection(
                            state = state,
                            viewModel = viewModel,
                            selectedMode = null,
                            onOpenAiModels = { viewModel.chrome.navigateScreen(app.mbrowser.viewmodel.MBrowserScreen.MODELS) },
                            onOpenModelCatalog = { selectedTab = 2 },
                        )
                    }

                    item {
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
                            MBrowserToggleRow(
                                title = "Только офлайн",
                                subtitle = "Использовать только скачанные языковые пакеты и модели",
                                checked = settings.offlineOnly,
                                showBottomDivider = TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine),
                                onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(offlineOnly = it)) },
                            )
                            if (TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)) {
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
                            MBrowserTextButton(
                                label = "Очистить словари серий",
                                onClick = viewModel.translation::clearSeriesGlossaries,
                            )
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
                                        testingApi = true
                                        apiTestResult = null
                                        scope.launch {
                                            runCatching {
                                                val sample = viewModel.translation.testTranslationApi(settings)
                                                apiTestResult = true to "Ответ API: $sample"
                                            }.onFailure { failure ->
                                                if (failure is CancellationException) throw failure
                                                apiTestResult = false to (failure.message ?: "Не удалось проверить API перевода")
                                            }
                                            testingApi = false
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
                }

                1 -> {
                    item {
                        SubheadTitle("Распознавание текста (OCR)")
                        TranslationSettingsCard {
                            MBrowserSelectField(
                                label = "Движок OCR",
                                options = TranslationOcr.entries.map { it.label },
                                selected = settings.ocr.label,
                                optionSubtitles = ocrSubtitles,
                                onSelect = { label ->
                                    TranslationOcr.entries.firstOrNull { it.label == label }?.let { chosen ->
                                        viewModel.translation.updateTranslationSettings(settings.copy(ocr = chosen))
                                    }
                                },
                            )
                            if (settings.ocr == TranslationOcr.PADDLE_VL) {
                                var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
                                MBrowserTextField(
                                    label = "Сервер PaddleOCR-VL",
                                    value = endpoint,
                                    onValueChange = { endpoint = it },
                                    placeholder = "http://127.0.0.1:8080",
                                )
                                if (endpoint != settings.paddleVlEndpoint) {
                                    MBrowserPrimaryButton(
                                        label = "Сохранить адрес сервера",
                                        onClick = {
                                            val ep = endpoint.trim()
                                            viewModel.translation.updateTranslationSettings(settings.copy(paddleVlEndpoint = ep))
                                        },
                                    )
                                }
                            }
                            if (settings.comicDetector && settings.ocr != TranslationOcr.PADDLE_VL) {
                                MBrowserSelectField(
                                    label = "Звуковые эффекты",
                                    options = ComicSoundEffects.entries.map { it.label },
                                    selected = settings.comicSoundEffects.label,
                                    onSelect = { label ->
                                        ComicSoundEffects.entries.firstOrNull { it.label == label }?.let { chosen ->
                                            viewModel.translation.updateTranslationSettings(settings.copy(comicSoundEffects = chosen))
                                        }
                                    },
                                )
                            }
                        }
                    }

                    if (settings.ocr == TranslationOcr.TESSERACT || settings.ocr != TranslationOcr.PADDLE_VL) {
                        item {
                            MBrowserRuleList {
                                if (settings.ocr == TranslationOcr.TESSERACT) {
                                    RuleListRow(
                                        title = "Языки и пакеты Tesseract",
                                        detail = "Настройка .traineddata и дополнительных OCR-модулей",
                                        leadingIcon = MBrowserIcons.TextScan,
                                        showBottomDivider = settings.ocr != TranslationOcr.PADDLE_VL,
                                        onClick = viewModel.profiles::openOcrSettings,
                                    )
                                }
                                if (settings.ocr != TranslationOcr.PADDLE_VL) {
                                    MBrowserToggleRow(
                                        title = "Детектор текста и облачков",
                                        subtitle = "Размечает границы реплик манги и текст вне облачков",
                                        checked = settings.comicDetector,
                                        showBottomDivider = false,
                                        onCheckedChange = {
                                            viewModel.translation.updateTranslationSettings(settings.copy(comicDetector = it))
                                        },
                                    )
                                }
                            }
                        }
                    }

                    item {
                        SubheadTitle("Восстановление и отрисовка")
                        TranslationSettingsCard {
                            MBrowserSelectField(
                                label = "Восстановление фона",
                                options = TranslationRetouch.entries.map { it.label },
                                selected = settings.retouch.label,
                                optionSubtitles = retouchSubtitles,
                                onSelect = { label ->
                                    TranslationRetouch.entries.firstOrNull { it.label == label }?.let { chosen ->
                                        viewModel.translation.updateTranslationSettings(settings.copy(retouch = chosen))
                                    }
                                },
                            )
                            MBrowserSelectField(
                                label = "Отрисовка на веб-странице",
                                options = TranslationComposition.entries.map { it.label },
                                selected = settings.composition.label,
                                optionSubtitles = compositionSubtitles,
                                onSelect = { label ->
                                    TranslationComposition.entries.firstOrNull { it.label == label }?.let { chosen ->
                                        viewModel.translation.updateTranslationSettings(settings.copy(composition = chosen))
                                    }
                                },
                            )
                        }
                    }
                }

                2 -> {
                    item {
                        MBrowserRichMetricGrid(
                            items = listOf(
                                MetricTileData(
                                    label = "Локальные пакеты",
                                    value = "${installedIds.size}",
                                    caption = if (installedBytes > 0L) formatFileSizeRu(installedBytes) else "не скачаны",
                                    icon = MBrowserIcons.Archive,
                                ),
                                MetricTileData(
                                    label = "Языки ML Kit",
                                    value = "${installedMlKitLangs.size}",
                                    caption = if (settings.mlKitWifiOnly) "только по Wi‑Fi" else "любая сеть",
                                    icon = MBrowserIcons.Lang,
                                ),
                            ),
                        )
                        Spacer(Modifier.height(10.dp))
                        MBrowserRuleList {
                            MBrowserToggleRow(
                                title = "Загружать языки ML Kit только по Wi‑Fi",
                                subtitle = "Экономит мобильный трафик при скачивании пакетов Google",
                                checked = settings.mlKitWifiOnly,
                                showBottomDivider = false,
                                onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(mlKitWifiOnly = it)) },
                            )
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ModelCatalogFilter.entries.forEach { f ->
                                val selected = catalogFilter == f
                                val shape = RoundedCornerShape(999.dp)
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .clip(shape)
                                        .background(if (selected) c.accentQuiet else c.surface)
                                        .border(
                                            width = if (selected) 1.5.dp else c.controlBorderWidth,
                                            color = if (selected) c.accent else c.divider,
                                            shape = shape,
                                        )
                                        .clickable { catalogFilter = f }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = f.label,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (selected) c.accent else c.ink,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    item {
                        MBrowserTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = "Найти модель, язык или OCR-пакет",
                            leading = {
                                Icon(
                                    imageVector = MBrowserIcons.Search,
                                    contentDescription = null,
                                    tint = c.inkSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            trailing = if (searchQuery.isNotEmpty()) {
                                {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = "Очистить поиск",
                                        onClick = { searchQuery = "" },
                                    )
                                }
                            } else null,
                        )
                    }

                    item {
                        val coreIds = remember(store) { store.recommendedCorePackageIds() }
                        val missingCore = remember(coreIds, installedIds) { coreIds.count { it !in installedIds } }
                        if (missingCore > 0) {
                            RecommendedCoreBundleBanner(
                                missingCount = missingCore,
                                totalCount = coreIds.size,
                                offlineOnly = settings.offlineOnly,
                                onDownload = viewModel.translation::downloadRecommendedTranslationBundle,
                            )
                        }
                    }

                    if (filteredPackages.isNotEmpty()) {
                        item {
                            SubheadTitle("Офлайн-пакеты (${filteredPackages.size})")
                        }
                        items(filteredPackages, key = { it.id }) { pack ->
                            val isInstalled = pack.id in installedIds
                            val isUpdating = !isInstalled && store.hasOlderVersion(pack)
                            val activeTransfer = transfers[pack.id]
                            TranslationPackageCard(
                                pack = pack,
                                installed = isInstalled,
                                updateAvailable = isUpdating,
                                selected = settings.modelId == pack.id,
                                transfer = activeTransfer,
                                pending = pack.id in pendingIds,
                                online = !settings.offlineOnly,
                                onSelect = { viewModel.translation.updateTranslationSettings(settings.copy(modelId = pack.id)) },
                                onDownload = { viewModel.translation.downloadTranslationModel(pack.id) },
                                onPause = { viewModel.translation.pauseModelTransfer(pack.id) },
                                onDelete = { viewModel.translation.deleteTranslationModel(pack.id) },
                                onImport = {
                                    importModelId = pack.id
                                    zipPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                                },
                            )
                        }
                    }

                    if (filteredMlKitCodes.isNotEmpty()) {
                        item {
                            SubheadTitle("Языки Google ML Kit (${filteredMlKitCodes.size})")
                            Text(
                                text = "Для неанглийских пар используется английский как промежуточный язык.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                            MBrowserRuleList {
                                filteredMlKitCodes.forEachIndexed { idx, code ->
                                    val langName = languageLabel(code)
                                    val isInstalled = code in installedMlKitLangs
                                    val transferId = "mlkit:$code"
                                    val activeTransfer = transfers[transferId]
                                    MlKitLanguageRow(
                                        code = code,
                                        displayName = langName,
                                        installed = isInstalled,
                                        transfer = activeTransfer,
                                        online = !settings.offlineOnly,
                                        showDivider = idx < filteredMlKitCodes.lastIndex,
                                        onDownload = { viewModel.translation.downloadMlKitLanguage(code, langName) },
                                        onDelete = { viewModel.translation.deleteMlKitLanguage(code, langName) },
                                    )
                                }
                            }
                        }
                    }

                    if (filteredPackages.isEmpty() && filteredMlKitCodes.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Search,
                                title = "Ничего не найдено",
                                detail = "Измените поисковый запрос или выберите другую категорию моделей.",
                                actionLabel = "Сбросить фильтр",
                                onAction = {
                                    searchQuery = ""
                                    catalogFilter = ModelCatalogFilter.ALL
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationSettingsCard(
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
                text = "Моделей: $installedModels · Языков ML Kit: $installedLanguages · Плашка ${if (visibleBar) "видна" else "скрыта"}",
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
private fun ModelDownloadProgressCard(
    transfer: ModelTransferProgress,
    onPause: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.accentQuiet)
            .border(1.dp, c.accent, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = transfer.label,
                style = MaterialTheme.typography.titleMedium,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(8.dp))
            StatusTag(
                text = transfer.percent?.let { "$it%" } ?: transfer.phase.label,
                tone = SemanticTone.NEUTRAL,
            )
        }
        ModelDownloadProgressTelemetry(transfer = transfer)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MBrowserTextButton(label = "К моделям", onClick = onOpenCatalog)
            if (onPause != null) {
                MBrowserSecondaryButton(
                    label = if (transfer.isImport) "Остановить" else "Приостановить",
                    onClick = onPause,
                )
            }
        }
    }
}

@Composable
internal fun ModelDownloadProgressTelemetry(transfer: ModelTransferProgress) {
    val c = MBrowserColors
    var elapsedSec by remember(transfer.startedAtMs) { mutableIntStateOf(0) }
    if (transfer.indeterminate) {
        LaunchedEffect(transfer.startedAtMs) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - transfer.startedAtMs) / 1000L).toInt().coerceAtLeast(0)
                delay(1000L)
            }
        }
    }
    MBrowserProgressBar(
        progress = transfer.fraction,
        height = 8.dp,
        color = c.accent,
        trackColor = c.surface,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val leftSummary = if (transfer.indeterminate) {
            "${transfer.phase.label} · Google Play (${elapsedSec} с)"
        } else {
            buildString {
                append(transfer.phase.label)
                if (transfer.totalBytes > 0L) {
                    append(" · ${formatTransferBytes(transfer.downloadedBytes)} / ${formatTransferBytes(transfer.totalBytes)}")
                }
                if (transfer.speedBytesPerSec > 0L) {
                    append(" · ${formatTransferBytes(transfer.speedBytesPerSec)}/с")
                }
                transfer.etaSeconds?.takeIf { it > 0L }?.let { eta ->
                    append(" · ~${formatTransferTime(eta)}")
                }
            }
        }
        Text(
            text = leftSummary,
            style = MaterialTheme.typography.labelMedium,
            color = c.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        transfer.percent?.let { pct ->
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = c.accent,
            )
        }
    }
    if (transfer.totalFiles > 1 && transfer.currentFileName.isNotBlank()) {
        Text(
            text = "Файл ${transfer.currentFileIndex} из ${transfer.totalFiles}: ${transfer.currentFileName}",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TranslationPackageCard(
    pack: TranslationModelPackage,
    installed: Boolean,
    updateAvailable: Boolean,
    selected: Boolean,
    transfer: ModelTransferProgress?,
    pending: Boolean,
    online: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onImport: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    val highlighted = transfer != null || selected
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) c.accentQuiet.copy(alpha = 0.45f) else c.surface)
            .border(
                width = if (highlighted) 1.5.dp else c.controlBorderWidth,
                color = if (highlighted) c.accent else c.divider,
                shape = shape,
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = pack.displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                )
                Text(
                    text = pack.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
            Spacer(Modifier.size(8.dp))
            when {
                transfer != null -> StatusTag(transfer.percent?.let { "$it%" } ?: "Загрузка", SemanticTone.NEUTRAL)
                selected && installed -> StatusTag("Выбран", SemanticTone.POSITIVE)
                installed -> StatusTag("Установлен", SemanticTone.POSITIVE)
                pending -> StatusTag("Пауза", SemanticTone.NEUTRAL)
                updateAvailable -> StatusTag("Обновление", SemanticTone.WARNING)
                else -> StatusTag(pack.category.label, SemanticTone.NEUTRAL)
            }
        }

        Text(
            text = "${formatFileSizeRu(pack.bytes)} · ${pack.licenseLabel} · файлов: ${pack.files.size}",
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
        )

        if (transfer != null) {
            ModelDownloadProgressTelemetry(transfer = transfer)
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserSecondaryButton(
                    label = if (transfer.isImport) "Остановить" else "Приостановить",
                    onClick = onPause,
                )
            }
        } else {
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                if (installed) {
                    if (pack.runtime in setOf("tflite", "marian")) {
                        if (selected) {
                            MBrowserSecondaryButton(
                                label = "Выбран",
                                icon = MBrowserIcons.Check,
                                enabled = false,
                                onClick = {},
                            )
                        } else {
                            MBrowserPrimaryButton(
                                label = "Выбрать",
                                onClick = onSelect,
                            )
                        }
                    }
                    MBrowserDangerButton(
                        label = "Удалить",
                        icon = MBrowserIcons.Trash,
                        onClick = onDelete,
                    )
                } else {
                    MBrowserPrimaryButton(
                        label = when {
                            pending -> "Продолжить"
                            updateAvailable -> "Обновить"
                            else -> "Скачать"
                        },
                        icon = MBrowserIcons.Download,
                        enabled = online,
                        onClick = onDownload,
                    )
                    MBrowserSecondaryButton(
                        label = "Импорт ZIP",
                        icon = MBrowserIcons.File,
                        onClick = onImport,
                    )
                }
            }
        }
    }
}

@Composable
private fun MlKitLanguageRow(
    code: String,
    displayName: String,
    installed: Boolean,
    transfer: ModelTransferProgress?,
    online: Boolean,
    showDivider: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(min = 38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.surfaceQuiet)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = code.uppercase(Locale.ROOT),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (installed) c.accent else c.inkSecondary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = c.ink,
                    )
                    Text(
                        text = when {
                            code == "en" -> "Встроен в систему"
                            transfer != null -> transfer.phase.label
                            installed -> "Готов к офлайн-переводу"
                            else -> "Не скачан"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (installed) c.positive else c.inkSecondary,
                    )
                }
                when {
                    code == "en" -> StatusTag("Встроен", SemanticTone.POSITIVE)
                    transfer != null -> Unit
                    installed -> MBrowserDangerButton(
                        label = "Удалить",
                        onClick = onDelete,
                    )
                    else -> MBrowserTextButton(
                        label = "Скачать",
                        icon = MBrowserIcons.Download,
                        enabled = online,
                        onClick = onDownload,
                    )
                }
            }
            if (transfer != null) {
                ModelDownloadProgressTelemetry(transfer = transfer)
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 1.dp,
                color = c.divider,
            )
        }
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

@Composable
private fun RecommendedCoreBundleBanner(
    missingCount: Int,
    totalCount: Int,
    offlineOnly: Boolean,
    onDownload: () -> Unit,
) {
    StatusBox(
        title = "Базовый набор для Гибрида и Офлайна (осталось $missingCount из $totalCount)",
        detail = "Компактные локальные модели (~42 МБ): INT8-детектор облачков, PP-OCRv6 Tiny и нейро-очистка MI-GAN.",
        tone = SemanticTone.NEUTRAL,
    )
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        MBrowserSecondaryButton(
            label = "Скачать базовый набор (~42 МБ)",
            enabled = !offlineOnly,
            onClick = onDownload,
        )
    }
}
