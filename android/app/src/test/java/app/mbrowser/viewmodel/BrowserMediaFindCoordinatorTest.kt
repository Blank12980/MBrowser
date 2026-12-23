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
        val clearedTabs = mutableListOf<String>()
        var clearedCount = 0
        var exitedFullscreenTab: String? = null
        var lastPipMode: Boolean? = null
        val pendingCallbacks = mutableListOf<Triple<String, String, (FindMatchResult?) -> Unit>>()

        override fun findInPage(
            tabId: String,
            query: String,
            flags: Int,
            onResult: (FindMatchResult?) -> Unit,
        ) {
            lastTabId = tabId
            lastQuery = query
            lastFlags = flags
            pendingCallbacks += Triple(tabId, query, onResult)
        }

        override fun clearFindInPage(tabId: String) {
            clearedTabs += tabId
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

    @Test
    fun bug082And083And084GuardStaleFindResponsesNullErrorsAndTabSwitchClear() {
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(BrowserTabState(id = "A", profileId = "p1"), BrowserTabState(id = "B", profileId = "p1")),
                activeTabId = "A",
            ),
        )
        val port = FakeFindPort()
        val coord = BrowserMediaFindCoordinator(state, port, MutableStateFlow(WebMediaState()))

        coord.openFindInPage()
        coord.updateFindQuery("initial")
        val cb1 = port.pendingCallbacks.last().third
        coord.updateFindQuery("more")
        val cb2 = port.pendingCallbacks.last().third

        // Newer completes first with 2, stale completes second with 9 -> must stay 2
        cb2(FindMatchResult(1, 2, true))
        cb1(FindMatchResult(1, 9, true))
        assertEquals(2, coord.findState.value.total)

        // BUG-083: null result clears stale count and sets failed=true
        coord.updateFindQuery("another")
        val cb3 = port.pendingCallbacks.last().third
        cb3(null)
        assertEquals(0, coord.findState.value.total)
        assertFalse(coord.findState.value.found)
        assertTrue(coord.findState.value.failed)

        // BUG-084: switching activeTabId before closeFindInPage still clears A, never B
        state.update { it.copy(activeTabId = "B") }
        coord.closeFindInPage()
        assertEquals("A", port.clearedTabs.last())
    }

    @Test
    fun bug088And089And090IsolatePipFullscreenTabsAndRejectAudioOnlyPip() {
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(BrowserTabState(id = "A", profileId = "p1"), BrowserTabState(id = "B", profileId = "p1")),
                activeTabId = "A",
            ),
        )
        val media = MutableStateFlow(WebMediaState(tabId = "A", active = true, playing = true, isVideo = true, videoWidth = 1280, videoHeight = 720))
        val coord = BrowserMediaFindCoordinator(state, FakeFindPort(), media)

        // BUG-088: inline video PiP enter/exit must restore isFullscreen = false
        assertTrue(coord.canEnterPipNow())
        assertFalse(coord.fullscreenState.value.isFullscreen)
        coord.setPictureInPictureMode(true)
        assertTrue(coord.fullscreenState.value.inPip)
        assertFalse(coord.fullscreenState.value.isFullscreen)
        coord.setPictureInPictureMode(false)
        assertFalse(coord.fullscreenState.value.inPip)
        assertFalse(coord.fullscreenState.value.isFullscreen)

        // BUG-089: delayed fullscreen exit from A does not wipe B
        coord.onFullscreenChanged("A", fullScreen = true, videoWidth = 1280, videoHeight = 720)
        state.update { it.copy(activeTabId = "B") }
        coord.onActiveTabChanged("B")
        assertFalse(coord.canEnterPipNow())
        coord.onFullscreenChanged("B", fullScreen = true, videoWidth = 800, videoHeight = 500)
        coord.onFullscreenChanged("A", fullScreen = false)
        assertTrue(coord.fullscreenState.value.isFullscreen)
        assertEquals("B", coord.fullscreenState.value.tabId)
        assertEquals(800L, coord.fullscreenState.value.videoWidth)

        // BUG-090: audio-only fullscreen must NOT allow video PiP
        coord.onFullscreenChanged("B", fullScreen = false)
        media.value = WebMediaState(tabId = "B", active = true, playing = true, isVideo = false, videoWidth = 0L, videoHeight = 0L)
        coord.onFullscreenChanged("B", fullScreen = true, videoWidth = 0L, videoHeight = 0L)
        assertFalse(coord.canEnterPipNow())
    }
}
