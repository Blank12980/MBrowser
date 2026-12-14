package app.mbrowser.e2e

import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.rules.ExternalResource
import java.io.File

private const val DEFAULT_READY_TIMEOUT_MS = 30_000L
private const val DEFAULT_WAIT_TIMEOUT_MS = 15_000L

class ClearBrowserStateRule : ExternalResource() {
    override fun before() {
        val filesDir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        listOf("profiles_registry.json", "profiles", "archives").forEach { name ->
            val target = File(filesDir, name)
            if (target.exists()) target.deleteRecursively()
        }
    }
}

fun ComposeTestRule.waitForBrowserReady(timeoutMillis: Long = DEFAULT_READY_TIMEOUT_MS) {
    waitForTag(MBrowserTestTags.BOTTOM_DOCK, timeoutMillis = timeoutMillis)
}

fun ComposeTestRule.waitForTag(
    tag: String,
    timeoutMillis: Long = DEFAULT_WAIT_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis) {
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed()
}

fun ComposeTestRule.waitForText(
    text: String,
    substring: Boolean = false,
    timeoutMillis: Long = DEFAULT_WAIT_TIMEOUT_MS,
) {
    waitUntil(timeoutMillis) {
        onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    onNodeWithText(text, substring = substring, useUnmergedTree = true).assertIsDisplayed()
}

fun ComposeTestRule.navigateToUrl(url: String) {
    waitForTag(MBrowserTestTags.DOCK_ADDRESS_PILL)
    onNodeWithTag(MBrowserTestTags.DOCK_ADDRESS_PILL, useUnmergedTree = true).performClick()
    waitForTag(MBrowserTestTags.ADDRESS_EDITOR_INPUT)
    onNodeWithTag(MBrowserTestTags.ADDRESS_EDITOR_INPUT, useUnmergedTree = true).performTextClearance()
    onNodeWithTag(MBrowserTestTags.ADDRESS_EDITOR_INPUT, useUnmergedTree = true).performTextInput(url)
    waitUntil(DEFAULT_WAIT_TIMEOUT_MS) {
        onAllNodes(hasTestTag(MBrowserTestTags.ADDRESS_EDITOR_SUBMIT), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    onNodeWithTag(MBrowserTestTags.ADDRESS_EDITOR_SUBMIT, useUnmergedTree = true).performClick()
    waitForTag(MBrowserTestTags.BOTTOM_DOCK)
}

fun ComposeTestRule.openBrowserMenu() {
    waitForTag(MBrowserTestTags.DOCK_MENU_BUTTON)
    onNodeWithTag(MBrowserTestTags.DOCK_MENU_BUTTON, useUnmergedTree = true).performClick()
    waitForTag(MBrowserTestTags.BROWSER_MENU_SHEET)
}

fun e2eString(@StringRes resId: Int, vararg args: Any): String =
    InstrumentationRegistry.getInstrumentation().targetContext.getString(resId, *args)

fun ComposeTestRule.openSettingsHub() {
    openBrowserMenu()
    onNode(
        hasText(e2eString(R.string.common_settings)) and hasAnyAncestor(hasTestTag(MBrowserTestTags.BROWSER_MENU_SHEET)),
        useUnmergedTree = true,
    ).performClick()
    waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)
}

fun ComposeTestRule.scrollAndClickSettingsRow(
    @StringRes titleRes: Int,
    listTag: String = MBrowserTestTags.SETTINGS_HUB_SCREEN,
) {
    scrollAndClickSettingsRow(e2eString(titleRes), listTag = listTag)
}

fun ComposeTestRule.scrollAndClickSettingsRow(
    title: String,
    listTag: String = MBrowserTestTags.SETTINGS_HUB_SCREEN,
) {
    waitForTag(listTag)
    onNodeWithTag(listTag, useUnmergedTree = true)
        .performScrollToNode(hasText(title))
    onNodeWithText(title, useUnmergedTree = true).performClick()
}

fun ComposeTestRule.clickNavigateBack() {
    onNodeWithContentDescription(e2eString(R.string.common_back), useUnmergedTree = true).performClick()
}
