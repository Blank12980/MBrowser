package app.mbrowser.e2e

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.filters.LargeTest
import app.mbrowser.MainActivity
import app.mbrowser.ui.theme.MBrowserTestTags
import org.junit.Rule
import org.junit.Test

@LargeTest
class AiAssistantAndModelsE2ETest {
    @get:Rule(order = 0)
    val clearStateRule = ClearBrowserStateRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun agentWorkspaceAndModelsAndStatsScreensOpenCleanly() {
        composeRule.waitForBrowserReady()

        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_AGENT_BUTTON, useUnmergedTree = true).performClick()
        composeRule.waitForTag(MBrowserTestTags.AGENT_SCREEN)
        composeRule.waitForTag(MBrowserTestTags.AGENT_INPUT_FIELD)
        composeRule.onNodeWithTag(MBrowserTestTags.AGENT_INPUT_FIELD, useUnmergedTree = true)
            .performTextInput("Summarize this loopback session")
        composeRule.onNodeWithTag(MBrowserTestTags.AGENT_SEND_BUTTON, useUnmergedTree = true).assertIsDisplayed()
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.BOTTOM_DOCK)

        composeRule.openSettingsHub()
        composeRule.scrollAndClickSettingsRow("ИИ и перевод")
        composeRule.waitForTag(MBrowserTestTags.AI_HUB_SCREEN)

        composeRule.scrollAndClickSettingsRow("Модели ИИ", listTag = MBrowserTestTags.AI_HUB_SCREEN)
        composeRule.waitForTag(MBrowserTestTags.MODELS_SCREEN)
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.AI_HUB_SCREEN)

        composeRule.scrollAndClickSettingsRow("Статистика и журнал ИИ", listTag = MBrowserTestTags.AI_HUB_SCREEN)
        composeRule.waitForTag(MBrowserTestTags.AI_STATS_SCREEN)
        composeRule.onNodeWithTag(MBrowserTestTags.AI_STATS_SCREEN, useUnmergedTree = true).assertIsDisplayed()
        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.AI_HUB_SCREEN)

        composeRule.clickNavigateBack()
        composeRule.waitForTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)
    }
}
