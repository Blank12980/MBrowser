package app.mbrowser.engine.book

import android.content.Context
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.DocumentSection
import app.mbrowser.rust.AiRequestTelemetryDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class BookNarrationPhase(val label: String) {
    IDLE("Озвучка не запущена"),
    PREPARING_MARKUP("Разметка скиллом…"),
    SYNTHESIZING("Синтез речи…"),
    PLAYING("Воспроизведение"),
    PAUSED("Пауза"),
    ERROR("Ошибка озвучки"),
}

enum class SleepTimerOption(val label: String, val durationMs: Long) {
    OFF("Выкл", 0L),
    MIN_10("10 м", 10L * 60_000L),
    MIN_15("15 м", 15L * 60_000L),
    MIN_30("30 м", 30L * 60_000L),
    MIN_45("45 м", 45L * 60_000L),
    MIN_60("60 м", 60L * 60_000L),
    END_OF_CHAPTER("Конец главы", -1L),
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

internal data class ResolvedBookTtsPipeline(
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
)

internal data class ActiveAudioStreamHandle(
    val chunkKey: String,
    val plan: TtsChunkPlan,
    val markup: SavedChunkMarkupMeta,
    val source: AudioChunkSource,
    val ready: Deferred<Result<Unit>>,
    val completion: Deferred<Result<Pair<File, SavedAudioChunkMeta>>>,
    val streamJob: Job? = null,
)

internal object BookTtsDurationEstimator {
    private const val MS_PER_CHAR_AT_1X = 75L

    fun estimateChunkDurationMs(text: String): Long =
        (text.trim().length * MS_PER_CHAR_AT_1X).coerceIn(3_000L, 120_000L)

