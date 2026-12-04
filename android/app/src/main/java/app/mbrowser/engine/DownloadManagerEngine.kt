package app.mbrowser.engine

import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap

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
    ) {
        val job = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
            val runningJob = coroutineContext[Job]
            val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
            var current = entry
            var lastNotify = 0L
            try {
                val proxy = if (!proxyHost.isNullOrBlank() && proxyPort > 0) {
                    Proxy(
                        if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                        InetSocketAddress.createUnresolved(proxyHost, proxyPort),
                    )
                } else {
                    Proxy.NO_PROXY
                }

                val effectiveUa = userAgent?.takeIf { it.isNotBlank() }
                    ?: "Mozilla/5.0 (Android 15; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
                val credentials = proxyUser?.takeIf(String::isNotBlank)
                    ?.let { HttpProxyCredentials(it, proxyPass.orEmpty()) }
                val options = HttpFileTransfer.Options(
                    proxy = proxy,
                    userAgent = effectiveUa,
                    proxyCredentials = credentials,
                    routeKey = "$proxy|$proxyUser|$proxyPass|${entry.notificationPrivate}",
                    maxConnections = maxConnections,
                    allowMobileSegments = allowMobileSegments && !entry.notificationPrivate,
                )
                val lock = fileLocks[Math.floorMod(targetFile.absolutePath.hashCode(), fileLocks.size)]
                lock.withLock {
                    val publishedSize = withContext(Dispatchers.IO) {
                        targetFile.takeIf { it.isFile && it.parentFile?.name == entry.id }?.length()
                    }
                    val result = if (publishedSize != null) {
                        HttpFileTransfer.Progress(publishedSize, publishedSize, entry.resumable)
                    } else transfer.download(entry.sourceUrl, targetFile, options) { progress ->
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
                        if (isActive && now - lastNotify >= PROGRESS_NOTIFY_INTERVAL_MS) {
                            lastNotify = now
                            val snapshot = current
                            scope.launch(Dispatchers.Main.immediate) {
                                if (activeJobs[entry.id] === runningJob && runningJob?.isActive == true) onUpdate(snapshot)
                            }
                        }
                    }
                    if (isActive && activeJobs[entry.id] === runningJob) onUpdate(
                        current.copy(
                            localPath = targetFile.absolutePath,
                            downloadedBytes = result.bytes,
                            totalBytes = result.total,
                            resumable = result.resumable,
                            paused = false,
                            completed = true,
                            failedMessage = null,
                        )
                    )
                }
            } catch (e: Exception) {
                if (isActive && activeJobs[entry.id] === runningJob) onUpdate(
                    current.copy(
                        localPath = targetFile.absolutePath,
                        paused = true,
                        completed = false,
                        failedMessage = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
                    )
                )
            }
        }
        activeJobs.put(entry.id, job)?.cancel()
        job.invokeOnCompletion { activeJobs.remove(entry.id, job) }
        job.start()
    }

    fun cancel(id: String) {
        activeJobs.remove(id)?.cancel()
    }

    fun isRunning(id: String): Boolean = activeJobs[id]?.isActive == true

    fun pause(entry: DownloadTaskEntry) {
        cancel(entry.id)
        onUpdate(entry.copy(paused = true, speedBytesPerSec = 0L))
    }
}
