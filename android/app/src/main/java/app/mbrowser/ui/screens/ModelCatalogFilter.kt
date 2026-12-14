package app.mbrowser.ui.screens

import androidx.annotation.StringRes
import app.mbrowser.R

internal enum class ModelCatalogFilter(@StringRes val labelRes: Int?) {
    ALL(R.string.common_all),
    INSTALLED(R.string.mod_filter_installed),
    TRANSLATION(R.string.dock_translate),
    OCR_VISION(R.string.mod_filter_ocr_gfx),
    SPEECH(R.string.mod_filter_speech),
    ML_KIT(null),
}
