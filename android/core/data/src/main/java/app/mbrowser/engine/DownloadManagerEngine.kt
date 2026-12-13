package app.mbrowser.engine

import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-scoped registry keeping track of running [DownloadManagerEngine] transfers
 * so [app.mbrowser.engine.FileDownloadService] survives Activity/ViewModel recreation.
 */
object DownloadRuntimeRegistry {
    val processScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _activeDownloads = MutableStateFlow<Map<String, DownloadTaskEntry>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, DownloadTaskEntry>> = _activeDownloads.asStateFlow()

    @Volatile
    var onStartService: (() -> Unit)? = null

    @Volatile
    var activeEngine: DownloadManagerEngine? = null

    fun markStarted(entry: DownloadTaskEntry) {
        val wasEmpty = _activeDownloads.value.isEmpty()
        _activeDownloads.update { it + (entry.id to entry) }
        if (wasEmpty) onStartService?.invoke()
    }

    fun updateEntry(entry: DownloadTaskEntry) {
        if (entry.completed || entry.paused || entry.failedMessage != null) {
            _activeDownloads.update { it - entry.id }
        } else {
            _activeDownloads.update { current ->
                if (entry.id in current) current + (entry.id to entry) else current
            }
        }
    }

    fun remove(id: String) {
        _activeDownloads.update { it - id }
    }

    fun pauseAllActive() {
        val engine = activeEngine ?: return
        _activeDownloads.value.values.toList().forEach { entry ->
            if (entry.resumable) engine.pause(entry) else engine.cancel(entry.id)
        }
    }
}

/**
 * HTTP Range-resumable download manager supporting Pause/Resume, proxy routing,
 * redirects, and live progress callbacks.
 */
