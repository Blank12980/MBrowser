package app.mbrowser.engine.book

import android.content.Context
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

internal object BookNarrationMediaSync {
    private const val BUFFER_BADGE_MIN_MS = 5_000L
    private const val MILLIS_PER_SECOND = 1_000L
    private const val SECONDS_PER_MINUTE = 60

    fun sync(
        appContext: Context,
        bookTitle: String,
        sections: List<DocumentSection>,
        st: BookNarrationState,
        isIncognito: Boolean = false,
    ) {
        val active = st.phase == BookNarrationPhase.PLAYING ||
            st.phase == BookNarrationPhase.PAUSED ||
            st.phase == BookNarrationPhase.PREPARING_MARKUP ||
            st.phase == BookNarrationPhase.SYNTHESIZING
        if (!active) {
            BookNarrationServiceBridge.stop(appContext)
            return
        }
        val chapterTitle = sections.getOrNull(st.sectionIndex)?.title?.takeIf { it.isNotBlank() }
            ?: docStr(R.string.doc_chapter_num, "Chapter %1\$d", st.sectionIndex + 1)
        val detail = buildString {
            append(
                docStr(
                    R.string.doc_chunk_progress,
                    "Chunk %1\$d/%2\$d",
                    st.chunkIndex + 1,
                    st.totalChunksInSection.coerceAtLeast(1),
                ),
            )
            if (st.bufferedAheadMs >= BUFFER_BADGE_MIN_MS) {
                val sec = st.bufferedAheadMs / MILLIS_PER_SECOND
                val secPart = String.format(Locale.US, "%02d", sec % SECONDS_PER_MINUTE)
                append(docStr(R.string.doc_buffer_ahead, " · Buffer +%1\$d:%2\$s", sec / SECONDS_PER_MINUTE, secPart))
            }
            if (st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER) {
                append(docStr(R.string.doc_sleep_chapter_end, " · Sleep: end of chapter"))
            } else if (st.sleepTimerRemainingMs > 0L) {
                val sec = st.sleepTimerRemainingMs / MILLIS_PER_SECOND
                val secPart = String.format(Locale.US, "%02d", sec % SECONDS_PER_MINUTE)
                append(docStr(R.string.doc_sleep_remaining, " · Sleep %1\$d:%2\$s", sec / SECONDS_PER_MINUTE, secPart))
            }
        }
        BookNarrationServiceBridge.updatePlayback(
            appContext,
            BookNarrationMediaSnapshot(
                bookTitle = bookTitle,
                chapterTitle = chapterTitle,
                statusDetail = detail,
                isPlaying = st.phase == BookNarrationPhase.PLAYING,
                isBuffering = st.isBuffering ||
                    st.phase == BookNarrationPhase.PREPARING_MARKUP ||
                    st.phase == BookNarrationPhase.SYNTHESIZING,
                positionMs = st.positionMs,
                durationMs = st.durationMs,
                speed = st.playbackSpeed,
                isIncognito = isIncognito,
            ),
        )
    }
}

