package app.mbrowser.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.mbrowser.MainActivity
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val DOWNLOAD_FGS_ID = 421
private const val CHANNEL_ID = "downloads"
private const val REFRESH_INTERVAL_MS = 750L
private const val PERCENT_SCALE = 100

/**
 * Foreground data-sync service keeping long file downloads alive when the app moves to background.
 * Incognito downloads are masked in notifications and never reveal file names.
 */
class FileDownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                appStr(R.string.downloads_channel_name, "Downloads"),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val initial = DownloadRuntimeRegistry.activeDownloads.value.values.toList()
        val notification = buildAggregateNotification(initial)
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                DOWNLOAD_FGS_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }.isSuccess
        if (!started) {
            DownloadRuntimeRegistry.pauseAllActive()
            stopSelf()
            return START_NOT_STICKY
        }
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive) {
                val active = DownloadRuntimeRegistry.activeDownloads.value.values.toList()
                if (active.isEmpty()) {
                    ServiceCompat.stopForeground(this@FileDownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                    break
                }
                manager?.notify(DOWNLOAD_FGS_ID, buildAggregateNotification(active))
                delay(REFRESH_INTERVAL_MS)
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        DownloadRuntimeRegistry.pauseAllActive()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildAggregateNotification(active: List<DownloadTaskEntry>): Notification {
        val single = active.singleOrNull()
        val hasPrivate = active.any { it.notificationPrivate }
        val detail = when {
            active.isEmpty() -> appStr(R.string.download_fgs_finishing, "Finishing downloads")
            single != null && !single.notificationPrivate -> {
                val pct = downloadProgress(single)?.let { " · ${(it * PERCENT_SCALE).toInt()}%" }.orEmpty()
                "${single.filename}$pct"
            }
            hasPrivate && active.size == 1 ->
                appStr(R.string.download_fgs_private_file, "Downloading private file")
            else -> appStr(R.string.download_fgs_active_count, "Active downloads: %1\$d", active.size)
        }
        val percent = single?.let(::downloadProgress)?.let { (it * PERCENT_SCALE).toInt() }
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).setAction(DownloadNotifications.OPEN_DOWNLOADS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(appStr(R.string.download_fgs_title, "Downloading files"))
            .setContentText(detail)
            .setContentIntent(openIntent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(PERCENT_SCALE, percent ?: 0, percent == null)
            .build()
    }
}
