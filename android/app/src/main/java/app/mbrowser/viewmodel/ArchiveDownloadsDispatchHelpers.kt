package app.mbrowser.viewmodel

import android.net.Uri
import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.ProxyRouteBlocked
import app.mbrowser.engine.appStr
import java.io.File
import java.io.InputStream
import java.util.UUID

private const val MAX_DL_FILENAME_CHARS = 150
private const val DL_CHECKPOINT_INTERVAL_MS = 15_000L

internal data class DownloadStartArgs(
    val url: String,
    val filenameHint: String? = null,
    val responseBody: InputStream? = null,
    val expectedBytes: Long = -1L,
    val sourceTab: BrowserTabState? = null,
)

internal fun prepareAndDispatchDownload(
    args: DownloadStartArgs,
    state: UiStateHolder,
    downloadsDirectory: File,
    downloadManager: DownloadManagerEngine,
    onUpsertDownload: (DownloadTaskEntry) -> Unit,
    onResumeDownload: (DownloadTaskEntry, Boolean) -> Unit,
    onValidateUrl: (String) -> Boolean,
) {
    val effectiveUrl = args.url.trim()
    val uri = Uri.parse(effectiveUrl)
    if (!onValidateUrl(effectiveUrl)) {
        runCatching { args.responseBody?.close() }
        state.setStatus(appStr(R.string.download_enter_http_url, "Enter an HTTP or HTTPS file URL"))
        return
    }
    val fallbackName = "download_${System.currentTimeMillis()}.bin"
    val name = (args.filenameHint?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: fallbackName)
        .substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\p{Cntrl}:*?\"<>|]"), "_")
        .takeLast(MAX_DL_FILENAME_CHARS).trim().takeUnless { it == "." || it == ".." }.orEmpty().ifBlank { fallbackName }
    val id = "dl-${UUID.randomUUID()}"
    val st = state.value
    val origin = args.sourceTab ?: st.activeTab
    val route = if (args.sourceTab != null) st.proxyRouting().downloadRoute(effectiveUrl, args.sourceTab)
    else st.proxyRouting().resolve(effectiveUrl, origin.incognito, origin.incognitoProxyEnabled)
    if (route.blocked) {
        runCatching { args.responseBody?.close() }
        state.setStatus(app.mbrowser.engine.PROXY_BLOCKED_MESSAGE)
        return
    }
    val entry = DownloadTaskEntry(
        id = id,
        filename = name,
        sourceUrl = effectiveUrl,
        localPath = File(File(downloadsDirectory, id), name).absolutePath,
        totalBytes = args.expectedBytes.coerceAtLeast(0L),
        resumable = args.responseBody == null,
        notificationPrivate = origin.incognito,
        requiredProxyId = route.profile?.id?.takeIf { st.proxyKillSwitch },
    )
    if (args.responseBody != null) {
        onUpsertDownload(entry)
        downloadManager.saveDirectStream(entry, args.responseBody, args.expectedBytes)
    } else {
        onResumeDownload(entry, origin.incognitoProxyEnabled)
    }
}

internal fun resumeFileDownloadHelper(
    item: DownloadTaskEntry,
    privateEnabled: Boolean,
    state: UiStateHolder,
    proxyPort: ProxyResolutionPort,
    downloadManager: DownloadManagerEngine,
    onUpsertDownload: (DownloadTaskEntry) -> Unit,
) {
    if (downloadManager.isRunning(item.id)) return
    val reset = item.copy(
        downloadedBytes = if (item.resumable) item.downloadedBytes else 0L,
        failedMessage = null,
        paused = false,
        speedBytesPerSec = 0L,
    )
    val st = state.value
    val policy = st.proxyRouting()
    val proxy = try {
        item.requiredProxyId?.takeIf { st.proxyKillSwitch }?.let { policy.route(it).checkedProfile() }
            ?: proxyPort.resolveEffectiveProxyForUrl(
                url = item.sourceUrl,
                incognito = item.notificationPrivate,
                privateProxyEnabled = privateEnabled,
                state = st,
            )
    } catch (error: ProxyRouteBlocked) {
        onUpsertDownload(reset.copy(failedMessage = error.message, paused = true))
        state.setStatus(error.message)
        return
    }
    onUpsertDownload(reset)
    downloadManager.startOrResume(
        entry = reset,
        proxyHost = proxy?.host,
        proxyPort = proxy?.port ?: 0,
        isSocks = proxy?.protocol == ProxyProtocol.SOCKS5,
        proxyUser = proxy?.username,
        proxyPass = proxy?.password,
        userAgent = state.value.fingerprintConfig.customUserAgent,
        maxConnections = state.value.concurrencySettings.downloadConnections,
        allowMobileSegments = st.concurrencySettings.downloadOverWifiAndMobile,
        checkDestination = if (proxy != null) null else policy.checkDirectDestination(item.notificationPrivate, privateEnabled),
    )
}

internal fun restoreFileDownloadHelper(
    item: DownloadTaskEntry,
    downloadManager: DownloadManagerEngine,
): DownloadTaskEntry {
    if (item.kind != "file" || item.completed || downloadManager.isRunning(item.id)) return item
    val published = File(item.localPath)
    val completeSize = item.totalBytes > 0L && published.length() == item.totalBytes
    return if (published.parentFile?.name == item.id && published.isFile && completeSize) {
        val bytes = published.length()
        item.copy(downloadedBytes = bytes, totalBytes = bytes, completed = true, paused = false, failedMessage = null)
    } else {
        item.copy(paused = true)
    }
}

internal fun upsertDownloadHelper(
    entry: DownloadTaskEntry,
    state: UiStateHolder,
    downloadCheckpointAt: MutableMap<String, Long>,
    showNotification: (DownloadTaskEntry) -> Unit,
    persistActiveProfile: () -> Unit,
) {
    showNotification(entry)
    val previous = state.value.downloads.firstOrNull { it.id == entry.id }
    state.update { st ->
        val exists = st.downloads.any { it.id == entry.id }
        val list = if (exists) st.downloads.map { if (it.id == entry.id) entry else it } else listOf(entry) + st.downloads
        st.copy(downloads = list)
    }
    val now = SystemClock.elapsedRealtime()
    val stateChanged = previous == null || previous.paused != entry.paused ||
        previous.completed != entry.completed
    val transition = stateChanged || previous.failedMessage != entry.failedMessage
    val running = !entry.paused && !entry.completed && entry.failedMessage == null
    if (!running) downloadCheckpointAt.remove(entry.id)
    val lastCheckpoint = downloadCheckpointAt[entry.id]
    val checkpointDue = lastCheckpoint == null || now - lastCheckpoint >= DL_CHECKPOINT_INTERVAL_MS
    if (transition || (running && checkpointDue)) {
        if (running) downloadCheckpointAt[entry.id] = now
        persistActiveProfile()
    }
}