internal class BookNarrationReserveManager(
    private val bookId: String,
    private val chunkStore: BookAudioChunkStore,
    private val orchestrator: BookTtsPipelineOrchestrator,
    private val player: BookAudioPlayer,
    private val state: MutableStateFlow<BookNarrationState>,
    private val scope: CoroutineScope,
    private val resolvePipeline: (String?, String?) -> ResolvedBookTtsPipeline?,
    private val collectNextTargets: (Int, Int, ResolvedBookTtsPipeline, Int) -> List<TtsChunkPlan>,
    private val chunksForSection: (Int, ResolvedBookTtsPipeline?) -> List<TtsChunkPlan>,
    private val onRefreshSectionStats: (Int) -> Unit,
) {
    companion object {
        private const val MARKUP_BATCH_SIZE = 4
        private const val PLAYER_QUEUE_DEPTH = 3
        private const val PARALLEL_SYNTH_BATCH = 2
        private const val LOOKAHEAD_TARGET_COUNT = 40
        private const val MIN_SPEED = 0.5f
        private const val MAX_SPEED = 2.5f
        private const val MIN_BUFFER_MINUTES = 1
        private const val MAX_BUFFER_MINUTES = 15
        private const val RESERVE_FULL_POLL_MS = 1_500L
        private const val RESERVE_ERROR_BACKOFF_MS = 5_000L
        const val DEFAULT_CHUNK_MIN_CHARS = 250
        const val DEFAULT_CHUNK_MAX_CHARS = 600
        private const val SLEEP_TIMER_TICK_MS = 1_000L
    }

    private var reserveJob: Job? = null
    private var chapterPregenJob: Job? = null
    private var sleepTimerJob: Job? = null

    fun cancelAll() {
        reserveJob?.cancel()
        chapterPregenJob?.cancel()
        sleepTimerJob?.cancel()
        sleepTimerJob = null
    }

    fun cancelReserveOnly() {
        reserveJob?.cancel()
    }

    fun setSleepTimer(option: SleepTimerOption, onPausePlayback: () -> Unit) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        when (option) {
            SleepTimerOption.OFF -> state.update { it.copy(sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingMs = 0L) }
            SleepTimerOption.END_OF_CHAPTER ->
                state.update { it.copy(sleepTimerOption = SleepTimerOption.END_OF_CHAPTER, sleepTimerRemainingMs = -1L) }
            else -> {
                val totalMs = option.durationMs
                state.update { it.copy(sleepTimerOption = option, sleepTimerRemainingMs = totalMs) }
                sleepTimerJob = scope.launch {
                    var remaining = totalMs
                    while (remaining > 0L) {
                        delay(SLEEP_TIMER_TICK_MS)
                        if (state.value.phase == BookNarrationPhase.PLAYING) {
                            remaining = (remaining - SLEEP_TIMER_TICK_MS).coerceAtLeast(0L)
                            state.update { it.copy(sleepTimerRemainingMs = remaining) }
                        }
                    }
                    if (state.value.phase == BookNarrationPhase.PLAYING) {
                        onPausePlayback()
                    } else {
                        state.update { it.copy(sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingMs = 0L) }
                    }
                }
            }
        }
    }

    fun toggleChapterPregeneration(targetSectionIndex: Int) {
        if (chapterPregenJob?.isActive == true) {
            chapterPregenJob?.cancel()
            state.update { it.copy(chapterPregenActive = false) }
            return
        }
        val st = state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: run {
            state.update {
                it.copy(
                    phase = BookNarrationPhase.ERROR,
                    errorMessage = docStr(R.string.doc_tts_add_model, "Add a TTS model under AI Models"),
                )
            }
            return
        }
        val plans = chunksForSection(targetSectionIndex, pipeline)
        if (plans.isEmpty()) return
        val useMarkup = st.useSkillMarkup
        val profKey = orchestrator.profileKeyFor(pipeline, useMarkup)

        chapterPregenJob = scope.launch {
            state.update {
                it.copy(chapterPregenActive = true, chapterPregenDone = 0, chapterPregenTotal = plans.size, errorMessage = null)
            }
            val completedCount = AtomicInteger(0)
            try {
                for (batch in plans.chunked(MARKUP_BATCH_SIZE)) {
                    val failure = runPregenBatch(batch, pipeline, useMarkup, profKey, targetSectionIndex, completedCount)
                    if (failure != null) {
                        state.update {
                            it.copy(
                                errorMessage = failure.message
                                    ?: docStr(R.string.doc_bg_narration_error, "Background narration error"),
                            )
                        }
                        return@launch
                    }
                }
            } finally {
                state.update { it.copy(chapterPregenActive = false) }
            }
        }
    }

    private suspend fun runPregenBatch(
        batch: List<TtsChunkPlan>,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        profKey: String,
        targetSectionIndex: Int,
        completedCount: AtomicInteger,
    ): Throwable? {
        orchestrator.launchParallelMarkupBatch(batch, pipeline, useMarkup)
        var batchFailure: Throwable? = null
        coroutineScope {
            batch.map { plan ->
                async {
                    val cached = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, plan) }
                    if (cached == null) {
                        val err = orchestrator.synthesizeToCache(plan, pipeline, useMarkup).exceptionOrNull()
                        if (err != null) {
                            if (err is CancellationException) throw err
                            if (batchFailure == null) batchFailure = err
                            return@async
                        }
                    }
                    val done = completedCount.incrementAndGet()
                    state.update { it.copy(chapterPregenDone = done) }
                    onRefreshSectionStats(targetSectionIndex)
                    refreshReserveMetrics()
                }
            }.awaitAll()
        }
        return batchFailure
    }

    fun refreshReserveMetrics() {
        val st = state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val candidates = collectNextTargets(st.sectionIndex, st.chunkIndex, pipeline, LOOKAHEAD_TARGET_COUNT)
        val profKey = orchestrator.profileKeyFor(pipeline, st.useSkillMarkup)
        val speed = st.playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        scope.launch {
            val (cachedAheadMs, cachedAheadCount) = withContext(Dispatchers.IO) {
                var totalMs = 0L
                var count = 0
                for (plan in candidates) {
                    val hit = chunkStore.getChunkFile(bookId, profKey, plan) ?: break
                    val rawMs = hit.second.durationMs.takeIf { it > 0L }
                        ?: BookTtsDurationEstimator.estimateChunkDurationMs(plan.text)
                    totalMs += (rawMs / speed).toLong()
                    count++
                }
                totalMs to count
            }
            state.update { it.copy(bufferedAheadMs = cachedAheadMs, bufferedAheadChunks = cachedAheadCount) }
        }
    }

    fun ensureReserveFilling() {
        if (reserveJob?.isActive == true) return
        reserveJob = scope.launch {
            try {
                runReserveFillLoop()
            } finally {
                state.update { it.copy(isReserveSynthesizing = false) }
            }
        }
    }

    private suspend fun runReserveFillLoop() {
        var keepRunning = true
        while (keepRunning) {
            val st = state.value
            val activePhase = st.phase == BookNarrationPhase.PLAYING || st.phase == BookNarrationPhase.PAUSED
            val pipeline = if (activePhase) resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) else null
            val candidates = pipeline?.let { collectNextTargets(st.sectionIndex, st.chunkIndex, it, LOOKAHEAD_TARGET_COUNT) }.orEmpty()
            if (pipeline == null || candidates.isEmpty()) {
                keepRunning = false
            } else {
                keepRunning = stepReserveFill(st, pipeline, candidates)
            }
        }
    }

    private suspend fun stepReserveFill(
        st: BookNarrationState,
        pipeline: ResolvedBookTtsPipeline,
        candidates: List<TtsChunkPlan>,
    ): Boolean {
        val useMarkup = st.useSkillMarkup
        val profKey = orchestrator.profileKeyFor(pipeline, useMarkup)
        val planned = planReserveTargets(st, profKey, candidates)
        val stopAtChapterEnd = st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER
        val nearPlans = planned.take(PLAYER_QUEUE_DEPTH).takeWhile { !stopAtChapterEnd || it.sectionIndex == st.sectionIndex }

        enqueueContiguousReadyChunks(nearPlans, profKey)
        val uncached = withContext(Dispatchers.IO) {
            planned.filter { p -> chunkStore.getChunkFile(bookId, profKey, p) == null }
        }
        refreshReserveMetrics()
        if (uncached.isEmpty()) {
            state.update { it.copy(isReserveSynthesizing = false) }
            if (state.value.phase != BookNarrationPhase.PLAYING) {
                return false
            }
            delay(RESERVE_FULL_POLL_MS)
            return true
        }
        synthesizeNextReservePair(uncached, nearPlans, pipeline, useMarkup, profKey)
        return true
    }

    private suspend fun planReserveTargets(
        st: BookNarrationState,
        profKey: String,
        candidates: List<TtsChunkPlan>,
    ): List<TtsChunkPlan> = withContext(Dispatchers.IO) {
        BookTtsDurationEstimator.planLookaheadChunksForMinutes(
            candidates = candidates,
            targetMinutes = st.bufferAheadMinutes.coerceIn(MIN_BUFFER_MINUTES, MAX_BUFFER_MINUTES),
            playbackSpeed = st.playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED),
            durationMsLookup = { p ->
                chunkStore.getChunkFile(bookId, profKey, p)?.second?.durationMs?.takeIf { it > 0L }
                    ?: BookTtsDurationEstimator.estimateChunkDurationMs(p.text)
            },
        )
    }

    private suspend fun enqueueContiguousReadyChunks(
        nearPlans: List<TtsChunkPlan>,
        profKey: String,
        extraReady: Map<String, ActiveAudioStreamHandle> = emptyMap(),
    ) {
        for (nearPlan in nearPlans) {
            val key = orchestrator.chunkPlaybackKey(nearPlan)
            if (!player.isChunkQueuedOrPlaying(key) && !tryEnqueueSingleChunk(nearPlan, key, profKey, extraReady)) {
                break
            }
        }
    }

    private suspend fun tryEnqueueSingleChunk(
        nearPlan: TtsChunkPlan,
        key: String,
        profKey: String,
        extraReady: Map<String, ActiveAudioStreamHandle>,
    ): Boolean {
        extraReady[key]?.let {
            player.enqueueNextSource(it.source)
            return true
        }
        val hit = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, nearPlan) }
        if (hit != null) {
            player.queueNextFile(hit.first, key, hit.second.durationMs)
            return true
        }
        val activeStream = orchestrator.findActiveStream(profKey, nearPlan)
        val streamReady = activeStream != null && activeStream.ready.isCompleted && activeStream.ready.await().isSuccess
        if (streamReady && activeStream != null) player.enqueueNextSource(activeStream.source)
        return streamReady
    }

    fun refreshCacheStatsForSection(sectionIndex: Int) {
        val st = state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val plans = chunksForSection(sectionIndex, pipeline)
        scope.launch {
            val stats = withContext(Dispatchers.IO) {
                val snapshot = state.value
                val profKey = pipeline?.let { orchestrator.profileKeyFor(it, snapshot.useSkillMarkup) }
                val idxSet = if (profKey != null) chunkStore.listCachedChunkIndices(bookId, profKey, plans) else emptySet()
                val (cnt, bytes) = chunkStore.bookCacheStats(bookId)
                val curDur = if (profKey != null && snapshot.sectionIndex == sectionIndex) {
                    plans.getOrNull(snapshot.chunkIndex)?.let { p ->
                        chunkStore.getChunkFile(bookId, profKey, p)?.second?.durationMs?.takeIf { it > 0L }
                            ?: BookTtsDurationEstimator.estimateChunkDurationMs(p.text)
                    } ?: 0L
                } else {
                    0L
                }
                Triple(idxSet, cnt to bytes, curDur)
            }
            val (idxSet, counts, curDur) = stats
            state.update {
                val total = if (it.sectionIndex == sectionIndex && plans.isNotEmpty()) plans.size else it.totalChunksInSection
                it.copy(
                    cachedChunkIndices = idxSet,
                    totalBookCachedChunks = counts.first,
                    totalBookCachedBytes = counts.second,
                    totalChunksInSection = total,
                    durationMs = if (it.durationMs == 0L && curDur > 0L) curDur else it.durationMs,
                )
            }
        }
    }

    private suspend fun synthesizeNextReservePair(
        uncached: List<TtsChunkPlan>,
        nearPlans: List<TtsChunkPlan>,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        profKey: String,
    ) {
        state.update { it.copy(isReserveSynthesizing = true) }
        orchestrator.launchParallelMarkupBatch(uncached.take(MARKUP_BATCH_SIZE), pipeline, useMarkup)

        var anySucceeded = false
        coroutineScope {
            val readyHandles = uncached.take(PARALLEL_SYNTH_BATCH)
                .map { targetPlan -> async { orchestrator.acquirePlayableStream(targetPlan, pipeline, useMarkup) } }
                .mapNotNull { it.await().getOrNull() }
            val phase = state.value.phase
            if (phase == BookNarrationPhase.PLAYING || phase == BookNarrationPhase.PAUSED) {
                enqueueContiguousReadyChunks(nearPlans, profKey, readyHandles.associateBy { it.chunkKey })
            }
            for (handle in readyHandles) {
                if (handle.completion.await().isSuccess) anySucceeded = true
            }
        }
        refreshReserveMetrics()
        if (!anySucceeded) {
            state.update { it.copy(isReserveSynthesizing = false) }
            delay(RESERVE_ERROR_BACKOFF_MS)
        }
    }
}
