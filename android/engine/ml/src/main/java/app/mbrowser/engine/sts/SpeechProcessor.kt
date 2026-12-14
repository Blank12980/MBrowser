package app.mbrowser.engine.sts

import android.media.MediaExtractor
import android.media.MediaFormat
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val TRANSCRIPT_OVERLAP_MS = 1500L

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
                check(count > 0) {
                    mlStr(R.string.ml_speech_not_detected, "Speech not detected. Check language and audio track")
                }
                movie.finish()
            }
        }
    }

    suspend fun play(
        source: SpeechMedia,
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
            check(count > 0) {
                mlStr(R.string.ml_speech_not_detected, "Speech not detected. Check language and audio track")
            }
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

    suspend fun exportTranscript(
        source: SpeechMedia.Document,
        title: String,
        subtitlesSrt: File,
        markdownFile: File,
        onProgress: (DubbingProgress) -> Unit,
    ): TranscriptResult = withContext(Dispatchers.IO) {
        val total = probeDurationMs(source)
        var merged = emptyList<TranscriptCue>()
        var detectedLanguage = ""
        SpeechModels(store, options, cloud = null).use { models ->
            val transcriber = models.prepareTranscriber()
            decode(source, overlapMs = TRANSCRIPT_OVERLAP_MS).collect { window ->
                val rawCues = transcriber.transcribeWindow(window, options.source)
                for (cue in rawCues) {
                    if (detectedLanguage.isEmpty() && cue.language.isNotEmpty()) detectedLanguage = cue.language
                    merged = TranscriptDeduplicator.merge(merged, cue)
                }
                onProgress(DubbingProgress(window.startMs + window.durationMs, total, merged.size))
            }
        }
        check(merged.isNotEmpty()) {
            mlStr(R.string.ml_speech_not_detected, "Speech not detected. Check language and audio track")
        }
        subtitlesSrt.writeText(TranscriptFormatter.toSrt(merged))
        markdownFile.writeText(TranscriptFormatter.toMarkdown(title, merged, detectedLanguage))
        TranscriptResult(merged, detectedLanguage)
    }

    suspend fun transcribe(
        source: SpeechMedia,
        fromMs: Long,
        onCue: suspend (TranscriptCue, Long) -> Unit,
    ): TranscriptResult = withContext(Dispatchers.IO) {
        val overlap = if (source is SpeechMedia.LivePcm) 0L else TRANSCRIPT_OVERLAP_MS
        var merged = emptyList<TranscriptCue>()
        var detectedLanguage = ""
        SpeechModels(store, options, cloud = null).use { models ->
            val transcriber = models.prepareTranscriber()
            decode(source, startMs = fromMs, overlapMs = overlap).collect { window ->
                val rawCues = transcriber.transcribeWindow(window, options.source)
                val until = window.startMs + window.durationMs
                for (cue in rawCues) {
                    if (detectedLanguage.isEmpty() && cue.language.isNotEmpty()) detectedLanguage = cue.language
                    val next = TranscriptDeduplicator.merge(merged, cue)
                    if (next.size > merged.size || next.lastOrNull() != merged.lastOrNull()) {
                        next.lastOrNull()?.let { onCue(it, until) }
                    }
                    merged = next
                }
            }
        }
        check(merged.isNotEmpty()) {
            mlStr(R.string.ml_speech_not_detected, "Speech not detected. Check language and audio track")
        }
        TranscriptResult(merged, detectedLanguage)
    }

    private fun probeDurationMs(source: SpeechMedia): Long {
        val extractor = MediaExtractor()
        return try {
            source.bind(extractor)
            val track = extractor.track("audio/")
            val format = track?.let { extractor.getTrackFormat(it) }
            if (format != null && format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION) / US_PER_MS
            } else {
                0L
            }
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { extractor.release() }
        }
    }
}