    /**
     * Selects consecutive chunks starting from [candidates] until the cumulative listening duration
     * (at [playbackSpeed]) meets or exceeds [targetMinutes] minutes (capped at [maxChunks]).
     */
    fun planLookaheadChunksForMinutes(
        candidates: List<TtsChunkPlan>,
        targetMinutes: Int,
        playbackSpeed: Float = 1.0f,
        maxChunks: Int = 36,
        durationMsLookup: (TtsChunkPlan) -> Long = { estimateChunkDurationMs(it.text) },
    ): List<TtsChunkPlan> {
        if (candidates.isEmpty()) return emptyList()
        val safeSpeed = playbackSpeed.coerceIn(0.5f, 2.5f)
        val targetListeningMs = targetMinutes.coerceIn(1, 15) * 60_000L
        val selected = mutableListOf<TtsChunkPlan>()
        var accumulatedListeningMs = 0L
        for (plan in candidates) {
            if (selected.size >= maxChunks) break
            selected.add(plan)
            val rawMs = durationMsLookup(plan).takeIf { it > 0L } ?: estimateChunkDurationMs(plan.text)
            accumulatedListeningMs += (rawMs / safeSpeed).toLong().coerceAtLeast(1_000L)
            if (accumulatedListeningMs >= targetListeningMs && selected.size >= 2) {
                break
            }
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
internal class BookTtsPipelineOrchestrator(
    private val bookId: String,
    private val bookTitle: String,
    private val chunkStore: BookAudioChunkStore,
    private val ioScope: CoroutineScope,
    private val onTelemetryLogs: (List<AiRequestTelemetryDto>) -> Unit,
    private val onChunkCached: (sectionIndex: Int) -> Unit = {},
    markupConcurrency: Int = 3,
    synthesisConcurrency: Int = 2,
    private val streamPrebufferBytes: Int = 12 * 1024,
) {
    private val markupSemaphore = Semaphore(markupConcurrency.coerceIn(1, 6))
    private val synthSemaphore = Semaphore(synthesisConcurrency.coerceIn(1, 4))

    private val inFlightMarkups = ConcurrentHashMap<String, Deferred<Result<SavedChunkMarkupMeta>>>()
    private val inFlightStreams = ConcurrentHashMap<String, ActiveAudioStreamHandle>()

    fun profileKeyFor(pipeline: ResolvedBookTtsPipeline, useMarkup: Boolean): String {
        val effectiveUse = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        return BookAudioChunkStore.computeProfileKey(
            ttsModelId = pipeline.ttsModel.id,
            voiceId = pipeline.ttsEndpoint.voiceId,
            skillContent = pipeline.skillContent,
            useSkillMarkup = effectiveUse,
        )
    }

    fun markupKeyFor(pipeline: ResolvedBookTtsPipeline, useMarkup: Boolean): String {
        val effectiveUse = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        return BookAudioChunkStore.computeMarkupKey(
            ttsModelId = pipeline.ttsModel.id,
            skillContent = pipeline.skillContent,
            useSkillMarkup = effectiveUse,
        )
    }

    private fun markupSlotKey(markupKey: String, plan: TtsChunkPlan): String =
        "$markupKey:${plan.sectionIndex}:${plan.chunkIndex}:${plan.textHash}"

    private fun audioSlotKey(profileKey: String, plan: TtsChunkPlan): String =
        "$profileKey:${plan.sectionIndex}:${plan.chunkIndex}:${plan.textHash}"

    fun chunkPlaybackKey(plan: TtsChunkPlan): String =
        "${plan.sectionIndex}:${plan.chunkIndex}:${plan.textHash}"

    fun findActiveStream(profileKey: String, plan: TtsChunkPlan): ActiveAudioStreamHandle? =
        inFlightStreams[audioSlotKey(profileKey, plan)]

    fun cancelAudioStreamsOnly() {
        val snapshot = inFlightStreams.values.toList()
        inFlightStreams.clear()
        snapshot.forEach { handle ->
            (handle.source as? AudioChunkSource.LiveStream)?.buffer?.cancel()
            handle.streamJob?.cancel()
        }
    }

    fun cancelStreamsExcept(keepChunkKeys: Set<String>) {
        val toCancel = inFlightStreams.entries.filter { it.value.chunkKey !in keepChunkKeys }
        for ((slot, handle) in toCancel) {
            if (inFlightStreams.remove(slot, handle)) {
                (handle.source as? AudioChunkSource.LiveStream)?.buffer?.cancel()
                handle.streamJob?.cancel()
            }
        }
    }

    fun cancelAll() {
        cancelAudioStreamsOnly()
        val markups = inFlightMarkups.values.toList()
        inFlightMarkups.clear()
        markups.forEach { it.cancel() }
    }

    fun launchParallelMarkupBatch(
        plans: List<TtsChunkPlan>,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ) {
        val canUseSkill = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        if (!canUseSkill || plans.isEmpty()) return
        for (plan in plans) {
            ensureMarkupDeferred(plan, pipeline, useMarkup)
        }
    }

    suspend fun obtainOrPrepareMarkup(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ): Result<SavedChunkMarkupMeta> {
        val canUseSkill = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        if (!canUseSkill) {
            return Result.success(
                SavedChunkMarkupMeta(
                    sectionIndex = plan.sectionIndex,
                    chunkIndex = plan.chunkIndex,
                    textHash = plan.textHash,
                    rawText = plan.text,
                    markedText = plan.text,
                    emotionSummary = "Прямой синтез",
                    voiceOverride = null,
                    usedToolCall = false,
                )
            )
        }
        return ensureMarkupDeferred(plan, pipeline, useMarkup).await()
    }

    private fun ensureMarkupDeferred(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ): Deferred<Result<SavedChunkMarkupMeta>> {
        val markupKey = markupKeyFor(pipeline, useMarkup)
        val slotKey = markupSlotKey(markupKey, plan)

        inFlightMarkups[slotKey]?.takeIf { it.isActive }?.let { return it }

        val cached = chunkStore.getMarkup(bookId, markupKey, plan)
        if (cached != null) {
            return CompletableDeferred(Result.success(cached))
        }

        val deferred = CompletableDeferred<Result<SavedChunkMarkupMeta>>()
        val raced = inFlightMarkups.putIfAbsent(slotKey, deferred)
        if (raced != null && raced.isActive) {
            return raced
        }
        if (raced != null) {
            inFlightMarkups[slotKey] = deferred
        }

        val llm = pipeline.llmEndpoint
        if (llm == null) {
            val raw = SavedChunkMarkupMeta(
                sectionIndex = plan.sectionIndex,
                chunkIndex = plan.chunkIndex,
                textHash = plan.textHash,
                rawText = plan.text,
                markedText = plan.text,
                emotionSummary = "Прямой синтез",
            )
            inFlightMarkups.remove(slotKey, deferred)
            deferred.complete(Result.success(raw))
            return deferred
        }

        ioScope.launch(Dispatchers.IO) {
            val outcome = try {
                markupSemaphore.withPermit {
                    chunkStore.getMarkup(bookId, markupKey, plan)?.let { hit ->
                        return@withPermit Result.success(hit)
                    }
                    val prepared = BookTtsMarkupClient.prepareMarkupWithSkill(
                        rawText = plan.text,
                        previousContext = plan.previousContext,
                        skillMarkdown = pipeline.skillContent,
                        llmConfig = llm,
                    )
                    prepared.fold(
                        onSuccess = { res ->
                            onTelemetryLogs(listOf(res.telemetryLog))
                            val saved = chunkStore.saveMarkup(
                                bookId = bookId,
                                markupKey = markupKey,
                                ttsModelId = pipeline.ttsModel.id,
                                skillName = pipeline.skillName,
                                plan = plan,
                                markedText = res.markedText,
                                emotionSummary = res.emotionSummary,
                                voiceOverride = res.voiceOverride,
                                usedToolCall = res.usedToolCall,
                            )
                            Result.success(saved)
                        },
                        onFailure = { err ->
                            if (err is TtsMarkupException && err.telemetryLogs.isNotEmpty()) {
                                onTelemetryLogs(err.telemetryLogs)
                            }
                            Result.failure(err)
                        },
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                inFlightMarkups.remove(slotKey, deferred)
            }
            deferred.complete(outcome)
        }
        return deferred
    }

    suspend fun acquirePlayableStream(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        onPhaseHint: (BookNarrationPhase) -> Unit = {},
        onMarkupReady: (SavedChunkMarkupMeta) -> Unit = {},
    ): Result<ActiveAudioStreamHandle> {
        val profKey = profileKeyFor(pipeline, useMarkup)
        val slotKey = audioSlotKey(profKey, plan)
        val chunkKey = chunkPlaybackKey(plan)
        val estDur = BookTtsDurationEstimator.estimateChunkDurationMs(plan.text)

        val cached = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, plan) }
        if (cached != null) {
            val (file, meta) = cached
            val knownDur = meta.durationMs.takeIf { it > 0L }
                ?: MpegAudioFrameParser.estimateDurationMs(file).takeIf { it > 0L }
                ?: estDur
            val markupMeta = SavedChunkMarkupMeta(
                sectionIndex = plan.sectionIndex,
                chunkIndex = plan.chunkIndex,
                textHash = plan.textHash,
                rawText = plan.text,
                markedText = meta.markedText.ifBlank { plan.text },
                emotionSummary = meta.emotionSummary,
                usedToolCall = meta.usedToolCall,
            )
            onMarkupReady(markupMeta)
            return Result.success(
                ActiveAudioStreamHandle(
                    chunkKey = chunkKey,
                    plan = plan,
                    markup = markupMeta,
                    source = AudioChunkSource.CachedFile(chunkKey, file, estimatedDurationMs = knownDur),
                    ready = CompletableDeferred(Result.success(Unit)),
                    completion = CompletableDeferred(Result.success(cached)),
                )
            )
        }

        inFlightStreams[slotKey]?.let { existing ->
            val buf = (existing.source as? AudioChunkSource.LiveStream)?.buffer
            if (buf == null || (!buf.isCancelled && buf.failure == null)) {
                onMarkupReady(existing.markup)
                val readyRes = existing.ready.await()
                return readyRes.fold(
                    onSuccess = { Result.success(existing) },
                    onFailure = { Result.failure(it) },
                )
            }
        }

        val canUseSkill = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        if (canUseSkill) {
            val markupKey = markupKeyFor(pipeline, useMarkup)
            val alreadyHasMarkup = withContext(Dispatchers.IO) { chunkStore.getMarkup(bookId, markupKey, plan) != null }
            if (!alreadyHasMarkup) {
                onPhaseHint(BookNarrationPhase.PREPARING_MARKUP)
            }
        }
        val markupResult = obtainOrPrepareMarkup(plan, pipeline, useMarkup)
        val markup = markupResult.getOrElse { return Result.failure(it) }
        onMarkupReady(markup)

        val cachedAfterMarkup = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, plan) }
        if (cachedAfterMarkup != null) {
            val (file, meta) = cachedAfterMarkup
            val knownDur = meta.durationMs.takeIf { it > 0L }
                ?: MpegAudioFrameParser.estimateDurationMs(file).takeIf { it > 0L }
                ?: estDur
            return Result.success(
                ActiveAudioStreamHandle(
                    chunkKey = chunkKey,
                    plan = plan,
                    markup = markup,
                    source = AudioChunkSource.CachedFile(chunkKey, file, estimatedDurationMs = knownDur),
                    ready = CompletableDeferred(Result.success(Unit)),
                    completion = CompletableDeferred(Result.success(cachedAfterMarkup)),
                )
            )
        }
        inFlightStreams[slotKey]?.let { existing ->
            val buf = (existing.source as? AudioChunkSource.LiveStream)?.buffer
            if (buf == null || (!buf.isCancelled && buf.failure == null)) {
                val readyRes = existing.ready.await()
                return readyRes.fold(
                    onSuccess = { Result.success(existing) },
                    onFailure = { Result.failure(it) },
                )
            }
        }

        onPhaseHint(BookNarrationPhase.SYNTHESIZING)
        val buffer = StreamingAudioBuffer()
        val completion = CompletableDeferred<Result<Pair<File, SavedAudioChunkMeta>>>()
        val firstAudioOrError = CompletableDeferred<Result<Unit>>()
        val fileExt = pipeline.ttsEndpoint.audioFormat.ifBlank { "mp3" }
        val liveSource = AudioChunkSource.LiveStream(
            chunkKey = chunkKey,
            buffer = buffer,
            fileExtension = fileExt,
            estimatedDurationMs = estDur,
        )
        val readyThreshold = streamPrebufferBytes.coerceAtLeast(1024)

        val streamJob = ioScope.launch(Dispatchers.IO) {
            val finalOutcome: Result<Pair<File, SavedAudioChunkMeta>> = try {
                synthSemaphore.withPermit {
                    var signalledReady = false
                    val synth = TtsSynthesisClient.synthesizeStream(
                        text = markup.markedText.ifBlank { plan.text },
                        config = pipeline.ttsEndpoint,
                        voiceOverride = markup.voiceOverride,
                        featureTag = "book_tts",
                        shouldCancel = { buffer.isCancelled },
                        onAudioChunk = { bytes, len ->
                            buffer.append(bytes, 0, len)
                            if (!signalledReady && buffer.currentSize >= readyThreshold) {
                                signalledReady = true
                                firstAudioOrError.complete(Result.success(Unit))
                            }
                        },
                    )
                    synth.fold(
                        onSuccess = { audio ->
                            buffer.complete()
                            if (!signalledReady) {
                                signalledReady = true
                                firstAudioOrError.complete(Result.success(Unit))
                            }
                            onTelemetryLogs(listOf(audio.telemetryLog))
                            val realDurationMs = MpegAudioFrameParser.estimateDurationMs(audio.audioBytes)
                                .takeIf { it > 0L } ?: estDur
                            val saved = chunkStore.saveChunk(
                                bookId = bookId,
                                profileKey = profKey,
                                bookTitle = bookTitle,
                                ttsModelName = pipeline.ttsModel.displayName,
                                skillName = if (canUseSkill) pipeline.skillName else "",
                                plan = plan,
                                audioBytes = audio.audioBytes,
                                fileExtension = audio.fileExtension,
                                mimeType = audio.mimeType,
                                markedText = markup.markedText.ifBlank { plan.text },
                                emotionSummary = markup.emotionSummary,
                                usedToolCall = markup.usedToolCall,
                                durationMs = realDurationMs,
                            )
                            onChunkCached(plan.sectionIndex)
                            Result.success(saved)
                        },
                        onFailure = { err ->
                            buffer.fail(err)
                            if (!signalledReady) {
                                signalledReady = true
                                firstAudioOrError.complete(Result.failure(err))
                            }
                            if (err is TtsSynthesisException) {
                                onTelemetryLogs(listOf(err.telemetryLog))
                            }
                            Result.failure(err)
                        },
                    )
                }
            } catch (c: CancellationException) {
                buffer.cancel()
                firstAudioOrError.complete(Result.failure(c))
                throw c
            } catch (t: Throwable) {
                buffer.fail(t)
                firstAudioOrError.complete(Result.failure(t))
                Result.failure(t)
            } finally {
                inFlightStreams.remove(slotKey)
            }
            completion.complete(finalOutcome)
        }

        val handle = ActiveAudioStreamHandle(
            chunkKey = chunkKey,
            plan = plan,
            markup = markup,
            source = liveSource,
            ready = firstAudioOrError,
            completion = completion,
            streamJob = streamJob,
        )
        inFlightStreams[slotKey] = handle

        val started = firstAudioOrError.await()
        return started.fold(
            onSuccess = { Result.success(handle) },
            onFailure = { err ->
                inFlightStreams.remove(slotKey, handle)
                Result.failure(err)
            },
        )
    }

    suspend fun synthesizeToCache(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ): Result<Pair<File, SavedAudioChunkMeta>> {
        val handleRes = acquirePlayableStream(plan, pipeline, useMarkup)
        val handle = handleRes.getOrElse { return Result.failure(it) }
        return handle.completion.await()
    }
}

/**
 * Full-featured audiobook narration controller:
 * - Configurable multi-minute lookahead reserve across chapters (default 3 min, adjustable 1..15 min)
 * - Exact millisecond position & playback speed persistence/resume
 * - Parallel batch LLM markup cached independently of voice
 * - Jitter-buffered live HTTP TTS streaming + seamless single-AudioTrack transitions
 * - Foreground MediaSession service with lock-screen & Bluetooth headset controls
 * - ±15s skip & Sleep Timer (10..60 min / End of Chapter)
 */
internal class BookNarrationController(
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
) {
    companion object {
        private const val MARKUP_BATCH_SIZE = 4
        private const val PLAYER_QUEUE_DEPTH = 3
        private const val POSITION_PERSIST_INTERVAL_MS = 3_000L
        private const val MEDIA_NOTIF_SYNC_INTERVAL_MS = 2_000L
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val safeInitialSec = initialSectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
    private val safeInitialChunk = initialChunkIndex.coerceAtLeast(0)
    private val safeInitialPos = initialPositionMs.coerceAtLeast(0L)
    private val safeInitialSpeed = initialPlaybackSpeed.coerceIn(0.5f, 2.5f)
    private val initialBufferMin = resolvePipeline(initialTtsModelId, initialVoiceEntityId)?.bufferAheadMinutes ?: 3

    private val _state = MutableStateFlow(
        BookNarrationState(
            visible = hasSavedAudioPosition,
            sectionIndex = safeInitialSec,
            chunkIndex = safeInitialChunk,
            positionMs = safeInitialPos,
            playbackSpeed = safeInitialSpeed,
            hasSavedPosition = hasSavedAudioPosition,
            bufferAheadMinutes = initialBufferMin.coerceIn(1, 15),
            selectedTtsModelId = initialTtsModelId,
            selectedVoiceEntityId = initialVoiceEntityId,
        )
    )
    val state: StateFlow<BookNarrationState> = _state.asStateFlow()

    private val sectionChunksCache = mutableMapOf<Int, List<TtsChunkPlan>>()
    private var lastPersistedPosAtMs = 0L
    private var lastMediaSyncAtMs = 0L

    private val orchestrator = BookTtsPipelineOrchestrator(
        bookId = bookId,
        bookTitle = bookTitle,
        chunkStore = chunkStore,
        ioScope = scope,
        onTelemetryLogs = { logs ->
            scope.launch(Dispatchers.Main.immediate) { onTelemetryLogs(logs) }
        },
        onChunkCached = { secIdx ->
            scope.launch(Dispatchers.Main.immediate) {
                refreshCacheStatsForSection(secIdx)
                refreshReserveMetrics()
            }
        },
        markupConcurrency = 3,
        synthesisConcurrency = 2,
    )

    private var playJob: Job? = null
    private var reserveJob: Job? = null
    private var chapterPregenJob: Job? = null
    private var sleepTimerJob: Job? = null

    private val mediaCallbacks = object : BookNarrationMediaCallbacks {
        override fun onMediaTogglePlayPause() {
            scope.launch { togglePlayPause() }
        }

        override fun onMediaRewind15() {
            scope.launch { skipByMs(-15_000L) }
        }

        override fun onMediaForward15() {
            scope.launch { skipByMs(15_000L) }
        }

        override fun onMediaNextChunk() {
            scope.launch { nextChunk() }
        }

        override fun onMediaPrevChunk() {
            scope.launch { previousChunk() }
        }

        override fun onMediaSeekTo(positionMs: Long) {
            scope.launch { seekToMs(positionMs) }
        }

        override fun onMediaStop() {
            scope.launch { stop() }
        }
    }

    private val player = BookAudioPlayer(
        context = appContext,
        onProgress = { pos, dur ->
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
        },
        onChunkCompleted = { handedOffGaplessly ->
            handleChunkCompleted(handedOffGaplessly)
        },
        onPausedExternally = {
            _state.update {
                if (it.phase == BookNarrationPhase.PLAYING) it.copy(phase = BookNarrationPhase.PAUSED, isBuffering = false) else it
            }
            persistPositionNow()
            syncMediaService()
        },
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
        BookNarrationServiceBridge.callbacks = mediaCallbacks
        refreshCacheStatsForSection(safeInitialSec)
        refreshReserveMetrics()
    }

    fun persistPositionNow() {
        val st = _state.value
        if (st.hasSavedPosition || st.phase != BookNarrationPhase.IDLE || st.positionMs > 0L || st.chunkIndex > 0 || st.sectionIndex > 0) {
            onPersistAudioPosition(st.sectionIndex, st.chunkIndex, st.positionMs, st.playbackSpeed)
        }
    }

    fun showPanel(currentSectionIndex: Int) {
        val st = _state.value
        val targetSec = if (st.hasSavedPosition) st.sectionIndex else currentSectionIndex
        _state.update { it.copy(visible = true) }
        refreshCacheStatsForSection(targetSec)
        refreshReserveMetrics()
    }

    fun hideBar() {
        persistPositionNow()
        stop()
        _state.update { it.copy(visible = false) }
    }

    fun resumeFromSavedPosition() {
        val st = _state.value
        playSpecificChunk(
            sectionIndex = st.sectionIndex,
            chunkIndex = st.chunkIndex,
            startOffsetMs = st.positionMs,
            fromGaplessHandoff = false,
        )
    }

    fun startFrom(sectionIndex: Int, paragraphIndex: Int = 0) {
        val safeSec = sectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val plans = chunksForSection(safeSec, pipeline)
        if (plans.isEmpty()) {
            val nextNonEmpty = ((safeSec + 1) until sections.size).firstOrNull { chunksForSection(it, pipeline).isNotEmpty() }
            if (nextNonEmpty != null) {
                startFrom(nextNonEmpty, 0)
            } else {
                _state.update {
                    it.copy(
                        visible = true,
                        phase = BookNarrationPhase.ERROR,
                        errorMessage = "В этой главе нет текста для озвучки",
                    )
                }
            }
            return
        }
        val chunkIdx = BookTtsChunker.findChunkForParagraph(plans, paragraphIndex)
        playSpecificChunk(safeSec, chunkIdx, startOffsetMs = 0L, fromGaplessHandoff = false)
    }

    fun startChunk(sectionIndex: Int, chunkIndex: Int, startOffsetMs: Long = 0L) {
        playSpecificChunk(sectionIndex, chunkIndex, startOffsetMs = startOffsetMs, fromGaplessHandoff = false)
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
                player.resume()
                _state.update { it.copy(phase = BookNarrationPhase.PLAYING, errorMessage = null) }
                syncMediaService()
                ensureReserveFilling()
            }
            BookNarrationPhase.IDLE, BookNarrationPhase.ERROR -> {
                playSpecificChunk(st.sectionIndex, st.chunkIndex, startOffsetMs = st.positionMs, fromGaplessHandoff = false)
            }
            BookNarrationPhase.PREPARING_MARKUP, BookNarrationPhase.SYNTHESIZING -> {
                playJob?.cancel()
                reserveJob?.cancel()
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
                val target = (st.positionMs + deltaMs).coerceAtLeast(0L)
                _state.update { it.copy(positionMs = target) }
                persistPositionNow()
            }
            return
        }
        val target = st.positionMs + deltaMs
        val dur = st.durationMs
        when {
            target < 0L -> {
                if (st.positionMs > 4_000L) {
                    seekToMs(0L)
                } else {
                    previousChunk(forcePrevious = true)
                }
            }
            dur > 0L && target >= dur - 400L -> {
                nextChunk()
            }
            else -> {
                seekToMs(target.coerceAtLeast(0L))
            }
        }
    }

