package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import app.mbrowser.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import java.lang.ref.WeakReference

private const val SEEK_STEP_SECONDS = 10.0

data class WebMediaState(
    val tabId: String = "",
    val active: Boolean = false,
    val playing: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val features: Long = 0L,
    val durationSec: Double = 0.0,
    val positionSec: Double = 0.0,
    val playbackRate: Double = 1.0,
    val isVideo: Boolean = false,
    val videoWidth: Long = 0L,
    val videoHeight: Long = 0L,
    val isFullscreen: Boolean = false,
    val incognito: Boolean = false,
    @Transient val artwork: Bitmap? = null,
)

/**
 * Tracks active GeckoView [MediaSession] state per tab and routes playback controls
 * from UI, notification shade, and Bluetooth/headset buttons back to GeckoView.
 */
internal class GeckoMediaSessionBridge(
    context: Context,
    private val onSuspendPolicyChanged: (tabId: String, allowBackgroundMedia: Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val _mediaState = MutableStateFlow(WebMediaState())
    val mediaState: StateFlow<WebMediaState> = _mediaState.asStateFlow()

    @Volatile
    private var activeMediaSessionRef: WeakReference<MediaSession>? = null

    fun isTabMediaActive(tabId: String): Boolean {
        val current = _mediaState.value
        return current.active && current.tabId == tabId
    }

    fun buildDelegate(
        tabId: String,
        incognito: Boolean,
        titleProvider: () -> String,
        onFullscreenMedia: (Boolean, Long, Long) -> Unit,
    ): MediaSession.Delegate = object : MediaSession.Delegate {
        override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
            activeMediaSessionRef = WeakReference(mediaSession)
            val title = titleProvider().ifBlank { appStr(R.string.web_media_in_mbrowser, "Media in MBrowser") }
            _mediaState.value = WebMediaState(
                tabId = tabId,
                active = true,
                playing = false,
                title = title,
                incognito = incognito,
            )
            onSuspendPolicyChanged(tabId, true)
            WebMediaControlRegistry.bridge = this@GeckoMediaSessionBridge
            syncForegroundService()
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            if (_mediaState.value.tabId == tabId) {
                activeMediaSessionRef = null
                _mediaState.value = WebMediaState()
                onSuspendPolicyChanged(tabId, false)
                stopForegroundService()
            }
        }

        override fun onMetadata(
            session: GeckoSession,
            mediaSession: MediaSession,
            meta: MediaSession.Metadata,
        ) {
            activeMediaSessionRef = WeakReference(mediaSession)
            if (_mediaState.value.tabId != tabId && _mediaState.value.active) return
            val nextTitle = meta.title?.takeIf { it.isNotBlank() }
                ?: titleProvider().ifBlank { appStr(R.string.web_media_short, "Media") }
            _mediaState.value = _mediaState.value.copy(
                tabId = tabId,
                active = true,
                title = nextTitle,
                artist = meta.artist.orEmpty(),
                album = meta.album.orEmpty(),
                incognito = incognito,
            )
            syncForegroundService()
        }

        override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
            if (_mediaState.value.tabId == tabId || !_mediaState.value.active) {
                _mediaState.value = _mediaState.value.copy(features = features)
                syncForegroundService()
            }
        }

        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
            activeMediaSessionRef = WeakReference(mediaSession)
            _mediaState.value = _mediaState.value.copy(
                tabId = tabId,
                active = true,
                playing = true,
                title = _mediaState.value.title.ifBlank {
                    titleProvider().ifBlank { appStr(R.string.web_media_short, "Media") }
                },
                incognito = incognito,
            )
            onSuspendPolicyChanged(tabId, true)
            WebMediaControlRegistry.bridge = this@GeckoMediaSessionBridge
            syncForegroundService()
        }

        override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
            if (_mediaState.value.tabId == tabId) {
                _mediaState.value = _mediaState.value.copy(playing = false)
                syncForegroundService()
            }
        }

        override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
            if (_mediaState.value.tabId == tabId) {
                _mediaState.value = _mediaState.value.copy(playing = false, active = false)
                onSuspendPolicyChanged(tabId, false)
                stopForegroundService()
            }
        }

        override fun onPositionState(
            session: GeckoSession,
            mediaSession: MediaSession,
            positionState: MediaSession.PositionState,
        ) {
            if (_mediaState.value.tabId == tabId) {
                _mediaState.value = _mediaState.value.copy(
                    durationSec = positionState.duration.coerceAtLeast(0.0),
                    positionSec = positionState.position.coerceAtLeast(0.0),
                    playbackRate = positionState.playbackRate.takeIf { it > 0.0 } ?: 1.0,
                )
                syncForegroundService()
            }
        }

        override fun onFullscreen(
            session: GeckoSession,
            mediaSession: MediaSession,
            enabled: Boolean,
            meta: MediaSession.ElementMetadata?,
        ) {
            val width = meta?.width ?: 0L
            val height = meta?.height ?: 0L
            val hasDims = width > 0L && height > 0L
            val isVideo = meta == null || meta.videoTrackCount > 0 || hasDims
            if (_mediaState.value.tabId == tabId || enabled) {
                _mediaState.value = _mediaState.value.copy(
                    tabId = tabId,
                    active = _mediaState.value.active || enabled,
                    isFullscreen = enabled,
                    isVideo = isVideo,
                    videoWidth = width,
                    videoHeight = height,
                    durationSec = meta?.duration?.takeIf { it > 0.0 } ?: _mediaState.value.durationSec,
                )
            }
            onFullscreenMedia(enabled, width, height)
        }
    }

    fun play() {
        activeMediaSessionRef?.get()?.play()
    }

    fun pause() {
        activeMediaSessionRef?.get()?.pause()
    }

    fun stop() {
        val tabId = _mediaState.value.tabId
        activeMediaSessionRef?.get()?.stop()
        activeMediaSessionRef = null
        _mediaState.value = WebMediaState()
        if (tabId.isNotBlank()) onSuspendPolicyChanged(tabId, false)
        stopForegroundService()
    }

    fun seekTo(positionSec: Double) {
        activeMediaSessionRef?.get()?.seekTo(positionSec.coerceAtLeast(0.0), false)
    }

    fun seekForward() {
        val current = _mediaState.value
        if ((current.features and MediaSession.Feature.SEEK_FORWARD) != 0L) {
            activeMediaSessionRef?.get()?.seekForward()
        } else {
            seekTo(current.positionSec + SEEK_STEP_SECONDS)
        }
    }

    fun seekBackward() {
        val current = _mediaState.value
        if ((current.features and MediaSession.Feature.SEEK_BACKWARD) != 0L) {
            activeMediaSessionRef?.get()?.seekBackward()
        } else {
            seekTo((current.positionSec - SEEK_STEP_SECONDS).coerceAtLeast(0.0))
        }
    }

    fun nextTrack() {
        activeMediaSessionRef?.get()?.nextTrack()
    }

    fun previousTrack() {
        activeMediaSessionRef?.get()?.previousTrack()
    }

    fun clearIfTabClosed(tabId: String) {
        if (_mediaState.value.tabId == tabId) {
            activeMediaSessionRef = null
            _mediaState.value = WebMediaState()
            stopForegroundService()
        }
    }

    private fun syncForegroundService() {
        val snap = _mediaState.value
        WebMediaControlRegistry.latestState.value = snap
        if (!snap.active) {
            stopForegroundService()
            return
        }
        if (snap.playing || WebMediaControlRegistry.serviceRunning) {
            val intent = Intent(appContext, WebMediaPlaybackService::class.java).apply {
                action = WebMediaPlaybackService.ACTION_SYNC
            }
            runCatching { ContextCompat.startForegroundService(appContext, intent) }
        }
    }

    private fun stopForegroundService() {
        WebMediaControlRegistry.latestState.value = WebMediaState()
        if (WebMediaControlRegistry.serviceRunning) {
            runCatching { appContext.stopService(Intent(appContext, WebMediaPlaybackService::class.java)) }
        }
    }
}

internal object WebMediaControlRegistry {
    @Volatile
    var bridge: GeckoMediaSessionBridge? = null

    @Volatile
    var serviceRunning: Boolean = false

    val latestState = MutableStateFlow(WebMediaState())
}
