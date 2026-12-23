package app.mbrowser.engine

import app.mbrowser.viewmodel.DUBBING_BLOCK_SIZE
import app.mbrowser.viewmodel.PageDataSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class LocalDubbingStreamServerTest {
    @Test
    fun rejectsUnauthorizedAndSupportsBinaryUploadCueAndLivePcm() = runBlocking {
        val server = LocalDubbingStreamServer()
        try {
            val base = server.baseUrl()
            val forbiddenConn = (URL("$base/cue?session=s1&id=c1").openConnection() as HttpURLConnection)
            assertEquals(403, forbiddenConn.responseCode)

            // Upload binary block
            val deferred = server.registerUpload("s1", "req-1")
            val payload = ByteArray(1024) { (it % 127).toByte() }
            val uploadConn = (URL("$base/upload?session=s1&req=req-1").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("X-MBrowser-Token", server.token)
                setFixedLengthStreamingMode(payload.size)
            }
            uploadConn.outputStream.use { it.write(payload) }
            assertEquals(200, uploadConn.responseCode)
            assertArrayEquals(payload, deferred.await())

            // Store & fetch synthesized cue
            val cuePcm = ByteArray(640) { (it % 79).toByte() }
            val cueId = server.putCue("s1", cuePcm)
            val cueConn = (URL("$base/cue?session=s1&id=$cueId").openConnection() as HttpURLConnection).apply {
                setRequestProperty("X-MBrowser-Token", server.token)
            }
            assertEquals(200, cueConn.responseCode)
            assertArrayEquals(cuePcm, cueConn.inputStream.readBytes())

            // Live PCM channel
            val channel = server.openLivePcmChannel("s1")
            val pcmPayload = byteArrayOf(1, 0, 2, 0, -1, 127)
            val liveConn = (URL("$base/live-pcm?session=s1&at=4500&rate=16000").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("X-MBrowser-Token", server.token)
                setFixedLengthStreamingMode(pcmPayload.size)
            }
            liveConn.outputStream.use { it.write(pcmPayload) }
            assertEquals(200, liveConn.responseCode)
            val win = channel.receive()
            assertEquals(4500L, win.startMs)
            assertEquals(16000, win.rate)
            assertEquals(3, win.samples.size)

            server.clearSession("s1")
            val goneConn = (URL("$base/cue?session=s1&id=$cueId").openConnection() as HttpURLConnection).apply {
                setRequestProperty("X-MBrowser-Token", server.token)
            }
            assertEquals(404, goneConn.responseCode)
        } finally {
            server.close()
        }
    }

    @Test
    fun pageDataSourcePrefetchesNextBlockOverBinaryLoopback(): Unit = runBlocking {
        val server = LocalDubbingStreamServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = server.baseUrl()
            val totalSize = DUBBING_BLOCK_SIZE + 512
            val requestedOffsets = mutableListOf<Long>()
            val secondBlockDone = CompletableDeferred<Unit>()
            val source = PageDataSource(scope.coroutineContext.job, "s2", server, scope) { reqId, offset, size ->
                synchronized(requestedOffsets) { requestedOffsets += offset }
                val blockBytes = minOf(size.toLong(), totalSize - offset).toInt()
                val body = ByteArray(blockBytes) { ((offset + it) % 97).toByte() }
                val conn = (URL("$base/upload?session=s2&req=$reqId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-MBrowser-Token", server.token)
                    setFixedLengthStreamingMode(body.size)
                }
                conn.outputStream.use { it.write(body) }
                assertEquals(200, conn.responseCode)
                if (offset == DUBBING_BLOCK_SIZE.toLong()) secondBlockDone.complete(Unit)
                JSONObject().put("total", totalSize).put("uploaded", true)
            }
            source.prepare()
            secondBlockDone.await()
            delay(50)
            val readBuf = ByteArray(256)
            val n = source.readAt(DUBBING_BLOCK_SIZE.toLong() + 10L, readBuf, 0, readBuf.size)
            assertEquals(256, n)
            assertEquals(((DUBBING_BLOCK_SIZE + 10L) % 97).toByte(), readBuf[0])
            assertTrue(requestedOffsets.contains(0L))
            assertTrue(requestedOffsets.contains(DUBBING_BLOCK_SIZE.toLong()))
            source.close()
        } finally {
            scope.cancel()
            server.close()
        }
    }

    @Test
    fun rejectsOversizedHeaderLineWith431() {
        val server = LocalDubbingStreamServer()
        try {
            val port = server.ensureStarted()
            val oversized = "x".repeat(9_000)
            val statusLine = java.net.Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3_000
                val payload = listOf(
                    "GET /cue?session=s1&id=c1 HTTP/1.1",
                    "X-Huge: $oversized",
                    "",
                    "",
                ).joinToString("\r\n")
                socket.getOutputStream().apply {
                    write(payload.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty()
            }
            assertTrue("Expected 431 for oversized header line, got: $statusLine", statusLine.contains(" 431 "))
        } finally {
            server.close()
        }
    }
}
