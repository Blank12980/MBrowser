package app.mbrowser.engine.translation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

interface ModelDownloadNotifier {
    val modelNotificationId: Int
    fun modelsNotification(active: Collection<ModelTransferProgress>): Notification
    fun updateModels(active: Collection<ModelTransferProgress>)
}

private class DefaultModelDownloadNotifier(private val context: Context) : ModelDownloadNotifier {
    private val manager = context.getSystemService(NotificationManager::class.java)
    override val modelNotificationId: Int = DEFAULT_MODEL_DOWNLOAD_ID

    init {
        manager?.createNotificationChannel(
            NotificationChannel(
                DEFAULT_CHANNEL,
                mlStr(R.string.ml_dl_channel_name, "Downloads"),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    override fun modelsNotification(active: Collection<ModelTransferProgress>): Notification {
        val model = active.singleOrNull()
        val percent = model?.percent
        val detail = if (active.isEmpty()) {
            mlStr(R.string.ml_dl_connecting, "Connecting")
        } else {
            mlStr(R.string.ml_dl_active_count, "Downloading models · %1\$d", active.size)
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(context.packageName)
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, DEFAULT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(mlStr(R.string.ml_dl_notif_title, "Downloading models"))
            .setContentText(detail)
            .setContentIntent(pendingIntent)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(MAX_PROGRESS_PERCENT, percent ?: 0, percent == null)
            .build()
    }

    override fun updateModels(active: Collection<ModelTransferProgress>) {
        runCatching { manager?.notify(modelNotificationId, modelsNotification(active)) }
    }

    private companion object {
        const val DEFAULT_CHANNEL = "downloads"
        const val DEFAULT_MODEL_DOWNLOAD_ID = 420
        const val MAX_PROGRESS_PERCENT = 100
    }
}

/** Lives for the process so leaving or closing the activity does not stop a download. */
object ModelDownloads {
    @Volatile
    var notifierFactory: (Context) -> ModelDownloadNotifier = ::DefaultModelDownloadNotifier
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _active = MutableStateFlow<Map<String, ModelTransferProgress>>(emptyMap())
    val active = _active.asStateFlow()
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    @MainThread
    fun start(
        context: Context,
        initial: ModelTransferProgress,
        download: suspend ((ModelTransferProgress) -> Unit) -> Unit,
    ) {
        val id = initial.packageId
        if (jobs.containsKey(id)) return
        val app = context.applicationContext
        try {
            ContextCompat.startForegroundService(app, Intent(app, ModelDownloadService::class.java))
        } catch (_: IllegalStateException) {
            _messages.tryEmit(mlStr(R.string.ml_dl_bg_unavail, "Background download unavailable"))
            return
        } catch (_: SecurityException) {
            _messages.tryEmit(mlStr(R.string.ml_dl_bg_start_err, "Failed to start background download"))
            return
        }
        _active.update { it + (id to initial) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            runCatching {
                download { progress -> _active.update { it + (id to progress) } }
                _messages.tryEmit(mlStr(R.string.ml_dl_installed, "Installed · %1\$s", initial.label))
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                _messages.tryEmit(
                    failure.message ?: mlStr(R.string.ml_dl_failed, "Failed to download model %1\$s", initial.label),
                )
            }
        }
        jobs[id] = job
        job.invokeOnCompletion {
            val removed = jobs.remove(id, job)
            scope.launch {
                if (removed && !jobs.containsKey(id)) {
                    _active.update { it - id }
                }
                catalogChanged()
            }
        }
        job.start()
    }

    @MainThread
    fun pause(id: String) {
        jobs[id]?.cancel()
    }

    @MainThread
    fun pauseAll() {
        val activeJobs = jobs.values.toList()
        if (activeJobs.isEmpty()) return
        activeJobs.forEach(Job::cancel)
        _messages.tryEmit(mlStr(R.string.ml_dl_paused_by_os, "Android paused background model downloads"))
    }

    fun catalogChanged() {
        _revision.update { it + 1 }
    }
}

class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications: ModelDownloadNotifier by lazy { ModelDownloads.notifierFactory(this) }
    private var observer: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        observer?.cancel()
        try {
            ServiceCompat.startForeground(
                this,
                notifications.modelNotificationId,
                notifications.modelsNotification(ModelDownloads.active.value.values),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: IllegalStateException) {
            ModelDownloads.pauseAll()
            stopSelf()
            return START_NOT_STICKY
        } catch (_: SecurityException) {
            ModelDownloads.pauseAll()
            stopSelf()
            return START_NOT_STICKY
        }
        observer = scope.launch {
            ModelDownloads.active.collect { active ->
                if (active.isEmpty()) {
                    // A newer start command owns the notification if one is already pending.
                    stopSelfResult(startId)
                } else {
                    notifications.updateModels(active.values)
                    delay(PROGRESS_POLL_INTERVAL_MS)
                }
            }
        }
        return START_NOT_STICKY
    }

    private companion object {
        const val PROGRESS_POLL_INTERVAL_MS = 750L
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        ModelDownloads.pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
