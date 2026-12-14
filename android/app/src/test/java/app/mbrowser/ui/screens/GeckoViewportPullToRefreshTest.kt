package app.mbrowser.ui.screens

import android.view.MotionEvent
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeckoViewportPullToRefreshTest {

    private class Harness(
        var enabled: Boolean = true,
        var atTop: Boolean = true,
        var settledAtTop: Boolean = true,
    ) {
        var refreshCount = 0
        val progress = mutableListOf<Float>()
        val helper = GeckoViewportTouchHelper(
            touchSlop = 8f,
            density = 1f,
            onScrollChanged = { {} },
            onMultiTapChanged = { {} },
            sensitivityProvider = { ChromeScrollSensitivity.MEDIUM },
            revealModeProvider = { ChromeRevealMode.MANUAL_ONLY },
            coveredProvider = { false },
            isAtTopProvider = { atTop },
            isSettledAtTopProvider = { settledAtTop },
            pullEnabledProvider = { enabled },
            onPullProgress = { { p -> progress += p } },
            onPullRefresh = { { refreshCount++ } },
        )

        fun send(action: Int, y: Float, time: Long, x: Float = 100f) {
            val event = MotionEvent.obtain(0L, time, action, x, y, 0)
            try {
                helper.onTouch(event)
            } finally {
                event.recycle()
            }
        }

        /** Drags straight down by [distance] px over [durationMs] and releases. */
        fun pull(distance: Float, durationMs: Long, startY: Float = 200f) {
            send(MotionEvent.ACTION_DOWN, startY, 0L)
            val steps = 10
            for (i in 1..steps) {
                send(MotionEvent.ACTION_MOVE, startY + distance * i / steps, durationMs * i / steps)
            }
            send(MotionEvent.ACTION_UP, startY + distance, durationMs)
        }
    }

    @Test
    fun slowPullFromTopRefreshesWhenEnabled() {
        val h = Harness()
        h.pull(distance = 200f, durationMs = 700L)
        assertEquals(1, h.refreshCount)
        assertEquals("indicator must be cleared on release", 0f, h.progress.last(), 0f)
    }

    @Test
    fun disabledByDefaultSettingNeverRefreshes() {
        val h = Harness(enabled = false)
        h.pull(distance = 400f, durationMs = 900L)
        assertEquals(0, h.refreshCount)
        assertTrue(h.progress.none { it > 0f })
    }

    @Test
    fun fastFlickToTopDoesNotRefresh() {
        val h = Harness()
        h.pull(distance = 400f, durationMs = 120L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun gestureStartedMidPageDoesNotRefreshEvenIfPageReachesTop() {
        val h = Harness(atTop = false, settledAtTop = false)
        h.send(MotionEvent.ACTION_DOWN, 200f, 0L)
        h.atTop = true
        h.settledAtTop = true
        for (i in 1..10) h.send(MotionEvent.ACTION_MOVE, 200f + 40f * i, 70L * i)
        h.send(MotionEvent.ACTION_UP, 600f, 700L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun pageStillSettlingAtTopDoesNotArmPull() {
        val h = Harness(atTop = true, settledAtTop = false)
        h.pull(distance = 200f, durationMs = 700L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun leavingTopDuringGestureCancelsPull() {
        val h = Harness()
        h.send(MotionEvent.ACTION_DOWN, 200f, 0L)
        h.send(MotionEvent.ACTION_MOVE, 260f, 100L)
        h.atTop = false
        h.send(MotionEvent.ACTION_MOVE, 330f, 200L)
        h.atTop = true
        for (i in 1..5) h.send(MotionEvent.ACTION_MOVE, 330f + 30f * i, 200L + 100L * i)
        h.send(MotionEvent.ACTION_UP, 480f, 800L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun shortPullBelowThresholdDoesNotRefresh() {
        val h = Harness()
        h.pull(distance = 60f, durationMs = 600L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun pullThenReverseUpwardCancelsRefresh() {
        val h = Harness()
        h.send(MotionEvent.ACTION_DOWN, 200f, 0L)
        for (i in 1..5) h.send(MotionEvent.ACTION_MOVE, 200f + 40f * i, 100L * i)
        for (i in 1..5) h.send(MotionEvent.ACTION_MOVE, 400f - 50f * i, 500L + 100L * i)
        h.send(MotionEvent.ACTION_UP, 150f, 1100L)
        assertEquals(0, h.refreshCount)
    }

    @Test
    fun multiTouchCancelsPull() {
        val h = Harness()
        h.send(MotionEvent.ACTION_DOWN, 200f, 0L)
        h.send(MotionEvent.ACTION_MOVE, 320f, 300L)
        h.send(MotionEvent.ACTION_POINTER_DOWN, 320f, 350L)
        h.send(MotionEvent.ACTION_MOVE, 420f, 600L)
        h.send(MotionEvent.ACTION_UP, 420f, 700L)
        assertEquals(0, h.refreshCount)
    }
}
