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
        val copy = existing.toMutableList()
        return if (mergeInto(copy, incoming)) copy else existing
    }

    /** Appends or merges [incoming] into [existing] in O(overlap) time; returns true when [existing] changed. */
    fun mergeInto(existing: MutableList<TranscriptCue>, incoming: TranscriptCue): Boolean {
        val trimmed = incoming.text.trim()
        if (trimmed.isEmpty()) return false
        val previous = existing.lastOrNull()
        if (previous == null) {
            existing += incoming.copy(text = trimmed)
            return true
        }
        return mergeWithPreviousInto(existing, previous, incoming.copy(text = trimmed))
    }

    private fun mergeWithPreviousInto(
        existing: MutableList<TranscriptCue>,
        previous: TranscriptCue,
        incoming: TranscriptCue,
    ): Boolean {
        val prevWords = splitWords(previous.text)
        val newWords = splitWords(incoming.text)
        val withinOverlap = incoming.startMs <= previous.endMs + OVERLAP_TOLERANCE_MS
        val overlap = if (withinOverlap && prevWords.isNotEmpty() && newWords.isNotEmpty()) {
            findWordOverlap(prevWords, newWords)
        } else 0
        return when {
            overlap == newWords.size && newWords.isNotEmpty() -> {
                val updated = previous.copy(endMs = maxOf(previous.endMs, incoming.endMs))
                if (updated == previous) false else {
                    existing[existing.lastIndex] = updated
                    true
                }
            }
            overlap > 0 -> {
                val remaining = stripLeadingWords(incoming.text, overlap)
                if (remaining.isBlank()) false else {
                    existing += incoming.copy(text = remaining)
                    true
                }
            }
            withinOverlap && normalizeToken(previous.text) == normalizeToken(incoming.text) -> {
                val updated = previous.copy(endMs = maxOf(previous.endMs, incoming.endMs))
                if (updated == previous) false else {
                    existing[existing.lastIndex] = updated
                    true
                }
            }
            else -> {
                existing += incoming
                true
            }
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
        token.lowercase(Locale.ROOT).replace(Regex("^[\\p{P}]+|[\\p{P}]+$"), "")

    private fun stripLeadingWords(text: String, count: Int): String {
        val matcher = Regex("\\S+")
        var idx = 0
        var seen = 0
        for (match in matcher.findAll(text).filter { normalizeToken(it.value).isNotEmpty() }) {
            seen++
            if (seen == count) {
                idx = match.range.last + 1
                break
            }
        }
        return if (seen < count || idx !in text.indices) "" else text.substring(idx).trimStart()
    }
}

object TranscriptFormatter {
    private val NEWLINE_REGEX = Regex("[\\r\\n]+")

    fun sanitizeSrtText(raw: String): String =
        NEWLINE_REGEX.replace(raw, " ").replace("-->", "->").trim()

    fun sanitizeMarkdownLine(raw: String): String =
        NEWLINE_REGEX.replace(raw, " ").trim()

    fun toSrt(cues: List<TranscriptCue>): String = buildString {
        cues.forEachIndexed { idx, cue ->
            appendLine((idx + 1).toString())
            append(formatSrtTime(cue.startMs)).append(" --> ").appendLine(formatSrtTime(cue.endMs))
            appendLine(sanitizeSrtText(cue.text))
            appendLine()
        }
    }

    fun toMarkdown(title: String, cues: List<TranscriptCue>, detectedLanguage: String): String = buildString {
        val safeTitle = sanitizeMarkdownLine(title.ifBlank { mlStr(R.string.ml_transcript_title, "Audio transcription") })
        append("# ").appendLine(safeTitle)
        if (detectedLanguage.isNotBlank()) {
            appendLine()
            appendLine(mlStr(R.string.ml_transcript_lang, "Language: `%1\$s`", sanitizeMarkdownLine(detectedLanguage)))
        }
        appendLine()
        cues.forEach { cue ->
            append("- **[").append(formatClockTime(cue.startMs)).append("]** ").appendLine(sanitizeMarkdownLine(cue.text))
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
        val hours = totalSeconds / (SECONDS_PER_MINUTE * SECONDS_PER_MINUTE)
        val minutes = (totalSeconds / SECONDS_PER_MINUTE) % SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }
}
