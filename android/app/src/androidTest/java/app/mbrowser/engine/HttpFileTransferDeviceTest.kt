package app.mbrowser.engine

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SmallTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

class HttpFileTransferDeviceTest {
    @SmallTest
    @Test
    fun androidHttpStackCombinesValidatedSegments() = runBlocking {
        val segmentSize = 64 * 1024
        val payload = ByteArray(segmentSize * 2) { (it % 251).toByte() }
        val tag = "\"device-fixture\""
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(target.cacheDir, "range-test-${UUID.randomUUID()}.bin")

        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val worker = thread(isDaemon = true) {
                repeat(3) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val headers = generateSequence { reader.readLine() }.takeWhile(String::isNotBlank).toList()
                        val range = headers.first { it.startsWith("Range:", ignoreCase = true) }.substringAfter('=')
                        val start = range.substringBefore('-').toInt()
                        val end = range.substringAfter('-').toInt()
                        val body = payload.copyOfRange(start, end + 1)
                        val checked = range == "0-0" ||
                            headers.any { it.equals("If-Range: $tag", ignoreCase = true) }
                        val status = if (checked) "206 Partial Content" else "412 Precondition Failed"
                        val response = "HTTP/1.1 $status\r\nConnection: close\r\nETag: $tag\r\n" +
                            "Content-Range: bytes $start-$end/${payload.size}\r\nContent-Length: ${body.size}\r\n\r\n"
                        with(socket.getOutputStream()) {
                            write(response.toByteArray(Charsets.US_ASCII))
                            write(body)
                        }
                    }
                }
            }
            try {
                val result = HttpFileTransfer(segmentBytes = segmentSize.toLong())
                    .download("http://127.0.0.1:${server.localPort}/model", file, expectedBytes = payload.size.toLong())
                assertEquals(payload.size.toLong(), result.bytes)
                assertArrayEquals(payload, file.readBytes())
            } finally {
                server.close()
                worker.join(1_000)
                file.delete()
                File(file.path + ".mbrowser-part").delete()
                File(file.path + ".mbrowser-part.ranges").delete()
            }
        }
    }
}
