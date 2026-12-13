package app.mbrowser.viewmodel

import android.util.Rational
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebMediaState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoSession

private const val PIP_MIN_RATIO = 0.42f
private const val PIP_MAX_RATIO = 2.39f
private const val PIP_DEFAULT_WIDTH = 16
private const val PIP_DEFAULT_HEIGHT = 9
private const val RATIO_SCALE = 1000

data class FindInPageState(
    val visible: Boolean = false,
    val query: String = "",
    val matchCase: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val found: Boolean = false,
)

data class FullscreenMediaState(
    val isFullscreen: Boolean = false,
    val inPip: Boolean = false,
    val tabId: String = "",
    val videoWidth: Long = 0L,
    val videoHeight: Long = 0L,
    val canEnterPip: Boolean = false,
)

internal interface FindEnginePort {
    fun findInPage(tabId: String, query: String, flags: Int, onResult: (GeckoSession.FinderResult?) -> Unit)
    fun clearFindInPage(tabId: String)
    fun exitFullScreen(tabId: String)
    fun setPipMode(inPip: Boolean)
}

/**
 * Coordinates in-page search ([SessionFinder]), fullscreen HTML5 video,
 * Picture-in-Picture transitions, and active GeckoView MediaSession controls.
 */
class BrowserMediaFindCoordinator internal constructor(
    private val state: UiStateHolder,
    private val enginePort: FindEnginePort,
    val mediaState: StateFlow<WebMediaState>,
    private val onPlay: () -> Unit = {},
    private val onPause: () -> Unit = {},
    private val onStopMedia: () -> Unit = {},
    private val onNextTrack: () -> Unit = {},
    private val onPrevTrack: () -> Unit = {},
) {
    private val _findState = MutableStateFlow(FindInPageState())
    val findState: StateFlow<FindInPageState> = _findState.asStateFlow()

    private val _fullscreenState = MutableStateFlow(FullscreenMediaState())
    val fullscreenState: StateFlow<FullscreenMediaState> = _fullscreenState.asStateFlow()

    fun openFindInPage() {
        _findState.update { it.copy(visible = true) }
        val existingQuery = _findState.value.query
        if (existingQuery.isNotEmpty()) {
            executeFind(existingQuery, backwards = false)
        }
    }

    fun updateFindQuery(query: String) {
        _findState.update {
            it.copy(
                query = query,
                current = if (query.isEmpty()) 0 else it.current,
                total = if (query.isEmpty()) 0 else it.total,
                found = if (query.isEmpty()) false else it.found,
            )
        }
        val tabId = state.value.activeTabId
        if (query.isEmpty()) {
            enginePort.clearFindInPage(tabId)
        } else {
            executeFind(query, backwards = false)
        }
    }

    fun findNext() {
        val query = _findState.value.query
        if (query.isNotEmpty()) executeFind(query, backwards = false)
    }

    fun findPrevious() {
        val query = _findState.value.query
        if (query.isNotEmpty()) executeFind(query, backwards = true)
    }

    fun toggleFindMatchCase() {
        _findState.update { it.copy(matchCase = !it.matchCase) }
        val query = _findState.value.query
        if (query.isNotEmpty()) executeFind(query, backwards = false)
    }

    fun closeFindInPage() {
        val tabId = state.value.activeTabId
        enginePort.clearFindInPage(tabId)
        _findState.value = FindInPageState()
    }

    fun onFullscreenChanged(
        tabId: String,
        fullScreen: Boolean,
        videoWidth: Long = 0L,
        videoHeight: Long = 0L,
    ) {
        val activeMedia = mediaState.value
        val hasVideoDims = videoWidth > 0L && videoHeight > 0L
        val isVideo = hasVideoDims || (activeMedia.tabId == tabId && (activeMedia.isVideo || activeMedia.playing))
        val w = if (videoWidth > 0L) videoWidth else activeMedia.videoWidth
        val h = if (videoHeight > 0L) videoHeight else activeMedia.videoHeight
        _fullscreenState.value = if (!fullScreen) {
            FullscreenMediaState()
        } else {
            FullscreenMediaState(
                isFullscreen = true,
                inPip = _fullscreenState.value.inPip,
                tabId = tabId,
                videoWidth = w,
                videoHeight = h,
                canEnterPip = isVideo,
            )
        }
    }

    fun exitFullScreen() {
        val tabId = _fullscreenState.value.tabId.ifBlank { state.value.activeTabId }
        enginePort.exitFullScreen(tabId)
        _fullscreenState.value = FullscreenMediaState()
    }

    fun setPictureInPictureMode(inPip: Boolean) {
        enginePort.setPipMode(inPip)
        _fullscreenState.update { cur ->
            val mediaActive = mediaState.value.active
            val stillFullscreen = inPip || cur.isFullscreen || mediaActive
            cur.copy(inPip = inPip, isFullscreen = if (inPip) true else cur.isFullscreen && stillFullscreen)
        }
    }

    fun canEnterPipNow(): Boolean {
        val fs = _fullscreenState.value
        val media = mediaState.value
        val activeTabId = state.value.activeTabId
        val activeVideoMedia = media.active && media.playing && media.isVideo && media.tabId == activeTabId
        val fullscreenVideo = fs.isFullscreen && fs.canEnterPip
        return state.value.activeScreen == MBrowserScreen.BROWSER && (fullscreenVideo || activeVideoMedia)
    }

    fun pipAspectRatio(): Rational {
        val fs = _fullscreenState.value
        val media = mediaState.value
        val rawW = fs.videoWidth.takeIf { it > 0L } ?: media.videoWidth
        val rawH = fs.videoHeight.takeIf { it > 0L } ?: media.videoHeight
        return clampPipAspectRatio(rawW, rawH)
    }

    fun toggleMediaPlayPause() {
        if (mediaState.value.playing) onPause() else onPlay()
    }

    fun stopMediaPlayback() = onStopMedia()

    fun nextMediaTrack() = onNextTrack()

    fun previousMediaTrack() = onPrevTrack()

    private fun executeFind(query: String, backwards: Boolean) {
        var flags = 0
        if (backwards) flags = flags or GeckoSession.FINDER_FIND_BACKWARDS
        if (_findState.value.matchCase) flags = flags or GeckoSession.FINDER_FIND_MATCH_CASE
        val tabId = state.value.activeTabId
        enginePort.findInPage(tabId, query, flags) { res ->
            if (res == null) return@findInPage
            _findState.update { cur ->
                if (!cur.visible) cur
                else cur.copy(current = res.current, total = res.total, found = res.found)
            }
        }
    }

    companion object {
        fun clampPipAspectRatio(width: Long, height: Long): Rational {
            if (width <= 0L || height <= 0L) {
                return Rational(PIP_DEFAULT_WIDTH, PIP_DEFAULT_HEIGHT)
            }
            val ratio = (width.toFloat() / height.toFloat()).coerceIn(PIP_MIN_RATIO, PIP_MAX_RATIO)
            return Rational((ratio * RATIO_SCALE).toInt().coerceAtLeast(1), RATIO_SCALE)
        }

        internal fun createAndroidPort(geckoEngine: MBrowserGeckoEngine): FindEnginePort =
            object : FindEnginePort {
                override fun findInPage(
                    tabId: String,
                    query: String,
                    flags: Int,
                    onResult: (GeckoSession.FinderResult?) -> Unit,
                ) = geckoEngine.pageActions.findInPage(tabId, query, flags, onResult)

                override fun clearFindInPage(tabId: String) = geckoEngine.pageActions.clearFindInPage(tabId)

                override fun exitFullScreen(tabId: String) = geckoEngine.pageActions.exitFullScreen(tabId)

                override fun setPipMode(inPip: Boolean) = geckoEngine.pageActions.setPipMode(inPip)
            }
    }
}
