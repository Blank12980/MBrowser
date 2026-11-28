package app.mbrowser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProfileStateWriterTest {
    @Test
    fun coalescesPendingWritesPerProfileAndDrainsWhenClosed() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val allWritten = CountDownLatch(3)
        val written = CopyOnWriteArrayList<Pair<String, String>>()
        val writer = ProfileStateWriter { profile, snapshot ->
            if (snapshot.activeTabId == "first") {
                firstStarted.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
            }
            written.add(profile to snapshot.activeTabId)
            allWritten.countDown()
        }
        try {
            writer.enqueue("personal", PersistedProfileState(activeTabId = "first"))
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            writer.enqueue("work", PersistedProfileState(activeTabId = "intermediate"))
            writer.enqueue("work", PersistedProfileState(activeTabId = "latest work"))
            writer.enqueue("personal", PersistedProfileState(activeTabId = "latest personal"))
            assertEquals("latest personal", writer.latest("personal")?.activeTabId)
        } finally {
            writer.close()
            releaseFirst.countDown()
        }
        assertTrue(allWritten.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("personal" to "first", "work" to "latest work", "personal" to "latest personal"), written)
    }
}
