package app.mbrowser.ui.theme

import androidx.annotation.StringRes
import app.mbrowser.core.designsystem.R
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationRetouch

@StringRes
fun TranslationMode.labelRes(): Int = when (this) {
    TranslationMode.OFF -> R.string.translation_mode_off_label
    TranslationMode.MODE_A_TEXT_CHUNKS -> R.string.translation_mode_text_label
    TranslationMode.MODE_B_TEXT_AND_BLOCKS -> R.string.translation_mode_blocks_label
    TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN -> R.string.translation_mode_images_label
}

@StringRes
fun TranslationMode.detailRes(): Int = when (this) {
    TranslationMode.OFF -> R.string.translation_mode_off_detail
    TranslationMode.MODE_A_TEXT_CHUNKS -> R.string.translation_mode_text_detail
    TranslationMode.MODE_B_TEXT_AND_BLOCKS -> R.string.translation_mode_blocks_detail
    TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN -> R.string.translation_mode_images_detail
}

@StringRes
fun OcrEngineKind.labelRes(): Int = when (this) {
    OcrEngineKind.AUTO -> R.string.ocr_engine_auto_label
    OcrEngineKind.PADDLE_OCR -> R.string.ocr_engine_paddle_label
    OcrEngineKind.TESSERACT_5 -> R.string.ocr_engine_tess_label
    OcrEngineKind.XIAOMI_OCR_0 -> R.string.ocr_engine_xiaomi_label
}

@StringRes
fun OcrEngineKind.descriptionRes(): Int = when (this) {
    OcrEngineKind.AUTO -> R.string.ocr_engine_auto_desc
    OcrEngineKind.PADDLE_OCR -> R.string.ocr_engine_paddle_desc
    OcrEngineKind.TESSERACT_5 -> R.string.ocr_engine_tess_desc
    OcrEngineKind.XIAOMI_OCR_0 -> R.string.ocr_engine_xiaomi_desc
}

@StringRes
fun TranslationPipelineMode.labelRes(): Int = when (this) {
    TranslationPipelineMode.HYBRID -> R.string.tr_pipeline_hybrid_label
    TranslationPipelineMode.OFFLINE -> R.string.tr_pipeline_offline_label
    TranslationPipelineMode.CUSTOM -> R.string.tr_pipeline_custom_label
}

@StringRes
fun TranslationPipelineMode.shortLabelRes(): Int = when (this) {
    TranslationPipelineMode.HYBRID -> R.string.tr_pipeline_hybrid_short
    TranslationPipelineMode.OFFLINE -> R.string.tr_pipeline_offline_short
    TranslationPipelineMode.CUSTOM -> R.string.tr_pipeline_custom_short
}

@StringRes
fun TranslationPipelineMode.subtitleRes(): Int = when (this) {
    TranslationPipelineMode.HYBRID -> R.string.tr_pipeline_hybrid_sub
    TranslationPipelineMode.OFFLINE -> R.string.tr_pipeline_offline_sub
    TranslationPipelineMode.CUSTOM -> R.string.tr_pipeline_custom_sub
}

@StringRes
fun TranslationEngineKind.labelRes(): Int = when (this) {
    TranslationEngineKind.LEGACY -> R.string.tr_engine_legacy
    TranslationEngineKind.ML_KIT -> R.string.tr_engine_mlkit
    TranslationEngineKind.MARIAN -> R.string.tr_engine_marian
    TranslationEngineKind.NLLB -> R.string.tr_engine_nllb
    TranslationEngineKind.HY_MT2 -> R.string.tr_engine_hymt2
    TranslationEngineKind.LLM -> R.string.tr_engine_llm
}

@StringRes
fun TranslationOcr.labelRes(): Int = when (this) {
    TranslationOcr.PADDLE -> R.string.tr_ocr_paddle
    TranslationOcr.PADDLE_TINY -> R.string.tr_ocr_paddle_tiny
    TranslationOcr.TESSERACT -> R.string.tr_ocr_tess
    TranslationOcr.ML_KIT -> R.string.tr_ocr_mlkit
    TranslationOcr.MANGA -> R.string.tr_ocr_manga
    TranslationOcr.PADDLE_VL -> R.string.tr_ocr_paddle_vl
}

@StringRes
fun TranslationRetouch.labelRes(): Int = when (this) {
    TranslationRetouch.AUTO -> R.string.tr_retouch_auto
    TranslationRetouch.OVERLAY -> R.string.tr_retouch_overlay
    TranslationRetouch.FILL -> R.string.tr_retouch_fill
    TranslationRetouch.TELEA -> R.string.tr_retouch_telea
    TranslationRetouch.NAVIER_STOKES -> R.string.tr_retouch_ns
    TranslationRetouch.MIGAN -> R.string.tr_retouch_migan
    TranslationRetouch.LAMA -> R.string.tr_retouch_lama
}

@StringRes
fun TranslationComposition.labelRes(): Int = when (this) {
    TranslationComposition.PAGE_MODE -> R.string.tr_comp_page
    TranslationComposition.OVERLAY -> R.string.tr_comp_overlay
    TranslationComposition.BITMAP -> R.string.tr_comp_bitmap
}

@StringRes
fun ComicSoundEffects.labelRes(): Int = when (this) {
    ComicSoundEffects.KEEP_ORIGINAL -> R.string.comic_sfx_keep
    ComicSoundEffects.TRANSLATE -> R.string.comic_sfx_translate
    ComicSoundEffects.SUBTITLE -> R.string.comic_sfx_subtitle
}

@StringRes
fun TranslationContentProfile.labelRes(): Int = when (this) {
    TranslationContentProfile.WEB -> R.string.tr_content_web
    TranslationContentProfile.BOOKS -> R.string.tr_content_books
    TranslationContentProfile.DOCUMENTS -> R.string.tr_content_documents
    TranslationContentProfile.COMICS -> R.string.tr_content_comics
    TranslationContentProfile.MANHWA -> R.string.tr_content_manhwa
}
