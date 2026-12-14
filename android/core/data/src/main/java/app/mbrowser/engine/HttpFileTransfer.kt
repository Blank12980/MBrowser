package app.mbrowser.engine

import app.mbrowser.core.data.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger

class HttpFileTransfer(
    private val interactive: () -> Boolean = { false },
    private val metered: () -> Boolean = { false },
    private val segmentBytes: Long = DEFAULT_SEGMENT_BYTES,
    private val secondaryNetwork: () -> SecondaryNetwork? = { null },
) {
    class SecondaryNetwork(
        val open: (URL) -> HttpURLConnection,
        val available: () -> Boolean,
    )

    data class Options(
        val proxy: Proxy = Proxy.NO_PROXY,
        val userAgent: String = "MBrowser/1.0",
        val proxyCredentials: HttpProxyCredentials? = null,
        val unmeteredOnly: Boolean = false,
        val routeKey: String = "",
        val maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
        val allowMobileSegments: Boolean = false,
        val checkDestination: ((String) -> Unit)? = null,
    )

    data class Progress(val bytes: Long, val total: Long, val resumable: Boolean, val speedBytesPerSec: Long = 0L)

    private data class Range(val start: Long, val end: Long, val total: Long)
    private data class Validator(val header: String, val value: String)
    private data class Resource(val url: URL, val size: Long, val validator: Validator)
    private class RangeChanged : IOException()
    private class Throttled(val delayMs: Long, code: Int) : IOException(
        dataStr(R.string.transfer_err_http, "Server returned HTTP %1\$d", code),
    )

    private val connections = Semaphore(DEFAULT_MAX_CONNECTIONS)
    private val interactiveConnection = Semaphore(1)
    private val mobileConnection = Semaphore(1)

    suspend fun download(
        source: String,
        destination: File,
        options: Options = Options(),
        expectedBytes: Long? = null,
        onProgress: (Progress) -> Unit = {},
    ): Progress = withContext(Dispatchers.IO) {
        check(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
            dataStr(R.string.transfer_err_mkdir, "Failed to create download directory")
        }
        val partial = File(destination.parentFile, "${destination.name}.mbrowser-part")
        val checkpoint = File(partial.path + ".ranges")
        val progress = ProgressReporter(onProgress)
        val result = coroutineScope {
            val ticker = launch {
                while (true) {
                    delay(MS_PER_SECOND)
                    progress.tick()
                }
            }
            try {
                transfer(source, partial, checkpoint, options, expectedBytes, progress)
            } catch (_: RangeChanged) {
                Files.deleteIfExists(checkpoint.toPath())
                fullDownload(source, partial, options, expectedBytes, progress)
            } finally {
                ticker.cancel()
            }
        }
        currentCoroutineContext().ensureActive()
        Files.move(partial.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        Files.deleteIfExists(checkpoint.toPath())
        Files.deleteIfExists(File(checkpoint.path + ".new").toPath())
        result
    }

    private suspend fun transfer(
        source: String,
        partial: File,
        checkpoint: File,
        options: Options,
        expectedBytes: Long?,
        progress: ProgressReporter,
    ): Progress {
        val resource = probeTransferResource(source, partial, checkpoint, options, expectedBytes, progress)
        resource.full?.let { return it }
        val remote = checkNotNull(resource.resource)
        check(expectedBytes == null || remote.size == expectedBytes) {
            dataStr(R.string.transfer_err_size_mismatch, "File size differs from expected")
        }

        val chunkSize = computeChunkSize(remote.size)
        val count = (1 + (remote.size - 1) / chunkSize).toInt()
        val key = fingerprint(
            source, options.routeKey, options.userAgent, remote.url.resourceLocation(),
            remote.validator.value, remote.size, chunkSize,
        )
        val offsets = prepareOffsets(checkpoint, partial, key, remote.size, count, chunkSize)
        val state = SegmentProgress(progress, remote.size, offsets).also { it.reportSaved() }
        val workers = if (isMetered() || remote.size / segmentBytes < 2) 1 else options.maxConnections.coerceIn(1, DEFAULT_MAX_CONNECTIONS)
        val secondary = resolveSecondaryNetwork(workers, options, remote.url)

        suspend fun runWorkers(workerCount: Int) = coroutineScope {
            val pending = (0 until count).filter { offsets[it] < segmentLength(it, chunkSize, remote.size) }
            val next = AtomicInteger()
            repeat(minOf(workerCount, pending.size)) { worker ->
                launch {
                    runSegmentWorker(
                        worker = worker,
                        pending = pending,
                        next = next,
                        secondary = secondary,
                        source = source,
                        partial = partial,
                        checkpoint = checkpoint,
                        options = options,
                        remote = remote,
                        key = key,
                        chunkSize = chunkSize,
                        offsets = offsets,
                        state = state,
                    )
                }
            }
        }
        runWorkersWithThrottleFallback(workers, state, ::runWorkers)
        return Progress(remote.size, remote.size, true).also { progress.emit(it, force = true) }
    }

    private suspend fun probeTransferResource(
        source: String,
        partial: File,
        checkpoint: File,
        options: Options,
        expectedBytes: Long?,
        progress: ProgressReporter,
    ): Probe = retry(allowThrottleRetry = true) {
        withConnectionSlot(options) {
            request(source, options, "bytes=0-0") { conn, status ->
                when (status) {
                    HTTP_OK -> {
                        Files.deleteIfExists(checkpoint.toPath())
                        Probe(full = copyFull(conn, partial, expectedBytes, options, progress))
                    }
                    HTTP_PARTIAL -> parsePartialProbe(conn)
                    HTTP_RANGE_UNSATISFIABLE -> throw RangeChanged()
                    else -> throw IOException(
                        dataStr(R.string.transfer_err_http, "Server returned HTTP %1\$d", status),
                    )
                }
            }
        }
    }

    private fun parsePartialProbe(conn: HttpURLConnection): Probe {
        val range = readRange(conn)
        val validator = rangeValidator(conn)
        val isSingleByteZero = range?.start == 0L && range.end == 0L
        if (isSingleByteZero && validator != null && identityEncoding(conn)) {
            if (conn.inputStream.use { it.read() >= 0 && it.read() == -1 }) {
                return Probe(resource = Resource(conn.url, range.total, validator))
            }
        }
        throw RangeChanged()
    }

    private fun computeChunkSize(totalSize: Long): Long =
        maxOf(minOf(segmentBytes, (totalSize / DEFAULT_MAX_CONNECTIONS).coerceAtLeast(MIN_CHUNK_BYTES)), 1 + (totalSize - 1) / MAX_CHUNKS)

    private fun segmentLength(index: Int, chunkSize: Long, totalSize: Long): Long =
        minOf(chunkSize, totalSize - index * chunkSize)

    private fun prepareOffsets(
        checkpoint: File,
        partial: File,
        key: String,
        totalSize: Long,
        count: Int,
        chunkSize: Long,
    ): LongArray {
        val offsets = readCheckpoint(checkpoint, partial, key, totalSize, count) { segmentLength(it, chunkSize, totalSize) }
        if (offsets.all { it == 0L }) {
            Files.deleteIfExists(checkpoint.toPath())
            RandomAccessFile(partial, "rw").use {
                it.setLength(0)
                it.setLength(totalSize)
            }
        }
        return offsets
    }

    private fun resolveSecondaryNetwork(workers: Int, options: Options, url: URL): SecondaryNetwork? {
        val canUseSecondary = workers > 1 && options.allowMobileSegments && !options.unmeteredOnly
        val directHttps = options.proxy == Proxy.NO_PROXY && url.protocol == "https"
        return if (canUseSecondary && directHttps) secondaryNetwork() else null
    }

    private suspend fun runWorkersWithThrottleFallback(
        initialWorkers: Int,
        state: SegmentProgress,
        runWorkers: suspend (Int) -> Unit,
    ) {
        try {
            runWorkers(initialWorkers)
        } catch (limited: Throttled) {
            if (limited.delayMs > MAX_RETRY_WAIT_MS) throw limited
            delay(limited.delayMs)
            state.reportSaved()
            runWorkers(1)
        }
    }

    private suspend fun runSegmentWorker(
        worker: Int,
        pending: List<Int>,
        next: AtomicInteger,
        secondary: SecondaryNetwork?,
        source: String,
        partial: File,
        checkpoint: File,
        options: Options,
        remote: Resource,
        key: String,
        chunkSize: Long,
        offsets: LongArray,
        state: SegmentProgress,
    ) {
        var alternate = secondary.takeIf { worker == 1 }
        while (true) {
            val index = pending.getOrNull(next.getAndIncrement()) ?: break
            retry {
                val route = alternate
                if (route != null && !interactive()) {
                    try {
                        mobileConnection.withPermit {
                            fetchSegment(index, source, partial, checkpoint, options, remote, key, chunkSize, offsets, state, route)
                        }
                        return@retry
                    } catch (failure: IOException) {
                        if (failure is Throttled) throw failure
                        alternate = null
                    }
                }
                fetchSegment(index, source, partial, checkpoint, options, remote, key, chunkSize, offsets, state, null)
            }
        }
    }

    private suspend fun fetchSegment(
        index: Int,
        source: String,
        partial: File,
        checkpoint: File,
        options: Options,
        remote: Resource,
        key: String,
        chunkSize: Long,
        offsets: LongArray,
        state: SegmentProgress,
        network: SecondaryNetwork?,
    ) {
        val segmentStart = index * chunkSize
        val size = segmentLength(index, chunkSize, remote.size)
        val end = segmentStart + size - 1
        val saved = offsets[index]
        val start = segmentStart + saved
        withConnectionSlot(options) {
            // A redirected CDN URL can expire or be signed for one specific range.
            request(source, options, "bytes=$start-$end", remote.validator.value, network) { conn, status ->
                validateSegmentResponse(conn, status, start, end, remote)
                writeSegmentPayload(conn, partial, checkpoint, options, key, index, start, saved, size, offsets, state, network)
            }
        }
    }

    private fun validateSegmentResponse(
        conn: HttpURLConnection,
        status: Int,
        start: Long,
        end: Long,
        remote: Resource,
    ) {
        if (status == HTTP_OK || status == HTTP_RANGE_UNSATISFIABLE) throw RangeChanged()
        if (status != HTTP_PARTIAL) {
            throw IOException(dataStr(R.string.transfer_err_http, "Server returned HTTP %1\$d", status))
        }
        val returnedValidator = conn.getHeaderField(remote.validator.header)?.trim()
        val matchesRange = readRange(conn) == Range(start, end, remote.size)
        val matchesLocation = conn.url.resourceLocation() == remote.url.resourceLocation()
        if (!matchesRange || !matchesLocation) {
            throw RangeChanged()
        }
        val matchesValidator = returnedValidator == null || returnedValidator == remote.validator.value
        if (!matchesValidator || !identityEncoding(conn)) {
            throw RangeChanged()
        }
    }

    private fun writeSegmentPayload(
        conn: HttpURLConnection,
        partial: File,
        checkpoint: File,
        options: Options,
        key: String,
        index: Int,
        start: Long,
        saved: Long,
        size: Long,
        offsets: LongArray,
        state: SegmentProgress,
        network: SecondaryNetwork?,
    ) {
        RandomAccessFile(partial, "rw").use { file ->
            file.seek(start)
            var received = saved
            fun save(offset: Long) {
                if (offset == offsets[index]) return
                file.fd.sync()
                synchronized(state) {
                    offsets[index] = offset
                    writeCheckpoint(checkpoint, key, offsets)
                }
            }
            var complete = false
            try {
                copyBody(conn, file, size - saved, options, network) { bytes ->
                    received = saved + bytes
                    if (received < size && received - offsets[index] >= CHECKPOINT_BYTES) save(received)
                    state.update(index, received)
                }
                complete = true
            } finally {
                // The last byte is committed only after the response ends cleanly.
                val interrupted = Thread.interrupted()
                try {
                    save(if (complete) size else minOf(received, size - 1))
                } finally {
                    if (interrupted) Thread.currentThread().interrupt()
                }
            }
        }
    }

    private data class Probe(val resource: Resource? = null, val full: Progress? = null)

    private suspend fun fullDownload(
        source: String,
        partial: File,
        options: Options,
        expectedBytes: Long?,
        progress: ProgressReporter,
    ): Progress = retry(allowThrottleRetry = true) {
        withConnectionSlot(options) {
            request(source, options) { conn, status ->
                if (status != HTTP_OK) {
                    throw IOException(dataStr(R.string.transfer_err_http, "Server returned HTTP %1\$d", status))
                }
                copyFull(conn, partial, expectedBytes, options, progress)
            }
        }
    }

    private fun copyFull(
        conn: HttpURLConnection,
        partial: File,
        expectedBytes: Long?,
        options: Options,
        progress: ProgressReporter,
    ): Progress {
        val declared = conn.contentLengthLong.takeIf { it >= 0 }
        check(identityEncoding(conn)) {
            dataStr(R.string.transfer_err_encoding, "Server returned unexpected content encoding")
        }
        check(expectedBytes == null || declared == null || declared == expectedBytes) {
            dataStr(R.string.transfer_err_size_mismatch, "File size differs from expected")
        }
        val size = expectedBytes ?: declared
        progress.emit(Progress(0, size ?: 0, false), force = true)
        val bytes = RandomAccessFile(partial, "rw").use { file ->
            file.setLength(0)
            copyBody(conn, file, size, options) { progress.emit(Progress(it, size ?: 0, false)) }
                .also { file.fd.sync() }
        }
        return Progress(bytes, bytes, false).also { progress.emit(it, force = true) }
    }

    private fun copyBody(
        conn: HttpURLConnection,
        file: RandomAccessFile,
        expected: Long?,
        options: Options,
        network: SecondaryNetwork? = null,
        progress: (Long) -> Unit,
    ): Long {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        val written = conn.inputStream.use { input -> readStreamToFile(input, file, expected, options, network, buffer, progress) }
        if (expected != null && written != expected) {
            throw EOFException(dataStr(R.string.transfer_err_incomplete, "File download incomplete"))
        }
        return written
    }

    private fun readStreamToFile(
        input: InputStream,
        file: RandomAccessFile,
        expected: Long?,
        options: Options,
        network: SecondaryNetwork?,
        buffer: ByteArray,
        progress: (Long) -> Unit,
    ): Long {
        var written = 0L
        while (true) {
            ensureBodyTransferActive(options, network)
            val read = input.read(buffer)
            if (read < 0) break
            if (expected != null && read > expected - written) {
                throw IOException(dataStr(R.string.transfer_err_excess_data, "Server sent more data than expected"))
            }
            file.write(buffer, 0, read)
            written += read
            progress(written)
        }
        return written
    }

    private fun ensureBodyTransferActive(options: Options, network: SecondaryNetwork?) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (options.unmeteredOnly && isMetered()) throw IOException(unmeteredRequiredMessage())
        if (network != null && (!network.available() || interactive())) {
            throw IOException(dataStr(R.string.net_secondary_unavailable, "Secondary network is unavailable"))
        }
    }

    private suspend fun <T> withConnectionSlot(options: Options, block: () -> T): T {
        suspend fun connect() = connections.withPermit {
            if (options.unmeteredOnly && isMetered()) throw IOException(unmeteredRequiredMessage())
            runInterruptible { block() }
        }
        return if (interactive() || isMetered()) interactiveConnection.withPermit { connect() } else connect()
    }

    private data class Metering(val at: Long, val value: Boolean)
    @Volatile private var metering: Metering? = null

    private fun isMetered(): Boolean {
        val now = System.nanoTime()
        val sample = metering
        if (sample != null && now - sample.at < METER_CACHE_NS) return sample.value
        return metered().also { metering = Metering(now, it) }
    }

    private fun <T> request(
        source: String,
        options: Options,
        range: String? = null,
        etag: String? = null,
        network: SecondaryNetwork? = null,
        read: (HttpURLConnection, Int) -> T,
    ): T = HttpProxyAuthentication.use(options.proxy, options.proxyCredentials).use {
        var url = URL(source)
        repeat(MAX_REDIRECTS) {
            val conn = openHttpRequestConnection(url, options, range, etag, network)
            try {
                val code = conn.responseCode
                if (code == HTTP_TOO_MANY || code == HTTP_UNAVAILABLE) {
                    throw Throttled(retryDelay(conn.getHeaderField("Retry-After")), code)
                }
                if (code in REDIRECTS) {
                    url = resolveNextRedirect(url, conn)
                } else {
                    return@use read(conn, code)
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException(dataStr(R.string.transfer_err_redirects, "Too many redirects"))
    }

    private fun openHttpRequestConnection(
        url: URL,
        options: Options,
        range: String?,
        etag: String?,
        network: SecondaryNetwork?,
    ): HttpURLConnection {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        check(url.protocol in ALLOWED_PROTOCOLS) {
            dataStr(R.string.transfer_err_http_schemes, "Only HTTP and HTTPS links are supported")
        }
        options.checkDestination?.invoke(url.toString())
        val networkBlocked = network != null && (url.protocol != "https" || !network.available() || interactive())
        if (networkBlocked) {
            throw IOException(dataStr(R.string.net_secondary_unavailable, "Secondary network is unavailable"))
        }
        return (network?.open?.invoke(url) ?: url.openConnection(options.proxy) as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", options.userAgent)
            if (url.protocol == "http" && options.proxy.type() == Proxy.Type.HTTP) {
                options.proxyCredentials?.let { setRequestProperty("Proxy-Authorization", it.basicHeader()) }
            }
            range?.let { setRequestProperty("Range", it) }
            etag?.let { setRequestProperty("If-Range", it) }
        }
    }

    private fun resolveNextRedirect(current: URL, conn: HttpURLConnection): URL {
        val location = conn.getHeaderField("Location")?.takeIf(String::isNotBlank)
            ?: throw IOException(dataStr(R.string.transfer_err_empty_redirect, "Server returned an empty redirect"))
        val next = URL(current, location)
        if (current.protocol == "https" && next.protocol != "https") {
            throw IOException(dataStr(R.string.transfer_err_redirect_http, "Redirected to HTTP"))
        }
        return next
    }

    private suspend fun <T> retry(allowThrottleRetry: Boolean = false, action: suspend () -> T): T {
        repeat(MAX_RETRY_ATTEMPTS) { attempt ->
            try {
                return action()
            } catch (e: IOException) {
                val wait = when (e) {
                    is Throttled -> e.delayMs.takeIf { allowThrottleRetry && attempt == 0 && it <= MAX_RETRY_WAIT_MS }
                    is EOFException, is SocketException, is SocketTimeoutException -> BACKOFF_BASE_MS shl attempt
                    else -> null
                }
                if (wait == null || attempt == MAX_RETRY_ATTEMPTS - 1) throw e
                delay(wait)
            }
        }
        error(dataStr(R.string.transfer_err_retries, "Download retries exhausted"))
    }

    private fun readRange(conn: HttpURLConnection): Range? {
        val match = CONTENT_RANGE.matchEntire(conn.getHeaderField("Content-Range")?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[RANGE_TOTAL_GROUP].toLongOrNull() ?: return null
        return Range(start, end, total).takeIf { start <= end && end < total }
    }

    private fun rangeValidator(conn: HttpURLConnection): Validator? {
        val etag = conn.getHeaderField("ETag")?.trim()
        if (etag != null) {
            return etag.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
                ?.let { Validator("ETag", it) }
        }
        val modified = conn.lastModified
        return conn.getHeaderField("Last-Modified")?.trim()
            ?.takeIf { modified > 0 && conn.date - modified >= MIN_VALIDATOR_AGE_MS }
            ?.let { Validator("Last-Modified", it) }
    }

    private fun identityEncoding(conn: HttpURLConnection): Boolean =
        conn.contentEncoding.let { it == null || it.equals("identity", ignoreCase = true) }

    private fun URL.resourceLocation(): String = "$protocol://$host:${if (port >= 0) port else defaultPort}$path"

    private fun readCheckpoint(
        file: File,
        partial: File,
        key: String,
        size: Long,
        count: Int,
        length: (Int) -> Long,
    ): LongArray {
        val offsets = LongArray(count)
        val unreadableFile = !file.isFile || file.length() > MAX_CHECKPOINT_BYTES || !partial.isFile || partial.length() != size
        val properties = if (unreadableFile) null else loadCheckpointProperties(file)
        if (properties != null && properties.getProperty("key") == key) {
            val saved = properties.getProperty("offsets")
            if (saved != null) {
                saved.split(',').take(count).forEachIndexed { index, value ->
                    offsets[index] = value.toLongOrNull()?.takeIf { it in 0..length(index) } ?: 0
                }
            } else {
                properties.getProperty("chunks", "").split(',').mapNotNull { it.toIntOrNull() }
                    .filter { it in 0 until count }.forEach { offsets[it] = length(it) }
            }
        }
        return offsets
    }

    private fun loadCheckpointProperties(file: File): Properties? = runCatching {
        Properties().also { props -> file.inputStream().use(props::load) }
    }.getOrNull()

    private fun writeCheckpoint(file: File, key: String, offsets: LongArray) {
        val temp = File(file.path + ".new")
        temp.outputStream().use { output ->
            Properties().apply {
                setProperty("key", key)
                setProperty("offsets", offsets.joinToString(","))
            }.store(output, null)
            output.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun fingerprint(vararg fields: Any): String = MessageDigest.getInstance("SHA-256")
        .digest(fields.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }

    private fun retryDelay(header: String?): Long {
        val seconds = header?.trim()?.toLongOrNull()
        if (seconds != null) return seconds.coerceIn(1L, Long.MAX_VALUE / MS_PER_SECOND) * MS_PER_SECOND
        val date = runCatching { ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
        return date?.let { (it.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(MIN_RETRY_DELAY_MS) }
            ?: MS_PER_SECOND
    }

    private class ProgressReporter(val deliver: (Progress) -> Unit) {
        private var lastAt = Long.MIN_VALUE
        private var latest: Progress? = null
        private val rate = TransferRate()

        @Synchronized
        fun emit(progress: Progress, force: Boolean = false) {
            latest = progress
            val now = System.nanoTime() / NANOS_PER_MS
            if (force || lastAt == Long.MIN_VALUE || now - lastAt >= PROGRESS_REPORT_INTERVAL_MS) {
                lastAt = now
                deliver(progress.copy(speedBytesPerSec = rate.update(now, progress.bytes)))
            }
        }

        @Synchronized
        fun tick() {
            latest?.let { emit(it) }
        }
    }

    private class SegmentProgress(
        val reporter: ProgressReporter,
        val total: Long,
        private val offsets: LongArray,
    ) {
        private val received = offsets.copyOf()
        private var bytes = received.sum()

        @Synchronized fun update(index: Int, value: Long) {
            bytes += value - received[index]
            received[index] = value
            reporter.emit(Progress(bytes, total, true))
        }

        @Synchronized fun reportSaved() {
            offsets.copyInto(received)
            bytes = offsets.sum()
            reporter.emit(Progress(bytes, total, true), force = true)
        }
    }

    private companion object {
        const val DEFAULT_SEGMENT_BYTES = 4L * 1024 * 1024
        const val MIN_CHUNK_BYTES = 512 * 1024L
        const val MAX_CHUNKS = 1024
        const val DEFAULT_MAX_CONNECTIONS = 4
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val METER_CACHE_NS = 250_000_000L
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 6
        const val MAX_RETRY_ATTEMPTS = 3
        const val BACKOFF_BASE_MS = 300L
        const val MIN_VALIDATOR_AGE_MS = 60_000L
        const val MAX_CHECKPOINT_BYTES = 32_768L
        const val MAX_RETRY_WAIT_MS = 15_000L
        const val CHECKPOINT_BYTES = 1024 * 1024L
        const val MS_PER_SECOND = 1_000L
        const val MIN_RETRY_DELAY_MS = 500L
        const val NANOS_PER_MS = 1_000_000L
        const val PROGRESS_REPORT_INTERVAL_MS = 250L
        const val HTTP_OK = 200
        const val HTTP_PARTIAL = 206
        const val HTTP_RANGE_UNSATISFIABLE = 416
        const val HTTP_TOO_MANY = 429
        const val HTTP_UNAVAILABLE = 503
        const val RANGE_TOTAL_GROUP = 3
        private fun unmeteredRequiredMessage(): String = dataStr(
            R.string.transfer_err_unmetered,
            "An unmetered network is required to download this model",
        )
        val ALLOWED_PROTOCOLS = setOf("https", "http")
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
    }
}
