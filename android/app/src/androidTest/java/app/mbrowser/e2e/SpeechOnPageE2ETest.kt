package app.mbrowser.e2e

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.engine.SpeechFixture
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.WebDubbing
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class SpeechOnPageE2ETest {
    @get:Rule(order = 0) val clearStateRule = ClearBrowserStateRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun browserMenuOpensOfflineFormAndSpeechCatalog() {
        val chooseFileLabel = e2eString(R.string.dub_choose_file)
        val offlineLabel = e2eString(R.string.tr_mode_offline)
        val catalogBtnLabel = e2eString(R.string.dub_model_catalog_btn)
        val translationScreenTitle = e2eString(R.string.screen_translation_settings)
        val speechTabLabel = e2eString(R.string.tr_tab_speech)
        compose.waitForBrowserReady()
        compose.openBrowserMenu()
        compose.onNodeWithTag(MBrowserTestTags.MENU_TRANSLATE_TILE, useUnmergedTree = true).performClick()
        compose.waitForText(chooseFileLabel)
        compose.onNodeWithText(offlineLabel).assertExists()
        compose.onNodeWithText(catalogBtnLabel).performScrollTo().performClick()
        compose.waitForText(translationScreenTitle)
        val catalog = compose.onNode(hasScrollToIndexAction())
        catalog.performScrollToNode(hasText(speechTabLabel))
        compose.onNodeWithText(speechTabLabel).performScrollTo().performClick()
        catalog.performScrollToNode(hasText("SenseVoice · INT8"))
        compose.onNodeWithText("SenseVoice · INT8").assertIsDisplayed()
    }

    @Test
    fun selectedPageAudioReachesDubbingAndReturnsToGecko() {
        compose.waitForBrowserReady()
        val vm = compose.runOnIdle { ViewModelProvider(compose.activity)[MBrowserViewModel::class.java] }
        LocalLoopbackTestServer(SpeechFixture.tone(320, 32000)).use { site ->
            compose.runOnIdle { vm.tabs.navigateToInput("${site.baseUrl}/dubbing") }
            compose.waitUntil(20_000) { vm.uiState.value.activeTab.title == "Ready to dub" }
            val tab = vm.uiState.value.activeTabId
            val session = WebDubbing(vm.geckoEngine, tab, null)
            var sent = false
            runBlocking {
                withTimeout(30_000) {
                    SpeechFixture.process(compose.activity) { processor ->
                        val readyLabel = e2eString(R.string.dub_translation_ready)
                        session.play(processor) { status ->
                            if (status == readyLabel) {
                                sent = true
                                tapPage()
                            }
                        }
                    }
                }
            }
            assertTrue(sent)
            compose.waitUntil(5_000) { vm.uiState.value.activeTab.title == "Dubbing active" }
        }
    }

    private fun tapPage() {
        val root = compose.activity.window.decorView
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root.width / 2f, root.height / 2f, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                InstrumentationRegistry.getInstrumentation().sendPointerSync(e)
            } finally {
                e.recycle()
            }
        }
    }
}
