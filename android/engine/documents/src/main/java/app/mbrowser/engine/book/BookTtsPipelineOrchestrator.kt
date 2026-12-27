package app.mbrowser.engine.book

import androidx.annotation.StringRes
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.rust.AiRequestTelemetryDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap


class BookTtsPipelineOrchestrator(
    private val bookId: String,
    private val bookTitle: String,
    private val chunkStore: BookAudioChunkStore,
    private val ioScope: CoroutineScope,
    private val onTelemetryLogs: (List<AiRequestTelemetryDto>) -> Unit,
    private val onChunkCached: (sectionIndex: Int) -> Unit = {},
    markupConcurrency: Int = DEFAULT_MARKUP_CONCURRENCY,
    synthesisConcurrency: Int = DEFAULT_SYNTH_CONCURRENCY,
    private val streamPrebufferBytes: Int = DEFAULT_PREBUFFER_BYTES,
) {
    companion object {
        private const val DEFAULT_MARKUP_CONCURRENCY = 3
        private const val DEFAULT_SYNTH_CONCURRENCY = 2
        private const val DEFAULT_PREBUFFER_BYTES = 12 * 1024
        private const val MAX_MARKUP_CONCURRENCY = 6
        private const val MAX_SYNTH_CONCURRENCY = 4
        private const val MIN_READY_THRESHOLD_BYTES = 1024
    }

    private val markupSemaphore = Semaphore(markupConcurrency.coerceIn(1, MAX_MARKUP_CONCURRENCY))
    private val synthSemaphore = Semaphore(synthesisConcurrency.coerceIn(1, MAX_SYNTH_CONCURRENCY))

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
            return Result.success(directMarkupMeta(plan))
        }
        return ensureMarkupDeferred(plan, pipeline, useMarkup).await()
    }

    private fun directMarkupMeta(plan: TtsChunkPlan) = SavedChunkMarkupMeta(
        sectionIndex = plan.sectionIndex,
        chunkIndex = plan.chunkIndex,
        textHash = plan.textHash,
        rawText = plan.text,
        markedText = plan.text,
        emotionSummary = docStr(R.string.doc_tts_direct, "Direct synthesis"),
        voiceOverride = null,
        usedToolCall = false,
    )

    private fun ensureMarkupDeferred(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ): Deferred<Result<SavedChunkMarkupMeta>> {
        val markupKey = markupKeyFor(pipeline, useMarkup)
        val slotKey = markupSlotKey(markupKey, plan)
        val existingOrCached: Deferred<Result<SavedChunkMarkupMeta>>? =
            inFlightMarkups[slotKey]?.takeIf { it.isActive }
                ?: chunkStore.getMarkup(bookId, markupKey, plan)?.let { CompletableDeferred(Result.success(it)) }
        if (existingOrCached != null) return existingOrCached

        val deferred = CompletableDeferred<Result<SavedChunkMarkupMeta>>()
        val raced = inFlightMarkups.putIfAbsent(slotKey, deferred)
        if (raced != null && raced.isActive) return raced
        if (raced != null) inFlightMarkups[slotKey] = deferred

        val llm = pipeline.llmEndpoint
        if (llm == null) {
            inFlightMarkups.remove(slotKey, deferred)
            deferred.complete(Result.success(directMarkupMeta(plan)))
        } else {
            launchMarkupTask(slotKey, markupKey, plan, pipeline, llm, deferred)
        }
        return deferred
    }

    private fun launchMarkupTask(
        slotKey: String,
        markupKey: String,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        llm: LlmEndpointConfig,
        deferred: CompletableDeferred<Result<SavedChunkMarkupMeta>>,
    ) {
        ioScope.launch(Dispatchers.IO) {
            val outcome = try {
                runCatching {
                    executeMarkupPermit(markupKey, plan, pipeline, llm)
                }.getOrElse { err ->
                    if (err is CancellationException) throw err
                    Result.failure(err)
                }
            } finally {
                inFlightMarkups.remove(slotKey, deferred)
            }
            deferred.complete(outcome)
        }
    }

    private suspend fun executeMarkupPermit(
        markupKey: String,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        llm: LlmEndpointConfig,
    ): Result<SavedChunkMarkupMeta> = markupSemaphore.withPermit {
        chunkStore.getMarkup(bookId, markupKey, plan)?.let { return@withPermit Result.success(it) }
        val prepared = BookTtsMarkupClient.prepareMarkupWithSkill(
            rawText = plan.text,
            previousContext = plan.previousContext,
            skillMarkdown = pipeline.skillContent,
            llmConfig = llm,
        )
        prepared.fold(
            onSuccess = { res ->
                onTelemetryLogs(listOf(res.telemetryLog))
                Result.success(
                    chunkStore.saveMarkup(
                        bookId = bookId,
                        markupKey = markupKey,
                        ttsModelId = pipeline.ttsModel.id,
                        skillName = pipeline.skillName,
                        plan = plan,
                        markedText = res.markedText,
                        emotionSummary = res.emotionSummary,
                        voiceOverride = res.voiceOverride,
                        usedToolCall = res.usedToolCall,
                    ),
                )
            },
            onFailure = { err ->
                if (err is TtsMarkupException && err.telemetryLogs.isNotEmpty()) onTelemetryLogs(err.telemetryLogs)
                Result.failure(err)
            },
        )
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

        val immediateHit = (
            loadCachedStreamHandle(plan, profKey, chunkKey, estDur) ?: awaitInFlightStream(slotKey)
            )?.also { onMarkupReady(it.markup) }
        if (immediateHit != null) return Result.success(immediateHit)

        val markup = prepareMarkupBeforeSynth(plan, pipeline, useMarkup, onPhaseHint).getOrElse { return Result.failure(it) }
        onMarkupReady(markup)

        val postMarkupHit = loadCachedStreamHandle(plan, profKey, chunkKey, estDur, markupOverride = markup)
            ?: awaitInFlightStream(slotKey)
        return if (postMarkupHit != null) {
            Result.success(postMarkupHit)
        } else {
            startLiveSynthesisStream(plan, pipeline, useMarkup, profKey, slotKey, chunkKey, estDur, markup, onPhaseHint)
        }
    }

    private suspend fun loadCachedStreamHandle(
        plan: TtsChunkPlan,
        profKey: String,
        chunkKey: String,
        estDur: Long,
        markupOverride: SavedChunkMarkupMeta? = null,
    ): ActiveAudioStreamHandle? {
        val cached = withContext(Dispatchers.IO) { chunkStore.getChunkFile(bookId, profKey, plan) } ?: return null
        val (file, meta) = cached
        val knownDur = meta.durationMs.takeIf { it > 0L }
            ?: MpegAudioFrameParser.estimateDurationMs(file).takeIf { it > 0L }
            ?: estDur
        val markup = markupOverride ?: SavedChunkMarkupMeta(
            sectionIndex = plan.sectionIndex,
            chunkIndex = plan.chunkIndex,
            textHash = plan.textHash,
            rawText = plan.text,
            markedText = meta.markedText.ifBlank { plan.text },
            emotionSummary = meta.emotionSummary,
            usedToolCall = meta.usedToolCall,
        )
        return ActiveAudioStreamHandle(
            chunkKey = chunkKey,
            plan = plan,
            markup = markup,
            source = AudioChunkSource.CachedFile(chunkKey, file, estimatedDurationMs = knownDur),
            ready = CompletableDeferred(Result.success(Unit)),
            completion = CompletableDeferred(Result.success(cached)),
        )
    }

    private suspend fun awaitInFlightStream(slotKey: String): ActiveAudioStreamHandle? {
        val existing = inFlightStreams[slotKey] ?: return null
        val buf = (existing.source as? AudioChunkSource.LiveStream)?.buffer
        if (buf != null && (buf.isCancelled || buf.failure != null)) return null
        return existing.ready.await().fold(onSuccess = { existing }, onFailure = { null })
    }

    private suspend fun prepareMarkupBeforeSynth(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        onPhaseHint: (BookNarrationPhase) -> Unit,
    ): Result<SavedChunkMarkupMeta> {
        val canUseSkill = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null
        if (canUseSkill) {
            val markupKey = markupKeyFor(pipeline, useMarkup)
            val hasCachedMarkup = withContext(Dispatchers.IO) { chunkStore.getMarkup(bookId, markupKey, plan) != null }
            if (!hasCachedMarkup) onPhaseHint(BookNarrationPhase.PREPARING_MARKUP)
        }
        return obtainOrPrepareMarkup(plan, pipeline, useMarkup)
    }

    private suspend fun startLiveSynthesisStream(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
        profKey: String,
        slotKey: String,
        chunkKey: String,
        estDur: Long,
        markup: SavedChunkMarkupMeta,
        onPhaseHint: (BookNarrationPhase) -> Unit,
    ): Result<ActiveAudioStreamHandle> {
        onPhaseHint(BookNarrationPhase.SYNTHESIZING)
        val buffer = StreamingAudioBuffer()
        val completion = CompletableDeferred<Result<Pair<File, SavedAudioChunkMeta>>>()
        val firstAudioOrError = CompletableDeferred<Result<Unit>>()
        val fileExt = pipeline.ttsEndpoint.audioFormat.ifBlank { "mp3" }
        val liveSource = AudioChunkSource.LiveStream(chunkKey, buffer, fileExt, estDur)
        val canUseSkill = useMarkup && pipeline.skillContent.isNotBlank() && pipeline.llmEndpoint != null

        var registeredHandle: ActiveAudioStreamHandle? = null
        val streamJob = ioScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val outcome = executeLiveSynthesisJob(
                slotKey = slotKey,
                profKey = profKey,
                plan = plan,
                pipeline = pipeline,
                canUseSkill = canUseSkill,
                markup = markup,
                estDur = estDur,
                buffer = buffer,
                firstAudioOrError = firstAudioOrError,
                ownerHandle = registeredHandle,
            )
            completion.complete(outcome)
        }

        val handle = ActiveAudioStreamHandle(chunkKey, plan, markup, liveSource, firstAudioOrError, completion, streamJob)
        registeredHandle = handle
        val winning = registerStreamHandle(slotKey, handle)
        if (winning !== handle) {
            streamJob.cancel()
            return winning.ready.await().fold(
                onSuccess = { Result.success(winning) },
                onFailure = { Result.failure(it) },
            )
        }
        streamJob.start()
        return try {
            firstAudioOrError.await().fold(
                onSuccess = { Result.success(handle) },
                onFailure = { err ->
                    inFlightStreams.remove(slotKey, handle)
                    Result.failure(err)
                },
            )
        } catch (ce: CancellationException) {
            buffer.cancel()
            streamJob.cancel()
            inFlightStreams.remove(slotKey, handle)
            throw ce
        }
    }

    private fun registerStreamHandle(
        slotKey: String,
        candidate: ActiveAudioStreamHandle,
    ): ActiveAudioStreamHandle {
        while (true) {
            val existing = inFlightStreams.putIfAbsent(slotKey, candidate) ?: return candidate
            val buf = (existing.source as? AudioChunkSource.LiveStream)?.buffer
            val stale = buf != null && (buf.isCancelled || buf.failure != null)
            if (!stale) return existing
            if (inFlightStreams.replace(slotKey, existing, candidate)) return candidate
        }
    }

    private suspend fun executeLiveSynthesisJob(
        slotKey: String,
        profKey: String,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        canUseSkill: Boolean,
        markup: SavedChunkMarkupMeta,
        estDur: Long,
        buffer: StreamingAudioBuffer,
        firstAudioOrError: CompletableDeferred<Result<Unit>>,
        ownerHandle: ActiveAudioStreamHandle?,
    ): Result<Pair<File, SavedAudioChunkMeta>> {
        val readyThreshold = streamPrebufferBytes.coerceAtLeast(MIN_READY_THRESHOLD_BYTES)
        return try {
            runCatching {
                synthSemaphore.withPermit {
                    var signalledReady = false
                    val chunkCallback: (ByteArray, Int) -> Unit = { bytes, len ->
                        buffer.append(bytes, 0, len)
                        if (!signalledReady && buffer.currentSize >= readyThreshold) {
                            signalledReady = true
                            firstAudioOrError.complete(Result.success(Unit))
                        }
                    }
                    val localSynth = pipeline.localSynthesizer
                    val synth = if (localSynth != null) {
                        localSynth.synthesizeWav(
                            text = markup.markedText.ifBlank { plan.text },
                            voiceKey = pipeline.localVoiceKey.ifBlank { pipeline.ttsEndpoint.voiceId },
                            shouldCancel = { buffer.isCancelled },
                            onAudioChunk = chunkCallback,
                        )
                    } else {
                        TtsSynthesisClient.synthesizeStream(
                            text = markup.markedText.ifBlank { plan.text },
                            config = pipeline.ttsEndpoint,
                            voiceOverride = markup.voiceOverride,
                            featureTag = "book_tts",
                            shouldCancel = { buffer.isCancelled },
                            onAudioChunk = chunkCallback,
                        )
                    }
                    handleSynthesisOutcome(
                        synth = synth,
                        profKey = profKey,
                        plan = plan,
                        pipeline = pipeline,
                        canUseSkill = canUseSkill,
                        markup = markup,
                        estDur = estDur,
                        buffer = buffer,
                        signalledReady = signalledReady,
                        firstAudioOrError = firstAudioOrError,
                    )
                }
            }.getOrElse { failure ->
                if (failure is CancellationException) {
                    buffer.cancel()
                    firstAudioOrError.complete(Result.failure(failure))
                    throw failure
                }
                buffer.fail(failure)
                firstAudioOrError.complete(Result.failure(failure))
                Result.failure(failure)
            }
        } finally {
            if (ownerHandle != null) inFlightStreams.remove(slotKey, ownerHandle)
        }
    }

    private fun handleSynthesisOutcome(
        synth: Result<TtsSynthesisResult>,
        profKey: String,
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        canUseSkill: Boolean,
        markup: SavedChunkMarkupMeta,
        estDur: Long,
        buffer: StreamingAudioBuffer,
        signalledReady: Boolean,
        firstAudioOrError: CompletableDeferred<Result<Unit>>,
    ): Result<Pair<File, SavedAudioChunkMeta>> = synth.fold(
        onSuccess = { audio ->
            buffer.complete()
            if (!signalledReady) firstAudioOrError.complete(Result.success(Unit))
            onTelemetryLogs(listOf(audio.telemetryLog))
            val realDurationMs = MpegAudioFrameParser.estimateDurationMs(audio.audioBytes).takeIf { it > 0L } ?: estDur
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
            if (!signalledReady) firstAudioOrError.complete(Result.failure(err))
            if (err is TtsSynthesisException) onTelemetryLogs(listOf(err.telemetryLog))
            Result.failure(err)
        },
    )

    suspend fun synthesizeToCache(
        plan: TtsChunkPlan,
        pipeline: ResolvedBookTtsPipeline,
        useMarkup: Boolean,
    ): Result<Pair<File, SavedAudioChunkMeta>> {
        val handle = acquirePlayableStream(plan, pipeline, useMarkup).getOrElse { return Result.failure(it) }
        return handle.completion.await()
    }
}
