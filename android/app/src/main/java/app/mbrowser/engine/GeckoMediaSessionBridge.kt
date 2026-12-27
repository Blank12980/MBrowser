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
    private val isLiveSession: (tabId: String, session: GeckoSession) -> Boolean = { _, _ -> true },
    private val onSuspendPolicyChanged: (tabId: String, allowBackgroundMedia: Boolean) -> Unit,
) {
    private data class TabMediaEntry(
        val state: WebMediaState,
        val sessionRef: WeakReference<MediaSession>? = null,
    )

    private val appContext = context.applicationContext
    private val lock = Any()
    private val tabEntries = LinkedHashMap<String, TabMediaEntry>()
    private var activeTabId: String? = null
    private val _mediaState = MutableStateFlow(WebMediaState())
    val mediaState: StateFlow<WebMediaState> = _mediaState.asStateFlow()

    fun isTabMediaActive(tabId: String): Boolean = synchronized(lock) {
        tabEntries[tabId]?.state?.active == true
    }

    private fun baseStateLocked(tabId: String, incognito: Boolean): WebMediaState =
        tabEntries[tabId]?.state ?: WebMediaState(tabId = tabId, incognito = incognito)

    private fun activeSession(): MediaSession? = synchronized(lock) {
        activeTabId?.let { tabEntries[it]?.sessionRef?.get() }
    }

    private fun publishActiveLocked(): WebMediaState {
        val snap = activeTabId?.let { tabEntries[it]?.state } ?: WebMediaState()
        _mediaState.value = snap
        return snap
    }

    private fun deactivateTab(tabId: String, notifyPolicy: Boolean) {
        val (snap, shouldSync, shouldStop) = synchronized(lock) {
            tabEntries.remove(tabId)
            if (activeTabId == tabId) {
                val fallback = tabEntries.entries.lastOrNull { it.value.state.playing }?.key
                activeTabId = fallback
                val next = publishActiveLocked()
                Triple(next, fallback != null, fallback == null)
            } else {
                Triple(_mediaState.value, false, false)
            }
        }
        if (notifyPolicy) onSuspendPolicyChanged(tabId, false)
        when {
            shouldSync -> syncForegroundService(snap)
            shouldStop -> stopForegroundService()
        }
    }

    fun buildDelegate(
        tabId: String,
        incognito: Boolean,
        titleProvider: () -> String,
        onFullscreenMedia: (Boolean, Long, Long) -> Unit,
    ): MediaSession.Delegate = object : MediaSession.Delegate {
        override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
            if (!isLiveSession(tabId, session)) return
            val title = titleProvider().ifBlank { appStr(R.string.web_media_in_mbrowser, "Media in MBrowser") }
            val next = WebMediaState(tabId = tabId, active = true, playing = false, title = title, incognito = incognito)
            val (snap, becameActive) = synchronized(lock) {
                tabEntries[tabId] = TabMediaEntry(next, WeakReference(mediaSession))
                val currentPlaying = activeTabId?.let { it != tabId && tabEntries[it]?.state?.playing == true } == true
                if (!currentPlaying) {
                    activeTabId = tabId
                    publishActiveLocked() to true
                } else {
                    _mediaState.value to false
                }
            }
            onSuspendPolicyChanged(tabId, true)
            if (becameActive) {
                WebMediaControlRegistry.bridge = this@GeckoMediaSessionBridge
                syncForegroundService(snap)
            }
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            if (!isLiveSession(tabId, session)) return
            deactivateTab(tabId, notifyPolicy = true)
        }

        override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
            if (!isLiveSession(tabId, session)) return
            val fallbackTitle = titleProvider().ifBlank { appStr(R.string.web_media_short, "Media") }
            val (snap, shouldSync) = synchronized(lock) {
                val base = baseStateLocked(tabId, incognito)
                val updated = base.copy(
                    tabId = tabId,
                    active = true,
                    title = meta.title?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                    artist = meta.artist.orEmpty(),
                    album = meta.album.orEmpty(),
                    incognito = incognito,
                )
                tabEntries[tabId] = TabMediaEntry(updated, WeakReference(mediaSession))
                val isCurrentOrEmpty = activeTabId == tabId || activeTabId == null
                if (isCurrentOrEmpty) {
                    activeTabId = tabId
                    publishActiveLocked() to true
                } else {
                    _mediaState.value to false
                }
            }
            if (shouldSync) syncForegroundService(snap)
        }

        override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
            if (!isLiveSession(tabId, session)) return
            val (snap, shouldSync) = synchronized(lock) {
                val base = baseStateLocked(tabId, incognito)
                val sessionRef = tabEntries[tabId]?.sessionRef ?: WeakReference(mediaSession)
                tabEntries[tabId] = TabMediaEntry(base.copy(features = features), sessionRef)
                if (activeTabId == tabId) publishActiveLocked() to true else _mediaState.value to false
            }
            if (shouldSync) syncForegroundService(snap)
        }

        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
            if (!isLiveSession(tabId, session)) return
            val fallbackTitle = titleProvider().ifBlank { appStr(R.string.web_media_short, "Media") }
            val snap = synchronized(lock) {
                val base = baseStateLocked(tabId, incognito)
                val updated = base.copy(
                    tabId = tabId,
                    active = true,
                    playing = true,
                    title = base.title.ifBlank { fallbackTitle },
                    incognito = incognito,
                )
                tabEntries[tabId] = TabMediaEntry(updated, WeakReference(mediaSession))
                activeTabId = tabId
                publishActiveLocked()
            }
            onSuspendPolicyChanged(tabId, true)
            WebMediaControlRegistry.bridge = this@GeckoMediaSessionBridge
            syncForegroundService(snap)
        }

        override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
            if (!isLiveSession(tabId, session)) return
            val (snap, shouldSync) = synchronized(lock) {
                val entry = tabEntries[tabId] ?: return@synchronized _mediaState.value to false
                tabEntries[tabId] = entry.copy(state = entry.state.copy(playing = false))
                if (activeTabId == tabId) publishActiveLocked() to true else _mediaState.value to false
            }
            if (shouldSync) syncForegroundService(snap)
        }

        override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
            if (!isLiveSession(tabId, session)) return
            deactivateTab(tabId, notifyPolicy = true)
        }

        override fun onPositionState(session: GeckoSession, mediaSession: MediaSession, positionState: MediaSession.PositionState) {
            if (!isLiveSession(tabId, session)) return
            val (snap, shouldSync) = synchronized(lock) {
                val entry = tabEntries[tabId] ?: return@synchronized _mediaState.value to false
                val updated = entry.state.copy(
                    durationSec = positionState.duration.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                    positionSec = positionState.position.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                    playbackRate = positionState.playbackRate.takeIf { it.isFinite() && it > 0.0 } ?: 1.0,
                )
                tabEntries[tabId] = entry.copy(state = updated)
                if (activeTabId == tabId) publishActiveLocked() to true else _mediaState.value to false
            }
            if (shouldSync) syncForegroundService(snap)
        }

        override fun onFullscreen(
            session: GeckoSession,
            mediaSession: MediaSession,
            enabled: Boolean,
            meta: MediaSession.ElementMetadata?,
        ) {
            if (!isLiveSession(tabId, session)) return
            val width = meta?.width ?: 0L
            val height = meta?.height ?: 0L
            val hasDims = width > 0L && height > 0L
            synchronized(lock) {
                val base = baseStateLocked(tabId, incognito)
                val isVideo = when {
                    meta != null -> meta.videoTrackCount > 0 || hasDims
                    enabled -> true
                    else -> base.isVideo
                }
                val updated = base.copy(
                    tabId = tabId,
                    active = base.active || enabled,
                    isFullscreen = enabled,
                    isVideo = isVideo,
                    videoWidth = width,
                    videoHeight = height,
                    durationSec = meta?.duration?.takeIf { it > 0.0 } ?: base.durationSec,
                )
                tabEntries[tabId] = TabMediaEntry(updated, WeakReference(mediaSession))
                if (activeTabId == tabId || (enabled && activeTabId == null)) {
                    activeTabId = tabId
                    publishActiveLocked()
                }
            }
            onFullscreenMedia(enabled, width, height)
        }
    }

    fun play() {
        activeSession()?.play()
    }

    fun pause() {
        activeSession()?.pause()
    }

    fun stop() {
        val entries = synchronized(lock) {
            val snapshot = tabEntries.entries.map { it.key to it.value.sessionRef?.get() }
            tabEntries.clear()
            activeTabId = null
            publishActiveLocked()
            snapshot
        }
        entries.forEach { (id, session) ->
            runCatching { session?.stop() }
            onSuspendPolicyChanged(id, false)
        }
        stopForegroundService()
    }

    fun dispose() {
        stop()
        if (WebMediaControlRegistry.bridge === this) {
            WebMediaControlRegistry.bridge = null
        }
    }

    fun seekTo(positionSec: Double) {
        activeSession()?.seekTo(positionSec.coerceAtLeast(0.0), false)
    }

    fun seekForward() {
        val current = _mediaState.value
        val session = activeSession() ?: return
        if ((current.features and MediaSession.Feature.SEEK_FORWARD) != 0L) session.seekForward()
        else session.seekTo((current.positionSec + SEEK_STEP_SECONDS).coerceAtLeast(0.0), false)
    }

    fun seekBackward() {
        val current = _mediaState.value
        val session = activeSession() ?: return
        if ((current.features and MediaSession.Feature.SEEK_BACKWARD) != 0L) session.seekBackward()
        else session.seekTo((current.positionSec - SEEK_STEP_SECONDS).coerceAtLeast(0.0), false)
    }

    fun nextTrack() {
        activeSession()?.nextTrack()
    }

    fun previousTrack() {
        activeSession()?.previousTrack()
    }

    fun clearIfTabClosed(tabId: String) {
        val hadEntry = synchronized(lock) { tabEntries.containsKey(tabId) }
        if (hadEntry) deactivateTab(tabId, notifyPolicy = true)
    }

    private fun syncForegroundService(snap: WebMediaState) {
        WebMediaControlRegistry.latestState.value = snap
        if (!snap.active) {
            stopForegroundService()
            return
        }
        if (snap.playing && !WebMediaControlRegistry.serviceRunning) {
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
