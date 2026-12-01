package app.mbrowser.engine

import android.util.Base64
import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * HTTP Range-resumable download manager supporting Pause/Resume, proxy routing,
 * redirects, and live progress callbacks.
 */
class DownloadManagerEngine(
    private val scope: CoroutineScope,
    private val downloadsDir: File,
    private val onUpdate: (DownloadTaskEntry) -> Unit,
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val proxyCredsByHostPort = ConcurrentHashMap<String, PasswordAuthentication>()

    init {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                if (requestorType != RequestorType.PROXY) return null
                val host = requestingHost?.lowercase().orEmpty()
                return proxyCredsByHostPort["$host:$requestingPort"]
                    ?: proxyCredsByHostPort.values.firstOrNull()
            }
        })
    }

    fun startOrResume(
        entry: DownloadTaskEntry,
        proxyHost: String? = null,
        proxyPort: Int = 0,
        isSocks: Boolean = false,
        proxyUser: String? = null,
        proxyPass: String? = null,
        userAgent: String? = null,
    ) {
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            downloadsDir.mkdirs()
            val targetFile = File(entry.localPath.ifBlank { File(downloadsDir, entry.filename).absolutePath })
            targetFile.parentFile?.mkdirs()
            var downloaded = if (targetFile.exists()) targetFile.length() else 0L

            try {
                val proxy = if (!proxyHost.isNullOrBlank() && proxyPort > 0) {
                    if (!proxyUser.isNullOrBlank()) {
                        proxyCredsByHostPort["${proxyHost.lowercase()}:$proxyPort"] =
                            PasswordAuthentication(proxyUser, (proxyPass ?: "").toCharArray())
                    }
                    Proxy(
                        if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                        InetSocketAddress(proxyHost, proxyPort)
                    )
                } else {
                    Proxy.NO_PROXY
                }

                val effectiveUa = userAgent?.takeIf { it.isNotBlank() }
                    ?: "Mozilla/5.0 (Android 15; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"

                fun openFollowingRedirects(urlStr: String, rangeFrom: Long): HttpURLConnection {
                    var currentUrl = urlStr
                    for (hop in 0..5) {
                        val conn = (URL(currentUrl).openConnection(proxy) as HttpURLConnection).apply {
                            connectTimeout = 15_000
                            readTimeout = 30_000
                            instanceFollowRedirects = false
                            setRequestProperty("User-Agent", effectiveUa)
                            if (!isSocks && !proxyUser.isNullOrBlank()) {
                                val creds = Base64.encodeToString(
                                    "$proxyUser:${proxyPass.orEmpty()}".toByteArray(),
                                    Base64.NO_WRAP
                                )
                                setRequestProperty("Proxy-Authorization", "Basic $creds")
                            }
                            if (rangeFrom > 0) {
                                setRequestProperty("Range", "bytes=$rangeFrom-")
                            }
                        }
                        val code = conn.responseCode
                        if (code in listOf(301, 302, 303, 307, 308)) {
                            val loc = conn.getHeaderField("Location")
                            conn.disconnect()
                            if (loc.isNullOrBlank()) return conn
                            currentUrl = URL(URL(currentUrl), loc).toString()
                            continue
                        }
                        return conn
                    }
                    throw IllegalStateException("Слишком много перенаправлений")
                }

                var conn = openFollowingRedirects(entry.sourceUrl, downloaded)
                if (conn.responseCode == 416 && downloaded > 0) {
                    conn.disconnect()
                    targetFile.delete()
                    downloaded = 0L
                    conn = openFollowingRedirects(entry.sourceUrl, 0L)
                }

                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IllegalStateException("Сервер вернул HTTP $code")
                }

                val resumable = code == HttpURLConnection.HTTP_PARTIAL ||
                    conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                if (code == HttpURLConnection.HTTP_OK && downloaded > 0) {
                    downloaded = 0L
                    if (targetFile.exists()) targetFile.delete()
                }
                val contentLen = conn.contentLengthLong
                val total = if (contentLen > 0) contentLen + downloaded else entry.totalBytes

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
                            if (isActive && now - lastNotify > 250) {
                                lastNotify = now
                                onUpdate(
                                    entry.copy(
                                        localPath = targetFile.absolutePath,
                                        downloadedBytes = downloaded,
                                        totalBytes = if (total > 0) total.coerceAtLeast(downloaded) else 0L,
                                        resumable = resumable,
                                        paused = false,
                                        completed = false,
                                        failedMessage = null,
                                    )
                                )
                            }
                        }
                    }
                }
                conn.disconnect()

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
                if (isActive) onUpdate(
                    entry.copy(
                        localPath = targetFile.absolutePath,
                        downloadedBytes = downloaded,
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

    fun pause(entry: DownloadTaskEntry) {
        cancel(entry.id)
        onUpdate(entry.copy(paused = true))
    }
}
