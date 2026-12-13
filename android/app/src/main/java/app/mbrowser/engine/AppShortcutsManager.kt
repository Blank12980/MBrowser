package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.mbrowser.MainActivity
import app.mbrowser.R

/**
 * Publishes dynamic launcher App Shortcuts for quick actions from the home screen.
 */
object AppShortcutsManager {
    const val ACTION_NEW_PRIVATE_TAB = "app.mbrowser.SHORTCUT_NEW_PRIVATE_TAB"
    const val ACTION_OPEN_ASSISTANT = "app.mbrowser.SHORTCUT_OPEN_ASSISTANT"
    const val ACTION_OPEN_LIBRARY = "app.mbrowser.SHORTCUT_OPEN_LIBRARY"

    private const val ID_NEW_PRIVATE = "shortcut_new_private_tab"
    private const val ID_ASSISTANT = "shortcut_assistant"
    private const val ID_LIBRARY = "shortcut_library"

    fun syncDynamicShortcuts(context: Context) {
        val app = context.applicationContext
        val shortcuts = listOf(
            buildShortcut(
                context = app,
                id = ID_NEW_PRIVATE,
                label = "Приватная вкладка",
                action = ACTION_NEW_PRIVATE_TAB,
                iconRes = R.mipmap.ic_launcher,
            ),
            buildShortcut(
                context = app,
                id = ID_ASSISTANT,
                label = "ИИ-ассистент",
                action = ACTION_OPEN_ASSISTANT,
                iconRes = R.mipmap.ic_launcher,
            ),
            buildShortcut(
                context = app,
                id = ID_LIBRARY,
                label = "Библиотека",
                action = ACTION_OPEN_LIBRARY,
                iconRes = R.mipmap.ic_launcher,
            ),
        )
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(app, shortcuts) }
    }

    private fun buildShortcut(
        context: Context,
        id: String,
        label: String,
        action: String,
        iconRes: Int,
    ): ShortcutInfoCompat = ShortcutInfoCompat.Builder(context, id)
        .setShortLabel(label)
        .setLongLabel(label)
        .setIcon(IconCompat.createWithResource(context, iconRes))
        .setIntent(Intent(context, MainActivity::class.java).setAction(action))
        .build()
}
