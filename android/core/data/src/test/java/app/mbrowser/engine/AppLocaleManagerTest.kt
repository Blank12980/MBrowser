package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.core.data.R
import app.mbrowser.data.AppLanguage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class AppLocaleManagerTest {
    private lateinit var app: Application
    private lateinit var prevLocale: Locale

    @Before
    fun setUp() {
        prevLocale = Locale.getDefault()
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("mbrowser_app_prefs", Application.MODE_PRIVATE).edit().clear().commit()
        AppLocaleManager.resetForTests()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDown() {
        app.getSharedPreferences("mbrowser_app_prefs", Application.MODE_PRIVATE).edit().clear().commit()
        AppLocaleManager.resetForTests()
        Locale.setDefault(prevLocale)
    }

    @Test
    fun resolveStringFallsBackToEnglishWhenContextNotInitialized() {
        AppLocaleManager.resetForTests()
        assertEquals("Page 3", AppLocaleManager.resolveString(R.string.repo_default_chat_title, "Page %1\$d", 3))
        assertEquals("Fallback", AppLocaleManager.resolveString(R.string.repo_default_chat_title, "Fallback"))
    }

    @Test
    fun setLanguagePersistsRestoresAndUpdatesLocalizedContextAndHook() {
        val hookEvents = mutableListOf<String>()
        AppLocaleManager.registerLanguageChangedHook { hookEvents += it }
        AppLocaleManager.init(app)

        assertEquals(AppLanguage.SYSTEM, AppLocaleManager.language.value)
        assertEquals("en", AppLocaleManager.effectiveLanguageCode(app))

        AppLocaleManager.setLanguage(app, AppLanguage.RUSSIAN)
        assertEquals(AppLanguage.RUSSIAN, AppLocaleManager.language.value)
        assertEquals("ru", AppLocaleManager.effectiveLanguageCode(app))
        assertTrue(AppLocaleManager.isRussian(app))
        assertEquals("ru", Locale.getDefault().language)
        assertEquals("ru", hookEvents.last())
        assertEquals("Беседа", AppLocaleManager.localizedContext(app).getString(R.string.repo_default_chat_title))
        assertEquals("Беседа", AppLocaleManager.getString(R.string.repo_default_chat_title))

        // Re-initialize cleanly from SharedPreferences (simulates cold process start)
        AppLocaleManager.resetForTests()
        AppLocaleManager.init(app)
        assertEquals(AppLanguage.RUSSIAN, AppLocaleManager.language.value)
        assertEquals("ru", Locale.getDefault().language)

        AppLocaleManager.setLanguage(app, AppLanguage.ENGLISH)
        assertEquals(AppLanguage.ENGLISH, AppLocaleManager.language.value)
        assertEquals("en", AppLocaleManager.effectiveLanguageCode(app))
        assertFalse(AppLocaleManager.isRussian(app))
        assertEquals("en", Locale.getDefault().language)
        assertEquals("Chat", AppLocaleManager.localizedContext(app).getString(R.string.repo_default_chat_title))
    }

    @Test
    fun systemLanguageResolvesRussianOnlyForRussianSystemLocale() {
        AppLocaleManager.init(app)
        AppLocaleManager.setLanguage(app, AppLanguage.SYSTEM)

        val enLoc = AppLocaleManager.resolveEffectiveLocale(app, AppLanguage.ENGLISH)
        val ruLoc = AppLocaleManager.resolveEffectiveLocale(app, AppLanguage.RUSSIAN)
        assertEquals("en", enLoc.language)
        assertEquals("ru", ruLoc.language)

        // With Robolectric default US resources configuration, SYSTEM resolves to English
        assertEquals("en", AppLocaleManager.resolveEffectiveLocale(app, AppLanguage.SYSTEM).language)
    }
}
