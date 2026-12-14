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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.BuildConfig
import app.mbrowser.R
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
            contentDescription = stringResource(R.string.prompt_selected),
            tint = c.accent,
            modifier = Modifier.size(20.dp),
        )
    }

    MBrowserBottomSheet(title = stringResource(operation.titleRes), onDismiss = onDismiss) {
        Text(
            text = stringResource(operation.descriptionRes),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )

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
        label = stringResource(R.string.tr_text_engine_title),
        options = engines,
        selected = settings.engine(false),
        optionLabel = { it.label },
        onSelect = { chosen ->
            viewModel.translation.updateTranslationSettings(settings.copy(nativeEngine = chosen))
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
                detail = stringResource(R.string.tr_mlkit_auto_packs_note),
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_mlkit_langs_label), onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.NLLB -> {
            val ready = packages.any { it.runtime == "nllb" && it.id in installedIds }
            StatusBox(
                title = stringResource(if (ready) R.string.tr_nllb_installed else R.string.tr_nllb_required),
                detail = stringResource(R.string.tr_nllb_text_sub),
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_offline_catalog_btn), onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.HY_MT2 -> {
            val ready = "hy-mt2-1.8b-q4" in installedIds
            StatusBox(
                title = stringResource(if (ready) R.string.tr_hymt_installed else R.string.tr_hymt_required),
                detail = stringResource(R.string.tr_hymt_text_sub),
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_offline_catalog_btn), onClick = onOpenModelCatalog)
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
        label = stringResource(R.string.tr_img_engine_title),
        options = engines,
        selected = settings.engine(true),
        optionLabel = { it.label },
        onSelect = { chosen ->
            viewModel.translation.updateTranslationSettings(settings.copy(imageEngine = chosen))
        },
    )
    when (settings.engine(true)) {
        TranslationEngineKind.LEGACY -> {
            StatusBox(
                title = stringResource(R.string.tr_ai_mode_active),
                detail = stringResource(R.string.tr_ai_mode_desc),
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.tr_config_vision),
                    onClick = { onSwitchOperation(TranslationOperationKind.IMAGE_OVERLAY_VISION) },
                )
                MBrowserSecondaryButton(
                    label = stringResource(R.string.tr_config_redraw),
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
                    title = stringResource(R.string.tr_same_as_text),
                    detail = textLlm?.let {
                        stringResource(R.string.tr_now_named, it.displayName)
                    } ?: stringResource(R.string.tr_uses_primary_llm),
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
                MBrowserTextButton(label = stringResource(R.string.screen_models), onClick = onOpenAiModels)
            }
        }
        TranslationEngineKind.MARIAN -> MarianPackPickerList(
            packs = marianPacks,
            installedIds = installedIds,
            selectedId = settings.imageModelId,
            includeFollowText = true,
            followTextDetail = packages.firstOrNull { it.id == settings.modelId }?.displayTitle
                ?.let { stringResource(R.string.tr_now_named, it) }
                ?: stringResource(R.string.tr_uses_text_model),
            onSelect = { id ->
                viewModel.translation.updateTranslationSettings(settings.copy(imageModelId = id))
                onDismiss()
            },
            onOpenModelCatalog = onOpenModelCatalog,
        )
        TranslationEngineKind.ML_KIT -> {
            StatusBox(
                title = "Google ML Kit",
                detail = stringResource(R.string.tr_mlkit_img_note),
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_mlkit_langs_label), onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.NLLB -> {
            val ready = packages.any { it.runtime == "nllb" && it.id in installedIds }
            StatusBox(
                title = stringResource(if (ready) R.string.tr_nllb_installed else R.string.tr_nllb_required),
                detail = stringResource(R.string.tr_nllb_img_sub),
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_offline_catalog_btn), onClick = onOpenModelCatalog)
            }
        }
        TranslationEngineKind.HY_MT2 -> {
            val ready = "hy-mt2-1.8b-q4" in installedIds
            StatusBox(
                title = stringResource(if (ready) R.string.tr_hymt_installed else R.string.tr_hymt_required),
                detail = stringResource(R.string.tr_hymt_img_sub),
                tone = if (ready) SemanticTone.POSITIVE else SemanticTone.WARNING,
            )
            MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
                MBrowserSecondaryButton(label = stringResource(R.string.tr_offline_catalog_btn), onClick = onOpenModelCatalog)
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
                    stringResource(if (ready) R.string.tr_ocr_nn_ready else R.string.tr_ocr_nn_needed)
                }
                TranslationOcr.PADDLE_TINY -> stringResource(
                    if ("paddle-v6-tiny-rec" in installedIds) R.string.tr_ocr_crop_ready else R.string.tr_ocr_crop_needed,
                )
                TranslationOcr.TESSERACT -> stringResource(R.string.tr_ocr_tess_sub)
                TranslationOcr.ML_KIT -> stringResource(R.string.tr_ocr_mlkit_sub)
                TranslationOcr.MANGA -> stringResource(
                    if ("manga-ocr" in installedIds) R.string.tr_ocr_manga_ready else R.string.tr_ocr_manga_needed,
                )
                TranslationOcr.PADDLE_VL -> if (settings.paddleVlEndpoint.isNotBlank()) {
                    stringResource(R.string.tr_paddlevl_server_val, settings.paddleVlEndpoint)
                } else stringResource(R.string.tr_paddlevl_remote)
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
            "" to stringResource(R.string.tr_ocr_lang_auto),
            "paddle-v6-tiny-rec" to stringResource(R.string.tr_ocr_pp_tiny),
            "paddle-v6-rec" to stringResource(R.string.tr_ocr_pp_latin),
            "paddle-v5-ko" to stringResource(R.string.tr_ocr_pp_korean),
            "paddle-v5-cyrillic" to stringResource(R.string.tr_ocr_pp_cyrillic),
        )
        MBrowserSelectField(
            label = stringResource(R.string.tr_ocr_pp_pack_label),
            options = recOptions.map { it.first },
            selected = settings.paddleRecPackageId,
            optionLabel = { id -> recOptions.firstOrNull { it.first == id }?.second ?: recOptions.first().second },
            onSelect = { chosenId ->
                viewModel.translation.updateTranslationSettings(settings.copy(paddleRecPackageId = chosenId))
            },
        )
    }

    if (activeOcr == TranslationOcr.PADDLE_VL) {
        var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
        MBrowserTextField(
            label = stringResource(R.string.tr_paddlevl_server_label),
            value = endpoint,
            onValueChange = { endpoint = it },
            placeholder = "http://127.0.0.1:8080",
        )
        if (endpoint.trim() != settings.paddleVlEndpoint) {
            MBrowserPrimaryButton(
                label = stringResource(R.string.tr_save_server_url),
                onClick = {
                    viewModel.translation.updateTranslationSettings(settings.copy(paddleVlEndpoint = endpoint.trim()))
                },
            )
        }
    } else {
        MBrowserRuleList {
            val detReady = "comic-detector-v4-int8" in installedIds || "comic-detector" in installedIds
            MBrowserToggleRow(
                title = stringResource(R.string.tr_bubble_detector_title),
                subtitle = stringResource(
                    if (detReady) R.string.tr_bubble_detector_sub else R.string.tr_bubble_detector_needed,
                ),
                checked = settings.comicDetector,
                showBottomDivider = false,
                onCheckedChange = { viewModel.translation.updateTranslationSettings(settings.copy(comicDetector = it)) },
            )
        }
    }

    MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
        MBrowserSecondaryButton(label = stringResource(R.string.tr_ocr_catalog_btn), onClick = onOpenModelCatalog)
        if (settings.ocr == TranslationOcr.TESSERACT) {
            MBrowserTextButton(label = stringResource(R.string.tr_tess_packs_btn), onClick = onOpenOcrSettings)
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
                TranslationRetouch.AUTO -> stringResource(R.string.tr_inpaint_auto)
                TranslationRetouch.OVERLAY -> stringResource(R.string.tr_inpaint_overlay)
                TranslationRetouch.FILL -> stringResource(R.string.tr_inpaint_fill)
                TranslationRetouch.TELEA -> stringResource(R.string.tr_inpaint_telea)
                TranslationRetouch.NAVIER_STOKES -> stringResource(R.string.tr_inpaint_ns)
                TranslationRetouch.MIGAN -> stringResource(
                    if ("migan" in installedIds) R.string.tr_inpaint_migan_ready else R.string.tr_inpaint_migan_needed,
                )
                TranslationRetouch.LAMA -> stringResource(
                    if ("lama" in installedIds) R.string.tr_inpaint_lama_ready else R.string.tr_inpaint_lama_needed,
                )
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
            MBrowserSecondaryButton(label = stringResource(R.string.tr_download_inpaint_btn), onClick = onOpenModelCatalog)
        }
    }
}
