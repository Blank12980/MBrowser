package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.PluginUiMenuItem
import app.mbrowser.data.PluginUiWidgetCard
import app.mbrowser.data.ThemePreference
import app.mbrowser.rust.PluginManifestDto
import app.mbrowser.rust.PluginPackageInspectionDto
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.PendingPluginInstall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PluginsAndWidgetsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pluginMenuAndWidgetsSectionsRenderAndDispatchActions() {
        val clicks = mutableListOf<Pair<String, String>>()
        val menuItems = listOf(
            PluginUiMenuItem("p1", "act1", "Clean Page", "Очистить", "Remove clutter", "Убрать шум", "wand", "NEW"),
        )
        val widgets = listOf(
            PluginUiWidgetCard("p2", "w1", "Shield Stats", "Щит", "Blocked 42", "Блок 42", "OK", "open", "Open", "Открыть"),
        )

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PluginMenuContributionsSection(menuItems) { pid, aid -> clicks += pid to aid }
                    PluginStartPageWidgetsSection(widgets) { pid, aid -> clicks += pid to aid }
                }
            }
        }

        composeRule.onNodeWithText("Clean Page").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Shield Stats").assertIsDisplayed()
        composeRule.onNodeWithText("Open").performScrollTo().performClick()
        assertEquals(listOf("p1" to "act1", "p2" to "open"), clicks)
    }

    @Test
    fun pluginPermissionSheetShowsEscalationHighRiskAndConfirmsSelection() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var confirmedCaps: List<String>? = null
        var confirmedIncog: Boolean? = null
        var dismissed = false
        val pending = PendingPluginInstall(
            packageBytes = byteArrayOf(1, 2, 3),
            inspection = PluginPackageInspectionDto(
                valid = true,
                manifest = PluginManifestDto(
                    id = "com.example.shield",
                    name = "Demo Shield",
                    version = "2.0.0",
                    capabilities = listOf("storage.kv", "dom.js"),
                ),
                packageSha256 = "abcdef1234567890abcdef1234567890",
                isUpdate = true,
                escalatedCapabilities = listOf("dom.js"),
            ),
            sourceLabel = "Bundled catalog",
        )

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                PluginPermissionSheet(
                    pending = pending,
                    previouslyGranted = setOf("storage.kv"),
                    previouslyAllowIncognito = false,
                    onDismiss = { dismissed = true },
                    onConfirm = { caps, incog ->
                        confirmedCaps = caps
                        confirmedIncog = incog
                    },
                )
            }
        }

        composeRule.onNodeWithText("Demo Shield v2.0.0").assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.plugins_perm_update_title)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.plugins_high_risk_title)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.common_refresh)).performClick()

        assertFalse(dismissed)
        assertEquals(listOf("storage.kv"), confirmedCaps)
        assertEquals(false, confirmedIncog)
        assertTrue(pending.packageBytes.isNotEmpty())
    }
}
