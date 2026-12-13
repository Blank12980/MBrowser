package app.mbrowser.engine.translation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

class PrioritySlotMultiplexerTest {

    @Test
    fun dispatchesHigherPriorityWaitersBeforeLowerPriorityWaiters() = runBlocking {
        val mux = PrioritySlotMultiplexer(maxSlots = 1)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val order = Collections.synchronizedList(mutableListOf<String>())

        val holder = async {
            mux.withSlot(StreamPriority.P2_SFX) {
                order.add("holder")
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }
        firstEntered.await()

        val lowWaiter = async {
            mux.withSlot(StreamPriority.P2_SFX) {
                order.add("low")
            }
        }
        delay(20L)
        val highWaiter = async {
            mux.withSlot(StreamPriority.P0_EXPRESS) {
                order.add("high")
            }
        }
        delay(20L)
        releaseFirst.complete(Unit)
        awaitAll(holder, lowWaiter, highWaiter)

        assertEquals(listOf("holder", "high", "low"), order)
    }
}
