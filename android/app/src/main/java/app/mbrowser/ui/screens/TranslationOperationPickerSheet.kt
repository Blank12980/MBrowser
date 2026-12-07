@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.BuildConfig
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun TranslationOperationModelPickerSheet(
    operation: TranslationOperationKind,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    onSwitchOperation: (TranslationOperationKind) -> Unit,
    onDismiss: () -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
    onOpenOcrSettings: () -> Unit,
) {
    val c = MBrowserColors
    val settings = state.translationSettings
    val engines = remember(settings.offlineOnly) {
        TranslationEngineKind.entries.filter {
            (BuildConfig.DEBUG || it != TranslationEngineKind.NLLB) &&
                (!settings.offlineOnly || (it != TranslationEngineKind.LEGACY && it != TranslationEngineKind.LLM))
        }
    }
    val marianPacks = remember(packages) {
        packages.filter { it.runtime in setOf("tflite", "marian") }
            .sortedWith(compareByDescending<TranslationModelPackage> { it.id in installedIds }.thenBy { it.displayTitle })
    }
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = "Выбрано",
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserBottomSheet(title = operation.title, onDismiss = onDismiss) {
        Text(text = operation.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)

        when (operation) {
            TranslationOperationKind.TEXT_TRANSLATION -> TextTranslationPickerBody(
                state = state,
                viewModel = viewModel,
                settings = settings,
                engines = engines,
                packages = packages,
                marianPacks = marianPacks,
                installedIds = installedIds,
                onDismiss = onDismiss,
                onOpenAiModels = onOpenAiModels,
                onOpenModelCatalog = onOpenModelCatalog,
            )

            TranslationOperationKind.IMAGE_TEXT_TRANSLATION -> ImageTextTranslationPickerBody(
                state = state,
                viewModel = viewModel,
                settings = settings,
                engines = engines,
                packages = packages,
                marianPacks = marianPacks,
                installedIds = installedIds,
                checkTrailing = checkTrailing,
                onSwitchOperation = onSwitchOperation,
                onDismiss = onDismiss,
                onOpenAiModels = onOpenAiModels,
                onOpenModelCatalog = onOpenModelCatalog,
            )

            TranslationOperationKind.IMAGE_OVERLAY_VISION -> AiFeatureModelPickerList(
                feature = AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
                state = state,
                viewModel = viewModel,
                onSelected = onDismiss,
                onOpenAiModels = onOpenAiModels,
            )

            TranslationOperationKind.IMAGE_REDRAW -> AiFeatureModelPickerList(
                feature = AiRoutingFeature.IMAGE_GENERATION,
                state = state,
                viewModel = viewModel,
                onSelected = onDismiss,
                onOpenAiModels = onOpenAiModels,
            )

            TranslationOperationKind.IMAGE_OCR -> ImageOcrPickerBody(
                settings = settings,
                viewModel = viewModel,
                installedIds = installedIds,
                checkTrailing = checkTrailing,
                onOpenModelCatalog = onOpenModelCatalog,
                onOpenOcrSettings = onOpenOcrSettings,
            )

            TranslationOperationKind.BACKGROUND_RETOUCH -> BackgroundRetouchPickerBody(
                settings = settings,
                viewModel = viewModel,
                installedIds = installedIds,
                checkTrailing = checkTrailing,
                onDismiss = onDismiss,
                onOpenModelCatalog = onOpenModelCatalog,
            )

            TranslationOperationKind.DECISION_GATE -> AiFeatureModelPickerList(
                feature = AiRoutingFeature.DECISION_GATE,
                state = state,
                viewModel = viewModel,
                onSelected = onDismiss,
                onOpenAiModels = onOpenAiModels,
            )
        }
    }
}

