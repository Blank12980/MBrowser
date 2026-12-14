package app.mbrowser.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** Unwraps nested [ContextWrapper] instances (such as localized UI contexts) to find the host [Activity]. */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
