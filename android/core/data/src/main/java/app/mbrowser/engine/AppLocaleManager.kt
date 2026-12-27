package app.mbrowser.engine

import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import app.mbrowser.data.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale

private class LocalizedContextWrapper(
    base: Context,
    private val resContext: Context,
) : ContextWrapper(base) {
    override fun getResources(): Resources = resContext.resources
    override fun getAssets(): AssetManager = resContext.assets
}

/**
 * Central application locale manager persisted outside per-profile state so startup splash,
 * foreground services, dynamic shortcuts, notifications, and Compose render consistently
 * in English or Russian across API 26–37 without recreating GeckoView sessions.
 */
object AppLocaleManager {
    private const val APP_PREFS_NAME = "mbrowser_app_prefs"
    private const val KEY_APP_LANGUAGE = "app_language"

    private val _language = MutableStateFlow(AppLanguage.SYSTEM)
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val stateLock = Any()

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var languageChangedHook: ((String) -> Unit)? = null

    private data class CachedLocaleContext(
        val baseRef: WeakReference<Context>,
        val localeTag: String,
        val configKey: Int,
        val resContext: Context,
    )

    @Volatile
    private var cachedResContext: CachedLocaleContext? = null

    fun registerLanguageChangedHook(hook: (String) -> Unit) {
        languageChangedHook = hook
        hook(effectiveLanguageCode())
    }

