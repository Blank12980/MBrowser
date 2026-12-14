package app.mbrowser.e2e

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@LargeTest
class BrowserNavigationE2ETest {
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
    fun loopbackNavigationBackForwardAndTabCreation() {
        composeRule.waitForBrowserReady()
        composeRule.waitForTag(MBrowserTestTags.NEW_TAB_HOME_SURFACE)

        composeRule.navigateToUrl("${server.baseUrl}/")
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag(MBrowserTestTags.NEW_TAB_HOME_SURFACE, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty()
        }

        composeRule.navigateToUrl("${server.baseUrl}/page2")
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_BACK_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_FORWARD_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_TABS_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.TABS_NEW_NORMAL_BUTTON)
        composeRule.onNodeWithTag(MBrowserTestTags.TABS_NEW_NORMAL_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForBrowserReady()

        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_TABS_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.TABS_NEW_NORMAL_BUTTON)
        composeRule.onNodeWithText(e2eString(R.string.common_incognito), substring = true, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.TABS_NEW_PRIVATE_BUTTON)
        composeRule.onNodeWithTag(MBrowserTestTags.TABS_NEW_PRIVATE_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForBrowserReady()
        composeRule.onNodeWithTag(MBrowserTestTags.BOTTOM_DOCK, useUnmergedTree = true).assertIsDisplayed()
    }
}
