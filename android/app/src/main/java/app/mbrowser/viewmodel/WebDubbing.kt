package app.mbrowser.viewmodel

import android.media.MediaDataSource
import app.mbrowser.R
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.engine.LocalDubbingStreamServer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.sts.SpeechBuffer
import app.mbrowser.engine.sts.SpeechMedia
import app.mbrowser.engine.sts.SpeechProcessor
import app.mbrowser.engine.sts.TranscriptCue
import app.mbrowser.engine.sts.TranscriptResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.UUID

internal class LiveCaptureSwitchException :
    IllegalStateException(appStr(R.string.dub_switching_direct_capture, "Switching to direct audio capture"))

internal class WebDubbing(
    private val gecko: MBrowserGeckoEngine,
    private val tab: String,
    private val selected: AudioTranscriptState?,
    private val streamServer: LocalDubbingStreamServer? = null,
    private val pageUrl: String = "",
) {
    private val session = UUID.randomUUID().toString()
    private var document = selected?.documentId.orEmpty()
    @Volatile private var position = 0L
    @Volatile private var ready = 0L
    @Volatile private var finished = false

    private fun registerPageOrigin() {
        val srv = streamServer ?: return
        val raw = pageUrl.ifBlank { selected?.audioUrl.orEmpty() }
        val origin = runCatching {
            val uri = java.net.URI(raw)
            val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT)
            val host = uri.host
            if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank()) {
                val portPart = if (uri.port > 0) ":${uri.port}" else ""
                "$scheme://$host$portPart"
            } else {
                ""
            }
        }.getOrDefault("")
        if (origin.isNotEmpty()) srv.registerSessionOrigin(session, origin)
    }

    private suspend fun command(action: String, extras: JSONObject.() -> Unit = {}): JSONObject {
        val reply = gecko.requestTabCommand("dubbing", tab, TIMEOUT) {
            put("action", action)
            put("session", session)
            if (document.isNotEmpty()) put("documentId", document)
            extras()
        }
        check(reply != null && !reply.has("error")) {
            if (action == "read") {
                appStr(R.string.dub_stream_unreadable, "Stream cannot be read. Open a local file")
            } else {
                appStr(R.string.dub_player_unavailable, "Player unavailable. Long-press audio or video and retry")
            }
        }
        return reply
    }

    fun stop() {
        gecko.sendTabCommand("dubbing", tab) {
            put("session", session)
            put("action", "stop")
            if (document.isNotBlank()) put("documentId", document)
        }
        streamServer?.clearSession(session)
    }

    suspend fun play(processor: SpeechProcessor, status: (String) -> Unit) = coroutineScope {
        try {
            registerPageOrigin()
            val info = command("start") {
                selected?.let { put("url", it.audioUrl) }
                streamServer?.let { srv ->
                    put("loopbackUrl", srv.baseUrl())
                    put("token", srv.token)
                }
            }
            document = info.getString("documentId")
            var from = time(info)
            var useLiveCapture = info.optString("streamMode") == "live_capture"
            var worker: Job? = null
            var suspended = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (worker == null) {
                    ready = from
                    position = from
                    finished = false
                    status(
                        if (useLiveCapture) {
                            appStr(R.string.dub_capturing_audio, "Capturing audio stream…")
                        } else {
                            appStr(R.string.dub_preparing_dubbing, "Preparing dubbing…")
                        },
                    )
                    val offset = from
                    val liveMode = useLiveCapture
                    worker = launch(Dispatchers.IO) {
                        runWorker(processor, offset, liveMode, status) {
                            useLiveCapture = true
                            worker = null
                        }
                    }
                }
                delay(POLL)
                val state = command("state")
                if (state.optBoolean("ended")) break
                suspended = if (!state.optBoolean("paused") && state.optString("audio") == "suspended") suspended + 1 else 0
                check(suspended < RESUME_LIMIT) {
                    appStr(R.string.dub_press_play_and_retry, "Press play on the page and retry translation")
                }
                position = time(state)
                val earliest = (state.getDouble("since") * MILLIS).toLong()
                if (needsReset(useLiveCapture, earliest)) {
                    worker?.cancelAndJoin()
                    worker = null
                    from = time(command("reset"))
                }
            }
            worker?.cancelAndJoin()
        } finally {
            stop()
        }
    }

    suspend fun transcribe(
        processor: SpeechProcessor,
        onCue: (TranscriptCue) -> Unit,
        status: (String) -> Unit,
    ): TranscriptResult = coroutineScope {
        try {
            registerPageOrigin()
            val info = command("start") {
                selected?.let { put("url", it.audioUrl) }
                put("transcribeOnly", true)
                streamServer?.let { srv ->
                    put("loopbackUrl", srv.baseUrl())
                    put("token", srv.token)
                }
            }
            document = info.getString("documentId")
            val from = time(info)
            val useLive = info.optString("streamMode") == "live_capture"
            if (useLive && streamServer != null) {
                val ch = streamServer.openLivePcmChannel(session)
                processor.transcribe(SpeechMedia.LivePcm(ch.consumeAsFlow()), from) { cue, until ->
                    pushSubtitle(cue, until, onCue, status)
                }
            } else {
                transcribeRangeOrSwitch(processor, from, onCue, status)
            }
        } finally {
            stop()
        }
    }

    private suspend fun transcribeRangeOrSwitch(
        processor: SpeechProcessor,
        from: Long,
        onCue: (TranscriptCue) -> Unit,
        status: (String) -> Unit,
    ): TranscriptResult = coroutineScope {
        val job = currentCoroutineContext().job
        val source = PageDataSource(job, session, streamServer, this) { reqId, offset, size ->
            command("read") {
                put("offset", offset)
                put("size", size)
                if (reqId != null) put("req", reqId)
            }
        }
        try {
            source.use { data ->
                data.prepare()
                processor.transcribe(SpeechMedia.Web(data), from) { cue, until ->
                    pushSubtitle(cue, until, onCue, status)
                }
            }
        } catch (_: LiveCaptureSwitchException) {
            val srv = checkNotNull(streamServer)
            val ch = srv.openLivePcmChannel(session)
            processor.transcribe(SpeechMedia.LivePcm(ch.consumeAsFlow()), from) { cue, until ->
                pushSubtitle(cue, until, onCue, status)
            }
        }
    }

    private suspend fun pushSubtitle(
        cue: TranscriptCue,
        until: Long,
        onCue: (TranscriptCue) -> Unit,
        status: (String) -> Unit,
    ) {
        onCue(cue)
        status(appStr(R.string.dub_transcribed_until_sec, "Transcribed up to %1\$d s", until / MILLIS))
        gecko.requestTabCommand("dubbing", tab, TIMEOUT) {
            put("action", "subtitle")
            put("session", session)
            if (document.isNotEmpty()) put("documentId", document)
            put("text", cue.text)
        }
    }

    private suspend fun runWorker(
        processor: SpeechProcessor,
        from: Long,
        liveMode: Boolean,
        status: (String) -> Unit,
        onSwitchToLive: () -> Unit,
    ) {
        if (liveMode && streamServer != null) {
            val ch = streamServer.openLivePcmChannel(session)
            processor.play(SpeechMedia.LivePcm(ch.consumeAsFlow()), from) { part ->
                push(part)
                ready = part.until
                finished = part.finished
                status(
                    if (finished) {
                        appStr(R.string.dub_translation_ready, "Translation ready")
                    } else {
                        appStr(R.string.dub_translated_until_sec, "Translated up to %1\$d s", ready / MILLIS)
                    },
                )
            }
            return
        }
        try {
            stream(processor, from, status)
        } catch (_: LiveCaptureSwitchException) {
            onSwitchToLive()
        }
    }

    private suspend fun stream(processor: SpeechProcessor, from: Long, status: (String) -> Unit) = coroutineScope {
        val job = currentCoroutineContext().job
        PageDataSource(job, session, streamServer, this) { reqId, offset, size ->
            command("read") {
                put("offset", offset)
                put("size", size)
                if (reqId != null) put("req", reqId)
            }
        }.use { data ->
            data.prepare()
            processor.play(SpeechMedia.Web(data), from) { part ->
                currentCoroutineContext().ensureActive()
                push(part)
                ready = part.until
                finished = part.finished
                status(
                    if (finished) {
                        appStr(R.string.dub_translation_ready, "Translation ready")
                    } else {
                        appStr(R.string.dub_translated_until_sec, "Translated up to %1\$d s", ready / MILLIS)
                    },
                )
                while (!finished && ready - position > LOOKAHEAD) delay(POLL)
            }
        }
    }

    private suspend fun push(part: SpeechBuffer) {
        val clips = JSONArray()
        part.cues.forEach { cue ->
            val obj = JSONObject().put("at", cue.at)
            if (streamServer != null) {
                obj.put("cueId", streamServer.putCue(session, cue.audio))
            } else {
                obj.put("data", Base64.getEncoder().encodeToString(cue.audio))
            }
            clips.put(obj)
        }
        command("push") { put("clips", clips).put("until", part.until).put("eof", part.finished) }
    }

    private fun time(info: JSONObject) = (info.getDouble("time") * MILLIS).toLong().coerceAtLeast(0)

    private fun needsReset(useLiveCapture: Boolean, earliest: Long): Boolean {
        val overranRange = !finished && !useLiveCapture && position > ready + TOLERANCE
        return overranRange || position + TOLERANCE < earliest
    }

    private companion object {
        const val MILLIS = 1000L
        const val POLL = 350L
        const val TIMEOUT = 14_000L
        const val TOLERANCE = 800L
        const val LOOKAHEAD = 12_000L
        const val RESUME_LIMIT = 10
    }
}

