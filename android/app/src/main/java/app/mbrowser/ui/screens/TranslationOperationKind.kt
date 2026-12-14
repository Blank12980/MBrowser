package app.mbrowser.ui.screens

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserIcons

internal enum class TranslationOperationKind(
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    val icon: ImageVector,
) {
    TEXT_TRANSLATION(
        titleRes = R.string.tr_op_text_title,
        descriptionRes = R.string.tr_op_text_sub,
        icon = MBrowserIcons.Lang,
    ),
    IMAGE_TEXT_TRANSLATION(
        titleRes = R.string.tr_op_img_title,
        descriptionRes = R.string.tr_op_img_sub,
        icon = MBrowserIcons.Image,
    ),
    IMAGE_OVERLAY_VISION(
        titleRes = R.string.tr_op_layout_title,
        descriptionRes = R.string.tr_op_layout_sub,
        icon = MBrowserIcons.Layout,
    ),
    IMAGE_REDRAW(
        titleRes = R.string.tr_op_redraw_title,
        descriptionRes = R.string.tr_op_redraw_sub,
        icon = MBrowserIcons.Brush,
    ),
    IMAGE_OCR(
        titleRes = R.string.ocr_sheet_title,
        descriptionRes = R.string.tr_op_ocr_sub,
        icon = MBrowserIcons.TextScan,
    ),
    BACKGROUND_RETOUCH(
        titleRes = R.string.tr_op_inpaint_title,
        descriptionRes = R.string.tr_op_inpaint_sub,
        icon = MBrowserIcons.Layers,
    ),
    DECISION_GATE(
        titleRes = R.string.tr_op_gate_title,
        descriptionRes = R.string.tr_op_gate_sub,
        icon = MBrowserIcons.Route,
    ),
}
