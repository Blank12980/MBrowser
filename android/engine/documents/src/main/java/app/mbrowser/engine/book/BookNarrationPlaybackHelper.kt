package app.mbrowser.engine.book

import android.content.Context
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class BookNarrationPlaybackHelper(
    private val appContext: Context,
    private val bookId: String,
    private val bookTitle: String,
    private val sections: List<DocumentSection>,
    private val chunkStore: BookAudioChunkStore,
    private val orchestrator: BookTtsPipelineOrchestrator,
    private val player: BookAudioPlayer,
    private val state: MutableStateFlow<BookNarrationState>,
    private val scope: CoroutineScope,
    private val resolvePipeline: (String?, String?) -> ResolvedBookTtsPipeline?,
    private val onActiveSectionChanged: (Int) -> Unit,
    private val onPersistAudioPosition: (Int, Int, Long, Float) -> Unit,
    private val onAfterChunkStarted: (sectionIndex: Int) -> Unit,
    private val isIncognito: Boolean = false,
) {
    companion object {
        private const val MARKUP_BATCH_SIZE = 4
        private const val UPCOMING_PLAN_COUNT = 36
        private const val DEFAULT_CHUNK_MIN_CHARS = 250
        private const val DEFAULT_CHUNK_MAX_CHARS = 600
    }

    private val sectionChunksCache = mutableMapOf<Int, List<TtsChunkPlan>>()
    private var playJob: Job? = null

    fun cancelPlayJob() {
        playJob?.cancel()
    }

    fun clearSectionCache() {
        sectionChunksCache.clear()
    }

    fun chunksForSection(sectionIndex: Int, pipeline: ResolvedBookTtsPipeline?): List<TtsChunkPlan> {
        val sec = sections.getOrNull(sectionIndex) ?: return emptyList()
        val minC = pipeline?.chunkMinChars ?: DEFAULT_CHUNK_MIN_CHARS
        val maxC = pipeline?.chunkMaxChars ?: DEFAULT_CHUNK_MAX_CHARS
        return sectionChunksCache.getOrPut(sectionIndex) {
            BookTtsChunker.chunkSection(sec, sectionIndex, minChars = minC, maxChars = maxC)
        }
    }

    fun collectNextTargets(
        sectionIndex: Int,
        chunkIndex: Int,
        pipeline: ResolvedBookTtsPipeline,
        count: Int,
    ): List<TtsChunkPlan> {
        val out = mutableListOf<TtsChunkPlan>()
        var sec = sectionIndex
        var chk = chunkIndex + 1
        while (out.size < count && sec < sections.size) {
            val plans = chunksForSection(sec, pipeline)
            if (chk < plans.size) {
                out.add(plans[chk])
                chk++
            } else {
                sec++
                chk = 0
            }
        }
        return out
    }

    fun playSpecificChunk(
        sectionIndex: Int,
        chunkIndex: Int,
        startOffsetMs: Long,
        fromGaplessHandoff: Boolean,
    ) {
        val st = state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: run {
            state.update {
                it.copy(
                    visible = true,
                    phase = BookNarrationPhase.ERROR,
                    errorMessage = docStr(
                        R.string.doc_tts_not_configured,
                        "TTS model not configured. Add a TTS model under AI Models.",
                    ),
                )
            }
            return
        }
        val plans = chunksForSection(sectionIndex, pipeline)
        val safeChunkIdx = chunkIndex.coerceIn(0, (plans.size - 1).coerceAtLeast(0))
        val plan = plans.getOrNull(safeChunkIdx) ?: run {
            state.update { it.copy(phase = BookNarrationPhase.IDLE, errorMessage = null) }
            return
        }
        playJob?.cancel()
        val useMarkup = st.useSkillMarkup
        onActiveSectionChanged(sectionIndex)
        onPersistAudioPosition(sectionIndex, safeChunkIdx, startOffsetMs, st.playbackSpeed)
        state.update {
            it.copy(
                visible = true,
                sectionIndex = sectionIndex,
                chunkIndex = safeChunkIdx,
                positionMs = startOffsetMs,
                hasSavedPosition = true,
                totalChunksInSection = plans.size,
                activeParagraphRange = plan.startParagraphIndex..plan.endParagraphIndex,
                currentChunkRawText = plan.text,
                errorMessage = null,
            )
        }
        scheduleChunkLookahead(sectionIndex, safeChunkIdx, plan, pipeline, useMarkup)
        launchChunkPlayback(sectionIndex, plan, pipeline, useMarkup, startOffsetMs, fromGaplessHandoff)
    }

    private fun scheduleChunkLookahead(
        sectionIndex: Int,
        safeChunkIdx: Int,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ) {
        val upcoming = collectNextTargets(sectionIndex, safeChunkIdx, pipeline, UPCOMING_PLAN_COUNT)
        val plannedReserve = BookTtsDurationEstimator.planLookaheadChunksForMinutes(
            candidates = upcoming,
            targetMinutes = state.value.bufferAheadMinutes,
            playbackSpeed = state.value.playbackSpeed,
        )
        val keepKeys = (listOf(plan) + plannedReserve).map { orchestrator.chunkPlaybackKey(it) }.toSet()
        orchestrator.cancelStreamsExcept(keepKeys)
        orchestrator.launchParallelMarkupBatch(listOf(plan) + plannedReserve.take(MARKUP_BATCH_SIZE), pipeline, useMarkup)
    }

    private fun launchChunkPlayback(
        sectionIndex: Int,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        startOffsetMs: Long,
        fromGaplessHandoff: Boolean,
    ) {
        playJob = scope.launch {
            val streamRes = orchestrator.acquirePlayableStream(
                plan = plan,
                pipeline = pipeline,
                useMarkup = useMarkup,
                onPhaseHint = { phase ->
                    if (!fromGaplessHandoff) {
                        state.update { it.copy(phase = phase) }
                        BookNarrationMediaSync.sync(appContext, bookTitle, sections, state.value, isIncognito)
                    }
                },
                onMarkupReady = { markup ->
                    state.update {
                        it.copy(
                            currentChunkMarkedText = markup.markedText.ifBlank { plan.text },
                            currentChunkEmotion = markup.emotionSummary,
                        )
                    }
                },
            )
            streamRes.onSuccess { handle ->
                state.update {
                    it.copy(
                        phase = BookNarrationPhase.PLAYING,
                        durationMs = handle.source.estimatedDurationMs.takeIf { d -> d > 0L } ?: it.durationMs,
                        currentChunkMarkedText = handle.markup.markedText.ifBlank { plan.text },
                        currentChunkEmotion = handle.markup.emotionSummary,
                        errorMessage = null,
                    )
                }
                if (!fromGaplessHandoff) player.playSource(handle.source, state.value.playbackSpeed, startOffsetMs = startOffsetMs)
                BookNarrationMediaSync.sync(appContext, bookTitle, sections, state.value, isIncognito)
                onAfterChunkStarted(sectionIndex)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val errMsg = err.message
                    ?: docStr(R.string.doc_narration_chunk_failed, "Failed to narrate fragment")
                state.update { it.copy(phase = BookNarrationPhase.ERROR, isBuffering = false, errorMessage = errMsg) }
                BookNarrationServiceBridge.stop(appContext)
            }
        }
    }

    fun handleChunkCompleted(handedOffGaplessly: Boolean, onPersistNow: () -> Unit) {
        val st = state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val nextPos = findNextPlaybackPosition(st, pipeline) ?: run {
            state.update { it.copy(phase = BookNarrationPhase.IDLE, positionMs = 0L, isBuffering = false) }
            onPersistNow()
            BookNarrationServiceBridge.stop(appContext)
            return
        }
        val (nextSec, nextChunk) = nextPos
        if (st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER && nextSec != st.sectionIndex) {
            pauseAtEndOfChapterBoundary(nextSec, nextChunk, st.playbackSpeed)
            return
        }
        if (handedOffGaplessly) {
            applyGaplessChunkAdvance(st, pipeline, nextSec, nextChunk)
        } else {
            playSpecificChunk(nextSec, nextChunk, startOffsetMs = 0L, fromGaplessHandoff = false)
        }
    }

    private fun findNextPlaybackPosition(st: BookNarrationState, pipeline: ResolvedBookTtsPipeline): Pair<Int, Int>? {
        val curPlans = chunksForSection(st.sectionIndex, pipeline)
        if (st.chunkIndex + 1 < curPlans.size) return st.sectionIndex to (st.chunkIndex + 1)
        val followingSec = ((st.sectionIndex + 1) until sections.size).firstOrNull { chunksForSection(it, pipeline).isNotEmpty() }
        return followingSec?.let { it to 0 }
    }

    private fun pauseAtEndOfChapterBoundary(nextSec: Int, nextChunk: Int, speed: Float) {
        player.stopAndRelease()
        onActiveSectionChanged(nextSec)
        onPersistAudioPosition(nextSec, nextChunk, 0L, speed)
        state.update {
            it.copy(
                phase = BookNarrationPhase.IDLE,
                sectionIndex = nextSec,
                chunkIndex = nextChunk,
                positionMs = 0L,
                durationMs = 0L,
                hasSavedPosition = true,
                sleepTimerOption = SleepTimerOption.OFF,
                sleepTimerRemainingMs = 0L,
                isBuffering = false,
                isReserveSynthesizing = false,
            )
        }
        BookNarrationServiceBridge.stop(appContext)
    }

    private fun applyGaplessChunkAdvance(
        st: BookNarrationState,
        pipeline: ResolvedBookTtsPipeline,
        nextSec: Int,
        nextChunk: Int,
    ) {
        val nextPlans = chunksForSection(nextSec, pipeline)
        val nextPlan = nextPlans.getOrNull(nextChunk) ?: return
        val profKey = orchestrator.profileKeyFor(pipeline, st.useSkillMarkup)
        val markupKey = orchestrator.markupKeyFor(pipeline, st.useSkillMarkup)
        onActiveSectionChanged(nextSec)
        onPersistAudioPosition(nextSec, nextChunk, 0L, st.playbackSpeed)
        state.update {
            it.copy(
                phase = BookNarrationPhase.PLAYING,
                sectionIndex = nextSec,
                chunkIndex = nextChunk,
                positionMs = 0L,
                hasSavedPosition = true,
                totalChunksInSection = nextPlans.size,
                activeParagraphRange = nextPlan.startParagraphIndex..nextPlan.endParagraphIndex,
                currentChunkRawText = nextPlan.text,
                currentChunkMarkedText = nextPlan.text,
                currentChunkEmotion = "",
            )
        }
        BookNarrationMediaSync.sync(appContext, bookTitle, sections, state.value, isIncognito)
        onAfterChunkStarted(nextSec)
        scope.launch {
            val (marked, emotion) = withContext(Dispatchers.IO) {
                val cachedMeta = chunkStore.getChunkFile(bookId, profKey, nextPlan)?.second
                val activeMarkup = orchestrator.findActiveStream(profKey, nextPlan)?.markup
                    ?: chunkStore.getMarkup(bookId, markupKey, nextPlan)
                val resolvedMarked = cachedMeta?.markedText?.takeIf { it.isNotBlank() }
                    ?: activeMarkup?.markedText?.takeIf { it.isNotBlank() }
                    ?: nextPlan.text
                val resolvedEmotion = cachedMeta?.emotionSummary?.takeIf { it.isNotBlank() }
                    ?: activeMarkup?.emotionSummary.orEmpty()
                resolvedMarked to resolvedEmotion
            }
            state.update {
                if (it.sectionIndex == nextSec && it.chunkIndex == nextChunk) {
                    it.copy(currentChunkMarkedText = marked, currentChunkEmotion = emotion)
                } else {
                    it
                }
            }
        }
    }
}
