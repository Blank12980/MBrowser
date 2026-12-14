package app.mbrowser.viewmodel

import app.mbrowser.data.MemorySnapshot
import app.mbrowser.engine.shouldClearLiveImageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryMaintenanceCoordinatorTest {
    @Test
    fun evaluateMemoryPressureThresholdsTriggersOnAppPssAndAggressivePss() {
        val calm = MemorySnapshot(
            systemTotalBytes = 4_000_000_000L,
            systemAvailableBytes = 2_000_000_000L,
            engineBytes = 100_000_000L,
            appBytes = 200_000_000L,
        )
        assertEquals(false to false, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(calm))

        val softAppTrim = calm.copy(appBytes = 460L * 1024L * 1024L)
        assertEquals(true to false, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(softAppTrim))

        val aggressiveAppTrim = calm.copy(appBytes = 660L * 1024L * 1024L)
        assertEquals(true to true, MemoryMaintenanceCoordinator.evaluateMemoryPressureThresholds(aggressiveAppTrim))
    }

    @Test
    fun shouldClearLiveImageCachePreservesForegroundPagesUnlessAggressiveOrBackgrounded() {
        assertFalse(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = false,
                appInForeground = true,
                hasActiveForegroundLoad = false,
            ),
        )
        assertFalse(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = true,
                hasActiveForegroundLoad = true,
            ),
        )
        assertTrue(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = false,
                appInForeground = false,
                hasActiveForegroundLoad = false,
            ),
        )
        assertTrue(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = true,
                hasActiveForegroundLoad = false,
            ),
        )
    }
}
