package app.mbrowser.engine

import app.mbrowser.engine.sts.AudioWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Loopback-only (`127.0.0.1`) binary HTTP transport for Web Dubbing & live transcription.
 * Replaces Base64 JSON serialization across the GeckoView WebExtension port with raw ArrayBuffer
 * uploads (`/upload`), live captured PCM streams (`/live-pcm`), and synthesized cue reads (`/cue`).
 */
class LocalDubbingStreamServer : Closeable {
    private val lock = Any()
    private val pendingUploads = ConcurrentHashMap<String, CompletableDeferred<ByteArray>>()
    private val liveChannels = ConcurrentHashMap<String, Channel<AudioWindow>>()
    private val sessionCues = ConcurrentHashMap<String, SessionCueStore>()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var workerPool: ExecutorService? = null
    @Volatile private var closed = false

    val token: String = generateToken()
    val port: Int get() = serverSocket?.localPort ?: -1

    fun ensureStarted(): Int {
        val current = serverSocket
        if (!closed && current != null && !current.isClosed) return current.localPort
        synchronized(lock) {
            val active = serverSocket
            if (!closed && active != null && !active.isClosed) return active.localPort
            closed = false
            val socket = ServerSocket(0, SERVER_BACKLOG, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            ensureWorkerPool()
            acceptThread = Thread({ acceptLoop(socket) }, "mb-dub-http-accept").apply {
                isDaemon = true
                start()
            }
            return socket.localPort
        }
    }

    fun baseUrl(): String = "http://127.0.0.1:${ensureStarted()}"

    fun registerUpload(sessionId: String, reqId: String): CompletableDeferred<ByteArray> {
        val deferred = CompletableDeferred<ByteArray>()
        pendingUploads[uploadKey(sessionId, reqId)] = deferred
        return deferred
    }

    fun cancelUpload(sessionId: String, reqId: String) {
        pendingUploads.remove(uploadKey(sessionId, reqId))?.cancel()
    }

    fun openLivePcmChannel(sessionId: String): Channel<AudioWindow> {
        val ch = Channel<AudioWindow>(LIVE_CHANNEL_CAPACITY)
        liveChannels.put(sessionId, ch)?.close()
        return ch
    }

    fun putCue(sessionId: String, pcmBytes: ByteArray): String {
        val id = UUID.randomUUID().toString()
        sessionCues.computeIfAbsent(sessionId) { SessionCueStore() }.put(id, pcmBytes)
        return id
    }

    fun clearSession(sessionId: String) {
        val prefix = "$sessionId:"
        pendingUploads.keys.filter { it.startsWith(prefix) }.forEach { k ->
            pendingUploads.remove(k)?.cancel()
        }
        liveChannels.remove(sessionId)?.close()
        sessionCues.remove(sessionId)?.clear()
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            pendingUploads.values.forEach { it.cancel() }
            pendingUploads.clear()
            liveChannels.values.forEach { it.close() }
            liveChannels.clear()
            sessionCues.values.forEach { it.clear() }
            sessionCues.clear()
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptThread?.interrupt()
            acceptThread = null
            workerPool?.shutdownNow()
            workerPool = null
        }
    }

