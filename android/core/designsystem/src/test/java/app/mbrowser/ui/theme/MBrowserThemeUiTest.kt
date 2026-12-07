package app.mbrowser.ui.theme

import app.mbrowser.data.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick

@RunWith(RobolectricTestRunner::class)
class MBrowserThemeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun primaryButtonRendersAndDispatchesClickUnderTheme() {
        var clicks = 0
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                MBrowserPrimaryButton(
                    label = "Продолжить",
                    onClick = { clicks += 1 },
                    modifier = Modifier.testTag(MBrowserTestTags.AGENT_SEND_BUTTON),
                )
            }
        }

        composeRule.onNodeWithTag(MBrowserTestTags.AGENT_SEND_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Продолжить").assertIsDisplayed().performClick()
        assertEquals(1, clicks)
    }
}
