package app.mbrowser.ui.screens

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserViewModel

internal fun LazyListScope.translationVisionOcrItems(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    item { TranslationOcrSettingsBlock(settings = settings, viewModel = viewModel) }
    if (settings.ocr == TranslationOcr.TESSERACT || settings.ocr != TranslationOcr.PADDLE_VL) {
        item { TranslationOcrSecondaryRules(settings = settings, viewModel = viewModel) }
    }
    item { TranslationRetouchAndCompositionBlock(settings = settings, viewModel = viewModel) }
}

@Composable
private fun TranslationOcrSettingsBlock(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    val ocrSubtitles = mapOf(
        TranslationOcr.PADDLE to stringResource(R.string.tr_vis_nn_sub),
        TranslationOcr.PADDLE_TINY to stringResource(R.string.tr_vis_crop_sub),
        TranslationOcr.TESSERACT to stringResource(R.string.tr_vis_tess_sub),
        TranslationOcr.ML_KIT to stringResource(R.string.tr_vis_mlkit_sub),
        TranslationOcr.MANGA to stringResource(R.string.tr_vis_manga_sub),
        TranslationOcr.PADDLE_VL to stringResource(R.string.tr_vis_paddlevl_sub),
    )
    SubheadTitle(stringResource(R.string.ocr_sheet_title))
    TranslationSettingsCard {
        MBrowserSelectField(
            label = stringResource(R.string.tr_vis_ocr_engine),
            options = TranslationOcr.entries,
            selected = settings.ocr,
            optionLabel = { it.label },
            optionSubtitle = { ocrSubtitles[it] },
            onSelect = { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(ocr = chosen))
            },
        )
        if (settings.ocr == TranslationOcr.PADDLE_VL) {
            var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
            MBrowserTextField(
                label = stringResource(R.string.tr_paddlevl_server_label),
                value = endpoint,
                onValueChange = { endpoint = it },
                placeholder = "http://127.0.0.1:8080",
            )
            if (endpoint != settings.paddleVlEndpoint) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.tr_save_server_url),
                    onClick = {
                        viewModel.translation.updateTranslationSettings(
                            settings.copy(paddleVlEndpoint = endpoint.trim()),
                        )
                    },
                )
            }
        }
        if (settings.comicDetector && settings.ocr != TranslationOcr.PADDLE_VL) {
            MBrowserSelectField(
                label = stringResource(R.string.tr_vis_sfx),
                options = ComicSoundEffects.entries,
                selected = settings.comicSoundEffects,
                optionLabel = { it.label },
                onSelect = { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(comicSoundEffects = chosen))
                },
            )
        }
    }
}

@Composable
private fun TranslationOcrSecondaryRules(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    MBrowserRuleList {
        if (settings.ocr == TranslationOcr.TESSERACT) {
            RuleListRow(
                title = stringResource(R.string.tr_vis_tess_packs),
                detail = stringResource(R.string.tr_vis_tess_packs_sub),
                leadingIcon = MBrowserIcons.TextScan,
                showBottomDivider = settings.ocr != TranslationOcr.PADDLE_VL,
                onClick = viewModel.profiles::openOcrSettings,
            )
        }
        if (settings.ocr != TranslationOcr.PADDLE_VL) {
            MBrowserToggleRow(
                title = stringResource(R.string.tr_bubble_detector_title),
                subtitle = stringResource(R.string.tr_bubble_detector_sub),
                checked = settings.comicDetector,
                showBottomDivider = false,
                onCheckedChange = {
                    viewModel.translation.updateTranslationSettings(settings.copy(comicDetector = it))
                },
            )
        }
    }
}

@Composable
private fun TranslationRetouchAndCompositionBlock(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    val retouchSubtitles = mapOf(
        TranslationRetouch.AUTO to stringResource(R.string.tr_inpaint_auto),
        TranslationRetouch.OVERLAY to stringResource(R.string.tr_inpaint_overlay),
        TranslationRetouch.FILL to stringResource(R.string.tr_inpaint_fill),
        TranslationRetouch.TELEA to stringResource(R.string.tr_inpaint_telea),
        TranslationRetouch.NAVIER_STOKES to stringResource(R.string.tr_inpaint_ns),
        TranslationRetouch.MIGAN to stringResource(R.string.tr_vis_inpaint_migan_sub),
        TranslationRetouch.LAMA to stringResource(R.string.tr_vis_inpaint_lama_sub),
    )
    val compositionSubtitles = mapOf(
        TranslationComposition.PAGE_MODE to stringResource(R.string.tr_vis_render_auto),
        TranslationComposition.OVERLAY to stringResource(R.string.tr_vis_render_overlay),
        TranslationComposition.BITMAP to stringResource(R.string.tr_vis_render_baked),
    )
    SubheadTitle(stringResource(R.string.tr_vis_restore_render))
    TranslationSettingsCard {
        MBrowserSelectField(
            label = stringResource(R.string.tr_op_inpaint_title),
            options = TranslationRetouch.entries,
            selected = settings.retouch,
            optionLabel = { it.label },
            optionSubtitle = { retouchSubtitles[it] },
            onSelect = { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(retouch = chosen))
            },
        )
        MBrowserSelectField(
            label = stringResource(R.string.tr_vis_render_webpage),
            options = TranslationComposition.entries,
            selected = settings.composition,
            optionLabel = { it.label },
            optionSubtitle = { compositionSubtitles[it] },
            onSelect = { chosen ->
                viewModel.translation.updateTranslationSettings(settings.copy(composition = chosen))
            },
        )
    }
}
