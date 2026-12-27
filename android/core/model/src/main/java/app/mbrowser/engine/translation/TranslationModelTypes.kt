package app.mbrowser.engine.translation

import app.mbrowser.data.biStr
import app.mbrowser.engine.ocr.NormalizedRect
import kotlinx.serialization.Serializable

@Serializable
enum class TranslationPipelineMode(
    private val enLabel: String,
    private val ruLabel: String,
    private val enShortLabel: String,
    private val ruShortLabel: String,
    private val enSubtitle: String,
    private val ruSubtitle: String,
) {
    HYBRID(
        enLabel = "Hybrid (recommended)",
        ruLabel = "Гибридный (основной)",
        enShortLabel = "Hybrid",
        ruShortLabel = "Гибрид",
        enSubtitle = "Local layout detection & cleanup + fast streaming AI · auto-offline fallback",
        ruSubtitle = "Локальная разметка и очистка + быстрый потоковый ИИ · авто-офлайн при сбое",
    ),
    OFFLINE(
        enLabel = "Offline cascade (on-device)",
        ruLabel = "Офлайн-каскад (на устройстве)",
        enShortLabel = "Offline",
        ruShortLabel = "Офлайн",
        enSubtitle = "No network: instant draft + background Hy-MT2 polish with series glossary",
        ruSubtitle = "Без сети: мгновенный черновик + фоновая полировка Hy-MT2 со словарём серии",
    ),
    CUSTOM(
        enLabel = "Manual setup",
        ruLabel = "Ручная настройка",
        enShortLabel = "Custom",
        ruShortLabel = "Свой",
        enSubtitle = "Choose engines, OCR, and inpainting separately per operation",
        ruSubtitle = "Отдельный выбор движков, OCR и ретуши для каждой операции",
    ),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
    val shortLabel: String get() = biStr(enShortLabel, ruShortLabel)
    val subtitle: String get() = biStr(enSubtitle, ruSubtitle)
}

