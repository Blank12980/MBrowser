package app.mbrowser.e2e

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deterministic loopback HTTP/1.1 test server bound to 127.0.0.1:0 for Android E2E tests.
 */
class LocalLoopbackTestServer(private val audio: ByteArray? = null) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val closed = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mbrowser-e2e-http").apply { isDaemon = true }
    }

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    init {
        executor.execute {
            while (!closed.get() && !serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                executor.execute { handleClient(client) }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val requestLine = reader.readLine().orEmpty()
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) {
                line = reader.readLine()
            }
            val rawPath = requestLine.split(' ').getOrNull(1).orEmpty().substringBefore('?')
            val (status, body) = routeResponse(rawPath)
            val media = audio?.takeIf { rawPath == "/tone.wav" }
            val bodyBytes = media ?: body.toByteArray(StandardCharsets.UTF_8)
            val type = if (media != null) "audio/wav" else "text/html; charset=utf-8"
            val header = buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                append("Content-Type: $type\r\n")
                append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(StandardCharsets.US_ASCII)
            val out = sock.getOutputStream()
            out.write(header)
            out.write(bodyBytes)
            out.flush()
        }
    }

    private fun routeResponse(path: String): Pair<String, String> = when (path) {
        "", "/" -> "200 OK" to HOME_HTML
        "/article" -> "200 OK" to ARTICLE_HTML
        "/tone.wav" -> "200 OK" to ""
        "/dubbing" -> "200 OK" to """
            <!doctype html><html><head><meta name="viewport" content="width=device-width"></head>
            <body style="height:100vh;margin:0" onclick="document.querySelector('audio').play()">
            <audio preload="auto" src="/tone.wav" oncanplay="this.oncanplay=null;document.title='Ready to dub'"
             onvolumechange="if(this.volume < 0.25) document.title='Dubbing active'"></audio></body></html>
        """.trimIndent()
        "/proxy-link" -> "200 OK" to """
            <!doctype html><html><head><meta name="viewport" content="width=device-width"></head>
            <body><a style="display:block;position:fixed;inset:0" href="https://target.invalid:8443/item?q=1">Link</a>
            <script>requestAnimationFrame(() => requestAnimationFrame(() => document.title = "Proxy link ready"))</script>
            </body></html>
        """.trimIndent()
        "/page2" -> "200 OK" to PAGE2_HTML
        "/404" -> "404 Not Found" to NOT_FOUND_HTML
        "/slow" -> {
            Thread.sleep(800L)
            "200 OK" to SLOW_HTML
        }
        else -> "404 Not Found" to NOT_FOUND_HTML
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }

    private companion object {
        val HOME_HTML = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>MBrowser E2E Home</title></head>
            <body>
              <main>
                <h1>MBrowser E2E Home</h1>
                <p>Loopback test home page for navigation verification.</p>
                <a href="/page2">Next page</a>
              </main>
            </body></html>
        """.trimIndent()

        val ARTICLE_HTML = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>E2E Article Title</title></head>
            <body>
              <article>
                <h1>E2E Article Title</h1>
                <p>First long paragraph describing browser reader extraction, offline snapshots, and zero-telemetry browsing architecture running locally on an Android device.</p>
                <p>Second detailed paragraph with enough readable sentences so reader mode heuristics recognize this loopback document as a primary article body without external network dependencies.</p>
                <p>Third paragraph verifying multi-paragraph DOM traversal, bookmarking, and offline archive pipelines across navigation boundaries.</p>
              </article>
            </body></html>
        """.trimIndent()

        val PAGE2_HTML = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>MBrowser E2E Page 2</title></head>
            <body>
              <main>
                <h1>MBrowser E2E Page 2</h1>
                <p>Second loopback page reached after forward navigation.</p>
              </main>
            </body></html>
        """.trimIndent()

        val NOT_FOUND_HTML = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>Not Found</title></head>
            <body><h1>404 Not Found</h1><p>Missing loopback route.</p></body></html>
        """.trimIndent()

        val SLOW_HTML = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>Slow Route</title></head>
            <body><p>Slow loaded</p></body></html>
        """.trimIndent()
    }
}
