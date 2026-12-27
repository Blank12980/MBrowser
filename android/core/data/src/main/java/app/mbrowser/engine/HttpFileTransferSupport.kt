package app.mbrowser.engine

import app.mbrowser.core.data.R
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

internal const val DEFAULT_SEGMENT_BYTES = 4L * 1024 * 1024
internal const val MIN_CHUNK_BYTES = 512 * 1024L
internal const val MAX_CHUNKS = 1024
internal const val DEFAULT_MAX_CONNECTIONS = 4
internal const val COPY_BUFFER_BYTES = 64 * 1024
internal const val METER_CACHE_NS = 250_000_000L
internal const val CONNECT_TIMEOUT_MS = 15_000
internal const val READ_TIMEOUT_MS = 30_000
internal const val MAX_REDIRECTS = 6
internal const val MAX_RETRY_ATTEMPTS = 3
internal const val BACKOFF_BASE_MS = 300L
internal const val MIN_VALIDATOR_AGE_MS = 60_000L
internal const val MAX_CHECKPOINT_BYTES = 32_768L
internal const val MAX_RETRY_WAIT_MS = 15_000L
internal const val CHECKPOINT_BYTES = 1024 * 1024L
internal const val MS_PER_SECOND = 1_000L
internal const val MIN_RETRY_DELAY_MS = 500L
internal const val TRANSFER_NANOS_PER_MS = 1_000_000L
internal const val PROGRESS_REPORT_INTERVAL_MS = 250L
internal const val TRANSFER_HTTP_OK = 200
internal const val HTTP_PARTIAL = 206
internal const val HTTP_RANGE_UNSATISFIABLE = 416
internal const val HTTP_TOO_MANY = 429
internal const val HTTP_UNAVAILABLE = 503
internal const val RANGE_TOTAL_GROUP = 3
internal val ALLOWED_PROTOCOLS = setOf("https", "http")
internal val REDIRECTS = setOf(301, 302, 303, 307, 308)
internal val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

internal fun unmeteredRequiredMessage(): String = dataStr(
    R.string.transfer_err_unmetered,
    "An unmetered network is required to download this model",
)

internal data class TransferRange(val start: Long, val end: Long, val total: Long)
internal data class TransferValidator(val header: String, val value: String)
internal data class TransferResource(val url: URL, val size: Long, val validator: TransferValidator)
internal class RangeChanged : IOException()
internal class Throttled(val delayMs: Long, code: Int) : IOException(
    dataStr(R.string.transfer_err_http, "Server returned HTTP %1\$d", code),
)

internal object HttpFileTransferSupport {
    fun readRange(conn: HttpURLConnection): TransferRange? {
        val match = CONTENT_RANGE.matchEntire(conn.getHeaderField("Content-Range")?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[RANGE_TOTAL_GROUP].toLongOrNull() ?: return null
        return TransferRange(start, end, total).takeIf { start <= end && end < total }
    }

    fun rangeValidator(conn: HttpURLConnection): TransferValidator? {
        val etag = conn.getHeaderField("ETag")?.trim()
        if (etag != null) {
            return etag.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
                ?.let { TransferValidator("ETag", it) }
        }
        val modified = conn.lastModified
        return conn.getHeaderField("Last-Modified")?.trim()
            ?.takeIf { modified > 0 && conn.date - modified >= MIN_VALIDATOR_AGE_MS }
            ?.let { TransferValidator("Last-Modified", it) }
    }

    fun identityEncoding(conn: HttpURLConnection): Boolean =
        conn.contentEncoding.let { it == null || it.equals("identity", ignoreCase = true) }

    fun resourceLocation(url: URL): String =
        "${url.protocol}://${url.host}:${if (url.port >= 0) url.port else url.defaultPort}${url.path}"

    fun readCheckpoint(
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

    fun writeCheckpoint(file: File, key: String, offsets: LongArray) {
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

    fun fingerprint(vararg fields: Any): String = MessageDigest.getInstance("SHA-256")
        .digest(fields.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }

    fun retryDelay(header: String?): Long {
        val seconds = header?.trim()?.toLongOrNull()
        if (seconds != null) return seconds.coerceIn(1L, Long.MAX_VALUE / MS_PER_SECOND) * MS_PER_SECOND
        val date = runCatching { ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()
        return date?.let { (it.toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(MIN_RETRY_DELAY_MS) }
            ?: MS_PER_SECOND
    }
}

internal class TransferProgressReporter(val deliver: (HttpFileTransfer.Progress) -> Unit) {
    private var lastAt = Long.MIN_VALUE
    private var latest: HttpFileTransfer.Progress? = null
    private val rate = TransferRate()

    @Synchronized
    fun emit(progress: HttpFileTransfer.Progress, force: Boolean = false) {
        latest = progress
        val now = System.nanoTime() / TRANSFER_NANOS_PER_MS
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

internal class TransferSegmentProgress(
    val reporter: TransferProgressReporter,
    val total: Long,
    private val offsets: LongArray,
) {
    private val received = offsets.copyOf()
    private var bytes = received.sum()

    @Synchronized fun update(index: Int, value: Long) {
        bytes += value - received[index]
        received[index] = value
        reporter.emit(HttpFileTransfer.Progress(bytes, total, true))
    }

    @Synchronized fun reportSaved() {
        offsets.copyInto(received)
        bytes = offsets.sum()
        reporter.emit(HttpFileTransfer.Progress(bytes, total, true), force = true)
    }
}