@Composable
private fun TextTranslationPickerBody(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    settings: TranslationSettings,
    engines: List<TranslationEngineKind>,
    packages: List<TranslationModelPackage>,
    marianPacks: List<TranslationModelPackage>,
    installedIds: Set<String>,
    onDismiss: () -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    MBrowserSelectField(
        label = "Движок перевода текста",
        options = engines.map { it.label },
        selected = settings.engine(false).label,
        onSelect = { label ->
            engines.firstOrNull { it.label == label }?.let { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(nativeEngine = chosen))
            }
        },
    )
    when (settings.engine(false)) {
        TranslationEngineKind.LEGACY, TranslationEngineKind.LLM -> AiFeatureModelPickerList(
            feature = AiRoutingFeature.TEXT_TRANSLATION,
            state = state,
            viewModel = viewModel,
            onSelected = onDismiss,
            onOpenAiModels = onOpenAiModels,
        )
        TranslationEngineKind.MARIAN -> MarianPackPickerList(
            packs = marianPacks,
            installedIds = installedIds,
            selectedId = settings.modelId,
            includeFollowText = false,
            onSelect = { id ->
                viewModel.translation.updateTranslationSettings(settings.copy(modelId = id))
                onDismiss()
            },
            onOpenModelCatalog = onOpenModelCatalog,
        )
        TranslationEngineKind.ML_KIT -> {
            StatusBox(
                title = "Google ML Kit",
                detail = "Языковые пакеты выбираются автоматически по языку страницы и цели.",
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Языки ML Kit", onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.NLLB -> {
            val ready = packages.any { it.runtime == "nllb" && it.id in installedIds }
            StatusBox(
                title = if (ready) "NLLB-200 установлен" else "Требуется загрузка NLLB-200",
                detail = "Единая многоязычная модель для перевода на 200 языков.",
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Каталог моделей", onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.HY_MT2 -> {
            val ready = "hy-mt2-1.8b-q4" in installedIds
            StatusBox(
                title = if (ready) "Hy-MT2-1.8B установлен" else "Требуется загрузка Hy-MT2-1.8B",
                detail = "Локальная модель GGUF для качественного литературного перевода и полировки.",
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Каталог моделей", onClick = onOpenModelCatalog)
            }
        }
    }
}

@Composable
private fun ImageTextTranslationPickerBody(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    settings: TranslationSettings,
    engines: List<TranslationEngineKind>,
    packages: List<TranslationModelPackage>,
    marianPacks: List<TranslationModelPackage>,
    installedIds: Set<String>,
    checkTrailing: @Composable () -> Unit,
    onSwitchOperation: (TranslationOperationKind) -> Unit,
    onDismiss: () -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    MBrowserSelectField(
        label = "Движок перевода на изображениях",
        options = engines.map { it.label },
        selected = settings.engine(true).label,
        onSelect = { label ->
            engines.firstOrNull { it.label == label }?.let { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(imageEngine = chosen))
            }
        },
    )
    when (settings.engine(true)) {
        TranslationEngineKind.LEGACY -> {
            StatusBox(
                title = "Действующий режим (ИИ)",
                detail = "Для режима «С сохранением вёрстки» используется Vision-модель, " +
                    "для режима «Текст и изображения» — модель генерации фото.",
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(
                    label = "Настроить Vision",
                    onClick = { onSwitchOperation(TranslationOperationKind.IMAGE_OVERLAY_VISION) },
                )
                MBrowserSecondaryButton(
                    label = "Настроить перерисовку",
                    onClick = { onSwitchOperation(TranslationOperationKind.IMAGE_REDRAW) },
                )
            }
        }
        TranslationEngineKind.LLM -> {
            val selectable = selectableModelsForFeature(
                feature = AiRoutingFeature.TEXT_TRANSLATION,
                models = state.aiModels,
                canResolve = { viewModel.aiModels.resolveModelRuntime(it) != null },
            )
            val textLlm = resolveFeatureModelConfigs(
                feature = AiRoutingFeature.TEXT_TRANSLATION,
                models = state.aiModels,
                routing = state.aiFeatureRouting,
                enableFallbackModel = state.concurrencySettings.enableFallbackModel,
                canResolve = { viewModel.aiModels.resolveModelRuntime(it) != null },
            ).primary
            MBrowserRuleList {
                RuleListRow(
                    title = "Как для перевода текста",
                    detail = textLlm?.let { "Сейчас: ${it.displayName}" } ?: "Использует основную LLM для текста",
                    active = settings.imageLlmModelId.isBlank(),
                    showBottomDivider = selectable.isNotEmpty(),
                    showChevron = false,
                    onClick = {
                        viewModel.translation.updateTranslationSettings(settings.copy(imageLlmModelId = ""))
                        onDismiss()
                    },
                    trailing = if (settings.imageLlmModelId.isBlank()) checkTrailing else null,
                )
                selectable.forEachIndexed { idx, model ->
                    val selected = settings.imageLlmModelId == model.id
                    val provName = viewModel.aiModels.resolveModelRuntime(model)?.provider?.name
                    RuleListRow(
                        title = model.displayName,
                        detail = buildString {
                            append(model.modelId)
                            if (!provName.isNullOrBlank()) append(" · $provName")
                        },
                        active = selected,
                        showBottomDivider = idx < selectable.lastIndex,
                        showChevron = false,
                        onClick = {
                            viewModel.translation.updateTranslationSettings(settings.copy(imageLlmModelId = model.id))
                            onDismiss()
                        },
                        trailing = if (selected) checkTrailing else null,
                    )
                }
            }
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserTextButton(label = "Модели ИИ", onClick = onOpenAiModels)
            }
        }
        TranslationEngineKind.MARIAN -> MarianPackPickerList(
            packs = marianPacks,
            installedIds = installedIds,
            selectedId = settings.imageModelId,
            includeFollowText = true,
            followTextDetail = packages.firstOrNull { it.id == settings.modelId }?.displayTitle
                ?.let { "Сейчас: $it" } ?: "Использует модель перевода текста",
            onSelect = { id ->
                viewModel.translation.updateTranslationSettings(settings.copy(imageModelId = id))
                onDismiss()
            },
            onOpenModelCatalog = onOpenModelCatalog,
        )
        TranslationEngineKind.ML_KIT -> {
            StatusBox(
                title = "Google ML Kit",
                detail = "Языковые пакеты для перевода распознанного текста работают локально.",
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Языки ML Kit", onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.NLLB -> {
            val ready = packages.any { it.runtime == "nllb" && it.id in installedIds }
            StatusBox(
                title = if (ready) "NLLB-200 установлен" else "Требуется загрузка NLLB-200",
                detail = "Многоязычная модель для перевода текста с изображений.",
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Каталог моделей", onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.HY_MT2 -> {
            val ready = "hy-mt2-1.8b-q4" in installedIds
            StatusBox(
                title = if (ready) "Hy-MT2-1.8B установлен" else "Требуется загрузка Hy-MT2-1.8B",
                detail = "Контекстный перевод реплик на изображениях через локальный llama.cpp.",
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = "Каталог моделей", onClick = onOpenModelCatalog)
            }
        }
    }
}

