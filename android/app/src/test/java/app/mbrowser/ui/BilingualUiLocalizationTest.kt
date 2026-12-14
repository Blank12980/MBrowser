package app.mbrowser.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AppLanguage
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.ThemePreference
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.rust.PRIVATE_AI_PAYLOAD
import app.mbrowser.rust.setRustUiLanguage
import app.mbrowser.ui.screens.formatFileSizeRu
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class BilingualUiLocalizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var prevLocale: Locale

    @Before
    fun setUp() {
        prevLocale = Locale.getDefault()
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("mbrowser_app_prefs", Application.MODE_PRIVATE).edit().clear().commit()
        AppLocaleManager.resetForTests()
        AppLocaleManager.registerLanguageChangedHook { setRustUiLanguage(it) }
        AppLocaleManager.init(app)
        AppLocaleManager.setLanguage(app, AppLanguage.ENGLISH)
    }

    @After
    fun tearDown() {
        app.getSharedPreferences("mbrowser_app_prefs", Application.MODE_PRIVATE).edit().clear().commit()
        setRustUiLanguage("en")
        AppLocaleManager.resetForTests()
        Locale.setDefault(prevLocale)
    }

    @Test
    fun modelEnumsRustStringsAndFormattersFollowLiveLanguageChanges() {
        assertEquals("Light", ThemePreference.LIGHT.label)
        assertEquals("TTS (Text to speech)", AiModelRole.TTS.label)
        assertEquals("Chat", LocalLlmCapability.CHAT.label)
        assertEquals("Off", TranslationMode.OFF.label)
        assertEquals("Site cache", StorageCategoryId.SITE_CACHE.label)
        assertEquals("withheld for security", PRIVATE_AI_PAYLOAD)
        assertEquals("120 KB", formatFileSizeRu(120L * 1024L))

        AppLocaleManager.setLanguage(app, AppLanguage.RUSSIAN)

        assertEquals("Светлая", ThemePreference.LIGHT.label)
        assertEquals("TTS (Текст в речь)", AiModelRole.TTS.label)
        assertEquals("Чат", LocalLlmCapability.CHAT.label)
        assertEquals("Выкл", TranslationMode.OFF.label)
        assertEquals("Кэш сайтов", StorageCategoryId.SITE_CACHE.label)
        assertEquals("не сохранено в рамках безопасности", PRIVATE_AI_PAYLOAD)
        assertEquals("120 КБ", formatFileSizeRu(120L * 1024L))
        assertNotEquals(ThemePreference.LIGHT.label, "Light")
    }

    @Test
    fun composeTreeSwitchesLanguagesWithoutActivityRecreation() {
        composeRule.setContent {
            val lang by AppLocaleManager.language.collectAsState()
            val localizedCtx = remember(lang) { AppLocaleManager.localizedContext(app, lang) }
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                CompositionLocalProvider(
                    LocalContext provides localizedCtx,
                    LocalConfiguration provides localizedCtx.resources.configuration,
                    LocalResources provides localizedCtx.resources,
                ) {
                    Text(stringResource(R.string.screen_settings_hub))
                }
            }
        }

        composeRule.onNodeWithText("Settings").assertIsDisplayed()

        AppLocaleManager.setLanguage(app, AppLanguage.RUSSIAN)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Настройки").assertIsDisplayed()

        AppLocaleManager.setLanguage(app, AppLanguage.ENGLISH)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
    }
}
