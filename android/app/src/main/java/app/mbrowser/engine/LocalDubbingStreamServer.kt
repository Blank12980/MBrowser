package app.mbrowser.engine

import app.mbrowser.engine.sts.AudioWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback-only (`127.0.0.1`) binary HTTP transport for Web Dubbing & live transcription.
 * Replaces Base64 JSON serialization across the GeckoView WebExtension port with raw ArrayBuffer
 * uploads (`/upload`), live captured PCM streams (`/live-pcm`), and synthesized cue reads (`/cue`).
 */

class LocalDubbingStreamServer : Closeable {
    private data class UploadKey(val sessionId: String, val reqId: String)

    private val lock = Any()
    private val pendingUploads = ConcurrentHashMap<UploadKey, CompletableDeferred<ByteArray>>()
    private val liveChannels = ConcurrentHashMap<String, Channel<AudioWindow>>()
    private val sessionCues = ConcurrentHashMap<String, DubbingSessionCueStore>()
    private val sessionOrigins = ConcurrentHashMap<String, String>()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var workerPool: ExecutorService? = null
    @Volatile private var closed = false

    @Volatile
    var token: String = LocalDubbingHttpCodec.generateToken()
        private set

    val port: Int get() = serverSocket?.localPort ?: -1

    fun ensureStarted(): Int {
        val current = serverSocket
        if (!closed && current != null && !current.isClosed) return current.localPort
        synchronized(lock) {
            val active = serverSocket
            if (!closed && active != null && !active.isClosed) return active.localPort
            closed = false
            val socket = ServerSocket(0, LocalDubbingHttpCodec.SERVER_BACKLOG, InetAddress.getByName("127.0.0.1"))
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
        pendingUploads[UploadKey(sessionId, reqId)] = deferred
        return deferred
    }

    fun cancelUpload(sessionId: String, reqId: String) {
        pendingUploads.remove(UploadKey(sessionId, reqId))?.cancel()
    }

    fun openLivePcmChannel(sessionId: String): Channel<AudioWindow> {
        val ch = Channel<AudioWindow>(LocalDubbingHttpCodec.LIVE_CHANNEL_CAPACITY)
        liveChannels.put(sessionId, ch)?.close()
        return ch
    }

    fun putCue(sessionId: String, pcmBytes: ByteArray): String {
        val id = UUID.randomUUID().toString()
        sessionCues.computeIfAbsent(sessionId) { DubbingSessionCueStore() }.put(id, pcmBytes)
        return id
    }

    fun registerSessionOrigin(sessionId: String, pageOrigin: String) {
        if (sessionId.isBlank()) return
        val sanitized = LocalDubbingHttpCodec.sanitizeCorsOrigin(pageOrigin) ?: return
        sessionOrigins[sessionId] = sanitized
    }

    fun clearSession(sessionId: String) {
        synchronized(lock) {
            pendingUploads.keys.filter { it.sessionId == sessionId }.forEach { k ->
                pendingUploads.remove(k)?.cancel()
            }
            liveChannels.remove(sessionId)?.close()
            sessionCues.remove(sessionId)?.clear()
            sessionOrigins.remove(sessionId)
            token = LocalDubbingHttpCodec.generateToken()
        }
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
            sessionOrigins.clear()
            token = LocalDubbingHttpCodec.generateToken()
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
            val counter = AtomicInteger(0)
            workerPool = ThreadPoolExecutor(
                LocalDubbingHttpCodec.WORKER_CORE_THREADS,
                LocalDubbingHttpCodec.WORKER_MAX_THREADS,
                LocalDubbingHttpCodec.WORKER_KEEP_ALIVE_SEC,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(LocalDubbingHttpCodec.WORKER_QUEUE_CAPACITY),
                { r -> Thread(r, "mb-dub-http-${counter.incrementAndGet()}").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy(),
            )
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
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LocalDubbingHttpCodec.REQUEST_DEADLINE_MS)
            if (!LocalDubbingHttpCodec.applyRemainingTimeout(socket, deadlineNs)) return
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readRequestLineOrRespond(input, socket, deadlineNs, output) ?: return
            val req = parseValidatedRequest(requestLine, input, socket, deadlineNs, output) ?: return
            processValidatedRequest(req, input, socket, deadlineNs, output)
        }
    }

