package app.mbrowser.engine

import app.mbrowser.data.DownloadTaskEntry
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadManagerEngineTest {

    @Before
    fun setMainDispatcher() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun cancelAndJoinScope(scope: CoroutineScope) {
        runBlocking {
            withTimeout(TEARDOWN_TIMEOUT_MS) {
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }

    @Test
    fun directStreamRejectsTruncatedAndExcessPayloadAndCommitsExactOrUnknownLength() {
        val dir = Files.createTempDirectory("dl-eof-test").toFile()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val updates = CopyOnWriteArrayList<DownloadTaskEntry>()
            val doneLatch = CountDownLatch(1)
            val engine = DownloadManagerEngine(ioScope, dir, { entry ->
                updates += entry
                if (entry.completed || entry.failedMessage != null) doneLatch.countDown()
            })

            // BUG-069: truncated 4/8 fails and does not publish targetFile
            val truncOut = File(dir, "trunc.bin")
            engine.saveDirectStream(
                DownloadTaskEntry(
                    id = "d-trunc",
                    filename = "trunc.bin",
                    sourceUrl = "https://example.org/trunc.bin",
                    localPath = truncOut.absolutePath,
                    resumable = true,
                ),
                ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)),
                expectedBytes = 8L,
            )
            assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
            val truncFail = updates.last()
            assertFalse(truncFail.completed)
            assertNotNull(truncFail.failedMessage)
            assertFalse(truncOut.exists())
            assertEquals(4L, truncFail.downloadedBytes)
            assertFalse(truncFail.resumable)

            // Unknown expectedBytes (-1L) commits normally
            val unkLatch = CountDownLatch(1)
            val unkUpdates = CopyOnWriteArrayList<DownloadTaskEntry>()
            val engine2 = DownloadManagerEngine(ioScope, dir, { entry ->
                unkUpdates += entry
                if (entry.completed || entry.failedMessage != null) unkLatch.countDown()
            })
            val unkOut = File(dir, "unknown.bin")
            engine2.saveDirectStream(
                DownloadTaskEntry(
                    id = "d-unk",
                    filename = "unknown.bin",
                    sourceUrl = "https://example.org/unknown.bin",
                    localPath = unkOut.absolutePath,
                ),
                ByteArrayInputStream(byteArrayOf(5, 6, 7, 8)),
                expectedBytes = -1L,
            )
            assertTrue(unkLatch.await(5, TimeUnit.SECONDS))
            assertTrue(unkUpdates.last().completed)
            assertEquals(4L, unkOut.length())
            assertEquals(4L, unkUpdates.last().totalBytes)
        } finally {
            cancelAndJoinScope(ioScope)
            DownloadRuntimeRegistry.activeEngine = null
            DownloadRuntimeRegistry.remove("d-trunc")
            DownloadRuntimeRegistry.remove("d-unk")
            dir.deleteRecursively()
        }
    }

    @Test
    fun directStreamUpdatesRegistryAndPreservesProgressOnFailureAndHandlesPauseAll() {
        val dir = Files.createTempDirectory("dl-reg-test").toFile()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val errLatch = CountDownLatch(1)
        val blockSecondRead = CountDownLatch(1)
        try {
            // BUG-070: mid-stream IOException preserves 4/8 bytes and resumable=false
            val errUpdates = CopyOnWriteArrayList<DownloadTaskEntry>()
            val errEngine = DownloadManagerEngine(ioScope, dir, { entry ->
                errUpdates += entry
                if (entry.failedMessage != null) errLatch.countDown()
            })
            val partialThenFail = object : InputStream() {
                private var reads = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads++
                    if (reads == 1) {
                        byteArrayOf(1, 2, 3, 4).copyInto(b, off)
                        return 4
                    }
                    throw IOException("stream broken")
                }
            }
            errEngine.saveDirectStream(
                DownloadTaskEntry(
                    id = "d-err",
                    filename = "err.bin",
                    sourceUrl = "https://example.org/err.bin",
                    localPath = File(dir, "err.bin").absolutePath,
                ),
                partialThenFail,
                expectedBytes = 8L,
            )
            assertTrue(errLatch.await(5, TimeUnit.SECONDS))
            val failed = errUpdates.last()
            assertEquals(4L, failed.downloadedBytes)
            assertEquals(8L, failed.totalBytes)
            assertFalse(failed.resumable)
            assertEquals(0L, failed.speedBytesPerSec)

            // BUG-071: service registry receives live progress and pauseAllActive stops cleanly
            val midRead = CountDownLatch(1)
            val pauseLatch = CountDownLatch(1)
            val regUpdates = CopyOnWriteArrayList<DownloadTaskEntry>()
            val regEngine = DownloadManagerEngine(ioScope, dir, { entry ->
                regUpdates += entry
                if (entry.failedMessage != null) pauseLatch.countDown()
            })
            val pausedStream = object : InputStream() {
                private var reads = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads++
                    if (reads == 1) {
                        byteArrayOf(1, 2, 3, 4).copyInto(b, off)
                        return 4
                    }
                    midRead.countDown()
                    blockSecondRead.await(5, TimeUnit.SECONDS)
                    return -1
                }
            }
            regEngine.saveDirectStream(
                DownloadTaskEntry(
                    id = "d-reg",
                    filename = "reg.bin",
                    sourceUrl = "https://example.org/reg.bin",
                    localPath = File(dir, "reg.bin").absolutePath,
                ),
                pausedStream,
                expectedBytes = 8L,
            )
            assertTrue(midRead.await(5, TimeUnit.SECONDS))
            val regEntry = DownloadRuntimeRegistry.activeDownloads.value["d-reg"]
            assertNotNull(regEntry)
            assertEquals(4L, regEntry!!.downloadedBytes)
            assertFalse(regEntry.resumable)

            DownloadRuntimeRegistry.pauseAllActive()
            blockSecondRead.countDown()
            assertTrue(pauseLatch.await(5, TimeUnit.SECONDS))
            val stopped = regUpdates.last()
            assertFalse(stopped.resumable)
            assertTrue(stopped.paused)
            assertNotNull(stopped.failedMessage)
        } finally {
            blockSecondRead.countDown()
            cancelAndJoinScope(ioScope)
            DownloadRuntimeRegistry.activeEngine = null
            DownloadRuntimeRegistry.remove("d-err")
            DownloadRuntimeRegistry.remove("d-reg")
            dir.deleteRecursively()
        }
    }

    @Test
    fun preStartCancelClosesDirectStreamAndPauseAllTerminatesNonResumableHttp() {
        val dir = Files.createTempDirectory("dl-cancel-test").toFile()
        try {
            // BUG-072: cancel before coroutine starts closes InputStream once
            val dispatcher = StandardTestDispatcher()
            Dispatchers.setMain(dispatcher)
            val scope = CoroutineScope(dispatcher)
            val closedCount = AtomicInteger(0)
            val closedLatch = CountDownLatch(1)
            val trackedStream = object : InputStream() {
                override fun read(): Int = -1
                override fun close() {
                    closedCount.incrementAndGet()
                    closedLatch.countDown()
                }
            }
            val engine = DownloadManagerEngine(scope, dir, {})
            engine.saveDirectStream(
                DownloadTaskEntry(
                    id = "d-pre",
                    filename = "pre.bin",
                    sourceUrl = "https://example.org/pre.bin",
                    localPath = File(dir, "pre.bin").absolutePath,
                ),
                trackedStream,
                expectedBytes = 4L,
            )
            engine.cancel("d-pre")
            dispatcher.scheduler.advanceUntilIdle()
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, closedCount.get())
            scope.cancel()
            Dispatchers.setMain(Dispatchers.Unconfined)

            // BUG-081: non-resumable HTTP 200 transfer publishes terminal failure on pauseAllActive
            val firstChunkSent = CountDownLatch(1)
            val allowFinish = CountDownLatch(1)
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/stream") { ex ->
                ex.responseHeaders.add("Content-Length", "8")
                ex.sendResponseHeaders(200, 8L)
                ex.responseBody.use { out ->
                    out.write(byteArrayOf(1, 2, 3, 4))
                    out.flush()
                    firstChunkSent.countDown()
                    allowFinish.await(5, TimeUnit.SECONDS)
                }
                ex.close()
            }
            server.start()
            val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val uiEvents = CopyOnWriteArrayList<DownloadTaskEntry>()
            val stopped = AtomicBoolean(false)
            val stoppedLatch = CountDownLatch(1)
            val httpEngine = DownloadManagerEngine(ioScope, dir, { entry ->
                uiEvents += entry
                if (entry.paused && entry.failedMessage != null) {
                    stopped.set(true)
                    stoppedLatch.countDown()
                }
            })
            try {
                httpEngine.startOrResume(
                    DownloadTaskEntry(
                        id = "d-http200",
                        filename = "http200.bin",
                        sourceUrl = "http://127.0.0.1:${server.address.port}/stream",
                        localPath = File(dir, "http200.bin").absolutePath,
                    ),
                )
                assertTrue(firstChunkSent.await(5, TimeUnit.SECONDS))
                runBlocking {
                    withTimeout(5_000L) {
                        DownloadRuntimeRegistry.activeDownloads.first { map ->
                            map["d-http200"]?.let { it.downloadedBytes >= 4L && !it.resumable } == true
                        }
                    }
                }
                DownloadRuntimeRegistry.pauseAllActive()
                assertTrue(stoppedLatch.await(5, TimeUnit.SECONDS))
                assertTrue(stopped.get())
                assertFalse(uiEvents.last().resumable)
                assertNotNull(uiEvents.last().failedMessage)
            } finally {
                allowFinish.countDown()
                server.stop(0)
                cancelAndJoinScope(ioScope)
                DownloadRuntimeRegistry.activeEngine = null
                DownloadRuntimeRegistry.remove("d-http200")
            }
        } finally {
            DownloadRuntimeRegistry.remove("d-pre")
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val TEARDOWN_TIMEOUT_MS = 5_000L
    }
}
