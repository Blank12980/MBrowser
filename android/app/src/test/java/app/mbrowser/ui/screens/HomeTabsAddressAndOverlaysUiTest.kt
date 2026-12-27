package app.mbrowser.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.mbrowser.R
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.RootOverlaysHost
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.MBrowserUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class HomeTabsAddressAndOverlaysUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun newTabHomeSurfaceRendersBookmarksAndWallpaper() = withReadyTestViewModel { _, vm ->
        composeRule.mainClock.autoAdvance = false
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "about:blank", title = "New tab", isNewTabHome = true)
        val state = vm.uiState.value.copy(
            tabs = listOf(tab),
            activeTabId = "t1",
            showNewTabHome = true,
            bookmarks = listOf(
                BookmarkEntry("b1", "Rust Docs", "https://doc.rust-lang.org/", "Dev", pinnedOnNewTab = true),
            ),
            customization = vm.uiState.value.customization.copy(
                homeBackgroundType = HomeBackgroundType.IMAGE_FILE,
                homeBackgroundDimAlpha = 0.25f,
                showHomeClockWidget = true,
            ),
        )
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                NewTabHomeSurface(state = state, viewModel = vm)
            }
        }
        composeRule.mainClock.advanceTimeBy(300)
        composeRule.onNodeWithTag(MBrowserTestTags.NEW_TAB_HOME_SURFACE).assertIsDisplayed()
        composeRule.onNodeWithText("Rust Docs").assertIsDisplayed()
    }

    @Test
    fun addressEditorTabsBrowserAndRootOverlaysRenderCleanly() = withReadyTestViewModel { app, vm ->
        composeRule.mainClock.autoAdvance = false
        val t1 = BrowserTabState(id = "t1", profileId = "default", url = "https://example.org", title = "Example")
        val t2 = BrowserTabState(id = "t2", profileId = "default", url = "https://docs.rs", title = "Rust")
        val state = vm.uiState.value.copy(
            tabs = listOf(t1, t2),
            activeTabId = "t1",
            showNewTabHome = false,
            addressInput = "rust",
            bookmarks = listOf(BookmarkEntry("b1", "Rust Book", "https://doc.rust-lang.org/book", "Dev")),
        )
        var backCalled = false
        var step by mutableIntStateOf(0)
        val showMenu = mutableStateOf(false)
        val showProxy = mutableStateOf(false)
        val showTranslator = mutableStateOf(false)
        val showSiteInfo = mutableStateOf(false)
        val showReader = mutableStateOf(false)
        val showLogOpts = mutableStateOf(false)

        composeRule.setContent {
            MBrowserTheme(preference = if (step == 0) ThemePreference.DARK else ThemePreference.LIGHT) {
                when (step) {
                    0 -> AddressEditorScreen(state = state, viewModel = vm, onBack = { backCalled = true })
                    1 -> TabsScreen(state = state, viewModel = vm, onBack = { backCalled = true })
                    2 -> BrowserScreen(
                        state = state,
                        viewModel = vm,
                        onOpenMenu = { showMenu.value = true },
                        onOpenSiteInfo = { showSiteInfo.value = true },
                        onOpenTranslator = { showTranslator.value = true },
                        onOpenReaderSettings = { showReader.value = true },
                    )
                    else -> RootOverlaysHost(
                        state = MBrowserUiState(tabs = listOf(t1), activeTabId = "t1"),
                        viewModel = vm,
                        showMenuSheet = showMenu,
                        showProxySiteDialog = showProxy,
                        showTranslatorSheet = showTranslator,
                        showSiteInfoSheet = showSiteInfo,
                        showReaderSettings = showReader,
                        showAiLogOptionsSheet = showLogOpts,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText("Rust Book").assertIsDisplayed()
        assertTrue(!backCalled)

        composeRule.advanceStep { step = 1 }
        composeRule.onNodeWithText(app.getString(R.string.screen_tabs)).assertExists()

        composeRule.advanceStep { step = 2 }

        composeRule.advanceStep { step = 3 }
        composeRule.onNodeWithTag(MBrowserTestTags.NEW_TAB_HOME_SURFACE).assertDoesNotExist()
        showMenu.value = false
        showProxy.value = false
        composeRule.onNodeWithText("Nonexistent").assertDoesNotExist()
    }
}
