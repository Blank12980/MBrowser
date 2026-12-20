package app.mbrowser.viewmodel

import android.util.Rational
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebMediaState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.atomic.AtomicLong

private const val PIP_MIN_RATIO = 0.42f
private const val PIP_MAX_RATIO = 2.39f
private const val PIP_DEFAULT_WIDTH = 16
private const val PIP_DEFAULT_HEIGHT = 9
private const val RATIO_SCALE = 1000

internal data class FindMatchResult(
    val current: Int,
    val total: Int,
    val found: Boolean,
)

private data class TabFullscreenEntry(
    val videoWidth: Long = 0L,
    val videoHeight: Long = 0L,
    val isVideo: Boolean = false,
)

data class FindInPageState(
    val visible: Boolean = false,
    val query: String = "",
    val matchCase: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val found: Boolean = false,
    val failed: Boolean = false,
    val searching: Boolean = false,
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
    fun findInPage(tabId: String, query: String, flags: Int, onResult: (FindMatchResult?) -> Unit)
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

    private val findRequestSeq = AtomicLong(0L)
    private var activeFindTabId: String? = null
    private val fullscreenByTab = mutableMapOf<String, TabFullscreenEntry>()
    private var inPipMode: Boolean = false

    fun openFindInPage() {
        val tabId = state.value.activeTabId
        if (activeFindTabId != null && activeFindTabId != tabId) {
            closeFindInPage(activeFindTabId)
        }
        activeFindTabId = tabId
        _findState.update { it.copy(visible = true) }
        val existingQuery = _findState.value.query
        if (existingQuery.isNotEmpty()) {
            executeFind(existingQuery, backwards = false)
        }
    }

    fun updateFindQuery(query: String) {
        val tabId = state.value.activeTabId
        if (query.isEmpty()) {
            findRequestSeq.incrementAndGet()
            _findState.update {
                it.copy(query = "", current = 0, total = 0, found = false, failed = false, searching = false)
            }
            enginePort.clearFindInPage(tabId)
        } else {
            _findState.update {
                it.copy(query = query, current = 0, total = 0, found = false, failed = false, searching = true)
            }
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
        val nextCase = !_findState.value.matchCase
        val query = _findState.value.query
        _findState.update {
            it.copy(
                matchCase = nextCase,
                current = 0,
                total = 0,
                found = false,
                failed = false,
                searching = query.isNotEmpty(),
            )
        }
        if (query.isNotEmpty()) executeFind(query, backwards = false)
    }

    fun closeFindInPage(targetTabId: String? = null) {
        findRequestSeq.incrementAndGet()
        val tabToClear = targetTabId ?: activeFindTabId ?: state.value.activeTabId
        activeFindTabId = null
        _findState.value = FindInPageState()
        if (tabToClear.isNotBlank()) enginePort.clearFindInPage(tabToClear)
    }

    fun onActiveTabChanged(tabId: String) {
        publishFullscreenState(tabId)
    }

    fun clearTabState(tabId: String) {
        fullscreenByTab.remove(tabId)
        if (activeFindTabId == tabId) closeFindInPage(tabId)
        publishFullscreenState(state.value.activeTabId)
    }

    fun onFullscreenChanged(
        tabId: String,
        fullScreen: Boolean,
        videoWidth: Long = 0L,
        videoHeight: Long = 0L,
    ) {
        if (!fullScreen) {
            fullscreenByTab.remove(tabId)
        } else {
            val existing = fullscreenByTab[tabId]
            val mediaForTab = mediaState.value.takeIf { it.tabId == tabId }
            val w = videoWidth.takeIf { it > 0L }
                ?: existing?.videoWidth?.takeIf { it > 0L }
                ?: mediaForTab?.videoWidth ?: 0L
            val h = videoHeight.takeIf { it > 0L }
                ?: existing?.videoHeight?.takeIf { it > 0L }
                ?: mediaForTab?.videoHeight ?: 0L
            val isVideo = (videoWidth > 0L && videoHeight > 0L) ||
                (w > 0L && h > 0L) ||
                (existing?.isVideo == true) ||
                (mediaForTab?.isVideo == true)
            fullscreenByTab[tabId] = TabFullscreenEntry(videoWidth = w, videoHeight = h, isVideo = isVideo)
        }
        publishFullscreenState(state.value.activeTabId)
    }

    fun exitFullScreen() {
        val tabId = state.value.activeTabId.ifBlank { _fullscreenState.value.tabId }
        fullscreenByTab.remove(tabId)
        enginePort.exitFullScreen(tabId)
        publishFullscreenState(state.value.activeTabId)
    }

    fun setPictureInPictureMode(inPip: Boolean) {
        inPipMode = inPip
        enginePort.setPipMode(inPip)
        publishFullscreenState(state.value.activeTabId)
    }

    fun canEnterPipNow(): Boolean {
        val activeTabId = state.value.activeTabId
        val entry = fullscreenByTab[activeTabId]
        val media = mediaState.value
        val activeVideoMedia = media.active && media.playing && media.isVideo && media.tabId == activeTabId
        val fullscreenVideo = entry?.isVideo == true
        return state.value.activeScreen == MBrowserScreen.BROWSER && (fullscreenVideo || activeVideoMedia)
    }

    fun pipAspectRatio(): Rational {
        val activeTabId = state.value.activeTabId
        val entry = fullscreenByTab[activeTabId]
        val mediaForTab = mediaState.value.takeIf { it.tabId == activeTabId }
        val rawW = entry?.videoWidth?.takeIf { it > 0L } ?: mediaForTab?.videoWidth ?: 0L
        val rawH = entry?.videoHeight?.takeIf { it > 0L } ?: mediaForTab?.videoHeight ?: 0L
        return clampPipAspectRatio(rawW, rawH)
    }

    fun toggleMediaPlayPause() {
        if (mediaState.value.playing) onPause() else onPlay()
    }

    fun stopMediaPlayback() = onStopMedia()

    fun nextMediaTrack() = onNextTrack()

    fun previousMediaTrack() = onPrevTrack()

    private fun publishFullscreenState(activeTabId: String) {
        val entry = fullscreenByTab[activeTabId]
        _fullscreenState.value = if (entry == null) {
            FullscreenMediaState(inPip = inPipMode, tabId = if (inPipMode) activeTabId else "")
        } else {
            FullscreenMediaState(
                isFullscreen = true,
                inPip = inPipMode,
                tabId = activeTabId,
                videoWidth = entry.videoWidth,
                videoHeight = entry.videoHeight,
                canEnterPip = entry.isVideo,
            )
        }
    }

    private fun executeFind(query: String, backwards: Boolean) {
        val reqSeq = findRequestSeq.incrementAndGet()
        val matchCase = _findState.value.matchCase
        var flags = 0
        if (backwards) flags = flags or GeckoSession.FINDER_FIND_BACKWARDS
        if (matchCase) flags = flags or GeckoSession.FINDER_FIND_MATCH_CASE
        val tabId = state.value.activeTabId
        activeFindTabId = tabId
        enginePort.findInPage(tabId, query, flags) { res ->
            if (reqSeq != findRequestSeq.get() || state.value.activeTabId != tabId) return@findInPage
            _findState.update { cur ->
                val sameQuery = cur.visible && cur.query == query && cur.matchCase == matchCase
                if (!sameQuery) {
                    cur
                } else if (res == null) {
                    cur.copy(current = 0, total = 0, found = false, failed = true, searching = false)
                } else {
                    cur.copy(current = res.current, total = res.total, found = res.found, failed = false, searching = false)
                }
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
                    onResult: (FindMatchResult?) -> Unit,
                ) = geckoEngine.pageActions.findInPage(tabId, query, flags) { res ->
                    onResult(res?.let { FindMatchResult(it.current, it.total, it.found) })
                }

                override fun clearFindInPage(tabId: String) = geckoEngine.pageActions.clearFindInPage(tabId)

                override fun exitFullScreen(tabId: String) = geckoEngine.pageActions.exitFullScreen(tabId)

                override fun setPipMode(inPip: Boolean) = geckoEngine.pageActions.setPipMode(inPip)
            }
    }
}