internal const val DUBBING_BLOCK_SIZE = 512 * 1024
private const val MAX_CACHED_BLOCKS = 8
private const val LRU_LOAD_FACTOR = 0.75f

/**
 * Multi-block LRU [MediaDataSource] supporting asynchronous next-block prefetch and binary loopback
 * transfers via [LocalDubbingStreamServer] (with automatic Base64 port IPC fallback).
 */
internal class PageDataSource(
    private val job: Job,
    private val sessionId: String,
    private val streamServer: LocalDubbingStreamServer?,
    private val prefetchScope: CoroutineScope? = null,
    private val fetch: suspend (reqId: String?, offset: Long, size: Int) -> JSONObject,
) : MediaDataSource() {
    private var length = 0L
    private val cacheLock = Any()
    private val blockCache = object : LinkedHashMap<Long, ByteArray>(MAX_CACHED_BLOCKS, LRU_LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_CACHED_BLOCKS
    }
    private val inFlightPrefetch = mutableSetOf<Long>()

    suspend fun prepare() {
        loadBlock(0L)
        schedulePrefetch(DUBBING_BLOCK_SIZE.toLong())
    }

    private suspend fun loadBlock(alignedStart: Long): ByteArray {
        synchronized(cacheLock) {
            blockCache[alignedStart]?.let { return it }
        }
        val reqId = streamServer?.let { UUID.randomUUID().toString() }
        val pendingUpload = reqId?.let { streamServer.registerUpload(sessionId, it) }
        var handoffToAwait = false
        try {
            val result = fetch(reqId, alignedStart, DUBBING_BLOCK_SIZE)
            if (result.optBoolean("liveCapture")) {
                throw LiveCaptureSwitchException()
            }
            val total = result.getLong("total")
            check(total > alignedStart && (length == 0L || total == length)) {
                appStr(R.string.dub_video_source_changed, "Video source changed")
            }
            val data = if (result.optBoolean("uploaded") && pendingUpload != null) {
                handoffToAwait = true
                pendingUpload.await()
            } else {
                if (reqId != null) streamServer.cancelUpload(sessionId, reqId)
                val encoded = result.getString("data")
                check(encoded.length <= DUBBING_BLOCK_SIZE * 2)
                Base64.getDecoder().decode(encoded)
            }
            check(data.isNotEmpty() && data.size <= minOf(DUBBING_BLOCK_SIZE.toLong(), total - alignedStart)) {
                appStr(R.string.dub_invalid_audio_range, "Invalid audio range")
            }
            synchronized(cacheLock) {
                length = total
                blockCache[alignedStart] = data
            }
            return data
        } finally {
            if (reqId != null && (!handoffToAwait || pendingUpload?.isActive == true)) {
                streamServer.cancelUpload(sessionId, reqId)
            }
        }
    }

    private fun schedulePrefetch(nextAlignedStart: Long) {
        val scope = prefetchScope ?: return
        val knownLen = synchronized(cacheLock) { length }
        if (knownLen <= 0L || nextAlignedStart >= knownLen) return
        val shouldStart = synchronized(cacheLock) {
            if (blockCache.containsKey(nextAlignedStart) || !inFlightPrefetch.add(nextAlignedStart)) false else true
        }
        if (!shouldStart) return
        scope.launch(Dispatchers.IO) {
            try {
                if (job.isActive) loadBlock(nextAlignedStart)
            } catch (_: IOException) {
            } catch (_: IllegalStateException) {
            } finally {
                synchronized(cacheLock) { inFlightPrefetch.remove(nextAlignedStart) }
            }
        }
    }

    override fun getSize() = synchronized(cacheLock) { length }

    override fun close() {
        synchronized(cacheLock) {
            blockCache.clear()
            inFlightPrefetch.clear()
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        val currentLength = synchronized(cacheLock) { length }
        if (position !in 0 until currentLength) return -1
        val alignedStart = (position / DUBBING_BLOCK_SIZE) * DUBBING_BLOCK_SIZE
        val block = synchronized(cacheLock) { blockCache[alignedStart] }
            ?: loadBlockOrThrowIo(alignedStart)
        val start = (position - alignedStart).toInt()
        val n = minOf(size, block.size - start)
        if (n <= 0) return -1
        block.copyInto(buffer, offset, start, start + n)
        schedulePrefetch(alignedStart + DUBBING_BLOCK_SIZE)
        return n
    }

    private fun loadBlockOrThrowIo(alignedStart: Long): ByteArray = try {
        runBlocking { withTimeout(READ_TIMEOUT) { job.ensureActive(); loadBlock(alignedStart) } }
    } catch (te: kotlinx.coroutines.TimeoutCancellationException) {
        throw IOException(appStr(R.string.dub_fetch_media_chunk_failed, "Could not retrieve media segment"), te)
    } catch (err: IllegalStateException) {
        throw IOException(appStr(R.string.dub_fetch_media_chunk_failed, "Could not retrieve media segment"), err)
    } catch (err: IllegalArgumentException) {
        throw IOException(appStr(R.string.dub_fetch_media_chunk_failed, "Could not retrieve media segment"), err)
    }

    private companion object {
        const val READ_TIMEOUT = 15_000L
    }
}
