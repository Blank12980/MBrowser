package app.mbrowser.engine

import androidx.annotation.StringRes

internal fun docStr(@StringRes resId: Int, fallback: String, vararg args: Any): String =
    AppLocaleManager.resolveString(resId, fallback, *args)
