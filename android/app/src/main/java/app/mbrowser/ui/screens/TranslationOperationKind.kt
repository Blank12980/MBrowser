package app.mbrowser.ui.screens

import androidx.compose.ui.graphics.vector.ImageVector
import app.mbrowser.ui.theme.MBrowserIcons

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
