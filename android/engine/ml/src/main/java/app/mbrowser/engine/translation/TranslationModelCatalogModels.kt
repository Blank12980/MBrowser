package app.mbrowser.engine.translation

import androidx.annotation.StringRes
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

enum class ModelPackageCategory(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    TRANSLATION(R.string.ml_cat_translation, "Text translation"),
    OCR(R.string.ml_cat_ocr, "OCR recognition"),
    DETECTION(R.string.ml_cat_detection, "Detection & layout"),
    INPAINT(R.string.ml_cat_inpaint, "Background inpainting"),
    OFFLINE_AGENT(R.string.ml_cat_offline_agent, "Offline assistant"),
    LOCAL_LLM(R.string.ml_cat_local_llm, "Local LLMs"),
    SPEECH(R.string.ml_cat_speech, "Speech translation");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

enum class ModelTransferPhase(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    CONNECTING(R.string.ml_xfer_connecting, "Connecting…"),
    DOWNLOADING(R.string.ml_xfer_downloading, "Downloading"),
    EXTRACTING(R.string.ml_xfer_extracting, "Extracting archive"),
    VERIFYING(R.string.ml_xfer_verifying, "Verifying integrity…"),
    INSTALLING(R.string.ml_xfer_installing, "Installing…");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

data class ModelTransferProgress(
    val packageId: String,
    val label: String,
    val phase: ModelTransferPhase,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val currentFileName: String = "",
    val currentFileIndex: Int = 0,
    val totalFiles: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val isImport: Boolean = false,
    val indeterminate: Boolean = false,
    val startedAtMs: Long = System.currentTimeMillis(),
) {
    val fraction: Float?
        get() = when {
            indeterminate || totalBytes <= 0L -> null
            else -> (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val percent: Int?
        get() = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }
}

private val langResByCode: Map<String, Pair<Int, String>> = mapOf(
    "ru" to (R.string.ml_lang_ru to "Russian"),
    "en" to (R.string.ml_lang_en to "English"),
    "fr" to (R.string.ml_lang_fr to "French"),
    "de" to (R.string.ml_lang_de to "German"),
    "it" to (R.string.ml_lang_it to "Italian"),
    "nl" to (R.string.ml_lang_nl to "Dutch"),
    "ko" to (R.string.ml_lang_ko to "Korean"),
    "ja" to (R.string.ml_lang_ja to "Japanese"),
    "zh" to (R.string.ml_lang_zh to "Chinese"),
    "ar" to (R.string.ml_lang_ar to "Arabic"),
    "ca" to (R.string.ml_lang_ca to "Catalan"),
    "es" to (R.string.ml_lang_es to "Spanish"),
    "el" to (R.string.ml_lang_el to "Greek"),
    "tr" to (R.string.ml_lang_tr to "Turkish"),
    "gl" to (R.string.ml_lang_gl to "Galician"),
    "eu" to (R.string.ml_lang_eu to "Basque"),
    "uk" to (R.string.ml_lang_uk to "Ukrainian"),
)

private fun readableLangName(code: String): String {
    val norm = code.trim().lowercase(Locale.ROOT)
    val mapped = langResByCode[norm]
    if (mapped != null) return mlStr(mapped.first, mapped.second)
    val displayLocale = AppLocaleManager.resolveEffectiveLocale()
    return Locale.forLanguageTag(norm)
        .getDisplayLanguage(displayLocale)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
        .ifBlank { norm.uppercase(Locale.ROOT) }
}

@Serializable
data class TranslationModelFile(
    val name: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
)

@Serializable
data class TranslationModelPackage(
    val id: String,
    val runtime: String,
    val source: String = "",
    val target: String = "",
    val repository: String,
    val revision: String,
    @SerialName("license") val licenseId: String,
    val files: List<TranslationModelFile>,
    val archiveUrl: String? = null,
) {
    val category: ModelPackageCategory
        get() = when (runtime) {
            "speech" -> ModelPackageCategory.SPEECH
            "ocr" -> ModelPackageCategory.OCR
            "detector" -> ModelPackageCategory.DETECTION
            "inpaint" -> ModelPackageCategory.INPAINT
            "offline_agent" -> ModelPackageCategory.OFFLINE_AGENT
            "local_llm" -> ModelPackageCategory.LOCAL_LLM
            "slm_gguf" -> ModelPackageCategory.TRANSLATION
            else -> ModelPackageCategory.TRANSLATION
        }

    val label: String
        get() = when (runtime) {
            "tflite" -> "OPUS-MT Tiny · $source → $target"
            "marian" -> "MarianMT · $source → $target"
            "nllb" -> "NLLB-200 Distilled 600M"
            else -> displayTitle
        }

    val displayTitle: String
        get() = when (id) {
            "sts-sensevoice" -> "SenseVoice · INT8"
            "sts-dmitri" -> mlStr(R.string.ml_pack_dmitri, "Piper · Dmitri")
            "sts-irina" -> mlStr(R.string.ml_pack_irina, "Piper · Irina")
            "sts-silero" -> "Silero VAD · v5"
            "offline-agent-qwen35" -> "Qwen3.5-0.8B · Q4_K_M"
            "manga-ocr" -> mlStr(R.string.ml_pack_manga_ocr, "Manga OCR · Japanese")
            "comic-detector" -> mlStr(R.string.ml_pack_comic_det, "Comic & manga detector")
            "comic-detector-v4-int8" -> mlStr(R.string.ml_pack_comic_det_v4, "RT-DETRv4 INT8 detector (fast)")
            "paddle-v6-det" -> mlStr(R.string.ml_pack_paddle_det, "PaddleOCR v6 · Text detector")
            "paddle-v6-rec" -> mlStr(R.string.ml_pack_paddle_rec, "PaddleOCR v6 · Latin & general")
            "paddle-v6-tiny-rec" -> mlStr(R.string.ml_pack_paddle_tiny, "PP-OCRv6 Tiny · Fast Crop OCR")
            "paddle-v5-ko" -> mlStr(R.string.ml_pack_paddle_ko, "PaddleOCR v5 · Korean")
            "paddle-v5-cyrillic" -> mlStr(R.string.ml_pack_paddle_cyr, "PaddleOCR v5 · Cyrillic")
            "lama" -> mlStr(R.string.ml_pack_lama, "LaMa · Background inpainting")
            "migan" -> mlStr(R.string.ml_pack_migan, "MI-GAN · Fast neural cleanup")
            "hy-mt2-1.8b-q4" -> mlStr(R.string.ml_pack_hymt2, "Hy-MT2-1.8B · Q4_K_M (polish)")
            "local-llm-llama32-1b" -> "Llama 3.2 1B Instruct · Q4_K_M"
            "local-llm-gemma3-1b" -> "Gemma 3 1B IT · Q4_K_M"
            "local-llm-qwen3-1.7b" -> "Qwen3 1.7B · Q4_K_M"
            "local-llm-qwen35-2b" -> "Qwen3.5 2B · Q4_K_M"
            "local-llm-phi4-mini" -> "Phi-4 Mini Instruct · Q4_K_M"
            "local-llm-qwen3-4b" -> "Qwen3 4B · Q4_K_M"
            else -> when (runtime) {
                "tflite" -> "OPUS-MT Tiny · ${readableLangName(source)} → ${readableLangName(target)}"
                "marian" -> "MarianMT · ${readableLangName(source)} → ${readableLangName(target)}"
                "nllb" -> "NLLB-200 Distilled 600M"
                else -> id
            }
        }

    val subtitle: String
        get() = when (id) {
            "sts-sensevoice" -> mlStr(R.string.ml_sub_sensevoice, "Speech recognition for hybrid and offline translation")
            "sts-dmitri", "sts-irina" -> mlStr(R.string.ml_sub_piper_ru, "Russian voice for offline speech translation")
            "sts-silero" -> mlStr(R.string.ml_sub_silero, "Speech detection in all modes instead of volume threshold")
            "offline-agent-qwen35" -> mlStr(R.string.ml_sub_offline_agent, "Local chat, page actions, tabs, and library")
            "manga-ocr" -> mlStr(R.string.ml_sub_manga_ocr, "Vertical and horizontal manga speech recognition")
            "comic-detector" -> mlStr(R.string.ml_sub_comic_det, "Detects speech bubbles, text, and SFX on pages")
            "comic-detector-v4-int8" ->
                mlStr(R.string.ml_sub_comic_det_v4, "Ultra-fast INT8 bubble & line detection for Hybrid & Offline")
            "paddle-v6-det" -> mlStr(R.string.ml_sub_paddle_det, "Local text region detector for images")
            "paddle-v6-rec" -> mlStr(R.string.ml_sub_paddle_rec, "English and European script recognition")
            "paddle-v6-tiny-rec" -> mlStr(R.string.ml_sub_paddle_tiny, "Compact fast OCR model (EN/ZH) for bubble crops")
            "paddle-v5-ko" -> mlStr(R.string.ml_sub_paddle_ko, "Korean text recognition (manhwa)")
            "paddle-v5-cyrillic" -> mlStr(R.string.ml_sub_paddle_cyr, "Cyrillic and Latin script recognition")
            "lama" -> mlStr(R.string.ml_sub_lama, "Neural source text removal before rendering translation")
            "migan" -> mlStr(R.string.ml_sub_migan, "Fast neural background restoration on textures & gradients (26 MB)")
            "hy-mt2-1.8b-q4" -> mlStr(R.string.ml_sub_hymt2, "Context-aware offline dialogue & glossary polishing for cascade")
            "local-llm-llama32-1b" -> mlStr(R.string.ml_sub_llama32, "Lightweight Meta model for fast local chat & commands")
            "local-llm-gemma3-1b" -> mlStr(R.string.ml_sub_gemma3, "Compact Google model with low RAM footprint")
            "local-llm-qwen3-1.7b" -> mlStr(R.string.ml_sub_qwen3_17, "Balanced Qwen3 model for reasoning and browser tasks")
            "local-llm-qwen35-2b" -> mlStr(R.string.ml_sub_qwen35_2b, "Higher command & chat accuracy based on Qwen3.5")
            "local-llm-phi4-mini" -> mlStr(R.string.ml_sub_phi4_mini, "Microsoft model for text analysis and reasoning tasks")
            "local-llm-qwen3-4b" -> mlStr(R.string.ml_sub_qwen3_4b, "Advanced 4B model for devices with extra RAM")
            else -> when (runtime) {
                "tflite" -> mlStr(
                    R.string.ml_sub_tflite_pair,
                    "Compact neural net for fast text translation (%1\$s → %2\$s)",
                    source,
                    target,
                )
                "marian" -> mlStr(
                    R.string.ml_sub_marian_pair,
                    "Accurate local translator (%1\$s → %2\$s)",
                    readableLangName(source),
                    readableLangName(target),
                )
                "nllb" -> mlStr(R.string.ml_sub_nllb, "Multilingual translation model for 200 languages")
                else -> repository
            }
        }

    val licenseLabel: String
        get() = when (licenseId.lowercase(Locale.ROOT)) {
            "apache-2.0" -> "Apache 2.0"
            "cc-by-nc-4.0" -> "CC BY-NC 4.0"
            "mit" -> "MIT"
            "" -> mlStr(R.string.ml_license_author, "Author license")
            else -> licenseId.uppercase(Locale.ROOT)
        }

    val bytes: Long get() = files.sumOf { it.bytes }
}

