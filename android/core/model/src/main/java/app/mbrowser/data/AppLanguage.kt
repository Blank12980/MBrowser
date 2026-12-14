package app.mbrowser.data

import kotlinx.serialization.Serializable

/** Supported application UI languages; [SYSTEM] follows OS locale with English fallback. */
@Serializable
enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    ENGLISH("en"),
    RUSSIAN("ru"),
    ;

    companion object {
        fun fromTag(tag: String?): AppLanguage = when {
            tag.isNullOrBlank() -> SYSTEM
            tag.startsWith("ru", ignoreCase = true) -> RUSSIAN
            tag.startsWith("en", ignoreCase = true) -> ENGLISH
            else -> ENGLISH
        }
    }
}
