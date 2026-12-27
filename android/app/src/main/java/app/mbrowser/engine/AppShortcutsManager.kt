package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.mbrowser.MainActivity
import app.mbrowser.R
import java.security.MessageDigest
import java.security.SecureRandom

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
    private const val PREFS_NAME = "mbrowser_app_prefs"
    private const val KEY_SHORTCUT_TOKEN = "shortcut_internal_token"
    private const val TOKEN_BYTES = 16
    private val tokenLock = Any()

    @Volatile
    private var cachedToken: String? = null

    fun internalShortcutToken(context: Context): String = cachedToken ?: synchronized(tokenLock) {
        val current = cachedToken
        if (current != null) {
            current
        } else {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_SHORTCUT_TOKEN, null)
            val token = if (!existing.isNullOrBlank()) {
                existing
            } else {
                val raw = ByteArray(TOKEN_BYTES).also { SecureRandom().nextBytes(it) }
                raw.joinToString("") { "%02x".format(it) }.also { generated ->
                    prefs.edit().putString(KEY_SHORTCUT_TOKEN, generated).commit()
                }
            }
            cachedToken = token
            token
        }
    }

    fun isValidInternalShortcutToken(context: Context, candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        val expected = internalShortcutToken(context)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8),
        )
    }

    fun syncDynamicShortcuts(context: Context) {
        val app = context.applicationContext
        val shortcuts = listOf(
            buildShortcut(
                context = app,
                id = ID_NEW_PRIVATE,
                label = appStr(R.string.shortcut_new_private_tab, "Private tab"),
                action = ACTION_NEW_PRIVATE_TAB,
                iconRes = R.mipmap.ic_launcher,
            ),
            buildShortcut(
                context = app,
                id = ID_ASSISTANT,
                label = appStr(R.string.shortcut_open_assistant, "AI assistant"),
                action = ACTION_OPEN_ASSISTANT,
                iconRes = R.mipmap.ic_launcher,
            ),
            buildShortcut(
                context = app,
                id = ID_LIBRARY,
                label = appStr(R.string.shortcut_open_library, "Library"),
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