@Composable
private fun ImageOcrPickerBody(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
    installedIds: Set<String>,
    checkTrailing: @Composable () -> Unit,
    onOpenModelCatalog: () -> Unit,
    onOpenOcrSettings: () -> Unit,
) {
    val availableOcrs = remember(settings.offlineOnly) {
        TranslationOcr.entries.filter { !settings.offlineOnly || it != TranslationOcr.PADDLE_VL }
    }
    val activeOcr = settings.effectiveOcr()
    MBrowserRuleList {
        availableOcrs.forEachIndexed { idx, ocr ->
            val selected = activeOcr == ocr
            val detail = when (ocr) {
                TranslationOcr.PADDLE -> {
                    val ready = "paddle-v6-det" in installedIds && settings.effectivePaddleRecPack() in installedIds
                    if (ready) "Локальный нейросетевой OCR · пакеты готовы"
                    else "Локальный нейросетевой OCR · требуется загрузка пакетов"
                }
                TranslationOcr.PADDLE_TINY -> if ("paddle-v6-tiny-rec" in installedIds) {
                    "Быстрый Crop OCR без тяжелого DBNet · готов"
                } else "Быстрый Crop OCR без тяжелого DBNet · требуется загрузка"
                TranslationOcr.TESSERACT -> "Классический офлайн-движок (.traineddata)"
                TranslationOcr.ML_KIT -> "Встроенный OCR Google ML Kit"
                TranslationOcr.MANGA -> if ("manga-ocr" in installedIds) {
                    "Только японская манга · установлен"
                } else "Только японская манга · требуется загрузка"
                TranslationOcr.PADDLE_VL -> if (settings.paddleVlEndpoint.isNotBlank()) {
                    "Сервер: ${settings.paddleVlEndpoint}"
                } else "Удалённый сервер PaddleOCR-VL"
            }
            RuleListRow(
                title = ocr.label,
                detail = detail,
                active = selected,
                showBottomDivider = idx < availableOcrs.lastIndex,
                showChevron = false,
                onClick = { viewModel.translation.updateTranslationSettings(settings.copy(ocr = ocr)) },
                trailing = if (selected) checkTrailing else null,
            )
        }
    }

    if (activeOcr == TranslationOcr.PADDLE || activeOcr == TranslationOcr.PADDLE_TINY) {
        val recOptions = listOf(
            "" to "Авто по языку",
            "paddle-v6-tiny-rec" to "PP-OCRv6 Tiny · Быстрый (EN/ZH)",
            "paddle-v6-rec" to "PaddleOCR v6 · Латиница и общие",
            "paddle-v5-ko" to "PaddleOCR v5 · Корейский",
            "paddle-v5-cyrillic" to "PaddleOCR v5 · Кириллица",
        )
        MBrowserSelectField(
            label = "Пакет распознавания PaddleOCR",
            options = recOptions.map { it.second },
            selected = recOptions.firstOrNull { it.first == settings.paddleRecPackageId }?.second ?: "Авто по языку",
            onSelect = { label ->
                val chosenId = recOptions.firstOrNull { it.second == label }?.first ?: ""
                viewModel.translation.updateTranslationSettings(settings.copy(paddleRecPackageId = chosenId))
            },
        )
    }

    if (activeOcr == TranslationOcr.PADDLE_VL) {
        var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
        MBrowserTextField(
            label = "Сервер PaddleOCR-VL",
            value = endpoint,
            onValueChange = { endpoint = it },
            placeholder = "http://127.0.0.1:8080",
        )
        if (endpoint.trim() != settings.paddleVlEndpoint) {
            MBrowserPrimaryButton(
                label = "Сохранить адрес сервера",
                onClick = {
                    viewModel.translation.updateTranslationSettings(settings.copy(paddleVlEndpoint = endpoint.trim()))
                },
            )
        }
    } else {
        MBrowserRuleList {
            val detReady = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
            MBrowserToggleRow(
                title = "Детектор текста и облачков",
                subtitle = if (detReady) {
                    "Размечает границы реплик манги и текст вне облачков"
                } else "Требуется пакет «Детектор комиксов v4 INT8» или «Детектор комиксов»",
                checked = settings.comicDetector,
                showBottomDivider = false,
                onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(comicDetector = it)) },
            )
        }
    }

    MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
        MBrowserSecondaryButton(label = "Каталог OCR-моделей", onClick = onOpenModelCatalog)
        if (settings.ocr == TranslationOcr.TESSERACT) {
            MBrowserTextButton(label = "Пакеты Tesseract", onClick = onOpenOcrSettings)
        }
    }
}

