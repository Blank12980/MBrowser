package app.mbrowser.ui.screens

internal enum class ModelCatalogFilter(val label: String) {
    ALL("Все"),
    INSTALLED("Установленные"),
    TRANSLATION("Перевод"),
    OCR_VISION("OCR и графика"),
    SPEECH("Речь"),
    ML_KIT("Google ML Kit"),
}