class DownloadManagerEngine(
    private val scope: CoroutineScope,
    private val downloadsDir: File,
    private val onUpdate: (DownloadTaskEntry) -> Unit,
    private val transfer: HttpFileTransfer = HttpFileTransfer(),
) {
    private companion object {
        const val PROGRESS_NOTIFY_INTERVAL_MS = 500L
        const val STREAM_COPY_BUF_BYTES = 16_384
        const val MILLIS_PER_SEC = 1_000L
    }

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val fileLocks = Array(32) { Mutex() }

    fun startOrResume(
        entry: DownloadTaskEntry,
        proxyHost: String? = null,
        proxyPort: Int = 0,
        isSocks: Boolean = false,
        proxyUser: String? = null,
        proxyPass: String? = null,
        userAgent: String? = null,
        maxConnections: Int = 4,
        allowMobileSegments: Boolean = false,
        checkDestination: ((String) -> Unit)? = null,
    ) {
        val job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val runningJob = coroutineContext[Job]
            val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
            try {
                val options = buildOptions(
                    entry,
                    proxyHost,
                    proxyPort,
                    isSocks,
                    proxyUser,
                    proxyPass,
                    userAgent,
                    maxConnections,
                    allowMobileSegments,
                ).copy(checkDestination = checkDestination)
                executeDownloadJob(entry, runningJob, targetFile, options)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                publishFailure(entry, runningJob, targetFile, e)
            } catch (e: IllegalStateException) {
                publishFailure(entry, runningJob, targetFile, e)
            }
        }
        activeJobs.put(entry.id, job)?.cancel()
        DownloadRuntimeRegistry.activeEngine = this
        DownloadRuntimeRegistry.markStarted(entry)
        job.invokeOnCompletion {
            activeJobs.remove(entry.id, job)
            if (activeJobs[entry.id] == null) DownloadRuntimeRegistry.remove(entry.id)
        }
        job.start()
    }

    private fun buildOptions(
        entry: DownloadTaskEntry,
        proxyHost: String?,
        proxyPort: Int,
        isSocks: Boolean,
        proxyUser: String?,
        proxyPass: String?,
        userAgent: String?,
        maxConnections: Int,
        allowMobileSegments: Boolean,
    ): HttpFileTransfer.Options {
        val proxy = if (!proxyHost.isNullOrBlank() && proxyPort > 0) {
            Proxy(
                if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved(proxyHost.trim().removeSurrounding("[", "]"), proxyPort),
            )
        } else {
            Proxy.NO_PROXY
        }
        val effectiveUa = userAgent?.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Android 15; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
        val credentials = proxyUser?.takeIf(String::isNotBlank)
            ?.let { HttpProxyCredentials(it, proxyPass.orEmpty()) }
        return HttpFileTransfer.Options(
            proxy = proxy,
            userAgent = effectiveUa,
            proxyCredentials = credentials,
            routeKey = "$proxy|$proxyUser|$proxyPass|${entry.notificationPrivate}",
            maxConnections = maxConnections,
            allowMobileSegments = allowMobileSegments && !entry.notificationPrivate,
        )
    }

    private suspend fun executeDownloadJob(
        entry: DownloadTaskEntry,
        runningJob: Job?,
        targetFile: File,
        options: HttpFileTransfer.Options,
    ) {
        var current = entry
        var lastNotify = 0L
        val lock = fileLocks[Math.floorMod(targetFile.absolutePath.hashCode(), fileLocks.size)]
        lock.withLock {
            val publishedSize = withContext(Dispatchers.IO) {
                targetFile.takeIf { it.isFile && it.parentFile?.name == entry.id }?.length()
            }
            val result = if (publishedSize != null) {
                HttpFileTransfer.Progress(publishedSize, publishedSize, entry.resumable)
            } else {
                transfer.download(entry.sourceUrl, targetFile, options) { progress ->
                    current = entry.copy(
                        localPath = targetFile.absolutePath,
                        downloadedBytes = progress.bytes,
                        totalBytes = progress.total,
                        speedBytesPerSec = progress.speedBytesPerSec,
                        resumable = progress.resumable,
                        paused = false,
                        completed = false,
                        failedMessage = null,
                    )
                    val now = System.currentTimeMillis()
                    if (runningJob?.isActive == true && now - lastNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
                        lastNotify = now
                        val snapshot = current
                        DownloadRuntimeRegistry.updateEntry(snapshot)
                        scope.launch(Dispatchers.Main.immediate) {
                            if (activeJobs[entry.id] === runningJob && runningJob.isActive) onUpdate(snapshot)
                        }
                    }
                }
            }
            if (runningJob?.isActive == true && activeJobs[entry.id] === runningJob) {
                val done = current.copy(
                    localPath = targetFile.absolutePath,
                    downloadedBytes = result.bytes,
                    totalBytes = result.total,
                    resumable = result.resumable,
                    paused = false,
                    completed = true,
                    failedMessage = null,
                )
                DownloadRuntimeRegistry.updateEntry(done)
                onUpdate(done)
            }
        }
    }

    private fun publishFailure(
        entry: DownloadTaskEntry,
        runningJob: Job?,
        targetFile: File,
        e: Exception,
    ) {
        if (runningJob?.isActive == true && activeJobs[entry.id] === runningJob) {
            val failed = entry.copy(
                localPath = targetFile.absolutePath,
                paused = true,
                completed = false,
                failedMessage = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
            )
            DownloadRuntimeRegistry.updateEntry(failed)
            onUpdate(failed)
        }
    }

    fun saveDirectStream(
        entry: DownloadTaskEntry,
        body: InputStream,
        expectedBytes: Long = -1L,
    ) {
        val job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val runningJob = coroutineContext[Job]
            val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
            try {
                executeDirectStreamJob(entry, runningJob, targetFile, body, expectedBytes)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                publishFailure(entry, runningJob, targetFile, e)
            } finally {
                runCatching { body.close() }
            }
        }
        activeJobs.put(entry.id, job)?.cancel()
        DownloadRuntimeRegistry.activeEngine = this
        DownloadRuntimeRegistry.markStarted(entry)
        job.invokeOnCompletion {
            activeJobs.remove(entry.id, job)
            if (activeJobs[entry.id] == null) DownloadRuntimeRegistry.remove(entry.id)
        }
        job.start()
    }

    private suspend fun executeDirectStreamJob(
        entry: DownloadTaskEntry,
        runningJob: Job?,
        targetFile: File,
        body: InputStream,
        expectedBytes: Long,
    ) {
        val lock = fileLocks[Math.floorMod(targetFile.absolutePath.hashCode(), fileLocks.size)]
        lock.withLock {
            val totalWritten = withContext(Dispatchers.IO) {
                streamToPartAndCommit(entry, runningJob, targetFile, body, expectedBytes)
            }
            if (runningJob?.isActive == true && activeJobs[entry.id] === runningJob) {
                val resolvedTotal = if (expectedBytes > 0L) expectedBytes else totalWritten
                onUpdate(
                    entry.copy(
                        localPath = targetFile.absolutePath,
                        downloadedBytes = totalWritten,
                        totalBytes = resolvedTotal,
                        speedBytesPerSec = 0L,
                        resumable = false,
                        paused = false,
                        completed = true,
                        failedMessage = null,
                    ),
                )
            }
        }
    }

    private fun streamToPartAndCommit(
        entry: DownloadTaskEntry,
        runningJob: Job?,
        targetFile: File,
        body: InputStream,
        expectedBytes: Long,
    ): Long {
        targetFile.parentFile?.mkdirs()
        val partFile = File(targetFile.parentFile, "${targetFile.name}.mbrowser-part")
        var copied = 0L
        var lastNotify = 0L
        val startedAt = System.currentTimeMillis()
        val buf = ByteArray(STREAM_COPY_BUF_BYTES)
        partFile.outputStream().use { output ->
            while (runningJob?.isActive != false) {
                val n = body.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                copied += n
                val now = System.currentTimeMillis()
                if (now - lastNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
                    lastNotify = now
                    val elapsedMs = (now - startedAt).coerceAtLeast(1L)
                    val speed = copied * MILLIS_PER_SEC / elapsedMs
                    val snap = entry.copy(
                        localPath = targetFile.absolutePath,
                        downloadedBytes = copied,
                        totalBytes = expectedBytes.coerceAtLeast(0L),
                        speedBytesPerSec = speed,
                        resumable = false,
                        paused = false,
                        completed = false,
                        failedMessage = null,
                    )
                    scope.launch(Dispatchers.Main.immediate) {
                        if (activeJobs[entry.id] === runningJob && runningJob?.isActive == true) onUpdate(snap)
                    }
                }
            }
            output.flush()
        }
        if (runningJob?.isActive == false) {
            partFile.delete()
            throw kotlinx.coroutines.CancellationException("Download cancelled")
        }
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
        return copied
    }

    fun cancel(id: String) {
        DownloadRuntimeRegistry.remove(id)
        activeJobs.remove(id)?.cancel()
    }

    fun isRunning(id: String): Boolean = activeJobs[id]?.isActive == true

    fun pause(entry: DownloadTaskEntry) {
        cancel(entry.id)
        val paused = entry.copy(paused = true, speedBytesPerSec = 0L)
        DownloadRuntimeRegistry.updateEntry(paused)
        onUpdate(paused)
    }
}
