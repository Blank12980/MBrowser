@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.ModelPackageCategory
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TranslationOperationKind(
    val title: String,
    val description: String,
    val icon: ImageVector,
) {
    TEXT_TRANSLATION(
        title = "Перевод текста",
        description = "Перевод текста веб-страниц, фрагментов и документов",
        icon = MBrowserIcons.Lang,
    ),
    IMAGE_TEXT_TRANSLATION(
        title = "Перевод на изображениях",
        description = "Перевод распознанного текста на картинках и в комиксах",
        icon = MBrowserIcons.Image,
    ),
    IMAGE_OVERLAY_VISION(
        title = "Схемы и вёрстка (Vision)",
        description = "Блочный перевод с сохранением расположения подписей",
        icon = MBrowserIcons.Layout,
    ),
    IMAGE_REDRAW(
        title = "Перерисовка изображений",
        description = "Режим «Текст и изображения» и точечный перевод фото",
        icon = MBrowserIcons.Brush,
    ),
    IMAGE_OCR(
        title = "Распознавание текста (OCR)",
        description = "Извлечение текста с изображений перед переводом",
        icon = MBrowserIcons.TextScan,
    ),
    BACKGROUND_RETOUCH(
        title = "Восстановление фона",
        description = "Очистка исходного текста перед отрисовкой перевода",
        icon = MBrowserIcons.Layers,
    ),
    DECISION_GATE(
        title = "Проверка необходимости перевода",
        description = "Быстрая оценка языка страницы и блоков перед запуском LLM",
        icon = MBrowserIcons.Route,
    ),
}

internal fun isTranslationOperationActiveForMode(
    operation: TranslationOperationKind,
    mode: TranslationMode?,
    settings: TranslationSettings,
): Boolean {
    if (mode == null || mode == TranslationMode.OFF) return false
    val textEngine = settings.engine(false)
    val imageEngine = settings.engine(true)
    return when (operation) {
        TranslationOperationKind.TEXT_TRANSLATION -> true
        TranslationOperationKind.IMAGE_TEXT_TRANSLATION ->
            mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_OVERLAY_VISION ->
            mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS && imageEngine == TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_REDRAW ->
            mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN && imageEngine == TranslationEngineKind.LEGACY
        TranslationOperationKind.IMAGE_OCR ->
            mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.BACKGROUND_RETOUCH ->
            mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN && imageEngine != TranslationEngineKind.LEGACY
        TranslationOperationKind.DECISION_GATE ->
            textEngine == TranslationEngineKind.LEGACY ||
                (mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine == TranslationEngineKind.LEGACY)
    }
}

private fun paddleRecPackLabel(packId: String): String = when (packId) {
    "paddle-v6-tiny-rec" -> "PP-OCRv6 Tiny · Быстрый (EN/ZH)"
    "paddle-v6-rec" -> "PaddleOCR v6 · Латиница и общие"
    "paddle-v5-ko" -> "PaddleOCR v5 · Корейский"
    "paddle-v5-cyrillic" -> "PaddleOCR v5 · Кириллица"
    else -> "Авто по языку"
}