    private fun readRequestLineOrRespond(
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ): String? {
        val result = try {
            LocalDubbingHttpCodec.readAsciiLine(input, socket, deadlineNs)
        } catch (_: SocketTimeoutException) {
            AsciiLine.Eof
        } catch (_: IOException) {
            AsciiLine.Eof
        }
        return when (result) {
            AsciiLine.Eof -> null
            AsciiLine.TooLong -> {
                LocalDubbingHttpCodec.sendText(
                    output,
                    LocalDubbingHttpCodec.HTTP_HEADER_FIELDS_TOO_LARGE,
                    "Request Header Fields Too Large",
                )
                null
            }
            AsciiLine.Malformed -> {
                LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_BAD_REQUEST, "Bad Request")
                null
            }
            is AsciiLine.Text -> result.value
        }
    }

    private fun parseValidatedRequest(
        requestLine: String,
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ): DubbingHttpRequest? {
        val headerResult = try {
            LocalDubbingHttpCodec.readHeaders(input, socket, deadlineNs)
        } catch (_: SocketTimeoutException) {
            return null
        } catch (_: IOException) {
            return null
        }
        val headers = when (headerResult) {
            HeadersResult.TooLarge -> {
                LocalDubbingHttpCodec.sendText(
                    output,
                    LocalDubbingHttpCodec.HTTP_HEADER_FIELDS_TOO_LARGE,
                    "Request Header Fields Too Large",
                )
                return null
            }
            HeadersResult.Malformed -> {
                LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_BAD_REQUEST, "Bad Request")
                return null
            }
            is HeadersResult.Ok -> headerResult.headers
        }
        val parts = requestLine.split(' ')
        if (parts.size < LocalDubbingHttpCodec.MIN_REQUEST_LINE_PARTS || parts[0].isEmpty() || parts[1].isEmpty()) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_BAD_REQUEST, "Bad Request")
            return null
        }
        val rawTarget = parts[1].substringBefore('#')
        return DubbingHttpRequest(
            method = parts[0].uppercase(Locale.ROOT),
            path = rawTarget.substringBefore('?'),
            query = LocalDubbingHttpCodec.parseQuery(rawTarget.substringAfter('?', "")),
            headers = headers,
            requestOrigin = LocalDubbingHttpCodec.sanitizeCorsOrigin(headers["origin"]),
            hasValidToken = LocalDubbingHttpCodec.constantTimeEquals(headers["x-mbrowser-token"], token),
        )
    }

    private fun processValidatedRequest(
        req: DubbingHttpRequest,
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ) {
        if (req.method == "OPTIONS") {
            LocalDubbingHttpCodec.sendOptionsResponse(
                output = output,
                requestOrigin = req.requestOrigin,
                hasValidToken = req.hasValidToken,
                sessionId = req.query["session"].orEmpty(),
                sessionOrigins = sessionOrigins,
            )
            return
        }
        if (!req.hasValidToken) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_FORBIDDEN, "Forbidden")
            return
        }
        dispatchRoute(req, input, socket, deadlineNs, output)
    }

    private fun dispatchRoute(
        req: DubbingHttpRequest,
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ) {
        val sessionId = req.query["session"].orEmpty()
        when {
            req.method == "POST" && req.path == "/upload" ->
                handleUpload(sessionId, req.query["req"].orEmpty(), req, input, socket, deadlineNs, output)
            req.method == "POST" && req.path == "/live-pcm" ->
                handleLivePcm(sessionId, req, input, socket, deadlineNs, output)
            req.method == "GET" && req.path == "/cue" ->
                handleGetCue(sessionId, req.query["id"].orEmpty(), req.requestOrigin, output)
            else -> LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_NOT_FOUND, "Not Found", req.requestOrigin)
        }
    }

    private fun handleUpload(
        sessionId: String,
        reqId: String,
        req: DubbingHttpRequest,
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ) {
        val key = UploadKey(sessionId, reqId)
        if (!pendingUploads.containsKey(key)) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_NOT_FOUND, "Unknown Request", req.requestOrigin)
            return
        }
        val body = LocalDubbingHttpCodec.readBody(input, socket, deadlineNs, req.headers) ?: run {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_BAD_REQUEST, "Invalid Body", req.requestOrigin)
            return
        }
        val deferred = pendingUploads.remove(key)
        if (deferred == null) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_NOT_FOUND, "Unknown Request", req.requestOrigin)
            return
        }
        deferred.complete(body)
        LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_OK, "OK", req.requestOrigin)
    }

    private fun handleLivePcm(
        sessionId: String,
        req: DubbingHttpRequest,
        input: InputStream,
        socket: Socket,
        deadlineNs: Long,
        output: OutputStream,
    ) {
        val ch = liveChannels[sessionId]
        if (ch == null) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_NOT_FOUND, "No Session", req.requestOrigin)
            return
        }
        val body = LocalDubbingHttpCodec.readBody(input, socket, deadlineNs, req.headers) ?: run {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_BAD_REQUEST, "Invalid Body", req.requestOrigin)
            return
        }
        val sampleRate = req.query["rate"]?.toIntOrNull()
            ?.coerceIn(LocalDubbingHttpCodec.MIN_SAMPLE_RATE, LocalDubbingHttpCodec.MAX_SAMPLE_RATE)
            ?: LocalDubbingHttpCodec.DEFAULT_SAMPLE_RATE
        val atMs = req.query["at"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val sampleCount = body.size / Short.SIZE_BYTES
        val samples = ShortArray(sampleCount)
        ByteBuffer.wrap(body, 0, sampleCount * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        if (!ch.trySend(AudioWindow(atMs, samples, sampleRate, 1)).isSuccess) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_SERVICE_UNAVAILABLE, "Buffer Full", req.requestOrigin)
            return
        }
        LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_OK, "OK", req.requestOrigin)
    }

    private fun handleGetCue(sessionId: String, cueId: String, requestOrigin: String?, output: OutputStream) {
        val bytes = sessionCues[sessionId]?.get(cueId)
        if (bytes == null) {
            LocalDubbingHttpCodec.sendText(output, LocalDubbingHttpCodec.HTTP_NOT_FOUND, "Not Found", requestOrigin)
            return
        }
        val head = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            with(LocalDubbingHttpCodec) { appendCorsHeaders(requestOrigin) }
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.write(bytes)
            output.flush()
        }
    }

}
