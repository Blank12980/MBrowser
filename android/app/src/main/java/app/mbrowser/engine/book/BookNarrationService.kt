package app.mbrowser.engine.book

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.mbrowser.MainActivity

internal data class BookNarrationMediaSnapshot(
    val bookTitle: String,
    val chapterTitle: String,
    val statusDetail: String,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
)

internal interface BookNarrationMediaCallbacks {
    fun onMediaTogglePlayPause()
    fun onMediaRewind15()
    fun onMediaForward15()
    fun onMediaNextChunk()
    fun onMediaPrevChunk()
    fun onMediaSeekTo(positionMs: Long)
    fun onMediaStop()
}

/**
 * Process-local bridge connecting [BookNarrationController] with [BookNarrationService]
 * so lock-screen controls, notification actions, and Bluetooth headset buttons drive playback directly.
 */
internal object BookNarrationServiceBridge {
    @Volatile var callbacks: BookNarrationMediaCallbacks? = null
    @Volatile var latestSnapshot: BookNarrationMediaSnapshot? = null
    @Volatile private var activeService: BookNarrationService? = null

    fun attachService(service: BookNarrationService) {
        activeService = service
    }

    fun detachService(service: BookNarrationService) {
        if (activeService === service) activeService = null
    }

    fun updatePlayback(context: Context, snapshot: BookNarrationMediaSnapshot) {
        latestSnapshot = snapshot
        val running = activeService
        if (running != null) {
            running.applySnapshot(snapshot)
            return
        }
        val intent = Intent(context.applicationContext, BookNarrationService::class.java).apply {
            action = BookNarrationService.ACTION_SYNC
        }
        runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }
    }

    fun stop(context: Context) {
        latestSnapshot = null
        val running = activeService
        if (running != null) {
            running.stopGracefully()
        } else {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, BookNarrationService::class.java)
                )
            }
        }
    }
}

/**
 * Foreground media playback service keeping audiobook playback and lookahead TTS synthesis alive
 * when the screen locks or the user switches apps, with lock-screen & Bluetooth headset controls.
 */
