package app.mbrowser.data

import java.util.Locale

internal fun isRussianLocale(): Boolean =
    Locale.getDefault().language.equals("ru", ignoreCase = true)

internal fun biStr(en: String, ru: String): String =
    if (isRussianLocale()) ru else en
