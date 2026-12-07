package app.mbrowser.engine.translation

import app.mbrowser.engine.ocr.NormalizedRect
import kotlinx.serialization.Serializable

@Serializable
enum class TranslationPipelineMode(val label: String, val shortLabel: String, val subtitle: String) {
    HYBRID(
        label = "Гибридный (основной)",
        shortLabel = "Гибрид",
        subtitle = "Локальная разметка и очистка + быстрый потоковый ИИ · авто-офлайн при сбое",
    ),
    OFFLINE(
        label = "Офлайн-каскад (на устройстве)",
        shortLabel = "Офлайн",
        subtitle = "Без сети: мгновенный черновик + фоновая полировка Hy-MT2 со словарём серии",
    ),
    CUSTOM(
        label = "Ручная настройка",
        shortLabel = "Свой",
        subtitle = "Отдельный выбор движков, OCR и ретуши для каждой операции",
    ),
}

@Serializable
enum class TranslationEngineKind(val label: String) {
    LEGACY("Действующий режим"),
    ML_KIT("Google ML Kit"),
    MARIAN("MarianMT / OPUS-MT"),
    NLLB("NLLB-200"),
    HY_MT2("Hy-MT2-1.8B · локальная SLM"),
    LLM("LLM · пакетный перевод"),
}

@Serializable
enum class TranslationOcr(val label: String) {
    PADDLE("PaddleOCR"),
    PADDLE_TINY("PP-OCRv6 Tiny · быстрый"),
    TESSERACT("Tesseract"),
    ML_KIT("Google ML Kit OCR"),
    MANGA("Manga OCR"),
    PADDLE_VL("PaddleOCR-VL"),
}

@Serializable
enum class TranslationRetouch(val label: String) {
    AUTO("Авто"),
    OVERLAY("Наложение"),
    FILL("Однотонная заливка"),
    TELEA("OpenCV Telea"),
    NAVIER_STOKES("OpenCV Navier–Stokes"),
    MIGAN("MI-GAN · быстрая нейро-очистка"),
    LAMA("LaMa"),
}

@Serializable
enum class TranslationComposition(val label: String) {
    PAGE_MODE("По режиму страницы"),
    OVERLAY("Слой поверх изображения"),
    BITMAP("Текст внутри изображения"),
}

@Serializable
enum class ComicSoundEffects(val label: String) {
    KEEP_ORIGINAL("Оставлять оригинал"),
    TRANSLATE("Переводить на месте"),
    SUBTITLE("Добавлять подпись"),
}

@Serializable
enum class TranslationContentProfile(val label: String) {
    WEB("Веб"),
    BOOKS("Книги"),
    DOCUMENTS("Документы"),
    COMICS("Манга"),
    MANHWA("Манхва"),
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
        when (sourceLanguage.substringBefore('-')) {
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
