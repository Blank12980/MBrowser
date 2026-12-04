package app.mbrowser.engine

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

class HttpFileTransfer internal constructor(
    private val interactive: () -> Boolean = { false },
    private val metered: () -> Boolean = { false },
    private val segmentBytes: Long = 4L * 1024 * 1024,
    private val secondaryNetwork: () -> SecondaryNetwork? = { null },
) {
    internal class SecondaryNetwork(
        val open: (URL) -> HttpURLConnection,
        val available: () -> Boolean,
    )

    internal data class Options(
        val proxy: Proxy = Proxy.NO_PROXY,
        val userAgent: String = "MBrowser/1.0",
        val proxyCredentials: HttpProxyCredentials? = null,
        val unmeteredOnly: Boolean = false,
        val routeKey: String = "",
        val maxConnections: Int = 4,
        val allowMobileSegments: Boolean = false,
    )

    internal data class Progress(val bytes: Long, val total: Long, val resumable: Boolean, val speedBytesPerSec: Long = 0L)

    private data class Range(val start: Long, val end: Long, val total: Long)
    private data class Validator(val header: String, val value: String)
    private data class Resource(val url: URL, val size: Long, val validator: Validator)
    private class RangeChanged : IOException()
    private class Throttled(val delayMs: Long, code: Int) : IOException("Сервер вернул HTTP $code")

    private val connections = Semaphore(4)
    private val interactiveConnection = Semaphore(1)
    private val mobileConnection = Semaphore(1)

    internal suspend fun download(
        source: String,
        destination: File,
        options: Options = Options(),
        expectedBytes: Long? = null,
        onProgress: (Progress) -> Unit = {},
    ): Progress = withContext(Dispatchers.IO) {
        check(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
            "Не удалось создать каталог загрузки"
        }
        val partial = File(destination.parentFile, "${destination.name}.mbrowser-part")
        val checkpoint = File(partial.path + ".ranges")
        val progress = ProgressReporter(onProgress)
        val result = coroutineScope {
            val ticker = launch {
                while (true) {
                    delay(1_000)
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
        val resource = retry(allowThrottleRetry = true) {
            withConnectionSlot(options) {
                request(source, options, "bytes=0-0") { conn, status ->
                    when (status) {
                        200 -> {
                            Files.deleteIfExists(checkpoint.toPath())
                            return@request Probe(full = copyFull(conn, partial, expectedBytes, options, progress))
                        }
                        206 -> {
                            val range = readRange(conn)
                            val validator = rangeValidator(conn)
                            if (range?.start == 0L && range.end == 0L && validator != null && identityEncoding(conn)) {
                                if (conn.inputStream.use { it.read() >= 0 && it.read() == -1 }) {
                                    return@request Probe(resource = Resource(conn.url, range.total, validator))
                                }
                            }
                            throw RangeChanged()
                        }
                        416 -> throw RangeChanged()
                        else -> throw IOException("Сервер вернул HTTP $status")
                    }
                }
            }
        }
        resource.full?.let { return it }
        val remote = checkNotNull(resource.resource)
        check(expectedBytes == null || remote.size == expectedBytes) { "Размер файла отличается от ожидаемого" }

        val chunkSize = maxOf(minOf(segmentBytes, (remote.size / 4).coerceAtLeast(512 * 1024L)), 1 + (remote.size - 1) / 1024)
        val count = (1 + (remote.size - 1) / chunkSize).toInt()
        fun length(index: Int): Long = minOf(chunkSize, remote.size - index * chunkSize)
        val key = fingerprint(source, options.routeKey, options.userAgent, remote.url.resourceLocation(),
            remote.validator.value, remote.size, chunkSize)
        val offsets = readCheckpoint(checkpoint, partial, key, remote.size, count, ::length)
        if (offsets.all { it == 0L }) {
            Files.deleteIfExists(checkpoint.toPath())
            RandomAccessFile(partial, "rw").use {
                it.setLength(0)
                it.setLength(remote.size)
            }
        }
        val state = SegmentProgress(progress, remote.size, offsets)
        state.reportSaved()
        val initialWorkers = if (isMetered() || remote.size / segmentBytes < 2) 1 else options.maxConnections.coerceIn(1, 4)
        val secondary = if (initialWorkers > 1 && options.allowMobileSegments && !options.unmeteredOnly &&
            options.proxy == Proxy.NO_PROXY && remote.url.protocol == "https"
        ) secondaryNetwork() else null

        suspend fun runWorkers(workers: Int) = coroutineScope {
            val pending = (0 until count).filter { offsets[it] < length(it) }
            val next = AtomicInteger()
            repeat(minOf(workers, pending.size)) { worker ->
                launch {
                    var alternate = secondary.takeIf { worker == 1 }
                    while (true) {
                        val index = pending.getOrNull(next.getAndIncrement()) ?: break
                        val segmentStart = index * chunkSize
                        val size = length(index)
                        val end = segmentStart + size - 1
                        suspend fun fetch(network: SecondaryNetwork?) {
                            val saved = offsets[index]
                            val start = segmentStart + saved
                            withConnectionSlot(options) {
                                // A redirected CDN URL can expire or be signed for one specific range.
                                request(source, options, "bytes=$start-$end", remote.validator.value, network) { conn, status ->
                                    if (status == 200 || status == 416) throw RangeChanged()
                                    if (status != 206) throw IOException("Сервер вернул HTTP $status")
                                    val returnedValidator = conn.getHeaderField(remote.validator.header)?.trim()
                                    if (readRange(conn) != Range(start, end, remote.size) ||
                                        conn.url.resourceLocation() != remote.url.resourceLocation() ||
                                        (returnedValidator != null && returnedValidator != remote.validator.value) || !identityEncoding(conn)
                                    ) throw RangeChanged()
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
                            }
                        }
                        retry {
                            val route = alternate
                            if (route != null && !interactive()) {
                                try {
                                    mobileConnection.withPermit { fetch(route) }
                                    return@retry
                                } catch (failure: IOException) {
                                    if (failure is Throttled) throw failure
                                    alternate = null
                                }
                            }
                            fetch(null)
                        }
                    }
                }
            }
        }
        try {
            runWorkers(initialWorkers)
        } catch (limited: Throttled) {
            if (limited.delayMs > MAX_RETRY_WAIT_MS) throw limited
            delay(limited.delayMs)
            state.reportSaved()
            runWorkers(1)
        }
        return Progress(remote.size, remote.size, true).also { progress.emit(it, force = true) }
    }

    private data class Probe(val resource: Resource? = null, val full: Progress? = null)

    private suspend fun fullDownload(
        source: String, partial: File, options: Options, expectedBytes: Long?, progress: ProgressReporter,
    ): Progress = retry(allowThrottleRetry = true) {
        withConnectionSlot(options) {
            request(source, options) { conn, status ->
                if (status != 200) throw IOException("Сервер вернул HTTP $status")
                copyFull(conn, partial, expectedBytes, options, progress)
            }
        }
    }

    private fun copyFull(
        conn: HttpURLConnection, partial: File, expectedBytes: Long?, options: Options, progress: ProgressReporter,
    ): Progress {
        val declared = conn.contentLengthLong.takeIf { it >= 0 }
        check(identityEncoding(conn)) { "Сервер вернул неожиданное кодирование файла" }
        check(expectedBytes == null || declared == null || declared == expectedBytes) {
            "Размер файла отличается от ожидаемого"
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
        conn: HttpURLConnection, file: RandomAccessFile, expected: Long?, options: Options,
        network: SecondaryNetwork? = null, progress: (Long) -> Unit,
    ): Long {
        var written = 0L
        val buffer = ByteArray(64 * 1024)
        conn.inputStream.use { input ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (options.unmeteredOnly && isMetered()) throw IOException(UNMETERED_REQUIRED)
                if (network != null && (!network.available() || interactive())) {
                    throw IOException("Дополнительная сеть недоступна")
                }
                val read = input.read(buffer)
                if (read < 0) break
                if (expected != null && read > expected - written) throw IOException("Сервер прислал лишние данные")
                file.write(buffer, 0, read)
                written += read
                progress(written)
            }
        }
        if (expected != null && written != expected) throw EOFException("Файл получен не полностью")
        return written
    }

    private suspend fun <T> withConnectionSlot(options: Options, block: () -> T): T {
        suspend fun connect() = connections.withPermit {
            if (options.unmeteredOnly && isMetered()) throw IOException(UNMETERED_REQUIRED)
            runInterruptible { block() }
        }
        return if (interactive() || isMetered()) interactiveConnection.withPermit { connect() } else connect()
    }

    private data class Metering(val at: Long, val value: Boolean)
    @Volatile private var metering: Metering? = null

    private fun isMetered(): Boolean {
        val now = System.nanoTime()
        val sample = metering
        if (sample != null && now - sample.at < 250_000_000) return sample.value
        return metered().also { metering = Metering(now, it) }
    }

    private fun <T> request(
        source: String, options: Options, range: String? = null, etag: String? = null,
        network: SecondaryNetwork? = null,
        read: (HttpURLConnection, Int) -> T,
    ): T = HttpProxyAuthentication.use(options.proxy, options.proxyCredentials).use {
        var url = URL(source)
        repeat(6) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(url.protocol in setOf("https", "http")) { "Допустимы только ссылки HTTP и HTTPS" }
            if (network != null && (url.protocol != "https" || !network.available() || interactive())) {
                throw IOException("Дополнительная сеть недоступна")
            }
            val conn = (network?.open?.invoke(url) ?: url.openConnection(options.proxy) as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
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
            try {
                val code = conn.responseCode
                if (code == 429 || code == 503) throw Throttled(retryDelay(conn.getHeaderField("Retry-After")), code)
                if (code in REDIRECTS) {
                    val location = conn.getHeaderField("Location")?.takeIf(String::isNotBlank)
                        ?: throw IOException("Сервер вернул пустое перенаправление")
                    val next = URL(url, location)
                    if (url.protocol == "https" && next.protocol != "https") throw IOException("Перенаправление на HTTP")
                    url = next
                } else {
                    return@use read(conn, code)
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Слишком много перенаправлений")
    }

    private suspend fun <T> retry(allowThrottleRetry: Boolean = false, action: suspend () -> T): T {
        repeat(3) { attempt ->
            try {
                return action()
            } catch (e: IOException) {
                val wait = when (e) {
                    is Throttled -> e.delayMs.takeIf { allowThrottleRetry && attempt == 0 && it <= MAX_RETRY_WAIT_MS }
                    is EOFException, is SocketException, is SocketTimeoutException -> 300L shl attempt
                    else -> null
                }
                if (wait == null || attempt == 2) throw e
                delay(wait)
            }
        }
        error("Исчерпаны попытки загрузки")
    }

    private fun readRange(conn: HttpURLConnection): Range? {
        val match = CONTENT_RANGE.matchEntire(conn.getHeaderField("Content-Range")?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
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
            ?.takeIf { modified > 0 && conn.date - modified >= 60_000 }
            ?.let { Validator("Last-Modified", it) }
    }

    private fun identityEncoding(conn: HttpURLConnection): Boolean =
        conn.contentEncoding.let { it == null || it.equals("identity", ignoreCase = true) }

    private fun URL.resourceLocation(): String = "$protocol://$host:${if (port >= 0) port else defaultPort}$path"

    private fun readCheckpoint(
        file: File, partial: File, key: String, size: Long, count: Int, length: (Int) -> Long,
    ): LongArray {
        val offsets = LongArray(count)
        if (!file.isFile || file.length() > 32_768 || !partial.isFile || partial.length() != size) return offsets
        val properties = Properties()
        try {
            file.inputStream().use(properties::load)
        } catch (_: IOException) {
            return offsets
        } catch (_: IllegalArgumentException) {
            return offsets
        }
        if (properties.getProperty("key") != key) return offsets
        val saved = properties.getProperty("offsets")
        if (saved != null) {
            saved.split(',').take(count).forEachIndexed { index, value ->
                offsets[index] = value.toLongOrNull()?.takeIf { it in 0..length(index) } ?: 0
            }
        } else {
            properties.getProperty("chunks", "").split(',').mapNotNull { it.toIntOrNull() }
                .filter { it in 0 until count }.forEach { offsets[it] = length(it) }
        }
        return offsets
    }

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
        if (seconds != null) return seconds.coerceIn(1L, Long.MAX_VALUE / 1000) * 1000
        val date = runCatching { ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
        return date?.let { (it.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(500) } ?: 1_000
    }

    private class ProgressReporter(val deliver: (Progress) -> Unit) {
        private var lastAt = Long.MIN_VALUE
        private var latest: Progress? = null
        private val rate = TransferRate()

        @Synchronized
        fun emit(progress: Progress, force: Boolean = false) {
            latest = progress
            val now = System.nanoTime() / 1_000_000
            if (force || lastAt == Long.MIN_VALUE || now - lastAt >= 250L) {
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
        val reporter: ProgressReporter, val total: Long, private val offsets: LongArray,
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
        const val MAX_RETRY_WAIT_MS = 15_000L
        const val CHECKPOINT_BYTES = 1024 * 1024L
        const val UNMETERED_REQUIRED = "Для загрузки модели нужна нетарифицируемая сеть"
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    }
}
