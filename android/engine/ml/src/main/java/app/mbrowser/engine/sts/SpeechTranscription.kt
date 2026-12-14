package app.mbrowser.engine.sts

import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import java.util.Locale

private const val OVERLAP_TOLERANCE_MS = 400L
private const val MILLIS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L

data class TranscriptCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val language: String = "",
)

data class TranscriptResult(
    val cues: List<TranscriptCue>,
    val detectedLanguage: String = "",
)

/**
 * Deduplicates speech segments recognized across overlapping 1.5s decode windows so boundary words
 * are captured cleanly without repeating phrases in SRT/Markdown outputs.
 */
object TranscriptDeduplicator {
    fun merge(existing: List<TranscriptCue>, incoming: TranscriptCue): List<TranscriptCue> {
        val trimmed = incoming.text.trim()
        val previous = existing.lastOrNull()
        val result: List<TranscriptCue> = when {
            trimmed.isEmpty() -> existing
            previous == null -> existing + incoming.copy(text = trimmed)
            else -> mergeWithPrevious(existing, previous, incoming.copy(text = trimmed))
        }
        return result
    }

    private fun mergeWithPrevious(
        existing: List<TranscriptCue>,
        previous: TranscriptCue,
        incoming: TranscriptCue,
    ): List<TranscriptCue> {
        val prevWords = splitWords(previous.text)
        val newWords = splitWords(incoming.text)
        val overlap = if (incoming.startMs <= previous.endMs + OVERLAP_TOLERANCE_MS && prevWords.isNotEmpty() && newWords.isNotEmpty()) {
            findWordOverlap(prevWords, newWords)
        } else 0
        return when {
            overlap == newWords.size && newWords.isNotEmpty() ->
                existing.dropLast(1) + previous.copy(endMs = maxOf(previous.endMs, incoming.endMs))
            overlap > 0 -> {
                val remaining = stripLeadingWords(incoming.text, overlap)
                if (remaining.isBlank()) existing else existing + incoming.copy(text = remaining)
            }
            incoming.startMs <= previous.endMs + OVERLAP_TOLERANCE_MS &&
                normalizeToken(previous.text) == normalizeToken(incoming.text) ->
                existing.dropLast(1) + previous.copy(endMs = maxOf(previous.endMs, incoming.endMs))
            else -> existing + incoming
        }
    }

    private fun findWordOverlap(prev: List<String>, next: List<String>): Int {
        val maxCheck = minOf(prev.size, next.size)
        for (len in maxCheck downTo 1) {
            var allMatch = true
            for (i in 0 until len) {
                if (prev[prev.size - len + i] != next[i]) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return len
        }
        return 0
    }

    private fun splitWords(text: String): List<String> =
        text.split(Regex("\\s+")).map(::normalizeToken).filter { it.isNotEmpty() }

    private fun normalizeToken(token: String): String =
        token.lowercase(Locale.ROOT).replace(Regex("^[\\p{Punct}]+|[\\p{Punct}]+$"), "")

    private fun stripLeadingWords(text: String, count: Int): String {
        val matcher = Regex("\\S+")
        var idx = 0
        var seen = 0
        for (match in matcher.findAll(text)) {
            seen++
            if (seen == count) {
                idx = match.range.last + 1
                break
            }
        }
        return if (idx in text.indices) text.substring(idx).trimStart() else ""
    }
}

object TranscriptFormatter {
    fun toSrt(cues: List<TranscriptCue>): String = buildString {
        cues.forEachIndexed { idx, cue ->
            appendLine((idx + 1).toString())
            append(formatSrtTime(cue.startMs)).append(" --> ").appendLine(formatSrtTime(cue.endMs))
            appendLine(cue.text)
            appendLine()
        }
    }

    fun toMarkdown(title: String, cues: List<TranscriptCue>, detectedLanguage: String): String = buildString {
        val safeTitle = title.ifBlank { mlStr(R.string.ml_transcript_title, "Audio transcription") }
        append("# ").appendLine(safeTitle)
        if (detectedLanguage.isNotBlank()) {
            appendLine()
            appendLine(mlStr(R.string.ml_transcript_lang, "Language: `%1\$s`", detectedLanguage))
        }
        appendLine()
        cues.forEach { cue ->
            append("- **[").append(formatClockTime(cue.startMs)).append("]** ").appendLine(cue.text)
        }
    }

    fun formatSrtTime(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / MILLIS_PER_SECOND
        val hours = totalSeconds / (SECONDS_PER_MINUTE * SECONDS_PER_MINUTE)
        val minutes = (totalSeconds / SECONDS_PER_MINUTE) % SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", hours, minutes, seconds, safeMs % MILLIS_PER_SECOND)
    }

    fun formatClockTime(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / MILLIS_PER_SECOND
        val minutes = totalSeconds / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}
