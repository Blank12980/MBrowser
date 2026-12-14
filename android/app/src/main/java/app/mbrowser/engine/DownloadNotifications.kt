package app.mbrowser.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.translation.ModelDownloadNotifier
import app.mbrowser.engine.translation.ModelTransferProgress

private const val PERCENT_SCALE = 100
private const val POST_NOTIFICATIONS_API = 33
private const val BYTES_IN_KB = 1024L
private const val BYTES_IN_MB_LONG = 1024L * 1024L
private const val BYTES_IN_MB_DOUBLE = 1024.0 * 1024.0

internal class DownloadNotifications(private val context: Context) : ModelDownloadNotifier {
    override val modelNotificationId: Int = MODEL_DOWNLOAD_ID
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        val channelName = appStr(R.string.downloads_channel_name, "Downloads")
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, channelName, NotificationManager.IMPORTANCE_LOW))
    }

    fun show(entry: DownloadTaskEntry) {
        if (!canShowDownloadNotification(entry)) return
        val running = !entry.completed && !entry.paused && entry.failedMessage == null
        val percent = downloadProgress(entry)?.let { (it * PERCENT_SCALE).toInt() }
        val progressInfo = buildDownloadProgressText(entry, running, percent)
        val intent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).setAction(OPEN_DOWNLOADS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(resolveDownloadTitle(entry))
            .setContentText(progressInfo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(progressInfo))
            .setOnlyAlertOnce(true)
            .setOngoing(running)
            .setAutoCancel(!running)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(intent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply { if (running) setProgress(PERCENT_SCALE, percent ?: 0, percent == null) }
            .build()
        runCatching { manager.notify(entry.id, NOTIFICATION_ID, notification) }
    }

    private fun canShowDownloadNotification(entry: DownloadTaskEntry): Boolean {
        if (entry.notificationPrivate || entry.kind != "file") return false
        if (Build.VERSION.SDK_INT < POST_NOTIFICATIONS_API) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun resolveDownloadTitle(entry: DownloadTaskEntry): String = when {
        entry.failedMessage != null -> appStr(R.string.download_notif_failed, "Download error")
        entry.completed -> appStr(R.string.download_notif_completed, "File downloaded")
        entry.paused -> appStr(R.string.download_notif_paused, "Download paused")
        else -> appStr(R.string.download_notif_active, "Downloading file")
    }

    private fun buildDownloadProgressText(
        entry: DownloadTaskEntry,
        running: Boolean,
        percent: Int?,
    ): String = buildString {
        append(entry.filename)
        if (running || entry.paused) {
            append(" · ")
            append(formatTransferBytes(entry.downloadedBytes))
            if (entry.totalBytes > 0) append(" / ${formatTransferBytes(entry.totalBytes)}")
            if (percent != null) append(" ($percent%)")
            downloadEta(entry)?.let { append(" · ~${formatTransferTime(it)}") }
        } else if (entry.completed && entry.totalBytes > 0) {
            append(" · ${formatTransferBytes(entry.totalBytes)}")
        }
    }

    fun remove(id: String) = manager.cancel(id, NOTIFICATION_ID)

    override fun modelsNotification(active: Collection<ModelTransferProgress>): Notification = models(active)

    fun models(active: Collection<ModelTransferProgress>): Notification {
        val model = active.singleOrNull()
        val percent = model?.percent
        val detail = if (active.isEmpty()) {
            appStr(R.string.download_models_connecting, "Connecting")
        } else {
            buildString {
                append(appStr(R.string.download_models_active_count, "Models downloading · %1\$d", active.size))
                model?.etaSeconds?.let { append(" · ~${formatTransferTime(it)}") }
            }
        }
        val action = if (active.any { it.packageId == OFFLINE_AGENT_ID }) OPEN_OFFLINE_AGENT_MODELS else OPEN_MODEL_CATALOG
        val intent = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(appStr(R.string.download_models_title, "Downloading models"))
            .setContentText(detail)
            .setContentIntent(intent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(PERCENT_SCALE, percent ?: 0, percent == null)
            .build()
    }

    override fun updateModels(active: Collection<ModelTransferProgress>) {
        runCatching { manager.notify(MODEL_DOWNLOAD_ID, models(active)) }
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 419
        const val OPEN_DOWNLOADS = "app.mbrowser.OPEN_DOWNLOADS"
        const val OPEN_MODEL_CATALOG = "app.mbrowser.OPEN_MODEL_CATALOG"
        const val OPEN_OFFLINE_AGENT_MODELS = "app.mbrowser.OPEN_OFFLINE_AGENT_MODELS"
        const val MODEL_DOWNLOAD_ID = 420
    }
}

internal fun downloadProgress(entry: DownloadTaskEntry): Float? =
    if (entry.completed) 1f else if (entry.totalBytes > 0)
        (entry.downloadedBytes.toDouble() / entry.totalBytes).toFloat().coerceIn(0f, 1f)
    else null

internal fun downloadEta(entry: DownloadTaskEntry): Long? =
    if (!entry.completed && !entry.paused && entry.failedMessage == null) {
        estimateTransferSeconds(entry.totalBytes - entry.downloadedBytes, entry.speedBytesPerSec)
    } else null

internal fun formatTransferBytes(bytes: Long): String = when {
    bytes < BYTES_IN_KB -> appStr(R.string.transfer_bytes_b, "%1\$d B", bytes)
    bytes < BYTES_IN_MB_LONG -> appStr(R.string.transfer_bytes_kb, "%1\$d KB", bytes / BYTES_IN_KB)
    else -> appStr(R.string.transfer_bytes_mb, "%1\$.1f MB", bytes / BYTES_IN_MB_DOUBLE)
}