    fun nextChunk() {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val curPlans = chunksForSection(st.sectionIndex, pipeline)
        if (st.chunkIndex + 1 < curPlans.size) {
            playSpecificChunk(st.sectionIndex, st.chunkIndex + 1, startOffsetMs = 0L, fromGaplessHandoff = false)
        } else {
            val nextSec = ((st.sectionIndex + 1) until sections.size)
                .firstOrNull { chunksForSection(it, pipeline).isNotEmpty() }
            if (nextSec != null) {
                playSpecificChunk(nextSec, 0, startOffsetMs = 0L, fromGaplessHandoff = false)
            }
        }
    }

    fun previousChunk(forcePrevious: Boolean = false) {
        val st = _state.value
        if (!forcePrevious && st.positionMs > 3_500L) {
            seekToMs(0L)
            return
        }
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        if (st.chunkIndex > 0) {
            playSpecificChunk(st.sectionIndex, st.chunkIndex - 1, startOffsetMs = 0L, fromGaplessHandoff = false)
        } else {
            val prevSec = ((st.sectionIndex - 1) downTo 0)
                .firstOrNull { chunksForSection(it, pipeline).isNotEmpty() }
            if (prevSec != null) {
                val prevPlans = chunksForSection(prevSec, pipeline)
                playSpecificChunk(prevSec, prevPlans.lastIndex.coerceAtLeast(0), startOffsetMs = 0L, fromGaplessHandoff = false)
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
        val clamped = speed.coerceIn(0.5f, 2.5f)
        player.setSpeed(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
        persistPositionNow()
        syncMediaService()
        ensureReserveFilling()
    }

    fun setBufferAheadMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(1, 15)
        _state.update { it.copy(bufferAheadMinutes = clamped) }
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        if (pipeline != null) {
            onPersistBufferAheadMinutes(pipeline.ttsModel.id, clamped)
        }
        refreshReserveMetrics()
        ensureReserveFilling()
    }

    fun setSleepTimer(option: SleepTimerOption) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        when (option) {
            SleepTimerOption.OFF -> {
                _state.update { it.copy(sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingMs = 0L) }
            }
            SleepTimerOption.END_OF_CHAPTER -> {
                _state.update { it.copy(sleepTimerOption = SleepTimerOption.END_OF_CHAPTER, sleepTimerRemainingMs = -1L) }
            }
            else -> {
                val totalMs = option.durationMs
                _state.update { it.copy(sleepTimerOption = option, sleepTimerRemainingMs = totalMs) }
                sleepTimerJob = scope.launch {
                    var remaining = totalMs
                    while (remaining > 0L) {
                        delay(1_000L)
                        if (_state.value.phase == BookNarrationPhase.PLAYING) {
                            remaining = (remaining - 1_000L).coerceAtLeast(0L)
                            _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                        }
                    }
                    if (_state.value.phase == BookNarrationPhase.PLAYING) {
                        player.pause()
                        _state.update {
                            it.copy(
                                phase = BookNarrationPhase.PAUSED,
                                sleepTimerOption = SleepTimerOption.OFF,
                                sleepTimerRemainingMs = 0L,
                            )
                        }
                        persistPositionNow()
                        syncMediaService()
                    } else {
                        _state.update { it.copy(sleepTimerOption = SleepTimerOption.OFF, sleepTimerRemainingMs = 0L) }
                    }
                }
            }
        }
    }

    fun setUseSkillMarkup(enabled: Boolean) {
        _state.update { it.copy(useSkillMarkup = enabled) }
        refreshCacheStatsForSection(_state.value.sectionIndex)
        refreshReserveMetrics()
    }

    fun setAutoScroll(enabled: Boolean) {
        _state.update { it.copy(autoScrollText = enabled) }
    }

    fun setSelectedTtsModelId(modelId: String?) {
        persistPositionNow()
        playJob?.cancel()
        reserveJob?.cancel()
        orchestrator.cancelAll()
        player.stopAndRelease()
        BookNarrationServiceBridge.stop(appContext)
        val nextPipeline = resolvePipeline(modelId, _state.value.selectedVoiceEntityId)
        val resolvedVoiceId = nextPipeline?.voice?.id
        _state.update {
            it.copy(
                selectedTtsModelId = modelId,
                selectedVoiceEntityId = resolvedVoiceId,
                bufferAheadMinutes = nextPipeline?.bufferAheadMinutes?.coerceIn(1, 15) ?: it.bufferAheadMinutes,
                phase = BookNarrationPhase.IDLE,
                isBuffering = false,
                isReserveSynthesizing = false,
                errorMessage = null,
            )
        }
        sectionChunksCache.clear()
        onPersistAudioSelection(modelId, resolvedVoiceId)
        refreshCacheStatsForSection(_state.value.sectionIndex)
        refreshReserveMetrics()
    }

    fun setSelectedVoiceId(voiceEntityId: String?) {
        persistPositionNow()
        playJob?.cancel()
        reserveJob?.cancel()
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
        refreshReserveMetrics()
    }

    fun regenerateCurrentChunk() {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val plans = chunksForSection(st.sectionIndex, pipeline)
        val plan = plans.getOrNull(st.chunkIndex) ?: return
        val profKey = orchestrator.profileKeyFor(pipeline, st.useSkillMarkup)
        val markupKey = orchestrator.markupKeyFor(pipeline, st.useSkillMarkup)
        chunkStore.deleteChunk(bookId, profKey, plan)
        chunkStore.deleteMarkup(bookId, markupKey, plan)
        refreshCacheStatsForSection(st.sectionIndex)
        playSpecificChunk(st.sectionIndex, st.chunkIndex, startOffsetMs = 0L, fromGaplessHandoff = false)
    }

    fun pregenerateCurrentChapter(targetSectionIndex: Int = _state.value.sectionIndex) {
        if (chapterPregenJob?.isActive == true) {
            chapterPregenJob?.cancel()
            _state.update { it.copy(chapterPregenActive = false) }
            return
        }
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        if (pipeline == null) {
            _state.update {
                it.copy(
                    phase = BookNarrationPhase.ERROR,
                    errorMessage = "Добавьте модель TTS в разделе «Модели ИИ»",
                )
            }
            return
        }
        val plans = chunksForSection(targetSectionIndex, pipeline)
        if (plans.isEmpty()) return
        val useMarkup = _state.value.useSkillMarkup
        val profKey = orchestrator.profileKeyFor(pipeline, useMarkup)

        chapterPregenJob = scope.launch {
            _state.update {
                it.copy(
                    chapterPregenActive = true,
                    chapterPregenDone = 0,
                    chapterPregenTotal = plans.size,
                    errorMessage = null,
                )
            }
            val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
            try {
                for (batch in plans.chunked(MARKUP_BATCH_SIZE)) {
                    orchestrator.launchParallelMarkupBatch(batch, pipeline, useMarkup)
                    var batchFailure: Throwable? = null
                    coroutineScope {
                        batch.map { plan ->
                            async {
                                val cached = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, plan) }
                                if (cached == null) {
                                    val res = orchestrator.synthesizeToCache(plan, pipeline, useMarkup)
                                    res.onFailure { err ->
                                        if (err is CancellationException) throw err
                                        if (batchFailure == null) batchFailure = err
                                        return@async
                                    }
                                }
                                val done = completedCount.incrementAndGet()
                                _state.update { it.copy(chapterPregenDone = done) }
                                refreshCacheStatsForSection(targetSectionIndex)
                                refreshReserveMetrics()
                            }
                        }.awaitAll()
                    }
                    batchFailure?.let { err ->
                        _state.update { it.copy(errorMessage = err.message ?: "Ошибка фоновой озвучки") }
                        return@launch
                    }
                }
            } finally {
                _state.update { it.copy(chapterPregenActive = false) }
            }
        }
    }

