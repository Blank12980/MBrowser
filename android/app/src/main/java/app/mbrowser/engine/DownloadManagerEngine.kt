package app.mbrowser.engine

import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * HTTP Range-resumable download manager supporting Pause/Resume, proxy routing,
 * and live progress callbacks.
 */
class DownloadManagerEngine(
    private val scope: CoroutineScope,
    private val downloadsDir: File,
    private val onUpdate: (DownloadTaskEntry) -> Unit,
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun startOrResume(
        entry: DownloadTaskEntry,
        proxyHost: String? = null,
        proxyPort: Int = 0,
        isSocks: Boolean = false,
    ) {
        activeJobs[entry.id]?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            downloadsDir.mkdirs()
            val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
            var downloaded = if (targetFile.exists()) targetFile.length() else 0L

            try {
                val proxy = if (!proxyHost.isNullOrBlank() && proxyPort > 0) {
                    Proxy(
                        if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                        InetSocketAddress(proxyHost, proxyPort)
                    )
                } else {
                    Proxy.NO_PROXY
                }

                val conn = (URL(entry.sourceUrl).openConnection(proxy) as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    if (downloaded > 0) {
                        setRequestProperty("Range", "bytes=$downloaded-")
                    }
                }

                val code = conn.responseCode
                val resumable = code == HttpURLConnection.HTTP_PARTIAL ||
                    conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                if (code == HttpURLConnection.HTTP_OK && downloaded > 0) {
                    downloaded = 0L
                }
                val contentLen = conn.contentLengthLong
                val total = if (contentLen > 0) contentLen + downloaded else entry.totalBytes.coerceAtLeast(downloaded)

                RandomAccessFile(targetFile, "rw").use { raf ->
                    raf.seek(downloaded)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(16 * 1024)
                        var lastNotify = 0L
                        while (isActive) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            raf.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastNotify > 250) {
                                lastNotify = now
                                onUpdate(
                                    entry.copy(
                                        localPath = targetFile.absolutePath,
                                        downloadedBytes = downloaded,
                                        totalBytes = total.coerceAtLeast(downloaded),
                                        resumable = resumable,
                                        paused = false,
                                        completed = false,
                                    )
                                )
                            }
                        }
                    }
                }

                if (isActive) {
                    onUpdate(
                        entry.copy(
                            localPath = targetFile.absolutePath,
                            downloadedBytes = downloaded,
                            totalBytes = downloaded,
                            resumable = resumable,
                            paused = false,
                            completed = true,
                            failedMessage = null,
                        )
                    )
                }
            } catch (e: Exception) {
                onUpdate(
                    entry.copy(
                        localPath = targetFile.absolutePath,
                        downloadedBytes = downloaded,
                        paused = true,
                        completed = false,
                        failedMessage = e.message ?: "Ошибка загрузки",
                    )
                )
            }
        }
        activeJobs[entry.id] = job
    }

    fun pause(entry: DownloadTaskEntry) {
        activeJobs.remove(entry.id)?.cancel()
        onUpdate(entry.copy(paused = true))
    }
}
