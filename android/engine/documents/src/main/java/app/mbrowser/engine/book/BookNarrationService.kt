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
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R

data class BookNarrationMediaSnapshot(
    val bookTitle: String,
    val chapterTitle: String,
    val statusDetail: String,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val isIncognito: Boolean = false,
)

interface BookNarrationMediaCallbacks {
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
object BookNarrationServiceBridge {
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
            putExtra(BookNarrationService.EXTRA_INCOGNITO, snapshot.isIncognito)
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
        const val EXTRA_INCOGNITO = "app.mbrowser.book.EXTRA_INCOGNITO"

        private const val REQ_OPEN_APP = 100
        private const val REQ_REWIND_15 = 101
        private const val REQ_TOGGLE_PLAY = 102
        private const val REQ_FORWARD_15 = 103
        private const val REQ_NEXT = 104
        private const val REQ_STOP = 105
    }

    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isForeground = false
    private var everStartedForeground = false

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
        val intentIncognito = intent?.getBooleanExtra(EXTRA_INCOGNITO, false) == true
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> BookNarrationServiceBridge.callbacks?.onMediaTogglePlayPause()
            ACTION_REWIND_15 -> BookNarrationServiceBridge.callbacks?.onMediaRewind15()
            ACTION_FORWARD_15 -> BookNarrationServiceBridge.callbacks?.onMediaForward15()
            ACTION_NEXT -> BookNarrationServiceBridge.callbacks?.onMediaNextChunk()
            ACTION_STOP -> {
                BookNarrationServiceBridge.latestSnapshot = null
                BookNarrationServiceBridge.callbacks?.onMediaStop()
                if (!everStartedForeground) ensureForegroundBeforeStop(intentIncognito)
                stopGracefully()
                return START_NOT_STICKY
            }
        }
        val snapshot = BookNarrationServiceBridge.latestSnapshot
        if (snapshot != null) {
            applySnapshot(snapshot)
        } else {
            if (!everStartedForeground) ensureForegroundBeforeStop(intentIncognito)
            stopGracefully()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        BookNarrationServiceBridge.latestSnapshot = null
        BookNarrationServiceBridge.callbacks?.onMediaStop()
        stopGracefully()
        super.onTaskRemoved(rootIntent)
    }

    private fun ensureForegroundBeforeStop(isIncognito: Boolean) {
        if (isForeground) return
        val notification = buildNotification(
            BookNarrationMediaSnapshot(
                bookTitle = if (isIncognito) {
                    docStr(R.string.doc_notif_incognito_title, "Incognito narration")
                } else {
                    "MBrowser"
                },
                chapterTitle = "",
                statusDetail = "",
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                speed = 1.0f,
                isIncognito = isIncognito,
            ),
        )
        promoteForeground(notification)
    }

    private fun promoteForeground(notification: Notification): Boolean =
        try {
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
            everStartedForeground = true
            true
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }

    fun applySnapshot(snapshot: BookNarrationMediaSnapshot) {
        updateWakeLock(active = snapshot.isPlaying || snapshot.isBuffering)
        updateMediaSession(snapshot)
        val notification = buildNotification(snapshot)
        if (!isForeground) {
            if (!promoteForeground(notification)) {
                stopGracefully()
            }
        } else {
            val nm = getSystemService(NotificationManager::class.java)
            runCatching { nm?.notify(NOTIF_ID, notification) }
        }
    }

    fun stopGracefully() {
        BookNarrationServiceBridge.detachService(this)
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
        val incognitoTitle = docStr(R.string.doc_notif_incognito_title, "Incognito narration")
        val metaTitle = if (snapshot.isIncognito) incognitoTitle else snapshot.chapterTitle.ifBlank { snapshot.bookTitle }
        val metaArtist = if (snapshot.isIncognito) "" else snapshot.bookTitle
        val metaAlbum = if (snapshot.isIncognito) "" else snapshot.statusDetail
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, metaTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, metaArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, metaAlbum)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, snapshot.durationMs.coerceAtLeast(0L))
                .build()
        )
    }

    private fun buildNotification(snapshot: BookNarrationMediaSnapshot): Notification {
        val launchIntent = (packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(packageName)).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val playIcon = if (snapshot.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playLabel = if (snapshot.isPlaying) {
            docStr(R.string.doc_notif_pause, "Pause")
        } else {
            docStr(R.string.doc_notif_resume, "Resume")
        }
        val mediaStyle = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }

        val contentTitle = if (snapshot.isIncognito) {
            docStr(R.string.doc_notif_incognito_title, "Incognito narration")
        } else {
            snapshot.bookTitle.ifBlank { docStr(R.string.doc_notif_title, "Book narration") }
        }
        val contentText = if (snapshot.isIncognito) "" else formatNotificationContentText(snapshot)
        val visibility = if (snapshot.isIncognito) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PUBLIC

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(snapshot.isPlaying || snapshot.isBuffering)
            .setOnlyAlertOnce(true)
            .setVisibility(visibility)
        return addPlaybackActions(builder, playIcon, playLabel)
            .setStyle(mediaStyle)
            .build()
    }

    private fun addPlaybackActions(
        builder: Notification.Builder,
        playIcon: Int,
        playLabel: String,
    ): Notification.Builder = builder
        .addAction(
            notificationAction(
                REQ_REWIND_15,
                ACTION_REWIND_15,
                android.R.drawable.ic_media_rew,
                docStr(R.string.doc_notif_rw_15, "-15s"),
            ),
        )
        .addAction(notificationAction(REQ_TOGGLE_PLAY, ACTION_TOGGLE_PLAY, playIcon, playLabel))
        .addAction(
            notificationAction(
                REQ_FORWARD_15,
                ACTION_FORWARD_15,
                android.R.drawable.ic_media_ff,
                docStr(R.string.doc_notif_ff_15, "+15s"),
            ),
        )
        .addAction(
            notificationAction(
                REQ_NEXT,
                ACTION_NEXT,
                android.R.drawable.ic_media_next,
                docStr(R.string.doc_notif_next, "Next"),
            ),
        )
        .addAction(
            notificationAction(
                REQ_STOP,
                ACTION_STOP,
                android.R.drawable.ic_menu_close_clear_cancel,
                docStr(R.string.doc_notif_stop, "Stop"),
            ),
        )

    private fun notificationAction(reqCode: Int, action: String, iconRes: Int, title: String): Notification.Action {
        val pendingIntent = PendingIntent.getService(
            this,
            reqCode,
            Intent(this, BookNarrationService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Action.Builder(Icon.createWithResource(this, iconRes), title, pendingIntent).build()
    }

    private fun formatNotificationContentText(snapshot: BookNarrationMediaSnapshot): String = buildString {
        if (snapshot.chapterTitle.isNotBlank()) {
            append(snapshot.chapterTitle)
            if (snapshot.statusDetail.isNotBlank()) append(" · ")
        }
        append(snapshot.statusDetail)
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            docStr(R.string.doc_notif_channel_name, "Book narration"),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = docStr(
                R.string.doc_notif_channel_desc,
                "Background audiobook playback and preloading",
            )
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }
}
