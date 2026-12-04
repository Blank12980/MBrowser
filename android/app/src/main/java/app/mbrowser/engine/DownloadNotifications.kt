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
import app.mbrowser.engine.translation.ModelTransferProgress

internal class DownloadNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, "Загрузки", NotificationManager.IMPORTANCE_LOW))
    }

    fun show(entry: DownloadTaskEntry) {
        if (entry.notificationPrivate || entry.kind != "file" ||
            Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val running = !entry.completed && !entry.paused && entry.failedMessage == null
        val title = when {
            entry.failedMessage != null -> "Ошибка загрузки"
            entry.completed -> "Файл скачан"
            entry.paused -> "Загрузка приостановлена"
            else -> "Скачивание файла"
        }
        val percent = downloadProgress(entry)?.let { (it * 100).toInt() }
        val progressInfo = buildString {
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
        val intent = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(OPEN_DOWNLOADS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(title)
            .setContentText(progressInfo)
            .setStyle(NotificationCompat.BigTextStyle().bigText(progressInfo))
            .setOnlyAlertOnce(true)
            .setOngoing(running)
            .setAutoCancel(!running)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(intent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .apply { if (running) setProgress(100, percent ?: 0, percent == null) }
            .build()
        runCatching { manager.notify(entry.id, NOTIFICATION_ID, notification) }
    }

    fun remove(id: String) = manager.cancel(id, NOTIFICATION_ID)

    fun models(active: Collection<ModelTransferProgress>): Notification {
        val model = active.singleOrNull()
        val percent = model?.percent
        val detail = if (active.isEmpty()) "Подключение" else buildString {
            append("Моделей в загрузке · ${active.size}")
            model?.etaSeconds?.let { append(" · ~${formatTransferTime(it)}") }
        }
        val action = if (active.any { it.packageId == OFFLINE_AGENT_ID }) OPEN_OFFLINE_AGENT_MODELS else OPEN_MODEL_CATALOG
        val intent = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle("Скачивание моделей")
            .setContentText(detail)
            .setContentIntent(intent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent ?: 0, percent == null)
            .build()
    }

    fun updateModels(active: Collection<ModelTransferProgress>) {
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
    bytes < 1024L -> "$bytes Б"
    bytes < 1024L * 1024L -> "${bytes / 1024L} КБ"
    else -> String.format(java.util.Locale.US, "%.1f МБ", bytes / (1024.0 * 1024.0))
}