    fun clearBookAudioCache() {
        stop()
        scope.launch {
            withContext(Dispatchers.IO) { chunkStore.clearBookCache(bookId) }
            refreshCacheStatsForSection(_state.value.sectionIndex)
            refreshReserveMetrics()
        }
    }

    fun stop() {
        persistPositionNow()
        playJob?.cancel()
        reserveJob?.cancel()
        chapterPregenJob?.cancel()
        sleepTimerJob?.cancel()
        sleepTimerJob = null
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
        if (BookNarrationServiceBridge.callbacks === mediaCallbacks) {
            BookNarrationServiceBridge.callbacks = null
        }
        stop()
        scope.cancel()
    }

    fun refreshCacheStatsForSection(sectionIndex: Int) {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        val plans = chunksForSection(sectionIndex, pipeline)
        scope.launch {
            var idxSet: Set<Int> = emptySet()
            var totalCount = 0
            var totalBytes = 0L
            var curDur = 0L
            withContext(Dispatchers.IO) {
                idxSet = if (pipeline != null) {
                    val profKey = orchestrator.profileKeyFor(pipeline, _state.value.useSkillMarkup)
                    chunkStore.listCachedChunkIndices(bookId, profKey, plans)
                } else emptySet()
                val (cnt, bytes) = chunkStore.bookCacheStats(bookId)
                totalCount = cnt
                totalBytes = bytes
                curDur = if (pipeline != null && _state.value.sectionIndex == sectionIndex) {
                    val profKey = orchestrator.profileKeyFor(pipeline, _state.value.useSkillMarkup)
                    plans.getOrNull(_state.value.chunkIndex)?.let { p ->
                        chunkStore.getChunkFile(bookId, profKey, p)?.second?.durationMs
                            ?.takeIf { it > 0L }
                            ?: BookTtsDurationEstimator.estimateChunkDurationMs(p.text)
                    } ?: 0L
                } else 0L
            }
            _state.update {
                it.copy(
                    cachedChunkIndices = idxSet,
                    totalBookCachedChunks = totalCount,
                    totalBookCachedBytes = totalBytes,
                    totalChunksInSection = if (it.sectionIndex == sectionIndex && plans.isNotEmpty()) plans.size else it.totalChunksInSection,
                    durationMs = if (it.durationMs == 0L && curDur > 0L) curDur else it.durationMs,
                )
            }
        }
    }

