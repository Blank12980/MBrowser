package app.mbrowser.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.mbrowser.MainActivity
import app.mbrowser.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val MEDIA_CHANNEL_ID = "web_media"
private const val MEDIA_NOTIFICATION_ID = 42082
private const val MILLIS_PER_SECOND = 1000.0
private const val REQ_PREV = 201
private const val REQ_PLAY_PAUSE = 202
private const val REQ_NEXT = 203
private const val REQ_STOP = 204
private const val REQ_CONTENT = 205

/**
 * Foreground playback service exposing system [MediaSession] + notification shade / headset controls
 * for HTML5 video and audio played inside GeckoView tabs.
 */
class WebMediaPlaybackService : Service() {
    companion object {
        const val ACTION_SYNC = "app.mbrowser.webmedia.SYNC"
        const val ACTION_TOGGLE_PLAY = "app.mbrowser.webmedia.TOGGLE_PLAY"
        const val ACTION_NEXT = "app.mbrowser.webmedia.NEXT"
        const val ACTION_PREV = "app.mbrowser.webmedia.PREV"
        const val ACTION_STOP = "app.mbrowser.webmedia.STOP"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private var platformSession: MediaSession? = null
    private var isForeground = false

    override fun onCreate() {
        super.onCreate()
        WebMediaControlRegistry.serviceRunning = true
        ensureChannel()
        platformSession = MediaSession(this, "MBrowserWebMedia").apply {
            setCallback(buildMediaCallback())
            isActive = true
        }
        collectorJob = serviceScope.launch {
            WebMediaControlRegistry.latestState.collect { snap ->
                if (!snap.active) {
                    if (isForeground) stopGracefully()
                } else {
                    applySnapshot(snap)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> {
                val bridge = WebMediaControlRegistry.bridge
                if (WebMediaControlRegistry.latestState.value.playing) bridge?.pause() else bridge?.play()
            }
            ACTION_NEXT -> WebMediaControlRegistry.bridge?.nextTrack()
            ACTION_PREV -> WebMediaControlRegistry.bridge?.previousTrack()
            ACTION_STOP -> {
                WebMediaControlRegistry.bridge?.stop()
                if (!isForeground) ensureForegroundBeforeStop()
                stopGracefully()
                return START_NOT_STICKY
            }
        }
        val snap = WebMediaControlRegistry.latestState.value
        if (!snap.active) {
            if (!isForeground) ensureForegroundBeforeStop()
            stopGracefully()
            return START_NOT_STICKY
        }
        applySnapshot(snap)
        return START_NOT_STICKY
    }

    private fun ensureForegroundBeforeStop() {
        if (isForeground) return
        applySnapshot(WebMediaState(active = true, playing = false, title = "MBrowser"))
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        WebMediaControlRegistry.bridge?.pause()
        stopGracefully()
    }

    override fun onDestroy() {
        WebMediaControlRegistry.serviceRunning = false
        collectorJob?.cancel()
        serviceScope.cancel()
        runCatching {
            platformSession?.isActive = false
            platformSession?.release()
        }
        platformSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildMediaCallback(): MediaSession.Callback = object : MediaSession.Callback() {
        override fun onPlay() {
            WebMediaControlRegistry.bridge?.play()
        }

        override fun onPause() {
            WebMediaControlRegistry.bridge?.pause()
        }

        override fun onStop() {
            WebMediaControlRegistry.bridge?.stop()
        }

        override fun onSkipToNext() {
            WebMediaControlRegistry.bridge?.nextTrack()
        }

        override fun onSkipToPrevious() {
            WebMediaControlRegistry.bridge?.previousTrack()
        }

        override fun onSeekTo(pos: Long) {
            WebMediaControlRegistry.bridge?.seekTo(pos / MILLIS_PER_SECOND)
        }
    }

    private fun applySnapshot(snap: WebMediaState) {
        val displayTitle = if (snap.incognito) {
            appStr(R.string.web_media_in_private_tab, "Media in private tab")
        } else {
            snap.title.ifBlank { appStr(R.string.web_media_in_mbrowser, "Media in MBrowser") }
        }
        val displayArtist = if (snap.incognito) appStr(R.string.common_incognito, "Incognito") else snap.artist.ifBlank { "MBrowser" }
        platformSession?.let { session ->
            val durationMs = safeSecondsToMillis(snap.durationSec)
            val positionMs = safeSecondsToMillis(snap.positionSec)
            val rate = snap.playbackRate.takeIf { it.isFinite() && it > 0.0 }?.toFloat() ?: 1.0f
            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, displayTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, displayArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, if (snap.incognito) "" else snap.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build()
            session.setMetadata(metadata)

            val stateCode = if (snap.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
            val actions = PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS
            val playback = PlaybackState.Builder()
                .setActions(actions)
                .setState(stateCode, positionMs, rate)
                .build()
            session.setPlaybackState(playback)
        }
        val notification = buildNotification(snap, displayTitle, displayArtist)
        if (!isForeground) {
            val started = runCatching {
                ServiceCompat.startForeground(
                    this,
                    MEDIA_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            }.isSuccess
            if (!started) {
                stopGracefully()
                return
            }
            isForeground = true
        } else {
            getSystemService(NotificationManager::class.java)?.notify(MEDIA_NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        snap: WebMediaState,
        displayTitle: String,
        displayArtist: String,
    ): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            REQ_CONTENT,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val prevPi = serviceActionIntent(ACTION_PREV, REQ_PREV)
        val togglePi = serviceActionIntent(ACTION_TOGGLE_PLAY, REQ_PLAY_PAUSE)
        val nextPi = serviceActionIntent(ACTION_NEXT, REQ_NEXT)
        val stopPi = serviceActionIntent(ACTION_STOP, REQ_STOP)
        val toggleLabel = if (snap.playing) {
            appStr(R.string.common_pause, "Pause")
        } else {
            appStr(R.string.common_play, "Play")
        }
        val toggleIcon = if (snap.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play

        val style = Notification.MediaStyle()
            .setMediaSession(platformSession?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        return Notification.Builder(this, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(displayTitle)
            .setContentText(displayArtist)
            .setContentIntent(openApp)
            .setDeleteIntent(stopPi)
            .setOngoing(snap.playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_previous,
                    appStr(R.string.common_previous, "Previous"),
                    prevPi,
                ).build(),
            )
            .addAction(Notification.Action.Builder(toggleIcon, toggleLabel, togglePi).build())
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_next,
                    appStr(R.string.common_next, "Next"),
                    nextPi,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    appStr(R.string.common_stop, "Stop"),
                    stopPi,
                ).build(),
            )
            .setStyle(style)
            .build()
    }

    private fun serviceActionIntent(action: String, reqCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            reqCode,
            Intent(this, WebMediaPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                MEDIA_CHANNEL_ID,
                appStr(R.string.web_media_channel_name, "Web media"),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun safeSecondsToMillis(seconds: Double): Long {
        if (!seconds.isFinite() || seconds <= 0.0) return 0L
        val maxSeconds = Long.MAX_VALUE.toDouble() / MILLIS_PER_SECOND
        return if (seconds >= maxSeconds) Long.MAX_VALUE else (seconds * MILLIS_PER_SECOND).toLong()
    }

    private fun stopGracefully() {
        isForeground = false
        WebMediaControlRegistry.serviceRunning = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
