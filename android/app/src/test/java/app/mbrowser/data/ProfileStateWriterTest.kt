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

    private fun awaitCount(list: List<*>, expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (list.size < expected && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(expected, list.size)
    }

    @Test
    fun skipsAnUnchangedSnapshotButAlwaysWritesOnFlush() {
        val written = CopyOnWriteArrayList<String>()
        val writer = ProfileStateWriter { profile, snapshot -> written.add("$profile:${snapshot.activeTabId}") }
        try {
            writer.enqueue("personal", PersistedProfileState(activeTabId = "a"))
            awaitCount(written, 1)

            // Тот же снимок для личного профиля пропускается, а запись другого профиля после него доказывает,
            // что очередь уже обработала пропущенный снимок.
            writer.enqueue("personal", PersistedProfileState(activeTabId = "a"))
            writer.enqueue("work", PersistedProfileState(activeTabId = "w"))
            awaitCount(written, 2)
            assertEquals(listOf("personal:a", "work:w"), written)

            // Уход в фон обязан записать снимок даже без изменений.
            writer.flushNow("personal", PersistedProfileState(activeTabId = "a"))
            awaitCount(written, 3)
            assertEquals("personal:a", written.last())

            writer.enqueue("personal", PersistedProfileState(activeTabId = "b"))
            awaitCount(written, 4)
            assertEquals("personal:b", written.last())
        } finally {
            writer.close()
        }
    }

    @Test
    fun aFailedWriteDoesNotStallTheQueueAndIsRetriedForTheSameSnapshot() {
        val failFirst = java.util.concurrent.atomic.AtomicBoolean(true)
        val written = CopyOnWriteArrayList<String>()
        val writer = ProfileStateWriter { profile, snapshot ->
            if (failFirst.getAndSet(false)) throw IllegalStateException("диск заполнен")
            written.add("$profile:${snapshot.activeTabId}")
        }
        try {
            writer.enqueue("personal", PersistedProfileState(activeTabId = "a"))
            writer.enqueue("work", PersistedProfileState(activeTabId = "w"))
            awaitCount(written, 1)
            assertEquals("work:w", written.single())

            // Неудачный снимок не считается записанным, поэтому такой же снимок уходит повторно.
            writer.enqueue("personal", PersistedProfileState(activeTabId = "a"))
            awaitCount(written, 2)
            assertEquals("personal:a", written.last())
        } finally {
            writer.close()
        }
    }
}