    fun init(context: Context) {
        val app = context.applicationContext ?: context
        appContextRef = app
        val prefs = app.getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)
        val hasStored = prefs.contains(KEY_APP_LANGUAGE)
        val stored = AppLanguage.fromTag(prefs.getString(KEY_APP_LANGUAGE, ""))
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasStored) {
            readSystemAppLocale(app) ?: stored
        } else {
            stored
        }
        applyInternal(app, resolved, persist = hasStored, syncPlatform = false)
        initialized = true
    }

    fun syncFromSystemIfNeeded(context: Context) {
        ensureLoaded(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val systemChoice = readSystemAppLocale(context) ?: return
        if (systemChoice != _language.value) {
            applyInternal(context.applicationContext ?: context, systemChoice, persist = true, syncPlatform = false)
        }
    }

    fun setLanguage(context: Context, lang: AppLanguage) {
        val app = context.applicationContext ?: context
        appContextRef = app
        applyInternal(app, lang, persist = true, syncPlatform = true)
    }

    fun refreshDefaultLocale(context: Context? = appContextRef) {
        val eff = resolveEffectiveLocale(context, _language.value)
        Locale.setDefault(eff)
        languageChangedHook?.invoke(if (eff.language.equals("ru", ignoreCase = true)) "ru" else "en")
    }

    fun localizedContext(base: Context, lang: AppLanguage = _language.value): Context {
        ensureLoaded(base)
        val effective = resolveEffectiveLocale(base, lang)
        val tag = effective.toLanguageTag()
        val cfg = base.resources.configuration
        val cfgKey = cfg.uiMode * CFG_HASH_MULT + cfg.densityDpi * CFG_HASH_MULT + cfg.fontScale.toBits()
        val cached = cachedResContext
        val resContext = if (isCachedContextValid(cached, base, tag, cfgKey)) {
            cached!!.resContext
        } else {
            val config = Configuration(cfg).apply { setLocales(LocaleList(effective)) }
            base.createConfigurationContext(config).also { created ->
                cachedResContext = CachedLocaleContext(WeakReference(base), tag, cfgKey, created)
            }
        }
        return LocalizedContextWrapper(base, resContext)
    }

    private fun isCachedContextValid(
        cached: CachedLocaleContext?,
        base: Context,
        tag: String,
        cfgKey: Int,
    ): Boolean = cached != null && cached.baseRef.get() === base && cached.localeTag == tag && cached.configKey == cfgKey

    private const val CFG_HASH_MULT = 31

    fun resolveEffectiveLocale(
        context: Context? = appContextRef,
        lang: AppLanguage = _language.value,
    ): Locale = when (lang) {
        AppLanguage.ENGLISH -> Locale.ENGLISH
        AppLanguage.RUSSIAN -> Locale.forLanguageTag("ru")
        AppLanguage.SYSTEM -> {
            val sysLocale = appContextRef?.resources?.configuration?.locales?.firstOrNullCompat()
                ?: context?.resources?.configuration?.locales?.firstOrNullCompat()
                ?: runCatching { Resources.getSystem()?.configuration?.locales?.firstOrNullCompat() }.getOrNull()
                ?: Locale.getDefault()
            if (sysLocale.language.equals("ru", ignoreCase = true)) {
                Locale.forLanguageTag("ru")
            } else {
                Locale.ENGLISH
            }
        }
    }

    fun isRussian(context: Context? = appContextRef): Boolean =
        resolveEffectiveLocale(context).language.equals("ru", ignoreCase = true)

    fun effectiveLanguageCode(context: Context? = appContextRef): String =
        if (isRussian(context)) "ru" else "en"

    fun getString(@StringRes resId: Int, vararg args: Any): String {
        val base = appContextRef ?: return ""
        return runCatching {
            val locCtx = localizedContext(base)
            if (args.isEmpty()) locCtx.getString(resId) else locCtx.getString(resId, *args)
        }.getOrDefault("")
    }

    fun resolveString(@StringRes resId: Int, fallbackEn: String, vararg args: Any): String {
        val base = appContextRef
        val fromCtx = base?.let { ctx ->
            runCatching {
                val locCtx = localizedContext(ctx)
                if (args.isEmpty()) locCtx.getString(resId) else locCtx.getString(resId, *args)
            }.getOrNull()
        }
        if (fromCtx != null) return fromCtx
        return if (args.isEmpty()) {
            fallbackEn
        } else {
            runCatching { String.format(Locale.US, fallbackEn, *args) }.getOrDefault(fallbackEn)
        }
    }

    fun resetForTests() = synchronized(stateLock) {
        initialized = false
        appContextRef = null
        cachedResContext = null
        languageChangedHook = null
        _language.value = AppLanguage.SYSTEM
    }

    private fun LocaleList.firstOrNullCompat(): Locale? = if (isEmpty) null else get(0)

    private fun ensureLoaded(context: Context) {
        val app = context.applicationContext ?: context
        if (initialized && appContextRef != null) return
        synchronized(stateLock) {
            if (appContextRef == null) appContextRef = app
            if (!initialized) {
                val prefs = app.getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)
                _language.value = AppLanguage.fromTag(prefs.getString(KEY_APP_LANGUAGE, ""))
                initialized = true
            }
        }
    }

    private fun applyInternal(
        app: Context,
        lang: AppLanguage,
        persist: Boolean,
        syncPlatform: Boolean,
    ) {
        _language.value = lang
        if (persist) {
            app.getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_APP_LANGUAGE, lang.tag)
                .apply()
        }
        if (syncPlatform && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            writeSystemAppLocale(app, lang)
        }
        val eff = resolveEffectiveLocale(app, lang)
        Locale.setDefault(eff)
        languageChangedHook?.invoke(if (eff.language.equals("ru", ignoreCase = true)) "ru" else "en")
    }

    private fun readSystemAppLocale(context: Context): AppLanguage? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            null
        } else {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java) ?: return@runCatching null
                val list = lm.applicationLocales
                if (list.isEmpty) AppLanguage.SYSTEM else AppLanguage.fromTag(list.get(0)?.toLanguageTag())
            }.getOrNull()
        }

    private fun writeSystemAppLocale(context: Context, lang: AppLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val lm = context.getSystemService(LocaleManager::class.java) ?: return@runCatching
            lm.applicationLocales = when (lang) {
                AppLanguage.SYSTEM -> LocaleList.getEmptyLocaleList()
                AppLanguage.ENGLISH -> LocaleList.forLanguageTags("en")
                AppLanguage.RUSSIAN -> LocaleList.forLanguageTags("ru")
            }
        }
    }
}