class BookNarrationService : Service() {
    companion object {
        const val CHANNEL_ID = "mbrowser_book_narration"
        const val NOTIF_ID = 42081

        const val ACTION_SYNC = "app.mbrowser.book.SYNC"
        const val ACTION_TOGGLE_PLAY = "app.mbrowser.book.TOGGLE_PLAY"
        const val ACTION_REWIND_15 = "app.mbrowser.book.REWIND_15"
        const val ACTION_FORWARD_15 = "app.mbrowser.book.FORWARD_15"
        const val ACTION_NEXT = "app.mbrowser.book.NEXT"
        const val ACTION_STOP = "app.mbrowser.book.STOP"
    }

    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isForeground = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        BookNarrationServiceBridge.attachService(this)
        mediaSession = MediaSession(this, "MBrowserBookNarration").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    val snap = BookNarrationServiceBridge.latestSnapshot
                    if (snap?.isPlaying != true) {
                        BookNarrationServiceBridge.callbacks?.onMediaTogglePlayPause()
                    }
                }

                override fun onPause() {
                    val snap = BookNarrationServiceBridge.latestSnapshot
                    if (snap?.isPlaying == true) {
                        BookNarrationServiceBridge.callbacks?.onMediaTogglePlayPause()
                    }
                }

                override fun onSkipToNext() {
                    BookNarrationServiceBridge.callbacks?.onMediaNextChunk()
                }

                override fun onSkipToPrevious() {
                    BookNarrationServiceBridge.callbacks?.onMediaPrevChunk()
                }

                override fun onRewind() {
                    BookNarrationServiceBridge.callbacks?.onMediaRewind15()
                }

                override fun onFastForward() {
                    BookNarrationServiceBridge.callbacks?.onMediaForward15()
                }

                override fun onSeekTo(pos: Long) {
                    BookNarrationServiceBridge.callbacks?.onMediaSeekTo(pos)
                }

                override fun onStop() {
                    BookNarrationServiceBridge.callbacks?.onMediaStop()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> BookNarrationServiceBridge.callbacks?.onMediaTogglePlayPause()
            ACTION_REWIND_15 -> BookNarrationServiceBridge.callbacks?.onMediaRewind15()
            ACTION_FORWARD_15 -> BookNarrationServiceBridge.callbacks?.onMediaForward15()
            ACTION_NEXT -> BookNarrationServiceBridge.callbacks?.onMediaNextChunk()
            ACTION_STOP -> {
                BookNarrationServiceBridge.callbacks?.onMediaStop()
                stopGracefully()
                return START_NOT_STICKY
            }
        }
        val snapshot = BookNarrationServiceBridge.latestSnapshot
        if (snapshot != null) {
            applySnapshot(snapshot)
        } else {
            stopGracefully()
        }
        return START_NOT_STICKY
    }

    internal fun applySnapshot(snapshot: BookNarrationMediaSnapshot) {
        updateWakeLock(active = snapshot.isPlaying || snapshot.isBuffering)
        updateMediaSession(snapshot)
        val notification = buildNotification(snapshot)
        if (!isForeground) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceCompat.startForeground(
                        this,
                        NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                    )
                } else {
                    startForeground(NOTIF_ID, notification)
                }
                isForeground = true
            }
        } else {
            val nm = getSystemService(NotificationManager::class.java)
            runCatching { nm?.notify(NOTIF_ID, notification) }
        }
    }

    internal fun stopGracefully() {
        updateWakeLock(active = false)
        if (isForeground) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            isForeground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        BookNarrationServiceBridge.detachService(this)
        updateWakeLock(active = false)
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateWakeLock(active: Boolean) {
        if (active) {
            val existing = wakeLock
            if (existing == null || !existing.isHeld) {
                val pm = getSystemService(PowerManager::class.java)
                val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MBrowser:BookNarration")?.apply {
                    setReferenceCounted(false)
                    acquire(4L * 60L * 60L * 1000L) // 4h safety cap
                }
                wakeLock = wl
            }
        } else {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
        }
    }

    private fun updateMediaSession(snapshot: BookNarrationMediaSnapshot) {
        val session = mediaSession ?: return
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        val stateCode = when {
            snapshot.isBuffering -> PlaybackState.STATE_BUFFERING
            snapshot.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(stateCode, snapshot.positionMs.coerceAtLeast(0L), if (snapshot.isPlaying) snapshot.speed else 0f)
                .build()
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, snapshot.chapterTitle.ifBlank { snapshot.bookTitle })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, snapshot.bookTitle)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, snapshot.statusDetail)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs.coerceAtLeast(0L))
                .build()
        )
    }

    private fun buildNotification(snapshot: BookNarrationMediaSnapshot): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun actionIntent(reqCode: Int, action: String): PendingIntent = PendingIntent.getService(
            this,
            reqCode,
            Intent(this, BookNarrationService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val rewindAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_rew),
            "-15 с",
            actionIntent(101, ACTION_REWIND_15),
        ).build()

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                this,
                if (snapshot.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            ),
            if (snapshot.isPlaying) "Пауза" else "Продолжить",
            actionIntent(102, ACTION_TOGGLE_PLAY),
        ).build()

        val forwardAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_ff),
            "+15 с",
            actionIntent(103, ACTION_FORWARD_15),
        ).build()

        val nextAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_media_next),
            "След.",
            actionIntent(104, ACTION_NEXT),
        ).build()

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Стоп",
            actionIntent(105, ACTION_STOP),
        ).build()

        val mediaStyle = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(snapshot.bookTitle.ifBlank { "Озвучка книги" })
            .setContentText(
                buildString {
                    if (snapshot.chapterTitle.isNotBlank()) {
                        append(snapshot.chapterTitle)
                        if (snapshot.statusDetail.isNotBlank()) append(" · ")
                    }
                    append(snapshot.statusDetail)
                }
            )
            .setContentIntent(openAppIntent)
            .setOngoing(snapshot.isPlaying || snapshot.isBuffering)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(rewindAction)
            .addAction(playPauseAction)
            .addAction(forwardAction)
            .addAction(nextAction)
            .addAction(stopAction)
            .setStyle(mediaStyle)
            .build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Озвучка книг",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Воспроизведение и предзагрузка аудиокниг в фоне"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }
}
