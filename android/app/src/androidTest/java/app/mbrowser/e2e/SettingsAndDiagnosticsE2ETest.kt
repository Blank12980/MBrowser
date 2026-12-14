package app.mbrowser.e2e

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.Rule
import org.junit.Test

@LargeTest
class SettingsAndDiagnosticsE2ETest {
    @get:Rule(order = 0)
    val clearStateRule = ClearBrowserStateRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun settingsHubOpensProfilesAppearancePrivacyAndDataMemorySubscreens() {
        composeRule.waitForBrowserReady()
        composeRule.openSettingsHub()

        composeRule.scrollAndClickSettingsRow(R.string.screen_profiles)
        composeRule.waitForTag(MBrowserTestTags.PROFILES_SUBSCREEN)
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)

        composeRule.scrollAndClickSettingsRow(R.string.screen_appearance)
        composeRule.waitForTag(MBrowserTestTags.APPEARANCE_SUBSCREEN)
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)

        composeRule.scrollAndClickSettingsRow(R.string.screen_privacy)
        composeRule.waitForTag(MBrowserTestTags.PRIVACY_PROXY_SCREEN)
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)

        composeRule.scrollAndClickSettingsRow(R.string.screen_data_memory)
        composeRule.waitForTag(MBrowserTestTags.DATA_MEMORY_SCREEN)
        composeRule.onNodeWithTag(MBrowserTestTags.DATA_MEMORY_SCREEN, useUnmergedTree = true).assertIsDisplayed()
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)
    }
}
