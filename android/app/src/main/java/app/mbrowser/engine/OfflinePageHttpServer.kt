package app.mbrowser.engine

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Loopback-only (`127.0.0.1`) ephemeral HTTP server for offline HTML snapshots.
 *
 * GeckoView does not reliably inject WebExtension content scripts (`mbrowser_ext/content.js`)
 * into `file://` URLs under internal app storage. Serving prepared offline HTML snapshots on a
 * loopback HTTP origin with a per-instance 128-bit secret token and strict `default-src 'none'` CSP
 * allows WebExtension content scripts (DOM translation, image translation, scroll sync) to attach
 * cleanly while preserving complete offline network isolation.
 */
internal class OfflinePageHttpServer {
    private sealed interface Entry {
        class FileEntry(val file: File) : Entry
        class BytesEntry(val bytes: ByteArray) : Entry
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val lock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var sessionToken: String = generateToken()

    val port: Int
        get() = serverSocket?.localPort ?: -1

    fun registerFile(tabId: String, file: File): String {
        val activePort = ensureStarted()
        val key = encodeKey(tabId)
        entries[key] = Entry.FileEntry(file)
        return "http://127.0.0.1:$activePort$PATH_PREFIX$sessionToken/$key.html"
    }

    fun registerBytes(tabId: String, bytes: ByteArray): String {
        val activePort = ensureStarted()
        val key = encodeKey(tabId)
        entries[key] = Entry.BytesEntry(bytes)
        return "http://127.0.0.1:$activePort$PATH_PREFIX$sessionToken/$key.html"
    }

    fun unregister(tabId: String) {
        entries.remove(encodeKey(tabId))
    }

    fun clear() {
        entries.clear()
    }

    fun stop() {
        synchronized(lock) {
            stopped = true
            entries.clear()
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptThread?.interrupt()
            acceptThread = null
            workerPool?.shutdownNow()
            workerPool = null
        }
    }

    private fun ensureStarted(): Int {
        val existing = serverSocket
        if (!stopped && existing != null && !existing.isClosed) {
            return existing.localPort
        }
        synchronized(lock) {
            val current = serverSocket
            if (!stopped && current != null && !current.isClosed) {
                return current.localPort
            }
            if (stopped) {
                stopped = false
                sessionToken = generateToken()
            }
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            var pool = workerPool
            if (pool == null || pool.isShutdown) {
                var threadCounter = 0
                pool = Executors.newFixedThreadPool(4) { runnable ->
                    Thread(runnable, "mb-offline-http-${++threadCounter}").apply { isDaemon = true }
                }
                workerPool = pool
            }
            val acceptor = Thread({
                while (!socket.isClosed && !Thread.currentThread().isInterrupted) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    val exec = workerPool
                    if (exec == null || exec.isShutdown) {
                        runCatching { client.close() }
                        break
                    }
                    runCatching {
                        exec.execute { handleClient(client) }
                    }.onFailure {
                        runCatching { client.close() }
                    }
                }
            }, "mb-offline-http-accept").apply { isDaemon = true }
            acceptThread = acceptor
            acceptor.start()
            return socket.localPort
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            runCatching { socket.soTimeout = SOCKET_TIMEOUT_MS }
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            while (true) {
                val hdr = readAsciiLine(input) ?: break
                if (hdr.isEmpty()) break
            }

            val parts = requestLine.trim().split(' ')
            if (parts.size < 2) {
                sendSimpleResponse(output, 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase(Locale.ROOT)
            if (method != "GET" && method != "HEAD") {
                sendSimpleResponse(output, 405, "Method Not Allowed")
                return
            }

            val rawTarget = parts[1].substringBefore('#').substringBefore('?')
            val expectedPrefix = "$PATH_PREFIX$sessionToken/"
            if (!rawTarget.startsWith(expectedPrefix) || !rawTarget.endsWith(".html")) {
                sendSimpleResponse(output, 404, "Not Found")
                return
            }
            val key = rawTarget.removePrefix(expectedPrefix).removeSuffix(".html")
            if (key.isEmpty() || '/' in key || '\\' in key || ".." in key) {
                sendSimpleResponse(output, 404, "Not Found")
                return
            }

            val entry = entries[key]
            if (entry == null) {
                sendSimpleResponse(output, 404, "Not Found")
                return
            }

            when (entry) {
                is Entry.FileEntry -> {
                    val file = entry.file
                    if (!file.isFile) {
                        sendSimpleResponse(output, 404, "Not Found")
                        return
                    }
                    val length = file.length()
                    writeOkHeaders(output, length)
                    if (method == "GET") {
                        FileInputStream(file).use { fis ->
                            val buf = ByteArray(STREAM_BUFFER_SIZE)
                            while (true) {
                                val count = fis.read(buf)
                                if (count < 0) break
                                output.write(buf, 0, count)
                            }
                        }
                    }
                    output.flush()
                }
                is Entry.BytesEntry -> {
                    val bytes = entry.bytes
                    writeOkHeaders(output, bytes.size.toLong())
                    if (method == "GET") {
                        output.write(bytes)
                    }
                    output.flush()
                }
            }
        }
    }

    private fun writeOkHeaders(output: OutputStream, contentLength: Long) {
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ").append(contentLength).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Security-Policy: ").append(CSP_HEADER).append("\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
    }

    private fun sendSimpleResponse(output: OutputStream, statusCode: Int, reason: String) {
        val body = reason.toByteArray(Charsets.US_ASCII)
        val head = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.write(body)
            output.flush()
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = StringBuilder(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code && buf.length < MAX_HEADER_LINE_CHARS) {
                buf.append(b.toChar())
            }
            b = input.read()
        }
        return buf.toString()
    }

    companion object {
        const val PATH_PREFIX = "/mb-offline/"
        private const val SOCKET_TIMEOUT_MS = 10_000
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val MAX_HEADER_LINE_CHARS = 8192
        private const val CSP_HEADER =
            "default-src 'none'; img-src data: blob:; style-src 'unsafe-inline'; " +
                "font-src data:; media-src data:; base-uri 'none'; form-action 'none'"

        private val random = SecureRandom()

        fun isOfflineUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val parsed = runCatching { URI(url) }.getOrNull() ?: return false
            if (!parsed.scheme.equals("http", ignoreCase = true)) return false
            val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
            if (host != "127.0.0.1" && host != "localhost") return false
            return parsed.rawPath?.startsWith(PATH_PREFIX) == true
        }

        private fun encodeKey(tabId: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(tabId.toByteArray(Charsets.UTF_8))

        private fun generateToken(): String {
            val bytes = ByteArray(16)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
        }
    }
}
