package app.mbrowser.engine.translation

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.annotation.MainThread
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.mbrowser.engine.DownloadNotifications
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

/** Lives for the process so leaving or closing the activity does not stop a download. */
internal object ModelDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<String, Job>()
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
        if (id in jobs) return
        val app = context.applicationContext
        try {
            ContextCompat.startForegroundService(app, Intent(app, ModelDownloadService::class.java))
        } catch (_: IllegalStateException) {
            _messages.tryEmit("Фоновая загрузка недоступна")
            return
        } catch (_: SecurityException) {
            _messages.tryEmit("Не удалось запустить фоновую загрузку")
            return
        }
        _active.update { it + (id to initial) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                download { progress -> _active.update { it + (id to progress) } }
                _messages.tryEmit("Установлено · ${initial.label}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _messages.tryEmit(failure.message ?: "Не удалось скачать модель ${initial.label}")
            }
        }
        jobs[id] = job
        job.invokeOnCompletion {
            scope.launch {
                jobs.remove(id)
                _active.update { it - id }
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
        jobs.values.toList().forEach(Job::cancel)
        _messages.tryEmit("Android приостановил фоновые загрузки моделей")
    }

    fun catalogChanged() {
        _revision.update { it + 1 }
    }
}

class ModelDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { DownloadNotifications(this) }
    private var observer: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        observer?.cancel()
        try {
            ServiceCompat.startForeground(
                this, DownloadNotifications.MODEL_DOWNLOAD_ID,
                notifications.models(ModelDownloads.active.value.values),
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
                    delay(750)
                }
            }
        }
        return START_NOT_STICKY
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