@Serializable
enum class TranslationEngineKind(
    private val enLabel: String,
    private val ruLabel: String,
) {
    LEGACY("Active mode", "Действующий режим"),
    ML_KIT("Google ML Kit", "Google ML Kit"),
    MARIAN("MarianMT / OPUS-MT", "MarianMT / OPUS-MT"),
    NLLB("NLLB-200", "NLLB-200"),
    HY_MT2("Hy-MT2-1.8B · local SLM", "Hy-MT2-1.8B · локальная SLM"),
    LLM("LLM · batch translation", "LLM · пакетный перевод"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class TranslationOcr(
    private val enLabel: String,
    private val ruLabel: String,
) {
    PADDLE("PaddleOCR", "PaddleOCR"),
    PADDLE_TINY("PP-OCRv6 Tiny · fast", "PP-OCRv6 Tiny · быстрый"),
    TESSERACT("Tesseract", "Tesseract"),
    ML_KIT("Google ML Kit OCR", "Google ML Kit OCR"),
    MANGA("Manga OCR", "Manga OCR"),
    PADDLE_VL("PaddleOCR-VL", "PaddleOCR-VL"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class TranslationRetouch(
    private val enLabel: String,
    private val ruLabel: String,
) {
    AUTO("Auto", "Авто"),
    OVERLAY("Overlay", "Наложение"),
    FILL("Solid background fill", "Однотонная заливка"),
    TELEA("OpenCV Telea", "OpenCV Telea"),
    NAVIER_STOKES("OpenCV Navier–Stokes", "OpenCV Navier–Stokes"),
    MIGAN("MI-GAN · fast neural cleanup", "MI-GAN · быстрая нейро-очистка"),
    LAMA("LaMa", "LaMa"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class TranslationComposition(
    private val enLabel: String,
    private val ruLabel: String,
) {
    PAGE_MODE("Follow page mode", "По режиму страницы"),
    OVERLAY("Layer over image", "Слой поверх изображения"),
    BITMAP("Text baked into image", "Текст внутри изображения"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class ComicSoundEffects(
    private val enLabel: String,
    private val ruLabel: String,
) {
    KEEP_ORIGINAL("Keep original", "Оставлять оригинал"),
    TRANSLATE("Translate in place", "Переводить на месте"),
    SUBTITLE("Add caption", "Добавлять подпись"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class TranslationContentProfile(
    private val enLabel: String,
    private val ruLabel: String,
) {
    WEB("Web", "Веб"),
    BOOKS("Books", "Книги"),
    DOCUMENTS("Documents", "Документы"),
    COMICS("Manga", "Манга"),
    MANHWA("Manhwa", "Манхва"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
data class TranslationSettings(
    val nativeEngine: TranslationEngineKind = TranslationEngineKind.LEGACY,
    val imageEngine: TranslationEngineKind = TranslationEngineKind.LEGACY,
    val sourceLanguage: String = "",
    val modelId: String = "",
    val imageModelId: String = "",
    val imageLlmModelId: String = "",
    val paddleRecPackageId: String = "",
    val offlineOnly: Boolean = false,
    val mlKitWifiOnly: Boolean = true,
    val structuredOutput: Boolean = false,
    val batchItems: Int = 0,
    val ocr: TranslationOcr = TranslationOcr.PADDLE,
    val comicDetector: Boolean = false,
    val comicSoundEffects: ComicSoundEffects = ComicSoundEffects.KEEP_ORIGINAL,
    val retouch: TranslationRetouch = TranslationRetouch.OVERLAY,
    val composition: TranslationComposition = TranslationComposition.PAGE_MODE,
    val paddleVlEndpoint: String = "",
    val contentProfile: TranslationContentProfile = TranslationContentProfile.WEB,
    val pipelineMode: TranslationPipelineMode = TranslationPipelineMode.HYBRID,
    val dualGearPolish: Boolean = true,
    val useSeriesGlossary: Boolean = true,
) {
    fun effectivePipelineMode(): TranslationPipelineMode = when {
        offlineOnly && pipelineMode == TranslationPipelineMode.HYBRID -> TranslationPipelineMode.OFFLINE
        else -> pipelineMode
    }

    fun engine(images: Boolean): TranslationEngineKind {
        val selected = if (images) imageEngine else nativeEngine
        if (offlineOnly && (selected == TranslationEngineKind.LEGACY || selected == TranslationEngineKind.LLM)) {
            return if (effectiveMarianModelId(images).isNotBlank()) TranslationEngineKind.MARIAN
            else TranslationEngineKind.ML_KIT
        }
        return selected
    }

    fun effectiveOcr(): TranslationOcr =
        if (offlineOnly && ocr == TranslationOcr.PADDLE_VL) TranslationOcr.PADDLE else ocr

    fun effectiveMarianModelId(images: Boolean): String =
        if (images && imageModelId.isNotBlank()) imageModelId else modelId

    fun effectivePaddleRecPack(): String = paddleRecPackageId.ifBlank {
        when (sourceLanguage.lowercase(java.util.Locale.ROOT).substringBefore('-')) {
            "ko" -> "paddle-v5-ko"
            "ru" -> "paddle-v5-cyrillic"
            else -> if (ocr == TranslationOcr.PADDLE_TINY) "paddle-v6-tiny-rec" else "paddle-v6-rec"
        }
    }

    fun withProfile(profile: TranslationContentProfile): TranslationSettings {
        val common = copy(
            nativeEngine = TranslationEngineKind.ML_KIT,
            imageEngine = TranslationEngineKind.ML_KIT,
            sourceLanguage = "",
            paddleRecPackageId = "",
            ocr = TranslationOcr.PADDLE,
            retouch = TranslationRetouch.AUTO,
            comicDetector = false,
            contentProfile = profile,
        )
        return when (profile) {
            TranslationContentProfile.WEB, TranslationContentProfile.BOOKS -> common
            TranslationContentProfile.DOCUMENTS -> common.copy(retouch = TranslationRetouch.FILL)
            TranslationContentProfile.COMICS -> common.copy(
                sourceLanguage = "ja", ocr = TranslationOcr.MANGA, retouch = TranslationRetouch.FILL, comicDetector = true,
            )
            TranslationContentProfile.MANHWA -> common.copy(sourceLanguage = "ko", retouch = TranslationRetouch.FILL, comicDetector = true)
        }
    }
}

@Serializable
data class CachedImageText(
    val text: String,
    val bounds: NormalizedRect,
    val kind: String = "dialogue",
    val speechBubble: NormalizedRect? = null,
    val angle: Float = 0f,
)
