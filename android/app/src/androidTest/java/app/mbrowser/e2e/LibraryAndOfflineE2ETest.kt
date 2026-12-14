package app.mbrowser.e2e

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.filters.LargeTest
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@LargeTest
class LibraryAndOfflineE2ETest {
    @get:Rule(order = 0)
    val clearStateRule = ClearBrowserStateRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var server: LocalLoopbackTestServer

    @Before
    fun setUp() {
        server = LocalLoopbackTestServer()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun bookmarkAndOfflineSaveFlowAndLibrarySearch() {
        composeRule.waitForBrowserReady()
        composeRule.navigateToUrl("${server.baseUrl}/article")

        composeRule.openBrowserMenu()
        composeRule.onNodeWithText(e2eString(R.string.menu_more_page_actions), useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForTag(MBrowserTestTags.MENU_BOOKMARK_TILE)
        composeRule.onNodeWithTag(MBrowserTestTags.MENU_BOOKMARK_TILE, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.openBrowserMenu()
        composeRule.onNodeWithText(e2eString(R.string.menu_save_offline), useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.openBrowserMenu()
        composeRule.onNodeWithText(e2eString(R.string.screen_library), useUnmergedTree = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForTag(MBrowserTestTags.LIBRARY_SCREEN)
        composeRule.waitForTag(MBrowserTestTags.LIBRARY_SEARCH_FIELD)
        composeRule.onNodeWithTag(MBrowserTestTags.LIBRARY_SEARCH_FIELD, useUnmergedTree = true)
            .performTextInput("127.0.0.1")
        composeRule.onNodeWithTag(MBrowserTestTags.LIBRARY_SCREEN, useUnmergedTree = true).assertIsDisplayed()
    }
}
