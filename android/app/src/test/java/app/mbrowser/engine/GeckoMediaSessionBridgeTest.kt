package app.mbrowser.engine

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class GeckoMediaSessionBridgeTest {

    private class FakeMediaSession(session: GeckoSession) : MediaSession(session) {
        var playCalls = 0
        var pauseCalls = 0
        var stopCalls = 0
        override fun play() { playCalls++ }
        override fun pause() { pauseCalls++ }
        override fun stop() { stopCalls++ }
    }

    private class FakeMetadata(
        title: String,
        artist: String = "",
        album: String = "",
    ) : MediaSession.Metadata(title, artist, album, null)

    private class FakePositionState(
        duration: Double,
        position: Double,
        playbackRate: Double = 1.0,
    ) : MediaSession.PositionState(duration, position, playbackRate)

    @Before
    fun setUp() {
        WebMediaControlRegistry.serviceRunning = false
        WebMediaControlRegistry.latestState.value = WebMediaState()
        WebMediaControlRegistry.bridge = null
    }

    @After
    fun tearDown() {
        WebMediaControlRegistry.serviceRunning = false
        WebMediaControlRegistry.latestState.value = WebMediaState()
        WebMediaControlRegistry.bridge = null
    }

    @Test
    fun bug091And092And093And094IsolateTabsServiceStartsAndBackgroundPolicies() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = Shadows.shadowOf(app)
        val policyCalls = mutableListOf<Pair<String, Boolean>>()
        val bridge = GeckoMediaSessionBridge(app) { tabId, allow -> policyCalls += tabId to allow }

        val sessionA = GeckoSession()
        val sessionB = GeckoSession()
        val msA = FakeMediaSession(sessionA)
        val msB = FakeMediaSession(sessionB)
        val delA = bridge.buildDelegate("A", incognito = false, titleProvider = { "Tab A" }) { _, _, _ -> }
        val delB = bridge.buildDelegate("B", incognito = false, titleProvider = { "Tab B" }) { _, _, _ -> }

        // Start audio A, then video B with position & metadata
        delA.onActivated(sessionA, msA)
        delA.onPlay(sessionA, msA)
        val firstStart: Intent? = shadowApp.nextStartedService
        assertNotNull(firstStart)

        // BUG-093: while serviceRunning == true, position updates must NOT call startForegroundService again
        WebMediaControlRegistry.serviceRunning = true
        delA.onPositionState(sessionA, msA, FakePositionState(duration = 60.0, position = 12.0))
        assertNull(shadowApp.nextStartedService)

        delB.onActivated(sessionB, msB)
        delB.onMetadata(sessionB, msB, FakeMetadata("track B"))
        delB.onPlay(sessionB, msB)
        delB.onPositionState(sessionB, msB, FakePositionState(duration = 120.0, position = 5.0))
        delB.onFullscreen(
            sessionB,
            msB,
            true,
            MediaSession.ElementMetadata(null, 120.0, 1280L, 720L, 1, 1),
        )

        // BUG-091: late metadata from A must NOT steal pause() target from B
        delA.onMetadata(sessionA, msA, FakeMetadata("track A"))
        assertEquals("track B", bridge.mediaState.value.title)
        bridge.pause()
        assertEquals(0, msA.pauseCalls)
        assertEquals(1, msB.pauseCalls)

        // BUG-092: resuming A must NOT inherit B's title, position, or video flag
        delB.onPause(sessionB, msB)
        delA.onPlay(sessionA, msA)
        val stateA = bridge.mediaState.value
        assertEquals("A", stateA.tabId)
        assertEquals("track A", stateA.title)
        assertEquals(12.0, stateA.positionSec, 0.01)
        assertEquals(60.0, stateA.durationSec, 0.01)
        assertFalse(stateA.isVideo)

        // BUG-094: deactivating non-active B must still update B's background media policy to false
        policyCalls.clear()
        delB.onDeactivated(sessionB, msB)
        assertFalse(bridge.isTabMediaActive("B"))
        assertTrue(bridge.isTabMediaActive("A"))
        assertTrue(policyCalls.contains("B" to false))
    }
}
