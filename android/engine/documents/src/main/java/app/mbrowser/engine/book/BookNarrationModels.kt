package app.mbrowser.engine.book

import androidx.annotation.StringRes
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.rust.AiRequestTelemetryDto
import java.io.File
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job

enum class BookNarrationPhase(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    IDLE(R.string.doc_phase_idle, "Narration idle"),
    PREPARING_MARKUP(R.string.doc_phase_markup, "Skill markup…"),
    SYNTHESIZING(R.string.doc_phase_synth, "Synthesizing speech…"),
    PLAYING(R.string.doc_phase_playing, "Playing"),
    PAUSED(R.string.doc_phase_paused, "Paused"),
    ERROR(R.string.doc_phase_error, "Narration error");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

enum class SleepTimerOption(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
    val durationMs: Long,
) {
    OFF(R.string.doc_sleep_off, "Off", 0L),
    MIN_10(R.string.doc_sleep_10m, "10m", 10L * 60_000L),
    MIN_15(R.string.doc_sleep_15m, "15m", 15L * 60_000L),
    MIN_30(R.string.doc_sleep_30m, "30m", 30L * 60_000L),
    MIN_45(R.string.doc_sleep_45m, "45m", 45L * 60_000L),
    MIN_60(R.string.doc_sleep_60m, "60m", 60L * 60_000L),
    END_OF_CHAPTER(R.string.doc_sleep_end_chapter, "End of chapter", -1L);

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

data class BookNarrationState(
    val phase: BookNarrationPhase = BookNarrationPhase.IDLE,
    val visible: Boolean = false,
    val sectionIndex: Int = 0,
    val chunkIndex: Int = 0,
    val totalChunksInSection: Int = 0,
    val activeParagraphRange: IntRange? = null,
    val playbackSpeed: Float = 1.0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val hasSavedPosition: Boolean = false,
    val isBuffering: Boolean = false,
    val bufferAheadMinutes: Int = 3,
    val bufferedAheadMs: Long = 0L,
    val bufferedAheadChunks: Int = 0,
    val isReserveSynthesizing: Boolean = false,
    val sleepTimerOption: SleepTimerOption = SleepTimerOption.OFF,
    val sleepTimerRemainingMs: Long = 0L,
    val useSkillMarkup: Boolean = true,
    val autoScrollText: Boolean = true,
    val selectedTtsModelId: String? = null,
    val selectedVoiceEntityId: String? = null,
    val currentChunkRawText: String = "",
    val currentChunkMarkedText: String = "",
    val currentChunkEmotion: String = "",
    val cachedChunkIndices: Set<Int> = emptySet(),
    val totalBookCachedChunks: Int = 0,
    val totalBookCachedBytes: Long = 0L,
    val chapterPregenActive: Boolean = false,
    val chapterPregenDone: Int = 0,
    val chapterPregenTotal: Int = 0,
    val errorMessage: String? = null,
)

data class ResolvedBookTtsPipeline(
    val ttsModel: AiModelConfig,
    val ttsEndpoint: TtsEndpointConfig,
    val llmEndpoint: LlmEndpointConfig?,
    val skillName: String,
    val skillContent: String,
    val chunkMinChars: Int,
    val chunkMaxChars: Int,
    val bufferAheadMinutes: Int = 3,
    val voice: TtsVoice? = null,
    val effectiveVoiceLabel: String = ttsEndpoint.voiceId,
    val localSynthesizer: LocalTtsSynthesizer? = null,
    val localVoiceKey: String = "",
)

data class ActiveAudioStreamHandle(
    val chunkKey: String,
    val plan: TtsChunkPlan,
    val markup: SavedChunkMarkupMeta,
    val source: AudioChunkSource,
    val ready: Deferred<Result<Unit>>,
    val completion: Deferred<Result<Pair<File, SavedAudioChunkMeta>>>,
    val streamJob: Job? = null,
)

object BookTtsDurationEstimator {
    private const val MS_PER_CHAR_AT_1X = 75L
    private const val MIN_CHUNK_MS = 3_000L
    private const val MAX_CHUNK_MS = 120_000L
    private const val MIN_SPEED = 0.5f
    private const val MAX_SPEED = 2.5f
    private const val MIN_TARGET_MINUTES = 1
    private const val MAX_TARGET_MINUTES = 15
    private const val MILLIS_PER_MINUTE = 60_000L
    private const val MIN_STEP_MS = 1_000L
    private const val DEFAULT_MAX_CHUNKS = 36

    fun estimateChunkDurationMs(text: String): Long =
        (text.trim().length * MS_PER_CHAR_AT_1X).coerceIn(MIN_CHUNK_MS, MAX_CHUNK_MS)

    /**
     * Selects consecutive chunks starting from [candidates] until the cumulative listening duration
     * (at [playbackSpeed]) meets or exceeds [targetMinutes] minutes (capped at [maxChunks]).
     */
    fun planLookaheadChunksForMinutes(
        candidates: List<TtsChunkPlan>,
        targetMinutes: Int,
        playbackSpeed: Float = 1.0f,
        maxChunks: Int = DEFAULT_MAX_CHUNKS,
        durationMsLookup: (TtsChunkPlan) -> Long = { estimateChunkDurationMs(it.text) },
    ): List<TtsChunkPlan> {
        if (candidates.isEmpty()) return emptyList()
        val safeSpeed = playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        val targetListeningMs = targetMinutes.coerceIn(MIN_TARGET_MINUTES, MAX_TARGET_MINUTES) * MILLIS_PER_MINUTE
        val selected = mutableListOf<TtsChunkPlan>()
        var accumulatedListeningMs = 0L
        var done = false
        for (plan in candidates) {
            if (done || selected.size >= maxChunks) break
            selected.add(plan)
            val rawMs = durationMsLookup(plan).takeIf { it > 0L } ?: estimateChunkDurationMs(plan.text)
            accumulatedListeningMs += (rawMs / safeSpeed).toLong().coerceAtLeast(MIN_STEP_MS)
            if (accumulatedListeningMs >= targetListeningMs && selected.size >= 2) done = true
        }
        return selected
    }
}

/**
 * Android-free orchestrator managing:
 * 1. Voice-independent persistent LLM markup caching (reused across voice changes on the same TTS model + skill).
 * 2. Parallel batch LLM markup across multiple upcoming chunks concurrently.
 * 3. Live HTTP streaming TTS synthesis with jitter pre-buffering and concurrent reserve synthesis.
 */