@Composable
private fun BackgroundRetouchPickerBody(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
    installedIds: Set<String>,
    checkTrailing: @Composable () -> Unit,
    onDismiss: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    MBrowserRuleList {
        TranslationRetouch.entries.forEachIndexed { idx, retouch ->
            val selected = settings.retouch == retouch
            val detail = when (retouch) {
                TranslationRetouch.AUTO -> "Подбирается автоматически под тип изображения"
                TranslationRetouch.OVERLAY -> "Перекрывает исходный текст подложкой"
                TranslationRetouch.FILL -> "Заливает область текста преобладающим фоном"
                TranslationRetouch.TELEA -> "Быстрая реставрация фона OpenCV Telea"
                TranslationRetouch.NAVIER_STOKES -> "Плавное восстановление текстур OpenCV Navier–Stokes"
                TranslationRetouch.MIGAN -> if ("migan" in installedIds) {
                    "Быстрая нейросетевая очистка MI-GAN · модель готова"
                } else "Быстрая нейросетевая очистка MI-GAN · требуется загрузка"
                TranslationRetouch.LAMA -> if ("lama" in installedIds) {
                    "Нейросетевая очистка фона · модель установлена"
                } else "Нейросетевая очистка фона · требуется загрузка LaMa"
            }
            RuleListRow(
                title = retouch.label,
                detail = detail,
                active = selected,
                showBottomDivider = idx < TranslationRetouch.entries.lastIndex,
                showChevron = false,
                onClick = {
                    viewModel.translation.updateTranslationSettings(settings.copy(retouch = retouch))
                    onDismiss()
                },
                trailing = if (selected) checkTrailing else null,
            )
        }
    }
    if ("migan" !in installedIds || "lama" !in installedIds) {
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton(label = "Скачать MI-GAN / LaMa", onClick = onOpenModelCatalog)
        }
    }
}
