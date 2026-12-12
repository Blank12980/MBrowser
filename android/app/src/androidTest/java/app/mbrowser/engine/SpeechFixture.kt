package app.mbrowser.engine

import android.content.Context
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.sts.SpeechProcessor
import app.mbrowser.engine.sts.StsCloud
import app.mbrowser.engine.sts.StsMode
import app.mbrowser.engine.sts.StsOptions
import app.mbrowser.engine.translation.TranslationModelStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

internal object SpeechFixture {
    suspend fun process(context: Context, keepOriginal: Boolean = false, block: suspend (SpeechProcessor) -> Unit) {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 20_000
            val worker = FutureTask { reply(server) }
            val task = thread(isDaemon = true) { worker.run() }
            try {
                val url = "http://127.0.0.1:${server.localPort}/v1"
                val ep = TtsEndpointConfig("loopback", url, UUID.randomUUID().toString(), "test", "openai", audioFormat = "wav")
                val config = StsOptions(mode = StsMode.CLOUD, keepOriginal = keepOriginal)
                block(SpeechProcessor(TranslationModelStore(context), config, StsCloud(ep, ep, "")))
                worker.get(5, TimeUnit.SECONDS)
            } finally {
                server.close()
                task.join(1000)
            }
        }
    }

    private fun reply(server: ServerSocket) {
        repeat(2) { index ->
            server.accept().use { socket ->
                socket.soTimeout = 5000
                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotBlank() }.toList()
                val size = headers.first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                check(size in 1..100_000)
                val text = ByteArray(size) { reader.read().toByte() }.decodeToString()
                val type = if (index == 0) "application/json" else "audio/wav"
                val body = if (index == 0) {
                    assertTrue(headers.first().startsWith("POST /v1/chat/completions"))
                    assertTrue(text.contains("input_audio"))
                    val line = """{"segments":[{"id":0,"is_speech":true,"subtitle_text":"Привет"}]}"""
                    """{"choices":[{"message":{"content":${JSONObject.quote(line)}}}]}""".toByteArray()
                } else {
                    assertTrue(headers.first().startsWith("POST /v1/audio/speech"))
                    assertEquals("Привет", JSONObject(text).getString("input"))
                    tone(620, 8000)
                }
                val head = "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n\r\n"
                socket.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
            }
        }
    }

    internal fun tone(hz: Int, n: Int): ByteArray {
        val buffer = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray())
        buffer.putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
        buffer.putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
        repeat(n) { buffer.putShort((sin(2 * PI * hz * it / 16000) * 5000).toInt().toShort()) }
        return buffer.array()
    }
}
