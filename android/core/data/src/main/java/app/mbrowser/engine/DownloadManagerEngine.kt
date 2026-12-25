package app.mbrowser.engine

import app.mbrowser.core.data.R
import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CancellationException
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
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
            if (entry.resumable) engine.pause(entry) else engine.interrupt(entry)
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
    private val latestEntries = ConcurrentHashMap<String, DownloadTaskEntry>()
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
        val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
        val hasResumeCheckpoint = entry.downloadedBytes > 0L || File("${targetFile.absolutePath}.mbrowser-part.ranges").isFile
        val initialEntry = entry.copy(
            localPath = targetFile.absolutePath,
            resumable = entry.resumable && hasResumeCheckpoint,
            paused = false,
            completed = false,
            failedMessage = null,
        )
        val job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val runningJob = coroutineContext[Job]
            try {
                val options = buildOptions(
                    initialEntry,
                    proxyHost,
                    proxyPort,
                    isSocks,
                    proxyUser,
                    proxyPass,
                    userAgent,
                    maxConnections,
                    allowMobileSegments,
                ).copy(checkDestination = checkDestination)
                executeDownloadJob(initialEntry, runningJob, targetFile, options)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                publishFailure(initialEntry, runningJob, targetFile, e)
            } catch (e: IllegalStateException) {
                publishFailure(initialEntry, runningJob, targetFile, e)
            }
        }
        latestEntries[entry.id] = initialEntry
        activeJobs.put(entry.id, job)?.cancel()
        DownloadRuntimeRegistry.activeEngine = this
        DownloadRuntimeRegistry.markStarted(initialEntry)
        job.invokeOnCompletion {
            if (activeJobs.remove(entry.id, job)) {
                latestEntries.remove(entry.id)
                DownloadRuntimeRegistry.remove(entry.id)
            }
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
                    if (activeJobs[entry.id] === runningJob) {
                        latestEntries[entry.id] = current
                        DownloadRuntimeRegistry.updateEntry(current)
                    }
                    val now = System.currentTimeMillis()
                    if (runningJob?.isActive == true && now - lastNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
                        lastNotify = now
                        val snapshot = current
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
                    speedBytesPerSec = 0L,
                    paused = false,
                    completed = true,
                    failedMessage = null,
                )
                latestEntries[entry.id] = done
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
            val base = latestEntries[entry.id] ?: entry
            val failed = base.copy(
                localPath = targetFile.absolutePath,
                paused = true,
                completed = false,
                speedBytesPerSec = 0L,
                failedMessage = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
            )
            latestEntries[entry.id] = failed
            DownloadRuntimeRegistry.updateEntry(failed)
            onUpdate(failed)
        }
    }

    fun saveDirectStream(
        entry: DownloadTaskEntry,
        body: InputStream,
        expectedBytes: Long = -1L,
    ) {
        val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
        val initialEntry = entry.copy(
            localPath = targetFile.absolutePath,
            totalBytes = if (expectedBytes >= 0L) expectedBytes else entry.totalBytes.coerceAtLeast(0L),
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            resumable = false,
            paused = false,
            completed = false,
            failedMessage = null,
        )
        val bodyClosed = AtomicBoolean(false)
        fun closeBodyOnce() {
            if (bodyClosed.compareAndSet(false, true)) runCatching { body.close() }
        }
        val job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val runningJob = coroutineContext[Job]
            try {
                executeDirectStreamJob(initialEntry, runningJob, targetFile, body, expectedBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                publishFailure(initialEntry, runningJob, targetFile, e)
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { closeBodyOnce() }
            }
        }
        latestEntries[entry.id] = initialEntry
        activeJobs.put(entry.id, job)?.cancel()
        DownloadRuntimeRegistry.activeEngine = this
        DownloadRuntimeRegistry.markStarted(initialEntry)
        job.invokeOnCompletion {
            if (!bodyClosed.get()) {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { closeBodyOnce() }
            }
            if (activeJobs.remove(entry.id, job)) {
                latestEntries.remove(entry.id)
                DownloadRuntimeRegistry.remove(entry.id)
            }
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
                val resolvedTotal = if (expectedBytes >= 0L) expectedBytes else totalWritten
                val done = entry.copy(
                    localPath = targetFile.absolutePath,
                    downloadedBytes = totalWritten,
                    totalBytes = resolvedTotal,
                    speedBytesPerSec = 0L,
                    resumable = false,
                    paused = false,
                    completed = true,
                    failedMessage = null,
                )
                latestEntries[entry.id] = done
                DownloadRuntimeRegistry.updateEntry(done)
                onUpdate(done)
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
                if (expectedBytes >= 0L && copied + n > expectedBytes) {
                    throw IOException(dataStr(R.string.transfer_err_excess_data, "Server sent more data than expected"))
                }
                output.write(buf, 0, n)
                copied += n
                lastNotify = emitStreamProgress(entry, runningJob, targetFile, copied, expectedBytes, startedAt, lastNotify)
            }
            output.flush()
        }
        verifyStreamCompleted(runningJob, partFile, copied, expectedBytes)
        commitPartFile(partFile, targetFile)
        return copied
    }

    private fun emitStreamProgress(
        entry: DownloadTaskEntry,
        runningJob: Job?,
        targetFile: File,
        copied: Long,
        expectedBytes: Long,
        startedAt: Long,
        lastNotify: Long,
    ): Long {
        val now = System.currentTimeMillis()
        val elapsedMs = (now - startedAt).coerceAtLeast(1L)
        val speed = copied * MILLIS_PER_SEC / elapsedMs
        val snap = entry.copy(
            localPath = targetFile.absolutePath,
            downloadedBytes = copied,
            totalBytes = if (expectedBytes >= 0L) expectedBytes else 0L,
            speedBytesPerSec = speed,
            resumable = false,
            paused = false,
            completed = false,
            failedMessage = null,
        )
        if (activeJobs[entry.id] === runningJob) {
            latestEntries[entry.id] = snap
            DownloadRuntimeRegistry.updateEntry(snap)
        }
        if (now - lastNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
            scope.launch(Dispatchers.Main.immediate) {
                if (activeJobs[entry.id] === runningJob && runningJob?.isActive == true) onUpdate(snap)
            }
            return now
        }
        return lastNotify
    }

    private fun verifyStreamCompleted(
        runningJob: Job?,
        partFile: File,
        copied: Long,
        expectedBytes: Long,
    ) {
        if (runningJob?.isActive == false) {
            partFile.delete()
            throw CancellationException("Download cancelled")
        }
        if (expectedBytes >= 0L && copied < expectedBytes) {
            partFile.delete()
            throw EOFException(dataStr(R.string.transfer_err_incomplete, "File download incomplete"))
        }
    }

    private fun commitPartFile(partFile: File, targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
    }

    fun cancelAndGetJob(id: String): Job? {
        DownloadRuntimeRegistry.remove(id)
        latestEntries.remove(id)
        val job = activeJobs.remove(id)
        job?.cancel()
        return job
    }

    fun cancel(id: String) {
        cancelAndGetJob(id)
    }

    fun isRunning(id: String): Boolean = activeJobs[id]?.isActive == true

    fun interrupt(
        entry: DownloadTaskEntry,
        reason: String = dataStr(R.string.transfer_err_interrupted, "Download interrupted"),
    ) {
        val latest = latestEntries[entry.id] ?: entry
        cancel(entry.id)
        val targetPath = latest.localPath.ifBlank { File(downloadsDir, latest.filename).absolutePath }
        File("${targetPath}.mbrowser-part").delete()
        val stopped = latest.copy(
            localPath = targetPath,
            downloadedBytes = 0L,
            resumable = false,
            paused = true,
            completed = false,
            speedBytesPerSec = 0L,
            failedMessage = reason,
        )
        DownloadRuntimeRegistry.updateEntry(stopped)
        onUpdate(stopped)
    }

    fun pause(entry: DownloadTaskEntry) {
        val latest = latestEntries[entry.id] ?: entry
        if (!latest.resumable) {
            interrupt(latest)
            return
        }
        cancel(entry.id)
        val paused = latest.copy(paused = true, speedBytesPerSec = 0L)
        DownloadRuntimeRegistry.updateEntry(paused)
        onUpdate(paused)
    }
}
