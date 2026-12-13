package app.mbrowser.viewmodel

import android.util.Rational
import app.mbrowser.data.BrowserTabState
import app.mbrowser.engine.WebMediaState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrowserMediaFindCoordinatorTest {
    private class FakeFindPort : FindEnginePort {
        var lastTabId: String = ""
        var lastQuery: String = ""
        var lastFlags: Int = -1
        var clearedCount = 0
        var exitedFullscreenTab: String? = null
        var lastPipMode: Boolean? = null

        override fun findInPage(
            tabId: String,
            query: String,
            flags: Int,
            onResult: (GeckoSession.FinderResult?) -> Unit,
        ) {
            lastTabId = tabId
            lastQuery = query
            lastFlags = flags
        }

        override fun clearFindInPage(tabId: String) {
            clearedCount++
        }

        override fun exitFullScreen(tabId: String) {
            exitedFullscreenTab = tabId
        }

        override fun setPipMode(inPip: Boolean) {
            lastPipMode = inPip
        }
    }

    @Test
    fun managesFindInPageStateFullscreenAndClampsPipAspectRatio() {
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(BrowserTabState(id = "t1", profileId = "p1")),
                activeTabId = "t1",
            ),
        )
        val port = FakeFindPort()
        val media = MutableStateFlow(WebMediaState())
        val coord = BrowserMediaFindCoordinator(state, port, media)

        coord.openFindInPage()
        assertTrue(coord.findState.value.visible)

        coord.updateFindQuery("kotlin")
        assertEquals("t1", port.lastTabId)
        assertEquals("kotlin", port.lastQuery)
        assertEquals(0, port.lastFlags)

        coord.toggleFindMatchCase()
        assertTrue((port.lastFlags and GeckoSession.FINDER_FIND_MATCH_CASE) != 0)

        coord.findPrevious()
        assertTrue((port.lastFlags and GeckoSession.FINDER_FIND_BACKWARDS) != 0)

        coord.closeFindInPage()
        assertFalse(coord.findState.value.visible)
        assertTrue(port.clearedCount >= 1)

        // Fullscreen + PiP checks
        assertFalse(coord.canEnterPipNow())
        coord.onFullscreenChanged("t1", fullScreen = true, videoWidth = 1920, videoHeight = 1080)
        assertTrue(coord.canEnterPipNow())

        coord.setPictureInPictureMode(true)
        assertEquals(true, port.lastPipMode)
        assertTrue(coord.fullscreenState.value.inPip)

        coord.exitFullScreen()
        assertEquals("t1", port.exitedFullscreenTab)
        assertFalse(coord.fullscreenState.value.isFullscreen)

        assertEquals(Rational(2390, 1000), BrowserMediaFindCoordinator.clampPipAspectRatio(5000, 500))
        assertEquals(Rational(420, 1000), BrowserMediaFindCoordinator.clampPipAspectRatio(100, 1000))
        assertEquals(Rational(16, 9), BrowserMediaFindCoordinator.clampPipAspectRatio(0, 0))
    }
}
