package app.mbrowser.engine.book

import android.content.Context
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.rust.AiRequestTelemetryDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-featured audiobook narration controller:
 * - Configurable multi-minute lookahead reserve across chapters (default 3 min, adjustable 1..15 min)
 * - Exact millisecond position & playback speed persistence/resume
 * - Parallel batch LLM markup cached independently of voice
 * - Jitter-buffered live HTTP TTS streaming + seamless single-AudioTrack transitions
 * - Foreground MediaSession service with lock-screen & Bluetooth headset controls
 * - ±15s skip & Sleep Timer (10..60 min / End of Chapter)
 */
class BookNarrationController(
    context: Context,
    private val bookId: String,
    private val bookTitle: String,
    private val sections: List<DocumentSection>,
    private val chunkStore: BookAudioChunkStore,
    private val resolvePipeline: (explicitTtsModelId: String?, explicitVoiceEntityId: String?) -> ResolvedBookTtsPipeline?,
    private val onTelemetryLogs: (List<AiRequestTelemetryDto>) -> Unit,
    private val onActiveSectionChanged: (Int) -> Unit,
    private val onPersistAudioPosition: (sectionIndex: Int, chunkIndex: Int, positionMs: Long, speed: Float) -> Unit,
    initialSectionIndex: Int = 0,
    initialChunkIndex: Int = 0,
    initialPositionMs: Long = 0L,
    initialPlaybackSpeed: Float = 1.0f,
    hasSavedAudioPosition: Boolean = false,
    initialTtsModelId: String? = null,
    initialVoiceEntityId: String? = null,
    private val onPersistAudioSelection: (ttsModelId: String?, voiceEntityId: String?) -> Unit = { _, _ -> },
    private val onPersistBufferAheadMinutes: (ttsModelId: String, minutes: Int) -> Unit = { _, _ -> },
    private val isIncognito: Boolean = false,
) {
    companion object {
        private const val DEFAULT_BUFFER_MINUTES = 3
        private const val MIN_BUFFER_MINUTES = 1
        private const val MAX_BUFFER_MINUTES = 15
        private const val MIN_SPEED = 0.5f
        private const val MAX_SPEED = 2.5f
        private const val POSITION_PERSIST_INTERVAL_MS = 3_000L
        private const val MEDIA_NOTIF_SYNC_INTERVAL_MS = 2_000L
        private const val SKIP_DELTA_MS = 15_000L
        private const val SKIP_BACK_RESTART_THRESHOLD_MS = 4_000L
        private const val SKIP_FORWARD_MARGIN_MS = 400L
        private const val PREV_RESTART_THRESHOLD_MS = 3_500L
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val safeInitialSec = initialSectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
    private val _state = MutableStateFlow(
        BookNarrationState(
            visible = hasSavedAudioPosition,
            sectionIndex = safeInitialSec,
            chunkIndex = initialChunkIndex.coerceAtLeast(0),
            positionMs = initialPositionMs.coerceAtLeast(0L),
            playbackSpeed = initialPlaybackSpeed.coerceIn(MIN_SPEED, MAX_SPEED),
            hasSavedPosition = hasSavedAudioPosition,
            bufferAheadMinutes = (
                resolvePipeline(initialTtsModelId, initialVoiceEntityId)?.bufferAheadMinutes ?: DEFAULT_BUFFER_MINUTES
                ).coerceIn(MIN_BUFFER_MINUTES, MAX_BUFFER_MINUTES),
            selectedTtsModelId = initialTtsModelId,
            selectedVoiceEntityId = initialVoiceEntityId,
        ),
    )
    val state: StateFlow<BookNarrationState> = _state.asStateFlow()

    private var lastPersistedPosAtMs = 0L
    private var lastMediaSyncAtMs = 0L

    private val orchestrator = BookTtsPipelineOrchestrator(
        bookId = bookId,
        bookTitle = bookTitle,
        chunkStore = chunkStore,
        ioScope = scope,
        onTelemetryLogs = { logs -> scope.launch(Dispatchers.Main.immediate) { onTelemetryLogs(logs) } },
        onChunkCached = { secIdx ->
            scope.launch(Dispatchers.Main.immediate) {
                refreshCacheStatsForSection(secIdx)
                reserveManager.refreshReserveMetrics()
            }
        },
        markupConcurrency = 3,
        synthesisConcurrency = 2,
    )

    private val mediaCallbacks = object : BookNarrationMediaCallbacks {
        override fun onMediaTogglePlayPause() { scope.launch { togglePlayPause() } }
        override fun onMediaRewind15() { scope.launch { skipByMs(-SKIP_DELTA_MS) } }
        override fun onMediaForward15() { scope.launch { skipByMs(SKIP_DELTA_MS) } }
        override fun onMediaNextChunk() { scope.launch { nextChunk() } }
        override fun onMediaPrevChunk() { scope.launch { previousChunk() } }
        override fun onMediaSeekTo(positionMs: Long) { scope.launch { seekToMs(positionMs) } }
        override fun onMediaStop() { scope.launch { stop() } }
    }

    private lateinit var reserveManager: BookNarrationReserveManager
    private lateinit var playbackHelper: BookNarrationPlaybackHelper

    private val player = BookAudioPlayer(
        context = appContext,
        onProgress = ::handlePlayerProgress,
        onChunkCompleted = { gapless -> playbackHelper.handleChunkCompleted(gapless, ::persistPositionNow) },
        onPausedExternally = ::handlePausedExternally,
        onPlaybackError = { msg ->
            _state.update { it.copy(phase = BookNarrationPhase.ERROR, isBuffering = false, errorMessage = msg) }
            persistPositionNow()
            BookNarrationServiceBridge.stop(appContext)
        },
        onBufferingChanged = { buffering ->
            _state.update { it.copy(isBuffering = buffering) }
            syncMediaService()
        },
    )

    init {
        playbackHelper = BookNarrationPlaybackHelper(
            appContext = appContext,
            bookId = bookId,
            bookTitle = bookTitle,
            sections = sections,
            chunkStore = chunkStore,
            orchestrator = orchestrator,
            player = player,
            state = _state,
            scope = scope,
            resolvePipeline = resolvePipeline,
            onActiveSectionChanged = onActiveSectionChanged,
            onPersistAudioPosition = onPersistAudioPosition,
            onAfterChunkStarted = { secIdx ->
                refreshCacheStatsForSection(secIdx)
                reserveManager.refreshReserveMetrics()
                reserveManager.ensureReserveFilling()
            },
            isIncognito = isIncognito,
        )
        reserveManager = BookNarrationReserveManager(
            bookId = bookId,
            chunkStore = chunkStore,
            orchestrator = orchestrator,
            player = player,
            state = _state,
            scope = scope,
            resolvePipeline = resolvePipeline,
            collectNextTargets = playbackHelper::collectNextTargets,
            chunksForSection = playbackHelper::chunksForSection,
            onRefreshSectionStats = ::refreshCacheStatsForSection,
        )
        BookNarrationServiceBridge.callbacks = mediaCallbacks
        refreshCacheStatsForSection(safeInitialSec)
        reserveManager.refreshReserveMetrics()
    }

    private fun handlePlayerProgress(pos: Long, dur: Long) {
        _state.update { it.copy(positionMs = pos, durationMs = dur, hasSavedPosition = true) }
        val now = System.currentTimeMillis()
        if (now - lastPersistedPosAtMs >= POSITION_PERSIST_INTERVAL_MS) {
            lastPersistedPosAtMs = now
            persistPositionNow()
        }
        if (now - lastMediaSyncAtMs >= MEDIA_NOTIF_SYNC_INTERVAL_MS) {
            lastMediaSyncAtMs = now
            syncMediaService()
        }
    }

    private fun handlePausedExternally() {
        _state.update {
            if (it.phase == BookNarrationPhase.PLAYING) it.copy(phase = BookNarrationPhase.PAUSED, isBuffering = false) else it
        }
        persistPositionNow()
        syncMediaService()
    }

    fun persistPositionNow() {
        val st = _state.value
        val hasProgress = st.hasSavedPosition || st.phase != BookNarrationPhase.IDLE || st.positionMs > 0L
        if (hasProgress || st.chunkIndex > 0 || st.sectionIndex > 0) {
            onPersistAudioPosition(st.sectionIndex, st.chunkIndex, st.positionMs, st.playbackSpeed)
        }
    }

    fun showPanel(currentSectionIndex: Int) {
        val st = _state.value
        val targetSec = if (st.hasSavedPosition) st.sectionIndex else currentSectionIndex
        _state.update { it.copy(visible = true) }
        refreshCacheStatsForSection(targetSec)
        reserveManager.refreshReserveMetrics()
    }

    fun hideBar() {
        persistPositionNow()
        stop()
        _state.update { it.copy(visible = false) }
    }

    fun resumeFromSavedPosition() {
        val st = _state.value
        playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex, startOffsetMs = st.positionMs, fromGaplessHandoff = false)
    }

    fun startFrom(sectionIndex: Int, paragraphIndex: Int = 0) {
        val safeSec = sectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val plans = playbackHelper.chunksForSection(safeSec, pipeline)
        if (plans.isEmpty()) {
            val nextNonEmpty = ((safeSec + 1) until sections.size).firstOrNull {
                playbackHelper.chunksForSection(it, pipeline).isNotEmpty()
            }
            if (nextNonEmpty != null) {
                startFrom(nextNonEmpty, 0)
            } else {
                _state.update {
                    it.copy(
                        visible = true,
                        phase = BookNarrationPhase.ERROR,
                        errorMessage = docStr(R.string.doc_chapter_no_text, "This chapter has no text to narrate"),
                    )
                }
            }
            return
        }
        playbackHelper.playSpecificChunk(safeSec, BookTtsChunker.findChunkForParagraph(plans, paragraphIndex), 0L, false)
    }

    fun startChunk(sectionIndex: Int, chunkIndex: Int, startOffsetMs: Long = 0L) {
        playbackHelper.playSpecificChunk(sectionIndex, chunkIndex, startOffsetMs = startOffsetMs, fromGaplessHandoff = false)
    }

    fun togglePlayPause() {
        val st = _state.value
        when (st.phase) {
            BookNarrationPhase.PLAYING -> {
                player.pause()
                _state.update { it.copy(phase = BookNarrationPhase.PAUSED, isBuffering = false) }
                persistPositionNow()
                syncMediaService()
            }
            BookNarrationPhase.PAUSED -> {
                if (player.resume()) {
                    _state.update { it.copy(phase = BookNarrationPhase.PLAYING, errorMessage = null) }
                    syncMediaService()
                    reserveManager.ensureReserveFilling()
                } else {
                    playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex, st.positionMs, fromGaplessHandoff = false)
                }
            }
            BookNarrationPhase.IDLE, BookNarrationPhase.ERROR ->
                playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex, st.positionMs, fromGaplessHandoff = false)
            BookNarrationPhase.PREPARING_MARKUP, BookNarrationPhase.SYNTHESIZING -> {
                playbackHelper.cancelPlayJob()
                reserveManager.cancelReserveOnly()
                orchestrator.cancelAudioStreamsOnly()
                _state.update { it.copy(phase = BookNarrationPhase.PAUSED, isBuffering = false, isReserveSynthesizing = false) }
                persistPositionNow()
                syncMediaService()
            }
        }
    }

    fun skipByMs(deltaMs: Long) {
        val st = _state.value
        if (st.phase != BookNarrationPhase.PLAYING && st.phase != BookNarrationPhase.PAUSED) {
            if (st.hasSavedPosition) {
                _state.update { it.copy(positionMs = (st.positionMs + deltaMs).coerceAtLeast(0L)) }
                persistPositionNow()
            }
            return
        }
        val target = st.positionMs + deltaMs
        val dur = st.durationMs
        when {
            target < 0L -> if (st.positionMs > SKIP_BACK_RESTART_THRESHOLD_MS) seekToMs(0L) else previousChunk(forcePrevious = true)
            dur > 0L && target >= dur - SKIP_FORWARD_MARGIN_MS -> nextChunk()
            else -> seekToMs(target.coerceAtLeast(0L))
        }
    }

    fun nextChunk() {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val curPlans = playbackHelper.chunksForSection(st.sectionIndex, pipeline)
        if (st.chunkIndex + 1 < curPlans.size) {
            playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex + 1, startOffsetMs = 0L, fromGaplessHandoff = false)
        } else {
            val nextSec = ((st.sectionIndex + 1) until sections.size).firstOrNull {
                playbackHelper.chunksForSection(it, pipeline).isNotEmpty()
            }
            if (nextSec != null) playbackHelper.playSpecificChunk(nextSec, 0, startOffsetMs = 0L, fromGaplessHandoff = false)
        }
    }

    fun previousChunk(forcePrevious: Boolean = false) {
        val st = _state.value
        if (!forcePrevious && st.positionMs > PREV_RESTART_THRESHOLD_MS) {
            seekToMs(0L)
            return
        }
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        if (st.chunkIndex > 0) {
            playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex - 1, startOffsetMs = 0L, fromGaplessHandoff = false)
        } else {
            val prevSec = ((st.sectionIndex - 1) downTo 0).firstOrNull {
                playbackHelper.chunksForSection(it, pipeline).isNotEmpty()
            }
            if (prevSec != null) {
                val prevPlans = playbackHelper.chunksForSection(prevSec, pipeline)
                playbackHelper.playSpecificChunk(prevSec, prevPlans.lastIndex.coerceAtLeast(0), 0L, false)
            }
        }
    }

    fun seekToMs(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        _state.update { it.copy(positionMs = clamped, hasSavedPosition = true) }
        player.seekTo(clamped)
        persistPositionNow()
        syncMediaService()
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        player.setSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
        persistPositionNow()
        syncMediaService()
        reserveManager.ensureReserveFilling()
    }

    fun setBufferAheadMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(MIN_BUFFER_MINUTES, MAX_BUFFER_MINUTES)
        _state.update { it.copy(bufferAheadMinutes = clamped) }
        val st = _state.value
        resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)?.let { onPersistBufferAheadMinutes(it.ttsModel.id, clamped) }
        reserveManager.refreshReserveMetrics()
        reserveManager.ensureReserveFilling()
    }

    fun setSleepTimer(option: SleepTimerOption) {
        reserveManager.setSleepTimer(option) {
            player.pause()
            _state.update {
                it.copy(phase = BookNarrationPhase.PAUSED, sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingMs = 0L)
            }
            persistPositionNow()
            syncMediaService()
        }
    }

    fun setUseSkillMarkup(enabled: Boolean) {
        _state.update { it.copy(useSkillMarkup = enabled) }
        refreshCacheStatsForSection(_state.value.sectionIndex)
        reserveManager.refreshReserveMetrics()
    }

    fun setAutoScroll(enabled: Boolean) {
        _state.update { it.copy(autoScrollText = enabled) }
    }

    fun setSelectedTtsModelId(modelId: String?) {
        persistPositionNow()
        playbackHelper.cancelPlayJob()
        reserveManager.cancelReserveOnly()
        orchestrator.cancelAll()
        player.stopAndRelease()
        BookNarrationServiceBridge.stop(appContext)
        val nextPipeline = resolvePipeline(modelId, _state.value.selectedVoiceEntityId)
        val resolvedVoiceId = nextPipeline?.voice?.id
        _state.update {
            it.copy(
                selectedTtsModelId = modelId,
                selectedVoiceEntityId = resolvedVoiceId,
                bufferAheadMinutes = nextPipeline?.bufferAheadMinutes?.coerceIn(MIN_BUFFER_MINUTES, MAX_BUFFER_MINUTES)
                    ?: it.bufferAheadMinutes,
                phase = BookNarrationPhase.IDLE,
                isBuffering = false,
                isReserveSynthesizing = false,
                errorMessage = null,
            )
        }
        playbackHelper.clearSectionCache()
        onPersistAudioSelection(modelId, resolvedVoiceId)
        refreshCacheStatsForSection(_state.value.sectionIndex)
        reserveManager.refreshReserveMetrics()
    }

    fun setSelectedVoiceId(voiceEntityId: String?) {
        persistPositionNow()
        playbackHelper.cancelPlayJob()
        reserveManager.cancelReserveOnly()
        // Changing ONLY the voice cancels audio streams but preserves cached & in-flight LLM markup!
        orchestrator.cancelAudioStreamsOnly()
        player.stopAndRelease()
        BookNarrationServiceBridge.stop(appContext)
        _state.update {
            it.copy(
                selectedVoiceEntityId = voiceEntityId,
                phase = BookNarrationPhase.IDLE,
                isBuffering = false,
                isReserveSynthesizing = false,
                errorMessage = null,
            )
        }
        onPersistAudioSelection(_state.value.selectedTtsModelId, voiceEntityId)
        refreshCacheStatsForSection(_state.value.sectionIndex)
        reserveManager.refreshReserveMetrics()
    }

    fun regenerateCurrentChunk() {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val plan = playbackHelper.chunksForSection(st.sectionIndex, pipeline).getOrNull(st.chunkIndex) ?: return
        chunkStore.deleteChunk(bookId, orchestrator.profileKeyFor(pipeline, st.useSkillMarkup), plan)
        chunkStore.deleteMarkup(bookId, orchestrator.markupKeyFor(pipeline, st.useSkillMarkup), plan)
        refreshCacheStatsForSection(st.sectionIndex)
        playbackHelper.playSpecificChunk(st.sectionIndex, st.chunkIndex, startOffsetMs = 0L, fromGaplessHandoff = false)
    }

    fun pregenerateCurrentChapter(targetSectionIndex: Int = _state.value.sectionIndex) {
        reserveManager.toggleChapterPregeneration(targetSectionIndex)
    }

    fun clearBookAudioCache() {
        stop()
        scope.launch {
            withContext(Dispatchers.IO) { chunkStore.clearBookCache(bookId) }
            refreshCacheStatsForSection(_state.value.sectionIndex)
            reserveManager.refreshReserveMetrics()
        }
    }

    fun stop() {
        persistPositionNow()
        playbackHelper.cancelPlayJob()
        reserveManager.cancelAll()
        orchestrator.cancelAll()
        player.stopAndRelease()
        BookNarrationServiceBridge.stop(appContext)
        _state.update {
            it.copy(
                phase = BookNarrationPhase.IDLE,
                isBuffering = false,
                isReserveSynthesizing = false,
                chapterPregenActive = false,
                sleepTimerOption = SleepTimerOption.OFF,
                sleepTimerRemainingMs = 0L,
                errorMessage = null,
            )
        }
    }

    fun release() {
        persistPositionNow()
        if (BookNarrationServiceBridge.callbacks === mediaCallbacks) BookNarrationServiceBridge.callbacks = null
        stop()
        scope.cancel()
    }

    fun refreshCacheStatsForSection(sectionIndex: Int) {
        reserveManager.refreshCacheStatsForSection(sectionIndex)
    }

    private fun syncMediaService() {
        BookNarrationMediaSync.sync(appContext, bookTitle, sections, _state.value, isIncognito)
    }
}
