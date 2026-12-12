package app.mbrowser.engine.sts

import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class DubbingProgress(val positionMs: Long, val totalMs: Long, val phrases: Int)
data class SpeechCue(val at: Long, val audio: ByteArray)
data class SpeechBuffer(val until: Long, val cues: List<SpeechCue>, val finished: Boolean = false)

class SpeechProcessor(
    private val store: TranslationModelStore,
    private val options: StsOptions,
    private val endpoints: StsCloud?,
) {
    suspend fun export(
        source: SpeechMedia.Document,
        destination: File,
        subtitles: File,
        onProgress: (DubbingProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        SpeechModels(store, options, endpoints).use { models ->
            val pipeline = models.prepare()
            DubbedMovie(destination, options).use { movie ->
                val total = movie.open(source)
                var count = 0
                subtitles.bufferedWriter().use { writer ->
                    var last: AudioWindow? = null
                    suspend fun write(window: AudioWindow, clips: List<Dub>) {
                        for (clip in clips.filter { it.text.isNotBlank() }) {
                            val start = stamp(window.startMs + clip.offset / PER_MS)
                            val end = stamp(window.startMs + clip.end / PER_MS)
                            writer.appendLine((++count).toString())
                            writer.appendLine("$start --> $end")
                            writer.appendLine(clip.text)
                            writer.newLine()
                        }
                        movie.write(window, clips)
                        onProgress(DubbingProgress(window.startMs + window.durationMs, total, count))
                    }
                    pipeline.run(decode(source)) { window, clips ->
                        write(window, clips)
                        last = window.copy(samples = ShortArray(0), startMs = window.startMs + window.durationMs)
                    }
                    val tail = pipeline.remaining()
                    if (tail.isNotEmpty()) {
                        val format = checkNotNull(last)
                        val frames = (tail.last().end.toLong() * format.rate / RATE).toInt()
                        write(format.copy(samples = ShortArray(frames * format.channels)), tail)
                    }
                }
                check(count > 0) { "Речь не обнаружена. Проверьте язык и звуковую дорожку" }
                movie.finish()
            }
        }
    }

    suspend fun play(
        source: SpeechMedia.Web,
        fromMs: Long,
        send: suspend (SpeechBuffer) -> Unit,
    ) = withContext(Dispatchers.IO) {
        SpeechModels(store, options, endpoints).use { models ->
            val pipeline = models.prepare()
            var until = fromMs
            var count = 0
            pipeline.run(decode(source, fromMs)) { window, clips ->
                val cues = clips.filter { it.text.isNotBlank() }.map {
                    SpeechCue(window.startMs + it.offset / PER_MS, pcmBytes(it.pcm))
                }
                count += cues.size
                until = window.startMs + window.durationMs
                send(SpeechBuffer(until, cues))
            }
            val tailCues = pipeline.remaining().filter { it.text.isNotBlank() }.map {
                SpeechCue(until + it.offset / PER_MS, pcmBytes(it.pcm))
            }
            count += tailCues.size
            check(count > 0) { "Речь не обнаружена. Проверьте язык и звуковую дорожку" }
            send(SpeechBuffer(until, tailCues, finished = true))
        }
    }

    private fun stamp(ms: Long): String {
        val seconds = ms / US_PER_MS
        val minute = 60L
        return String.format(
            Locale.ROOT, "%02d:%02d:%02d,%03d",
            seconds / minute / minute, seconds / minute % minute, seconds % minute, ms % US_PER_MS,
        )
    }
}