internal fun translationOperationSummary(
    operation: TranslationOperationKind,
    state: MBrowserUiState,
    packages: List<TranslationModelPackage>,
    installedIds: Set<String>,
    canResolveAi: (AiModelConfig) -> Boolean,
): String {
    val settings = state.translationSettings
    fun resolveFeature(feature: AiRoutingFeature, overrideId: String? = null) = resolveFeatureModelConfigs(
        feature = feature,
        models = state.aiModels,
        routing = state.aiFeatureRouting,
        explicitOverrideModelId = overrideId,
        enableFallbackModel = state.concurrencySettings.enableFallbackModel,
        canResolve = canResolveAi,
    )

    fun marianLabel(packId: String): String {
        if (packId.isBlank()) return "модель не выбрана"
        val pack = packages.firstOrNull { it.id == packId } ?: return packId
        val installed = pack.id in installedIds
        return if (installed) pack.displayTitle else "${pack.displayTitle} (требуется загрузка)"
    }

    return when (operation) {
        TranslationOperationKind.TEXT_TRANSLATION -> when (val engine = settings.engine(false)) {
            TranslationEngineKind.LEGACY, TranslationEngineKind.LLM -> {
                val res = resolveFeature(AiRoutingFeature.TEXT_TRANSLATION)
                val modelName = res.primary?.displayName ?: "не задана"
                val prefix = if (res.usingExplicitRoute) "" else if (res.primary != null) "Авто: " else ""
                "${engine.label} · $prefix$modelName"
            }
            TranslationEngineKind.ML_KIT -> "Google ML Kit · офлайн-пакеты"
            TranslationEngineKind.MARIAN -> "MarianMT · ${marianLabel(settings.effectiveMarianModelId(false))}"
            TranslationEngineKind.NLLB -> {
                val nllbInstalled = packages.any { it.runtime == "nllb" && it.id in installedIds }
                if (nllbInstalled) "NLLB-200 · установлен" else "NLLB-200 · требуется загрузка"
            }
            TranslationEngineKind.HY_MT2 -> {
                if ("hy-mt2-1.8b-q4" in installedIds) "Hy-MT2-1.8B · установлен" else "Hy-MT2-1.8B · требуется загрузка"
            }
        }

        TranslationOperationKind.IMAGE_TEXT_TRANSLATION -> when (val engine = settings.engine(true)) {
            TranslationEngineKind.LEGACY -> "Действующий режим · Vision / перерисовка ИИ"
            TranslationEngineKind.ML_KIT -> "Google ML Kit · офлайн-пакеты"
            TranslationEngineKind.MARIAN -> {
                val id = settings.effectiveMarianModelId(true)
                val suffix = if (settings.imageModelId.isBlank() && id.isNotBlank()) " (как текст)" else ""
                "MarianMT · ${marianLabel(id)}$suffix"
            }
            TranslationEngineKind.NLLB -> {
                val nllbInstalled = packages.any { it.runtime == "nllb" && it.id in installedIds }
                if (nllbInstalled) "NLLB-200 · установлен" else "NLLB-200 · требуется загрузка"
            }
            TranslationEngineKind.HY_MT2 -> {
                if ("hy-mt2-1.8b-q4" in installedIds) "Hy-MT2-1.8B · установлен" else "Hy-MT2-1.8B · требуется загрузка"
            }
            TranslationEngineKind.LLM -> {
                val overrideId = settings.imageLlmModelId.takeIf(String::isNotBlank)
                val res = resolveFeature(AiRoutingFeature.TEXT_TRANSLATION, overrideId)
                val modelName = res.primary?.displayName ?: "не задана"
                val suffix = if (overrideId == null && res.primary != null) " (как текст)" else ""
                "LLM · $modelName$suffix"
            }
        }

        TranslationOperationKind.IMAGE_OVERLAY_VISION -> {
            if (settings.engine(true) != TranslationEngineKind.LEGACY) {
                "Не используется с локальным движком"
            } else {
                val res = resolveFeature(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
                when {
                    res.primary == null -> "Нет включённой LLM с Vision"
                    res.usingExplicitRoute -> res.primary.displayName
                    else -> "Авто: ${res.primary.displayName}"
                }
            }
        }

        TranslationOperationKind.IMAGE_REDRAW -> {
            if (settings.engine(true) != TranslationEngineKind.LEGACY) {
                "Не используется с локальным движком"
            } else {
                val res = resolveFeature(AiRoutingFeature.IMAGE_GENERATION)
                when {
                    res.primary == null -> "Нет модели (Генерация фото)"
                    res.usingExplicitRoute -> res.primary.displayName
                    else -> "Авто: ${res.primary.displayName}"
                }
            }
        }

        TranslationOperationKind.IMAGE_OCR -> buildString {
            val activeOcr = settings.effectiveOcr()
            append(activeOcr.label)
            when (activeOcr) {
                TranslationOcr.PADDLE -> {
                    val recId = settings.effectivePaddleRecPack()
                    append(" · ")
                    append(paddleRecPackLabel(settings.paddleRecPackageId))
                    val ready = "paddle-v6-det" in installedIds && recId in installedIds
                    if (!ready) append(" · пакеты не скачаны")
                }
                TranslationOcr.PADDLE_TINY -> {
                    append(" · PP-OCRv6 Tiny")
                    if ("paddle-v6-tiny-rec" !in installedIds) append(" · пакет не скачан")
                }
                TranslationOcr.MANGA -> {
                    append(" (японский)")
                    if ("manga-ocr" !in installedIds) append(" · требуется загрузка")
                }
                TranslationOcr.PADDLE_VL -> {
                    if (settings.paddleVlEndpoint.isNotBlank()) {
                        append(" · ")
                        append(settings.paddleVlEndpoint)
                    } else {
                        append(" · адрес не задан")
                    }
                }
                TranslationOcr.TESSERACT, TranslationOcr.ML_KIT -> Unit
            }
            if (settings.comicDetector && activeOcr != TranslationOcr.PADDLE_VL) {
                val hasDet = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
                append(if (hasDet) " · детектор комиксов" else " · детектор не скачан")
            }
        }

        TranslationOperationKind.BACKGROUND_RETOUCH -> when (settings.retouch) {
            TranslationRetouch.LAMA -> if ("lama" in installedIds) "LaMa · модель готова" else "LaMa · требуется загрузка"
            TranslationRetouch.MIGAN -> {
                if ("migan" in installedIds) "MI-GAN · модель готова" else "MI-GAN · требуется загрузка"
            }
            else -> settings.retouch.label
        }

        TranslationOperationKind.DECISION_GATE -> {
            if (settings.engine(false) != TranslationEngineKind.LEGACY &&
                settings.engine(true) != TranslationEngineKind.LEGACY
            ) {
                "Не используется в локальном режиме"
            } else {
                val res = resolveFeature(AiRoutingFeature.DECISION_GATE)
                when {
                    res.primary == null -> "Быстрая эвристика (без модели)"
                    res.usingExplicitRoute -> res.primary.displayName
                    else -> "Авто: ${res.primary.displayName}"
                }
            }
        }
    }
}

@Composable
internal fun TranslationOperationModelsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    selectedMode: TranslationMode? = null,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val store = viewModel.translationModels
    val packages = remember(store) {
        store.packages.filter { it.category != ModelPackageCategory.OFFLINE_AGENT }
    }
    val catalogRevision by viewModel.modelCatalogRevision.collectAsStateWithLifecycle()
    var installedIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(store, catalogRevision) {
        try {
            installedIds = withContext(Dispatchers.IO) {
                packages.filter(store::installed).mapTo(mutableSetOf()) { it.id }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            installedIds = emptySet()
        }
    }

    var editingOperation by remember { mutableStateOf<TranslationOperationKind?>(null) }

    MBrowserRuleList {
        val operations = if (state.translationSettings.offlineOnly) {
            TranslationOperationKind.entries.filterNot {
                it == TranslationOperationKind.IMAGE_OVERLAY_VISION ||
                    it == TranslationOperationKind.IMAGE_REDRAW ||
                    it == TranslationOperationKind.DECISION_GATE
            }
        } else {
            TranslationOperationKind.entries
        }
        operations.forEachIndexed { idx, op ->
            val summary = translationOperationSummary(
                operation = op,
                state = state,
                packages = packages,
                installedIds = installedIds,
                canResolveAi = { viewModel.resolveModelRuntime(it) != null },
            )
            val isActive = isTranslationOperationActiveForMode(op, selectedMode, state.translationSettings)
            RuleListRow(
                title = op.title,
                detail = summary,
                leadingIcon = op.icon,
                active = isActive,
                showBottomDivider = idx < operations.lastIndex,
                onClick = { editingOperation = op },
            )
        }
    }

    editingOperation?.let { op ->
        TranslationOperationModelPickerSheet(
            operation = op,
            state = state,
            viewModel = viewModel,
            packages = packages,
            installedIds = installedIds,
            onSwitchOperation = { editingOperation = it },
            onDismiss = { editingOperation = null },
            onOpenAiModels = {
                editingOperation = null
                onOpenAiModels()
            },
            onOpenModelCatalog = {
                editingOperation = null
                onOpenModelCatalog()
            },
            onOpenOcrSettings = {
                editingOperation = null
                viewModel.openOcrSettings()
            },
        )
    }
}

@Composable
private fun TranslationOperationModelPickerSheet(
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

    MBrowserBottomSheet(
        title = operation.title,
        onDismiss = onDismiss,
    ) {
        Text(
            text = operation.description,
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )

        when (operation) {
            TranslationOperationKind.TEXT_TRANSLATION -> {
                MBrowserSelectField(
                    label = "Движок перевода текста",
                    options = engines.map { it.label },
                    selected = settings.engine(false).label,
                    onSelect = { label ->
                        engines.firstOrNull { it.label == label }?.let { chosen ->
                            viewModel.updateTranslationSettings(settings.copy(nativeEngine = chosen))
                        }
                    },
                )
                when (settings.engine(false)) {
                    TranslationEngineKind.LEGACY, TranslationEngineKind.LLM -> {
                        AiFeatureModelPickerList(
                            feature = AiRoutingFeature.TEXT_TRANSLATION,
                            state = state,
                            viewModel = viewModel,
                            onSelected = onDismiss,
                            onOpenAiModels = onOpenAiModels,
                        )
                    }
                    TranslationEngineKind.MARIAN -> {
                        MarianPackPickerList(
                            packs = marianPacks,
                            installedIds = installedIds,
                            selectedId = settings.modelId,
                            includeFollowText = false,
                            onSelect = { id ->
                                viewModel.updateTranslationSettings(settings.copy(modelId = id))
                                onDismiss()
                            },
                            onOpenModelCatalog = onOpenModelCatalog,
                        )
                    }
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

            TranslationOperationKind.IMAGE_TEXT_TRANSLATION -> {
                MBrowserSelectField(
                    label = "Движок перевода на изображениях",
                    options = engines.map { it.label },
                    selected = settings.engine(true).label,
                    onSelect = { label ->
                        engines.firstOrNull { it.label == label }?.let { chosen ->
                            viewModel.updateTranslationSettings(settings.copy(imageEngine = chosen))
                        }
                    },
                )
                when (settings.engine(true)) {
                    TranslationEngineKind.LEGACY -> {
                        StatusBox(
                            title = "Действующий режим (ИИ)",
                            detail = "Для режима «С сохранением вёрстки» используется Vision-модель, для режима «Текст и изображения» — модель генерации фото.",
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
                            canResolve = { viewModel.resolveModelRuntime(it) != null },
                        )
                        val textLlm = resolveFeatureModelConfigs(
                            feature = AiRoutingFeature.TEXT_TRANSLATION,
                            models = state.aiModels,
                            routing = state.aiFeatureRouting,
                            enableFallbackModel = state.concurrencySettings.enableFallbackModel,
                            canResolve = { viewModel.resolveModelRuntime(it) != null },
                        ).primary
                        MBrowserRuleList {
                            RuleListRow(
                                title = "Как для перевода текста",
                                detail = textLlm?.let { "Сейчас: ${it.displayName}" } ?: "Использует основную LLM для текста",
                                active = settings.imageLlmModelId.isBlank(),
                                showBottomDivider = selectable.isNotEmpty(),
                                showChevron = false,
                                onClick = {
                                    viewModel.updateTranslationSettings(settings.copy(imageLlmModelId = ""))
                                    onDismiss()
                                },
                                trailing = if (settings.imageLlmModelId.isBlank()) checkTrailing else null,
                            )
                            selectable.forEachIndexed { idx, model ->
                                val selected = settings.imageLlmModelId == model.id
                                val provName = viewModel.resolveModelRuntime(model)?.provider?.name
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
                                        viewModel.updateTranslationSettings(settings.copy(imageLlmModelId = model.id))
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
                    TranslationEngineKind.MARIAN -> {
                        MarianPackPickerList(
                            packs = marianPacks,
                            installedIds = installedIds,
                            selectedId = settings.imageModelId,
                            includeFollowText = true,
                            followTextDetail = packages.firstOrNull { it.id == settings.modelId }?.displayTitle
                                ?.let { "Сейчас: $it" } ?: "Использует модель перевода текста",
                            onSelect = { id ->
                                viewModel.updateTranslationSettings(settings.copy(imageModelId = id))
                                onDismiss()
                            },
                            onOpenModelCatalog = onOpenModelCatalog,
                        )
                    }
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

            TranslationOperationKind.IMAGE_OVERLAY_VISION -> {
                AiFeatureModelPickerList(
                    feature = AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
                    state = state,
                    viewModel = viewModel,
                    onSelected = onDismiss,
                    onOpenAiModels = onOpenAiModels,
                )
            }

            TranslationOperationKind.IMAGE_REDRAW -> {
                AiFeatureModelPickerList(
                    feature = AiRoutingFeature.IMAGE_GENERATION,
                    state = state,
                    viewModel = viewModel,
                    onSelected = onDismiss,
                    onOpenAiModels = onOpenAiModels,
                )
            }

            TranslationOperationKind.IMAGE_OCR -> {
                val availableOcrs = remember(settings.offlineOnly) {
                    TranslationOcr.entries.filter { !settings.offlineOnly || it != TranslationOcr.PADDLE_VL }
                }
                val activeOcr = settings.effectiveOcr()
                MBrowserRuleList {
                    availableOcrs.forEachIndexed { idx, ocr ->
                        val selected = activeOcr == ocr
                        val detail = when (ocr) {
                            TranslationOcr.PADDLE -> if ("paddle-v6-det" in installedIds && settings.effectivePaddleRecPack() in installedIds) {
                                "Локальный нейросетевой OCR · пакеты готовы"
                            } else {
                                "Локальный нейросетевой OCR · требуется загрузка пакетов"
                            }
                            TranslationOcr.PADDLE_TINY -> if ("paddle-v6-tiny-rec" in installedIds) {
                                "Быстрый Crop OCR без тяжелого DBNet · готов"
                            } else {
                                "Быстрый Crop OCR без тяжелого DBNet · требуется загрузка"
                            }
                            TranslationOcr.TESSERACT -> "Классический офлайн-движок (.traineddata)"
                            TranslationOcr.ML_KIT -> "Встроенный OCR Google ML Kit"
                            TranslationOcr.MANGA -> if ("manga-ocr" in installedIds) "Только японская манга · установлен" else "Только японская манга · требуется загрузка"
                            TranslationOcr.PADDLE_VL -> if (settings.paddleVlEndpoint.isNotBlank()) "Сервер: ${settings.paddleVlEndpoint}" else "Удалённый сервер PaddleOCR-VL"
                        }
                        RuleListRow(
                            title = ocr.label,
                            detail = detail,
                            active = selected,
                            showBottomDivider = idx < availableOcrs.lastIndex,
                            showChevron = false,
                            onClick = {
                                viewModel.updateTranslationSettings(settings.copy(ocr = ocr))
                            },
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
                            viewModel.updateTranslationSettings(settings.copy(paddleRecPackageId = chosenId))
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
                            onClick = { viewModel.updateTranslationSettings(settings.copy(paddleVlEndpoint = endpoint.trim())) },
                        )
                    }
                } else {
                    MBrowserRuleList {
                        val detReady = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
                        MBrowserToggleRow(
                            title = "Детектор текста и облачков",
                            subtitle = if (detReady) {
                                "Размечает границы реплик манги и текст вне облачков"
                            } else {
                                "Требуется пакет «Детектор комиксов v4 INT8» или «Детектор комиксов»"
                            },
                            checked = settings.comicDetector,
                            showBottomDivider = false,
                            onCheckedChange = { viewModel.updateTranslationSettings(settings.copy(comicDetector = it)) },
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

            TranslationOperationKind.BACKGROUND_RETOUCH -> {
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
                            } else {
                                "Быстрая нейросетевая очистка MI-GAN · требуется загрузка"
                            }
                            TranslationRetouch.LAMA -> if ("lama" in installedIds) {
                                "Нейросетевая очистка фона · модель установлена"
                            } else {
                                "Нейросетевая очистка фона · требуется загрузка LaMa"
                            }
                        }
                        RuleListRow(
                            title = retouch.label,
                            detail = detail,
                            active = selected,
                            showBottomDivider = idx < TranslationRetouch.entries.lastIndex,
                            showChevron = false,
                            onClick = {
                                viewModel.updateTranslationSettings(settings.copy(retouch = retouch))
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

            TranslationOperationKind.DECISION_GATE -> {
                AiFeatureModelPickerList(
                    feature = AiRoutingFeature.DECISION_GATE,
                    state = state,
                    viewModel = viewModel,
                    onSelected = onDismiss,
                    onOpenAiModels = onOpenAiModels,
                )
            }
        }
    }
}

@Composable
private fun AiFeatureModelPickerList(
    feature: AiRoutingFeature,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onSelected: () -> Unit,
    onOpenAiModels: () -> Unit,
) {
    val c = MBrowserColors
    val selectable = selectableModelsForFeature(
        feature = feature,
        models = state.aiModels,
        canResolve = { viewModel.resolveModelRuntime(it) != null },
    )
    val autoResolution = resolveFeatureModelConfigs(
        feature = feature,
        models = state.aiModels,
        routing = emptyMap(),
        enableFallbackModel = state.concurrencySettings.enableFallbackModel,
    ) { viewModel.resolveModelRuntime(it) != null }
    val configuredId = state.aiFeatureRouting[feature.wire]
    val autoSubtitle = when {
        feature == AiRoutingFeature.DECISION_GATE && autoResolution.primary == null ->
            "Сейчас: быстрая эвристика без запроса к модели"
        autoResolution.primary != null ->
            "Сейчас: ${autoResolution.primary.displayName} (${autoResolution.primary.modelId})"
        else ->
            "По приоритету роли «${feature.defaultRole.label}»"
    }
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = "Выбрано",
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserRuleList {
        RuleListRow(
            title = "Автовыбор (по умолчанию)",
            detail = autoSubtitle,
            active = configuredId == null,
            showBottomDivider = selectable.isNotEmpty(),
            showChevron = false,
            onClick = {
                viewModel.setAiFeatureRoute(feature, null)
                onSelected()
            },
            trailing = if (configuredId == null) checkTrailing else null,
        )
        selectable.forEachIndexed { idx, model ->
            val selected = configuredId == model.id
            val provName = viewModel.resolveModelRuntime(model)?.provider?.name
            val detail = buildString {
                append(model.modelId)
                append(" · ")
                append(if (model.priority == 1) "основная" else "резервная")
                if (feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION && model.supportsVision) {
                    append(" · Vision")
                }
                if (!provName.isNullOrBlank()) {
                    append(" · ")
                    append(provName)
                }
            }
            RuleListRow(
                title = model.displayName,
                detail = detail,
                active = selected,
                showBottomDivider = idx < selectable.lastIndex,
                showChevron = false,
                onClick = {
                    viewModel.setAiFeatureRoute(feature, model.id)
                    onSelected()
                },
                trailing = if (selected) checkTrailing else null,
            )
        }
    }
    if (selectable.isEmpty()) {
        Text(
            text = when (feature) {
                AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> "Нет включённых LLM-моделей с поддержкой Vision."
                AiRoutingFeature.DECISION_GATE -> "Нет включённых моделей Decision Model или LLM."
                else -> "Нет включённых моделей с ролью «${feature.defaultRole.label}»."
            },
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
        MBrowserSecondaryButton(label = "Настроить модели ИИ", onClick = onOpenAiModels)
    }
}

@Composable
private fun MarianPackPickerList(
    packs: List<TranslationModelPackage>,
    installedIds: Set<String>,
    selectedId: String,
    includeFollowText: Boolean,
    followTextDetail: String = "",
    onSelect: (String) -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val checkTrailing: @Composable () -> Unit = {
        Icon(
            imageVector = MBrowserIcons.Check,
            contentDescription = "Выбрано",
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserRuleList {
            if (includeFollowText) {
                RuleListRow(
                    title = "Как для перевода текста",
                    detail = followTextDetail,
                    active = selectedId.isBlank(),
                    showBottomDivider = packs.isNotEmpty(),
                    showChevron = false,
                    onClick = { onSelect("") },
                    trailing = if (selectedId.isBlank()) checkTrailing else null,
                )
            }
            packs.forEachIndexed { idx, pack ->
                val selected = selectedId == pack.id
                val installed = pack.id in installedIds
                RuleListRow(
                    title = pack.displayTitle,
                    detail = if (installed) "Установлена (${formatFileSizeRu(pack.bytes)})" else "Не скачана (${formatFileSizeRu(pack.bytes)})",
                    active = selected,
                    showBottomDivider = idx < packs.lastIndex,
                    showChevron = false,
                    onClick = { onSelect(pack.id) },
                    trailing = if (selected) checkTrailing else null,
                )
            }
        }
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton(label = "Каталог офлайн-моделей", onClick = onOpenModelCatalog)
        }
    }
}
