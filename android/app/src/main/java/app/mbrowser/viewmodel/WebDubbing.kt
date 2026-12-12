package app.mbrowser.viewmodel

import android.media.MediaDataSource
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.sts.SpeechBuffer
import app.mbrowser.engine.sts.SpeechMedia
import app.mbrowser.engine.sts.SpeechProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.UUID

internal class WebDubbing(
    private val gecko: MBrowserGeckoEngine,
    private val tab: String,
    private val selected: AudioTranscriptState?,
) {
    private val session = UUID.randomUUID().toString()
    private var document = selected?.documentId.orEmpty()
    @Volatile private var position = 0L
    @Volatile private var ready = 0L
    @Volatile private var finished = false

    private suspend fun command(action: String, extras: JSONObject.() -> Unit = {}): JSONObject {
        val reply = gecko.requestTabCommand("dubbing", tab, TIMEOUT) {
            put("action", action)
            put("session", session)
            if (document.isNotEmpty()) put("documentId", document)
            extras()
        }
        check(reply != null && !reply.has("error")) {
            if (action == "read") "Поток недоступен для чтения. Откройте локальный файл"
            else "Плеер недоступен. Удерживайте аудио или видео и повторите"
        }
        return reply
    }

    fun stop() {
        gecko.sendTabCommand("dubbing", tab) {
            put("session", session)
            put("action", "stop")
            if (document.isNotBlank()) put("documentId", document)
        }
    }

    suspend fun play(processor: SpeechProcessor, status: (String) -> Unit) = coroutineScope {
        try {
            val info = command("start") { selected?.let { put("url", it.audioUrl) } }
            document = info.getString("documentId")
            var from = time(info)
            var worker: Job? = null
            var suspended = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (worker == null) {
                    ready = from
                    position = from
                    finished = false
                    status("Подготовка озвучки…")
                    val offset = from
                    worker = launch(Dispatchers.IO) { stream(processor, offset, status) }
                }
                delay(POLL)
                val state = command("state")
                if (state.optBoolean("ended")) break
                suspended = if (!state.optBoolean("paused") && state.optString("audio") == "suspended") suspended + 1 else 0
                check(suspended < RESUME_LIMIT) { "Нажмите воспроизведение на странице и повторите перевод" }
                position = time(state)
                val earliest = (state.getDouble("since") * MILLIS).toLong()
                if ((!finished && position > ready + TOLERANCE) || position + TOLERANCE < earliest) {
                    worker.cancelAndJoin()
                    worker = null
                    from = time(command("reset"))
                }
            }
            worker.cancelAndJoin()
        } finally {
            stop()
        }
    }

    private suspend fun stream(processor: SpeechProcessor, from: Long, status: (String) -> Unit) {
        val job = currentCoroutineContext().job
        PageDataSource(job) { offset ->
            command("read") { put("offset", offset).put("size", BLOCK) }
        }.use { data ->
            data.prepare()
            processor.play(SpeechMedia.Web(data), from) { part ->
                currentCoroutineContext().ensureActive()
                push(part)
                ready = part.until
                finished = part.finished
                status(if (finished) "Перевод готов" else "Переведено до ${ready / MILLIS} с")
                while (!finished && ready - position > LOOKAHEAD) delay(POLL)
            }
        }
    }

    private suspend fun push(part: SpeechBuffer) {
        val clips = JSONArray()
        part.cues.forEach {
            clips.put(JSONObject().put("at", it.at).put("data", Base64.getEncoder().encodeToString(it.audio)))
        }
        command("push") { put("clips", clips).put("until", part.until).put("eof", part.finished) }
    }

    private fun time(info: JSONObject) = (info.getDouble("time") * MILLIS).toLong().coerceAtLeast(0)

    private companion object {
        const val MILLIS = 1000L
        const val POLL = 350L
        const val TIMEOUT = 14_000L
        const val TOLERANCE = 800L
        const val LOOKAHEAD = 12_000L
        const val RESUME_LIMIT = 10
    }
}

private const val BLOCK = 512 * 1024

// MediaExtractor calls readAt synchronously on its media thread. The Gecko port stays on Main.
private class PageDataSource(
    private val job: Job,
    private val fetch: suspend (Long) -> JSONObject,
) : MediaDataSource() {
    private var length = 0L
    private var base = 0L
    private var bytes = ByteArray(0)

    suspend fun prepare() = load(0)

    private suspend fun load(at: Long) {
        val result = fetch(at)
        val total = result.getLong("total")
        check(total > at && (length == 0L || total == length)) { "Источник видео изменился" }
        val encoded = result.getString("data")
        check(encoded.length <= BLOCK * 2)
        val data = Base64.getDecoder().decode(encoded)
        check(data.isNotEmpty() && data.size <= minOf(BLOCK.toLong(), total - at)) { "Неверный диапазон аудио" }
        length = total
        base = at
        bytes = data
    }

    override fun getSize() = length
    override fun close() {
        bytes = ByteArray(0)
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position !in 0 until length) return -1
        if (position !in base until base + bytes.size) {
            runCatching { runBlocking { withTimeout(READ_TIMEOUT) { job.ensureActive(); load(position) } } }
                .getOrElse { throw IOException("Не удалось получить фрагмент медиа", it) }
        }
        val start = (position - base).toInt()
        val n = minOf(size, bytes.size - start)
        bytes.copyInto(buffer, offset, start, start + n)
        return n
    }

    private companion object {
        const val READ_TIMEOUT = 15_000L
    }
}
