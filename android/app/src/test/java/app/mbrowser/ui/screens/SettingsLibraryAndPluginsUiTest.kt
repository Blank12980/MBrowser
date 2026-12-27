package app.mbrowser.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsLibraryAndPluginsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pluginsAndDetailScreensRenderEmptyAndNotFoundStates() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        var backed = false
        var step by mutableIntStateOf(0)
        composeRule.setContent {
            MBrowserTheme(preference = if (step == 0) ThemePreference.LIGHT else ThemePreference.DARK) {
                if (step == 0) {
                    PluginsScreen(viewModel = vm, onBack = { backed = true })
                } else {
                    PluginDetailScreen(viewModel = vm, onBack = { backed = true })
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(app.getString(R.string.screen_plugins)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.plugins_catalog_tab, vm.plugins.pluginsState.value.catalog.size)).performClick()
        composeRule.mainClock.advanceTimeBy(200)
        assertTrue(!backed)

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText(app.getString(R.string.plugins_not_found_title)).assertExists()
    }

    @Test
    fun searchHomeStorageBookmarksAndExtensionsScreensRender() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        var step by mutableIntStateOf(0)
        val state = vm.uiState.value.copy(
            bookmarks = listOf(
                BookmarkEntry("b1", "Alpha", "https://alpha.example", "Work", tags = listOf("news")),
            ),
        )
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                when (step) {
                    0 -> SearchSettingsSubScreen(state = state, viewModel = vm, onBack = {})
                    1 -> HomeSettingsSubScreen(state = state, viewModel = vm, onBack = {})
                    2 -> StorageConcurrencyScreen(state = state, viewModel = vm, onBack = {})
                    3 -> BookmarksSection(
                        state = state,
                        viewModel = vm,
                        hPad = 16.dp,
                        tabs = listOf("Bookmarks", "History"),
                        selectedTabIdx = 0,
                        onSelectTab = {},
                        showBookmarksMenu = false,
                        onDismissBookmarksMenu = {},
                        onExport = {},
                        onImport = {},
                    )
                    else -> ExtensionsScreen(viewModel = vm, onBack = {})
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(app.getString(R.string.screen_search_settings)).assertIsDisplayed()

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText(app.getString(R.string.home_customize_action)).assertExists()

        composeRule.advanceStep { step = 2 }
        composeRule.onNodeWithText(app.getString(R.string.screen_storage)).assertExists()

        composeRule.advanceStep { step = 3 }
        composeRule.onNodeWithText("Alpha").assertExists()

        composeRule.advanceStep { step = 4 }
        composeRule.onNodeWithText(app.getString(R.string.screen_extensions)).assertExists()
    }
}
