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
import java.security.MessageDigest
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
class OfflinePageHttpServer {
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

    fun isOwnOfflineUrl(url: String?): Boolean {
        val activePort = port
        if (activePort <= 0 || url.isNullOrBlank()) return false
        val parsed = runCatching { URI(url) }.getOrNull() ?: return false
        if (!parsed.scheme.equals("http", ignoreCase = true)) return false
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
        if (host != "127.0.0.1" || parsed.port != activePort) return false
        val rawPath = parsed.rawPath ?: return false
        if (!rawPath.startsWith(PATH_PREFIX) || !rawPath.endsWith(".html")) return false
        val afterPrefix = rawPath.removePrefix(PATH_PREFIX)
        val slashIdx = afterPrefix.indexOf('/')
        if (slashIdx <= 0) return false
        val token = afterPrefix.substring(0, slashIdx)
        return MessageDigest.isEqual(
            token.toByteArray(Charsets.UTF_8),
            sessionToken.toByteArray(Charsets.UTF_8),
        )
    }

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
            val socket = ServerSocket(0, SERVER_BACKLOG, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            ensureWorkerPool()
            val acceptor = Thread({ acceptLoop(socket) }, "mb-offline-http-accept").apply { isDaemon = true }
            acceptThread = acceptor
            acceptor.start()
            return socket.localPort
        }
    }

    private fun ensureWorkerPool() {
        val pool = workerPool
        if (pool == null || pool.isShutdown) {
            var threadCounter = 0
            workerPool = Executors.newFixedThreadPool(WORKER_THREADS) { runnable ->
                Thread(runnable, "mb-offline-http-${++threadCounter}").apply { isDaemon = true }
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed && !Thread.currentThread().isInterrupted) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            val exec = workerPool
            if (exec == null || exec.isShutdown) {
                runCatching { client.close() }
                return
            }
            runCatching {
                exec.execute { handleClient(client) }
            }.onFailure {
                runCatching { client.close() }
            }
        }
    }

    private sealed interface AsciiLine {
        data object Eof : AsciiLine
        data object TooLong : AsciiLine
        class Text(val value: String) : AsciiLine
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            runCatching { socket.soTimeout = SOCKET_TIMEOUT_MS }
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            when (val requestLineResult = readAsciiLine(input)) {
                AsciiLine.Eof -> Unit
                AsciiLine.TooLong ->
                    sendSimpleResponse(output, HTTP_HEADER_FIELDS_TOO_LARGE, "Request Header Fields Too Large")
                is AsciiLine.Text -> handleParsedRequest(requestLineResult.value, input, output)
            }
        }
    }

    private fun handleParsedRequest(requestLine: String, input: InputStream, output: OutputStream) {
        if (!drainHeaderLinesBounded(input)) {
            sendSimpleResponse(output, HTTP_HEADER_FIELDS_TOO_LARGE, "Request Header Fields Too Large")
            return
        }
        val (method, entry) = resolveRequestEntry(requestLine, output) ?: return
        writeEntryResponse(output, method, entry)
    }

    private fun drainHeaderLinesBounded(input: InputStream): Boolean {
        var count = 0
        var totalBytes = 0
        var ok = true
        var done = false
        while (!done && ok) {
            val hdr = readAsciiLine(input)
            if (hdr is AsciiLine.TooLong) {
                ok = false
            } else if (hdr !is AsciiLine.Text || hdr.value.isEmpty()) {
                done = true
            } else {
                count++
                totalBytes += hdr.value.length + 2
                ok = count <= MAX_HEADERS &&
                    totalBytes <= MAX_TOTAL_HEADER_BYTES &&
                    hdr.value.length < MAX_HEADER_LINE_CHARS
            }
        }
        return ok
    }

    private fun resolveRequestEntry(requestLine: String, output: OutputStream): Pair<String, Entry>? {
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2) {
            sendSimpleResponse(output, HTTP_BAD_REQUEST, "Bad Request")
            return null
        }
        val method = parts[0].uppercase(Locale.ROOT)
        if (method != "GET" && method != "HEAD") {
            sendSimpleResponse(output, HTTP_METHOD_NOT_ALLOWED, "Method Not Allowed")
            return null
        }
        val rawTarget = parts[1].substringBefore('#').substringBefore('?')
        val expectedPrefix = "$PATH_PREFIX$sessionToken/"
        val prefixMatches = rawTarget.length >= expectedPrefix.length && MessageDigest.isEqual(
            rawTarget.substring(0, expectedPrefix.length).toByteArray(Charsets.UTF_8),
            expectedPrefix.toByteArray(Charsets.UTF_8),
        )
        val key = rawTarget
            .takeIf { prefixMatches && it.endsWith(".html") }
            ?.removePrefix(expectedPrefix)
            ?.removeSuffix(".html")
            ?.takeUnless { it.isEmpty() || '/' in it || '\\' in it || ".." in it }
        val entry = key?.let(entries::get)
        val missingFile = (entry as? Entry.FileEntry)?.let { !it.file.isFile } == true
        if (entry == null || missingFile) {
            sendSimpleResponse(output, HTTP_NOT_FOUND, "Not Found")
            return null
        }
        return method to entry
    }

    private fun writeEntryResponse(output: OutputStream, method: String, entry: Entry) {
        when (entry) {
            is Entry.FileEntry -> {
                val file = entry.file
                writeOkHeaders(output, file.length())
                if (method == "GET") {
                    streamFile(file, output)
                }
                output.flush()
            }
            is Entry.BytesEntry -> {
                writeOkHeaders(output, entry.bytes.size.toLong())
                if (method == "GET") output.write(entry.bytes)
                output.flush()
            }
        }
    }

    private fun streamFile(file: File, output: OutputStream) {
        FileInputStream(file).use { fis ->
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            while (true) {
                val count = fis.read(buf)
                if (count < 0) break
                output.write(buf, 0, count)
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

    private fun readAsciiLine(input: InputStream): AsciiLine {
        val buf = StringBuilder(HEADER_LINE_BUF_SIZE)
        var b = input.read()
        if (b == -1) return AsciiLine.Eof
        var seen = 0
        while (b != -1) {
            if (b == '\n'.code) break
            if (++seen > MAX_HEADER_LINE_CHARS + 2) return AsciiLine.TooLong
            if (b != '\r'.code && buf.length < MAX_HEADER_LINE_CHARS) {
                buf.append(b.toChar())
            }
            b = input.read()
        }
        return AsciiLine.Text(buf.toString())
    }

    companion object {
        const val PATH_PREFIX = "/mb-offline/"
        private const val SERVER_BACKLOG = 16
        private const val WORKER_THREADS = 4
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_METHOD_NOT_ALLOWED = 405
        private const val HTTP_HEADER_FIELDS_TOO_LARGE = 431
        private const val TOKEN_BYTES = 16
        private const val HEADER_LINE_BUF_SIZE = 128
        private const val MAX_HEADERS = 64
        private const val MAX_TOTAL_HEADER_BYTES = 16 * 1024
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
            val bytes = ByteArray(TOKEN_BYTES)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
        }
    }
}
