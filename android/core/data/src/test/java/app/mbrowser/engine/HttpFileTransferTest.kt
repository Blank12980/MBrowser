package app.mbrowser.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class HttpFileTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val segment = 64 * 1024
    private val original = ByteArray(segment * 3) { (it % 251).toByte() }
    private val single = HttpFileTransfer.Options(maxConnections = 1)

    @Test
    fun simultaneousRangesProduceTheExactFile() = withServer {
        val overlap = CountDownLatch(2)
        handler = { exchange, range ->
            if (range != "bytes=0-0") {
                overlap.countDown()
                if (!overlap.await(5, TimeUnit.SECONDS)) {
                    exchange.respond(500)
                } else {
                    exchange.range(original, range)
                }
            } else {
                exchange.range(original, range)
            }
        }
        val destination = destination()
        val result = engine().download(url, destination, expectedBytes = original.size.toLong())
        assertTrue(result.resumable)
        assertEquals(0L, overlap.count)
        assertArrayEquals(original, destination.readBytes())
        assertEquals(3, requests.count { it.second == "\"v1\"" })
    }

    @Test
    fun resumeKeepsVerifiedSegmentsAndDiscardsAnOlderRepresentation() = withServer {
        val destination = destination()
        handler = { exchange, range ->
            if (range == "bytes=$segment-${segment * 2 - 1}") exchange.respond(500)
            else exchange.range(original, range)
        }
        assertTrue(runCatching { engine().download(url, destination, single) }.exceptionOrNull() is IOException)
        assertFalse(destination.exists())
        requests.clear()
        handler = { exchange, range -> exchange.range(original, range) }
        engine().download(url, destination, single)
        assertFalse(requests.any { it.first == "bytes=0-${segment - 1}" })
        assertArrayEquals(original, destination.readBytes())

        handler = { exchange, range ->
            if (range == "bytes=$segment-${segment * 2 - 1}") exchange.respond(500)
            else exchange.range(original, range)
        }
        assertTrue(runCatching { engine().download(url, destination, single) }.isFailure)
        val changed = original.map { (it.toInt() xor 0x55).toByte() }.toByteArray()
        requests.clear()
        handler = { exchange, range -> exchange.range(changed, range, "\"v2\"") }
        engine().download(url, destination, single)
        assertTrue(requests.any { it.first == "bytes=0-${segment - 1}" && it.second == "\"v2\"" })
        assertArrayEquals(changed, destination.readBytes())
    }

    @Test
    fun resumeStartsAtTheSavedByteInsideAnInterruptedSegment() = withServer {
        val split = segment / 2
        val destination = destination()
        handler = { exchange, range ->
            when (range) {
                "bytes=0-${segment - 1}" -> {
                    exchange.responseHeaders.set("Connection", "close")
                    exchange.responseHeaders.set("ETag", "\"v1\"")
                    exchange.responseHeaders.set("Content-Range", "bytes 0-${segment - 1}/${original.size}")
                    exchange.sendResponseHeaders(206, segment.toLong())
                    exchange.responseBody.write(original, 0, split)
                }
                "bytes=0-0" -> exchange.range(original, range)
                else -> exchange.respond(500)
            }
        }
        assertTrue(runCatching { engine().download(url, destination, single) }.exceptionOrNull() is IOException)
        assertFalse(destination.exists())
        requests.clear()
        handler = { exchange, range -> exchange.range(original, range) }

        val checkpoints = mutableListOf<HttpFileTransfer.Progress>()
        engine().download(url, destination, single, onProgress = checkpoints::add)
        assertEquals(split.toLong(), checkpoints.first().bytes)
        assertEquals("bytes=$split-${segment - 1}", requests[1].first)
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun usesFullResponseWhenServerIgnoresRangesOrSendsAWrongRange() = withServer {
        val destination = destination()
        handler = { exchange, _ -> exchange.respond(200, original) }
        assertFalse(engine().download(url, destination).resumable)
        assertEquals(1, requests.size)
        assertArrayEquals(original, destination.readBytes())

        requests.clear()
        handler = { exchange, range ->
            when (range) {
                null -> exchange.respond(200, original)
                "bytes=0-0" -> exchange.range(original, range)
                else -> {
                    exchange.responseHeaders.set("Content-Range", "bytes 1-1/${original.size}")
                    exchange.respond(206, byteArrayOf(original[1]))
                }
            }
        }
        assertFalse(engine().download(url, destination).resumable)
        assertTrue(requests.any { it.first == null })
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun unmeteredOnlyStopsBeforeMakingARequest() = withServer {
        val destination = destination()
        val transfer = HttpFileTransfer(metered = { true })
        val error = runCatching {
            transfer.download(url, destination, HttpFileTransfer.Options(unmeteredOnly = true))
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(requests.isEmpty())
        assertFalse(destination.exists())
    }

    @Test
    fun retriesRateLimitedRangesAfterRetryAfter() = withServer {
        val limited = AtomicBoolean(false)
        handler = { exchange, range ->
            if (range != "bytes=0-0" && limited.compareAndSet(false, true)) {
                exchange.responseHeaders.set("Retry-After", "1")
                exchange.respond(429)
            } else {
                exchange.range(original, range)
            }
        }
        val destination = destination()
        val start = System.nanoTime()
        engine().download(url, destination, single)
        assertTrue(limited.get())
        assertTrue(System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(1))
        assertArrayEquals(original, destination.readBytes())
    }

    @Test
    fun knownLengthPreventsPublishingATruncatedModel() = withServer {
        handler = { exchange, _ -> exchange.respond(200, original.copyOf(50)) }
        val destination = destination()
        assertTrue(runCatching { engine().download(url, destination, expectedBytes = original.size.toLong()) }.isFailure)
        assertFalse(destination.exists())
    }

    @Test
    fun redirectedDownloadChecksTheNewRouteBeforeOpeningASecondConnection() = withServer {
        handler = { exchange, _ ->
            exchange.responseHeaders.set("Location", "/protected")
            exchange.respond(302)
        }
        val options = single.copy(checkDestination = { target ->
            if (target.endsWith("/protected")) throw IOException("blocked")
        })
        val output = destination()
        val result = runCatching { engine().download(url, output, options) }
        assertEquals("blocked", result.exceptionOrNull()?.message)
        assertEquals(1, requests.size)
        assertFalse(output.exists())
    }

    @Test
    fun obtainsAFreshRedirectForEachRange() = withServer {
        handler = { exchange, range ->
            if (exchange.requestURI.path == "/model" && range != null) {
                exchange.responseHeaders.set("Location", "/storage?range=$range")
                exchange.respond(302)
            } else if (exchange.requestURI.rawQuery == "range=$range") {
                exchange.range(original, range)
            } else {
                exchange.respond(403)
            }
        }
        val destination = destination()
        engine().download(url, destination)
        assertArrayEquals(original, destination.readBytes())
    }

    private fun engine() = HttpFileTransfer(segmentBytes = segment.toLong())
    private fun destination() = File(folder.newFolder(), "model.bin")

    private fun withServer(test: suspend TestServer.() -> Unit) {
        TestServer().use { server -> runBlocking { server.test() } }
    }

    private class TestServer : AutoCloseable {
        private val executor = Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/model"
        val requests: MutableList<Pair<String?, String?>> = Collections.synchronizedList(mutableListOf())
        @Volatile var handler: (HttpExchange, String?) -> Unit = { exchange, _ -> exchange.respond(500) }

        init {
            server.executor = executor
            server.createContext("/") { exchange ->
                exchange.use {
                    val range = it.requestHeaders.getFirst("Range")
                    requests += range to it.requestHeaders.getFirst("If-Range")
                    handler(it, range)
                }
            }
            server.start()
        }

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }

        fun HttpExchange.respond(code: Int, bytes: ByteArray = byteArrayOf()) {
            sendResponseHeaders(code, if (bytes.isEmpty()) -1L else bytes.size.toLong())
            if (bytes.isNotEmpty()) responseBody.write(bytes)
        }

        fun HttpExchange.range(bytes: ByteArray, header: String?, tag: String = "\"v1\"") {
            val values = checkNotNull(header).removePrefix("bytes=").split('-')
            val start = values[0].toInt()
            val end = values[1].toInt()
            responseHeaders.set("Content-Range", "bytes $start-$end/${bytes.size}")
            responseHeaders.set("ETag", tag)
            respond(206, bytes.copyOfRange(start, end + 1))
        }
    }
}
