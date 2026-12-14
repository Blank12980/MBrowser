package app.mbrowser.engine

import androidx.annotation.StringRes

internal fun dataStr(@StringRes resId: Int, fallbackEn: String, vararg args: Any): String =
    AppLocaleManager.resolveString(resId, fallbackEn, *args)