    private fun ensureWorkerPool() {
        val pool = workerPool
        if (pool == null || pool.isShutdown) {
            var count = 0
            workerPool = Executors.newFixedThreadPool(WORKER_THREADS) { r ->
                Thread(r, "mb-dub-http-${++count}").apply { isDaemon = true }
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
            runCatching { exec.execute { handleClient(client) } }.onFailure { runCatching { client.close() } }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            runCatching { socket.soTimeout = SOCKET_TIMEOUT_MS }
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readAsciiLine(input) ?: return
            val headers = readHeaders(input)
            val parts = requestLine.trim().split(' ')
            if (parts.size < 2) {
                sendText(output, HTTP_BAD_REQUEST, "Bad Request")
                return
            }
            val method = parts[0].uppercase(Locale.ROOT)
            if (method == "OPTIONS") {
                sendOptionsOk(output)
                return
            }
            if (headers["x-mbrowser-token"] != token) {
                sendText(output, HTTP_FORBIDDEN, "Forbidden")
                return
            }
            val rawTarget = parts[1].substringBefore('#')
            val path = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))
            dispatchRoute(method, path, query, headers, input, output)
        }
    }

    private fun dispatchRoute(
        method: String,
        path: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream,
    ) {
        val sessionId = query["session"].orEmpty()
        when {
            method == "POST" && path == "/upload" -> handleUpload(sessionId, query["req"].orEmpty(), headers, input, output)
            method == "POST" && path == "/live-pcm" -> handleLivePcm(sessionId, query, headers, input, output)
            method == "GET" && path == "/cue" -> handleGetCue(sessionId, query["id"].orEmpty(), output)
            else -> sendText(output, HTTP_NOT_FOUND, "Not Found")
        }
    }

    private fun handleUpload(
        sessionId: String,
        reqId: String,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream,
    ) {
        val body = readBody(input, headers) ?: run {
            sendText(output, HTTP_BAD_REQUEST, "Invalid Body")
            return
        }
        val deferred = pendingUploads.remove(uploadKey(sessionId, reqId))
        if (deferred == null) {
            sendText(output, HTTP_NOT_FOUND, "Unknown Request")
            return
        }
        deferred.complete(body)
        sendText(output, HTTP_OK, "OK")
    }

    private fun handleLivePcm(
        sessionId: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream,
    ) {
        val body = readBody(input, headers) ?: run {
            sendText(output, HTTP_BAD_REQUEST, "Invalid Body")
            return
        }
        val ch = liveChannels[sessionId]
        if (ch == null) {
            sendText(output, HTTP_NOT_FOUND, "No Session")
            return
        }
        val sampleRate = query["rate"]?.toIntOrNull()?.coerceIn(MIN_SAMPLE_RATE, MAX_SAMPLE_RATE) ?: DEFAULT_SAMPLE_RATE
        val atMs = query["at"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val sampleCount = body.size / Short.SIZE_BYTES
        val samples = ShortArray(sampleCount)
        ByteBuffer.wrap(body, 0, sampleCount * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        ch.trySend(AudioWindow(atMs, samples, sampleRate, 1))
        sendText(output, HTTP_OK, "OK")
    }

    private fun handleGetCue(sessionId: String, cueId: String, output: OutputStream) {
        val bytes = sessionCues[sessionId]?.get(cueId)
        if (bytes == null) {
            sendText(output, HTTP_NOT_FOUND, "Not Found")
            return
        }
        val head = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            appendCorsHeaders()
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(head.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray? {
        val len = headers["content-length"]?.toIntOrNull() ?: return null
        if (len < 0 || len > MAX_BODY_BYTES) return null
        val out = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val read = input.read(out, offset, len - offset)
            if (read <= 0) return null
            offset += read
        }
        return out
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        while (map.size < MAX_HEADERS) {
            val line = readAsciiLine(input)
            if (line.isNullOrEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                map[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
            }
        }
        return map
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    private fun sendOptionsOk(output: OutputStream) {
        val head = buildString {
            append("HTTP/1.1 204 No Content").append(CRLF)
            appendCorsHeaders()
            append("Content-Length: 0").append(CRLF)
            append("Connection: close").append(CRLF).append(CRLF)
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    private fun sendText(output: OutputStream, status: Int, reason: String) {
        val body = reason.toByteArray(Charsets.US_ASCII)
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            appendCorsHeaders()
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.write(body)
            output.flush()
        }
    }

    private fun StringBuilder.appendCorsHeaders() {
        append("Access-Control-Allow-Origin: *\r\n")
        append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        append("Access-Control-Allow-Headers: X-MBrowser-Token, Content-Type\r\n")
    }

    private fun readAsciiLine(input: InputStream): String? {
        val buf = StringBuilder(HEADER_LINE_BUF_SIZE)
        var b = input.read()
        if (b == -1) return null
        var done = false
        while (!done && b != -1) {
            if (b == '\n'.code) {
                done = true
            } else {
                if (b != '\r'.code && buf.length < MAX_HEADER_LINE_CHARS) buf.append(b.toChar())
                b = input.read()
            }
        }
        return buf.toString()
    }

    private class SessionCueStore {
        private val map = LinkedHashMap<String, ByteArray>(MAX_CUES_PER_SESSION, LOAD_FACTOR, true)
        private var totalBytes = 0

        @Synchronized
        fun put(id: String, bytes: ByteArray) {
            val prev = map.remove(id)
            if (prev != null) totalBytes -= prev.size
            map[id] = bytes
            totalBytes += bytes.size
            while (map.size > MAX_CUES_PER_SESSION || totalBytes > MAX_CUE_BYTES_PER_SESSION) {
                val eldest = map.entries.iterator().next()
                totalBytes -= eldest.value.size
                map.remove(eldest.key)
            }
        }

        @Synchronized
        fun get(id: String): ByteArray? = map[id]

        @Synchronized
        fun clear() {
            map.clear()
            totalBytes = 0
        }
    }

    private companion object {
        const val SERVER_BACKLOG = 16
        const val WORKER_THREADS = 4
        const val SOCKET_TIMEOUT_MS = 10_000
        const val MAX_HEADER_LINE_CHARS = 8192
        const val HEADER_LINE_BUF_SIZE = 128
        const val MAX_HEADERS = 64
        const val MAX_BODY_BYTES = 1024 * 1024
        const val TOKEN_BYTES = 16
        const val CRLF = "\r\n"
        const val LIVE_CHANNEL_CAPACITY = 8
        const val MIN_SAMPLE_RATE = 8_000
        const val MAX_SAMPLE_RATE = 96_000
        const val DEFAULT_SAMPLE_RATE = 16_000
        const val MAX_CUES_PER_SESSION = 64
        const val MAX_CUE_BYTES_PER_SESSION = 16 * 1024 * 1024
        const val LOAD_FACTOR = 0.75f
        const val HTTP_OK = 200
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404

        val random = SecureRandom()

        fun uploadKey(sessionId: String, reqId: String): String = "$sessionId:$reqId"

        fun generateToken(): String {
            val bytes = ByteArray(TOKEN_BYTES)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
        }
    }
}
