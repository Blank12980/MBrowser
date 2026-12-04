package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferRateTest {
    @Test
    fun exactWindowUsesElapsedTimeAndInterpolatesAtTheBoundary() {
        val rate = TransferRate()
        assertEquals(0L, rate.update(0, 200_000))
        assertEquals(1_000L, rate.update(3_000, 203_000))
        assertEquals(550L, rate.update(12_000, 207_500))
        assertEquals(0L, rate.update(22_000, 207_500))
    }

    @Test
    fun remainingTimeFollowsTheLastTenSecondsAfterASlowdown() {
        val rate = TransferRate()
        assertEquals(0L, rate.update(0, 0))
        assertEquals(10_000L, rate.update(10_000, 100_000))
        // Nothing arrived during the last five seconds of the window: 50 000 bytes in 10 s.
        val speed = rate.update(15_000, 100_000)
        assertEquals(5_000L, speed)
        assertEquals(20L, estimateTransferSeconds(100_000, speed))
        assertEquals(1_000L, rate.update(25_000, 110_000))
    }

    @Test
    fun savedBytesAndRestartDoNotInflateTheEstimate() {
        val rate = TransferRate()
        assertEquals(0L, rate.update(1_000, 40_000))
        assertEquals(2_000L, rate.update(2_000, 42_000))
        assertEquals(0L, rate.update(3_000, 0))
        assertEquals(1_000L, rate.update(4_000, 1_000))
        assertEquals(3L, estimateTransferSeconds(2_001, 1_000))
        assertNull(estimateTransferSeconds(2_001, 0))
        assertNull(estimateTransferSeconds(0, 1_000))
    }
}