    private fun refreshReserveMetrics() {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val candidates = collectNextTargets(st.sectionIndex, st.chunkIndex, pipeline, count = 40)
        val useMarkup = st.useSkillMarkup
        val profKey = orchestrator.profileKeyFor(pipeline, useMarkup)
        val speed = st.playbackSpeed.coerceIn(0.5f, 2.5f)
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
            _state.update { it.copy(bufferedAheadMs = cachedAheadMs, bufferedAheadChunks = cachedAheadCount) }
        }
    }

    private fun playSpecificChunk(
        sectionIndex: Int,
        chunkIndex: Int,
        startOffsetMs: Long,
        fromGaplessHandoff: Boolean,
    ) {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId)
        if (pipeline == null) {
            _state.update {
                it.copy(
                    visible = true,
                    phase = BookNarrationPhase.ERROR,
                    errorMessage = "Не настроена TTS-модель. Добавьте модель с ролью TTS в разделе «Модели ИИ».",
                )
            }
            return
        }

        val plans = chunksForSection(sectionIndex, pipeline)
        val safeChunkIdx = chunkIndex.coerceIn(0, (plans.size - 1).coerceAtLeast(0))
        val plan = plans.getOrNull(safeChunkIdx)
        if (plan == null) {
            _state.update { it.copy(phase = BookNarrationPhase.IDLE, errorMessage = null) }
            return
        }

        playJob?.cancel()

        val useMarkup = _state.value.useSkillMarkup
        onActiveSectionChanged(sectionIndex)
        onPersistAudioPosition(sectionIndex, safeChunkIdx, startOffsetMs, st.playbackSpeed)

        _state.update {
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

        // Launch parallel batch markup for current chunk + upcoming batch immediately!
        val upcoming = collectNextTargets(sectionIndex, safeChunkIdx, pipeline, count = 36)
        val plannedReserve = BookTtsDurationEstimator.planLookaheadChunksForMinutes(
            candidates = upcoming,
            targetMinutes = _state.value.bufferAheadMinutes,
            playbackSpeed = _state.value.playbackSpeed,
        )
        val keepKeys = (listOf(plan) + plannedReserve).map { orchestrator.chunkPlaybackKey(it) }.toSet()
        orchestrator.cancelStreamsExcept(keepKeys)
        orchestrator.launchParallelMarkupBatch(listOf(plan) + plannedReserve.take(MARKUP_BATCH_SIZE), pipeline, useMarkup)

        playJob = scope.launch {
            val streamRes = orchestrator.acquirePlayableStream(
                plan = plan,
                pipeline = pipeline,
                useMarkup = useMarkup,
                onPhaseHint = { phase ->
                    if (!fromGaplessHandoff) {
                        _state.update { it.copy(phase = phase) }
                        syncMediaService()
                    }
                },
                onMarkupReady = { markup ->
                    _state.update {
                        it.copy(
                            currentChunkMarkedText = markup.markedText.ifBlank { plan.text },
                            currentChunkEmotion = markup.emotionSummary,
                        )
                    }
                },
            )
            streamRes.onSuccess { handle ->
                _state.update {
                    it.copy(
                        phase = BookNarrationPhase.PLAYING,
                        durationMs = handle.source.estimatedDurationMs.takeIf { d -> d > 0L } ?: it.durationMs,
                        currentChunkMarkedText = handle.markup.markedText.ifBlank { plan.text },
                        currentChunkEmotion = handle.markup.emotionSummary,
                        errorMessage = null,
                    )
                }
                if (!fromGaplessHandoff) {
                    player.playSource(handle.source, _state.value.playbackSpeed, startOffsetMs = startOffsetMs)
                }
                syncMediaService()
                refreshCacheStatsForSection(sectionIndex)
                refreshReserveMetrics()
                ensureReserveFilling()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _state.update {
                    it.copy(
                        phase = BookNarrationPhase.ERROR,
                        isBuffering = false,
                        errorMessage = err.message ?: "Не удалось озвучить фрагмент",
                    )
                }
                BookNarrationServiceBridge.stop(appContext)
            }
        }
    }

    private fun handleChunkCompleted(handedOffGaplessly: Boolean) {
        val st = _state.value
        val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: return
        val curPlans = chunksForSection(st.sectionIndex, pipeline)

        val (nextSec, nextChunk) = if (st.chunkIndex + 1 < curPlans.size) {
            st.sectionIndex to (st.chunkIndex + 1)
        } else {
            val followingSec = ((st.sectionIndex + 1) until sections.size)
                .firstOrNull { chunksForSection(it, pipeline).isNotEmpty() }
            if (followingSec != null) followingSec to 0 else {
                _state.update { it.copy(phase = BookNarrationPhase.IDLE, positionMs = 0L, isBuffering = false) }
                persistPositionNow()
                BookNarrationServiceBridge.stop(appContext)
                return
            }
        }

        // Sleep timer: pause cleanly at chapter boundary when set to END_OF_CHAPTER
        if (st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER && nextSec != st.sectionIndex) {
            player.stopAndRelease()
            onActiveSectionChanged(nextSec)
            onPersistAudioPosition(nextSec, nextChunk, 0L, st.playbackSpeed)
            _state.update {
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
            return
        }

        val nextPlans = chunksForSection(nextSec, pipeline)
        val nextPlan = nextPlans.getOrNull(nextChunk) ?: return
        val profKey = orchestrator.profileKeyFor(pipeline, st.useSkillMarkup)
        val markupKey = orchestrator.markupKeyFor(pipeline, st.useSkillMarkup)

        if (handedOffGaplessly) {
            val cachedMeta = chunkStore.getChunkFile(bookId, profKey, nextPlan)?.second
            val activeMarkup = orchestrator.findActiveStream(profKey, nextPlan)?.markup
                ?: chunkStore.getMarkup(bookId, markupKey, nextPlan)
            val marked = cachedMeta?.markedText?.takeIf { it.isNotBlank() }
                ?: activeMarkup?.markedText?.takeIf { it.isNotBlank() }
                ?: nextPlan.text
            val emotion = cachedMeta?.emotionSummary?.takeIf { it.isNotBlank() }
                ?: activeMarkup?.emotionSummary.orEmpty()

            onActiveSectionChanged(nextSec)
            onPersistAudioPosition(nextSec, nextChunk, 0L, st.playbackSpeed)
            _state.update {
                it.copy(
                    phase = BookNarrationPhase.PLAYING,
                    sectionIndex = nextSec,
                    chunkIndex = nextChunk,
                    positionMs = 0L,
                    hasSavedPosition = true,
                    totalChunksInSection = nextPlans.size,
                    activeParagraphRange = nextPlan.startParagraphIndex..nextPlan.endParagraphIndex,
                    currentChunkRawText = nextPlan.text,
                    currentChunkMarkedText = marked,
                    currentChunkEmotion = emotion,
                )
            }
            syncMediaService()
            refreshCacheStatsForSection(nextSec)
            refreshReserveMetrics()
            ensureReserveFilling()
        } else {
            playSpecificChunk(nextSec, nextChunk, startOffsetMs = 0L, fromGaplessHandoff = false)
        }
    }

    /**
     * Persistent minute-based lookahead reserve loop:
     * Continuously fills audio ahead of the current playback position up to [bufferAheadMinutes],
     * runs parallel LLM markup batches ahead of TTS, saves completed chunks to local cache,
     * and enqueues the next [PLAYER_QUEUE_DEPTH] chunks onto the single AudioTrack seamlessly.
     */
    private fun ensureReserveFilling() {
        if (reserveJob?.isActive == true) return
        reserveJob = scope.launch {
            try {
                while (true) {
                    val st = _state.value
                    if (st.phase != BookNarrationPhase.PLAYING && st.phase != BookNarrationPhase.PAUSED) break
                    val pipeline = resolvePipeline(st.selectedTtsModelId, st.selectedVoiceEntityId) ?: break
                    val useMarkup = st.useSkillMarkup
                    val profKey = orchestrator.profileKeyFor(pipeline, useMarkup)
                    val speed = st.playbackSpeed.coerceIn(0.5f, 2.5f)
                    val targetMinutes = st.bufferAheadMinutes.coerceIn(1, 15)

                    val candidates = collectNextTargets(st.sectionIndex, st.chunkIndex, pipeline, count = 40)
                    if (candidates.isEmpty()) break

                    val planned = withContext(Dispatchers.IO) {
                        BookTtsDurationEstimator.planLookaheadChunksForMinutes(
                            candidates = candidates,
                            targetMinutes = targetMinutes,
                            playbackSpeed = speed,
                            durationMsLookup = { p ->
                                chunkStore.getChunkFile(bookId, profKey, p)?.second?.durationMs
                                    ?.takeIf { it > 0L }
                                    ?: BookTtsDurationEstimator.estimateChunkDurationMs(p.text)
                            },
                        )
                    }

                    // Strictly enqueue contiguous ready chunks onto AudioTrack (never skip over a missing gap!)
                    val stopAtChapterEnd = st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER
                    for (nearPlan in planned.take(PLAYER_QUEUE_DEPTH)) {
                        if (stopAtChapterEnd && nearPlan.sectionIndex != st.sectionIndex) break
                        val key = orchestrator.chunkPlaybackKey(nearPlan)
                        if (player.isChunkQueuedOrPlaying(key)) continue
                        val hit = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, nearPlan) }
                        if (hit != null) {
                            player.queueNextFile(hit.first, key, hit.second.durationMs)
                        } else {
                            val activeStream = orchestrator.findActiveStream(profKey, nearPlan)
                            if (activeStream != null && activeStream.ready.isCompleted && activeStream.ready.await().isSuccess) {
                                player.enqueueNextSource(activeStream.source)
                            } else {
                                // Stop here so a later chunk cannot jump ahead of this missing chunk
                                break
                            }
                        }
                    }

                    // Find uncached chunks inside the minute reserve window
                    val uncached = withContext(Dispatchers.IO) {
                        planned.filter { p -> chunkStore.getChunkFile(bookId, profKey, p) == null }
                    }
                    refreshReserveMetrics()
                    if (uncached.isEmpty()) {
                        _state.update { it.copy(isReserveSynthesizing = false) }
                        // Reserve is completely full — wait briefly and re-check if playback moved forward
                        delay(1_500L)
                        continue
                    }

                    _state.update { it.copy(isReserveSynthesizing = true) }

                    // Launch parallel LLM markup batch for the next 4 uncached chunks
                    orchestrator.launchParallelMarkupBatch(uncached.take(MARKUP_BATCH_SIZE), pipeline, useMarkup)

                    // Synthesize up to 2 chunks concurrently into cache, enqueueing contiguous near chunks in strict order!
                    val toSynthNow = uncached.take(2)
                    val nearPlans = planned.take(PLAYER_QUEUE_DEPTH)
                        .takeWhile { !stopAtChapterEnd || it.sectionIndex == st.sectionIndex }
                    var anySucceeded = false
                    coroutineScope {
                        val streamDeferreds = toSynthNow.map { targetPlan ->
                            async { orchestrator.acquirePlayableStream(targetPlan, pipeline, useMarkup) }
                        }
                        val readyHandles = mutableListOf<ActiveAudioStreamHandle>()
                        for (def in streamDeferreds) {
                            val handle = def.await().getOrNull() ?: continue
                            readyHandles += handle
                        }
                        // Enqueue in strict sequential order without skipping any gap
                        val readyByKey = readyHandles.associateBy { it.chunkKey }
                        val nowPhase = _state.value.phase
                        if (nowPhase == BookNarrationPhase.PLAYING || nowPhase == BookNarrationPhase.PAUSED) {
                            for (nearPlan in nearPlans) {
                                val key = orchestrator.chunkPlaybackKey(nearPlan)
                                if (player.isChunkQueuedOrPlaying(key)) continue
                                val readyHandle = readyByKey[key]
                                if (readyHandle != null) {
                                    player.enqueueNextSource(readyHandle.source)
                                } else {
                                    val cached = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, nearPlan) }
                                    if (cached != null) {
                                        player.queueNextFile(cached.first, key, cached.second.durationMs)
                                    } else {
                                        break
                                    }
                                }
                            }
                        }
                        for (handle in readyHandles) {
                            if (handle.completion.await().isSuccess) {
                                anySucceeded = true
                            }
                        }
                    }
                    refreshReserveMetrics()
                    if (!anySucceeded) {
                        _state.update { it.copy(isReserveSynthesizing = false) }
                        // Back off on transient network error instead of hot-looping
                        delay(5_000L)
                    }
                }
            } finally {
                _state.update { it.copy(isReserveSynthesizing = false) }
            }
        }
    }

    private fun syncMediaService() {
        val st = _state.value
        val active = st.phase == BookNarrationPhase.PLAYING ||
            st.phase == BookNarrationPhase.PAUSED ||
            st.phase == BookNarrationPhase.PREPARING_MARKUP ||
            st.phase == BookNarrationPhase.SYNTHESIZING
        if (!active) {
            BookNarrationServiceBridge.stop(appContext)
            return
        }
        val chapterTitle = sections.getOrNull(st.sectionIndex)?.title
            ?.takeIf { it.isNotBlank() }
            ?: "Глава ${st.sectionIndex + 1}"
        val detail = buildString {
            val total = st.totalChunksInSection.coerceAtLeast(1)
            append("Чанк ${st.chunkIndex + 1}/$total")
            if (st.bufferedAheadMs >= 5_000L) {
                val sec = st.bufferedAheadMs / 1000L
                append(" · Запас +${sec / 60}:${String.format(java.util.Locale.US, "%02d", sec % 60)}")
            }
            if (st.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER) {
                append(" · Сон: конец главы")
            } else if (st.sleepTimerRemainingMs > 0L) {
                val sec = st.sleepTimerRemainingMs / 1000L
                append(" · Сон ${sec / 60}:${String.format(java.util.Locale.US, "%02d", sec % 60)}")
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
            ),
        )
    }

    private fun collectNextTargets(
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

    private fun chunksForSection(sectionIndex: Int, pipeline: ResolvedBookTtsPipeline?): List<TtsChunkPlan> {
        val sec = sections.getOrNull(sectionIndex) ?: return emptyList()
        val minC = pipeline?.chunkMinChars ?: 250
        val maxC = pipeline?.chunkMaxChars ?: 600
        return sectionChunksCache.getOrPut(sectionIndex) {
            BookTtsChunker.chunkSection(sec, sectionIndex, minChars = minC, maxChars = maxC)
        }
    }
}
