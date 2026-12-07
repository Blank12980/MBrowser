package app.mbrowser.engine.book

import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentSection
import java.security.MessageDigest
import java.util.Locale

data class TtsChunkPlan(
    val sectionIndex: Int,
    val chunkIndex: Int,
    val startParagraphIndex: Int,
    val endParagraphIndex: Int,
    val text: String,
    val previousContext: String,
    val textHash: String,
)

/**
 * Splits book chapters into natural, prosody-friendly TTS chunks.
 * Preserves dialogue turns, avoids splitting Russian/English abbreviations and initials,
 * balances orphan tail chunks, and carries trailing context into the next chunk.
 */
object BookTtsChunker {
    private val abbreviations = setOf(
        "т.е", "т.д", "т.п", "др", "г", "гг", "в", "вв", "ул", "д", "кв", "стр", "рис", "табл",
        "гл", "см", "ср", "проф", "акад", "им", "руб", "коп", "тыс", "млн", "млрд", "ок", "прим", "напр",
        "mr", "mrs", "ms", "dr", "prof", "st", "jr", "sr", "vs", "etc", "e.g", "i.e", "fig", "no", "vol",
    )

    private val closingPunctuation = setOf('"', '\'', '»', '”', '’', ')', ']', '}')
    private val dialoguePrefixes = listOf("—", "–", "- ", "«", "\"")

    private const val MAX_INLINE_TITLE_LEN = 80
    private const val TRAILING_CONTEXT_CHARS = 160
    private const val DIALOGUE_TARGET_SLACK_CHARS = 40
    private const val SHA_SHORT_BYTES = 8
    private const val MAX_INITIAL_TOKEN_PART_LEN = 2

    fun chunkSection(
        section: DocumentSection,
        sectionIndex: Int,
        minChars: Int = 250,
        maxChars: Int = 600,
    ): List<TtsChunkPlan> {
        val safeMin = minChars.coerceIn(100, 1_500)
        val safeMax = maxChars.coerceIn(safeMin + 50, 2_500)
        val targetChars = ((safeMin + safeMax) * 0.72).toInt().coerceIn(safeMin, safeMax)
        val hardMaxChars = (safeMax * 1.45).toInt().coerceAtLeast(safeMax + 150)

        val speakableParas = extractSpeakableParagraphs(section)
        val rawTitle = section.title.trim()

        if (speakableParas.isEmpty()) {
            if (rawTitle.isBlank()) return emptyList()
            return listOf(
                TtsChunkPlan(
                    sectionIndex = sectionIndex,
                    chunkIndex = 0,
                    startParagraphIndex = 0,
                    endParagraphIndex = 0,
                    text = rawTitle,
                    previousContext = "",
                    textHash = sha256Short(rawTitle),
                )
            )
        }

        val items = buildChunkInputItems(rawTitle, speakableParas)
        val rawChunks = groupItemsIntoRawChunks(items, safeMin, targetChars, safeMax, hardMaxChars)
        val plans = mutableListOf<TtsChunkPlan>()
        var prevContext = ""
        rawChunks.forEachIndexed { idx, (startP, endP, text) ->
            plans.add(
                TtsChunkPlan(
                    sectionIndex = sectionIndex,
                    chunkIndex = idx,
                    startParagraphIndex = startP,
                    endParagraphIndex = endP,
                    text = text,
                    previousContext = prevContext,
                    textHash = sha256Short(text),
                )
            )
            prevContext = extractTrailingContext(text, TRAILING_CONTEXT_CHARS)
        }
        return plans
    }

    private fun buildChunkInputItems(
        rawTitle: String,
        speakableParas: List<Pair<Int, String>>,
    ): List<Pair<Int, String>> {
        if (rawTitle.isBlank()) return speakableParas
        val items = mutableListOf<Pair<Int, String>>()
        val firstIdx = speakableParas[0].first
        val firstText = speakableParas[0].second
        if (rawTitle.length <= MAX_INLINE_TITLE_LEN) {
            val endsWithPunctuation = rawTitle.endsWith(".") || rawTitle.endsWith("!") || rawTitle.endsWith("?")
            val joined = if (endsWithPunctuation) "$rawTitle\n\n$firstText" else "$rawTitle.\n\n$firstText"
            items.add(firstIdx to joined)
            for (i in 1 until speakableParas.size) items.add(speakableParas[i])
        } else {
            items.add(0 to rawTitle)
            items.addAll(speakableParas)
        }
        return items
    }

    private fun groupItemsIntoRawChunks(
        items: List<Pair<Int, String>>,
        safeMin: Int,
        targetChars: Int,
        safeMax: Int,
        hardMaxChars: Int,
    ): List<Triple<Int, Int, String>> {
        val rawChunks = mutableListOf<Triple<Int, Int, String>>()
        val buf = StringBuilder()
        var bufStartPara = items[0].first
        var bufEndPara = items[0].first
        var prevWasDialogue = false

        fun flushBuf() {
            val txt = buf.toString().trim()
            if (txt.isNotEmpty()) rawChunks.add(Triple(bufStartPara, bufEndPara, txt))
            buf.clear()
        }

        for ((paraIdx, paraText) in items) {
            val isDialogue = isDialogueLine(paraText)
            if (paraText.length > safeMax) {
                if (buf.isNotEmpty()) flushBuf()
                splitLongParagraph(paraText, safeMin, targetChars, safeMax, hardMaxChars).forEach { piece ->
                    rawChunks.add(Triple(paraIdx, paraIdx, piece))
                }
                prevWasDialogue = false
            } else if (buf.isEmpty()) {
                bufStartPara = paraIdx
                bufEndPara = paraIdx
                buf.append(paraText)
                prevWasDialogue = isDialogue
            } else {
                val projected = buf.length + 2 + paraText.length
                val keepDialogueTogether = isDialogue && prevWasDialogue && projected <= safeMax
                val fitsTarget = projected <= targetChars || (buf.length < safeMin && projected <= safeMax)
                if (fitsTarget || keepDialogueTogether) {
                    buf.append("\n\n").append(paraText)
                    bufEndPara = paraIdx
                } else {
                    flushBuf()
                    bufStartPara = paraIdx
                    bufEndPara = paraIdx
                    buf.append(paraText)
                }
                prevWasDialogue = isDialogue
            }
        }
        if (buf.isNotEmpty()) flushBuf()
        return rawChunks
    }

    fun findChunkForParagraph(chunks: List<TtsChunkPlan>, paragraphIndex: Int): Int {
        if (chunks.isEmpty()) return 0
        val exact = chunks.indexOfFirst { paragraphIndex in it.startParagraphIndex..it.endParagraphIndex }
        if (exact >= 0) return exact
        val next = chunks.indexOfFirst { it.startParagraphIndex >= paragraphIndex }
        return if (next >= 0) next else chunks.lastIndex
    }

    private fun extractSpeakableParagraphs(section: DocumentSection): List<Pair<Int, String>> {
        if (section.paragraphs.isNotEmpty()) {
            return section.paragraphs.mapIndexedNotNull { idx, p: BookParagraph ->
                if (p.kind == BookParagraphKind.IMAGE || p.kind == BookParagraphKind.EMPTY_LINE) {
                    null
                } else {
                    val t = p.text.trim()
                    if (t.isNotEmpty()) idx to t else null
                }
            }
        }
        return section.text
            .split(Regex("""\n\s*\n"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapIndexed { idx, t -> idx to t }
    }

    private fun isDialogueLine(text: String): Boolean {
        val t = text.trimStart()
        return dialoguePrefixes.any { t.startsWith(it) }
    }

    fun splitSentences(text: String): List<String> {
        val normalized = text.replace(Regex("""[ \t\r\n]+"""), " ").trim()
        if (normalized.isEmpty()) return emptyList()
        val sentences = mutableListOf<String>()
        var start = 0
        var i = 0
        val n = normalized.length
        while (i < n) {
            val end = sentenceBoundaryEndOrNegative(normalized, i, n)
            if (end >= 0) {
                val piece = normalized.substring(start, end).trim()
                if (piece.isNotEmpty()) sentences.add(piece)
                var nextStart = end
                while (nextStart < n && normalized[nextStart].isWhitespace()) nextStart++
                start = nextStart
                i = nextStart
            } else {
                i = advanceAfterTerminatorOrNext(normalized, i, n)
            }
        }
        if (start < n) {
            val tail = normalized.substring(start).trim()
            if (tail.isNotEmpty()) sentences.add(tail)
        }
        return sentences
    }

    private fun advanceAfterTerminatorOrNext(text: String, index: Int, length: Int): Int {
        if (!isSentenceTerminator(text[index])) return index + 1
        var end = index + 1
        while (end < length && isSentenceTerminator(text[end])) end++
        while (end < length && text[end] in closingPunctuation) end++
        val isBoundary = isSentenceBoundary(text, index, end, length)
        val isAbbrev = isBoundary && end < length && text[index] == '.' && isAbbreviationOrInitial(text, index)
        return if (isAbbrev) end else index + 1
    }

    private fun sentenceBoundaryEndOrNegative(text: String, index: Int, length: Int): Int {
        if (!isSentenceTerminator(text[index])) return -1
        var end = index + 1
        while (end < length && isSentenceTerminator(text[end])) end++
        while (end < length && text[end] in closingPunctuation) end++
        val isBoundary = isSentenceBoundary(text, index, end, length)
        val isAbbrev = isBoundary && end < length && text[index] == '.' && isAbbreviationOrInitial(text, index)
        return if (isBoundary && !isAbbrev) end else -1
    }

    private fun isSentenceTerminator(ch: Char): Boolean =
        ch == '.' || ch == '!' || ch == '?' || ch == '…'

    private fun isSentenceBoundary(text: String, dotIndex: Int, end: Int, length: Int): Boolean {
        val isDecimal = text[dotIndex] == '.' &&
            dotIndex > 0 && text[dotIndex - 1].isDigit() &&
            end < length && text[end].isDigit()
        val endsAtSeparator = end == length || text[end].isWhitespace()
        return !isDecimal && endsAtSeparator
    }

    private fun isAbbreviationOrInitial(text: String, dotIndex: Int): Boolean {
        // Extract preceding token including dots (e.g. "т.е", "e.g", "А", "Mr")
        var k = dotIndex - 1
        while (k >= 0 && (text[k].isLetterOrDigit() || text[k] == '.')) k--
        val token = text.substring(k + 1, dotIndex).lowercase(Locale.ROOT)
        return token.isNotEmpty() && (
            (token.length == 1 && token[0].isLetter()) ||
                token in abbreviations ||
                ('.' in token && token.split('.').all { it.length <= MAX_INITIAL_TOKEN_PART_LEN })
            )
    }

    private fun splitLongParagraph(
        text: String,
        minChars: Int,
        targetChars: Int,
        maxChars: Int,
        hardMaxChars: Int,
    ): List<String> {
        val rawSentences = splitSentences(text).flatMap { sentence ->
            if (sentence.length <= hardMaxChars) listOf(sentence)
            else splitOversizedSentence(sentence, targetChars, hardMaxChars)
        }
        if (rawSentences.isEmpty()) return listOf(text)

        val grouped = mutableListOf<MutableList<String>>()
        var cur = mutableListOf<String>()
        var curLen = 0

        for (sentence in rawSentences) {
            val addLen = if (cur.isEmpty()) sentence.length else 1 + sentence.length
            if (cur.isNotEmpty() && curLen + addLen > maxChars) {
                grouped.add(cur)
                cur = mutableListOf(sentence)
                curLen = sentence.length
            } else if (cur.isNotEmpty() && curLen >= targetChars && curLen + addLen > targetChars + DIALOGUE_TARGET_SLACK_CHARS) {
                grouped.add(cur)
                cur = mutableListOf(sentence)
                curLen = sentence.length
            } else {
                cur.add(sentence)
                curLen += addLen
            }
        }
        if (cur.isNotEmpty()) grouped.add(cur)

        // Balance orphan trailing chunk if possible without exceeding hardMaxChars
        if (grouped.size >= 2) {
            val last = grouped.last()
            val prev = grouped[grouped.lastIndex - 1]
            val lastLen = last.sumOf { it.length } + (last.size - 1).coerceAtLeast(0)
            if (lastLen < minChars / 2 && prev.size >= 2) {
                val moved = prev.removeAt(prev.lastIndex)
                last.add(0, moved)
                val newLastLen = last.sumOf { it.length } + (last.size - 1).coerceAtLeast(0)
                if (newLastLen > hardMaxChars) {
                    // Revert if it would overshoot hard max
                    last.removeAt(0)
                    prev.add(moved)
                }
            }
        }

        return grouped.map { it.joinToString(" ") }
    }

    private fun splitOversizedSentence(sentence: String, targetChars: Int, hardMaxChars: Int): List<String> {
        val parts = mutableListOf<String>()
        var remaining = sentence.trim()
        while (remaining.length > hardMaxChars) {
            val windowEnd = minOf(remaining.length, hardMaxChars)
            val splitAt = findClauseSplit(remaining, targetChars, windowEnd)
            val head = remaining.substring(0, splitAt).trim()
            if (head.isNotEmpty()) parts.add(head)
            remaining = remaining.substring(splitAt).trim()
        }
        if (remaining.isNotEmpty()) parts.add(remaining)
        return parts
    }

    private fun findClauseSplit(text: String, target: Int, limit: Int): Int {
        val minBound = (target * 0.45).toInt().coerceAtLeast(20)
        // Prefer clause delimiters near target
        val delimiters = listOf(" — ", "; ", ": ", ", ")
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        for (delim in delimiters) {
            var idx = text.indexOf(delim, minBound)
            while (idx in minBound until limit) {
                val splitEnd = idx + delim.length
                val dist = kotlin.math.abs(splitEnd - target)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = splitEnd
                }
                idx = text.indexOf(delim, idx + 1)
            }
            if (bestIdx > 0) return bestIdx
        }
        // Fallback to whitespace
        val spaceBackward = text.lastIndexOf(' ', limit - 1)
        return if (spaceBackward > minBound) spaceBackward + 1 else limit
    }

    private fun extractTrailingContext(text: String, maxLen: Int): String {
        val sentences = splitSentences(text)
        if (sentences.isEmpty()) return text.takeLast(maxLen)
        val sb = StringBuilder()
        for (i in sentences.lastIndex downTo 0) {
            val s = sentences[i]
            if (sb.isEmpty()) {
                sb.append(s)
            } else if (sb.length + 1 + s.length <= maxLen) {
                sb.insert(0, "$s ")
            } else {
                break
            }
        }
        val result = sb.toString().trim()
        return if (result.length > maxLen) result.takeLast(maxLen) else result
    }

    fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.take(SHA_SHORT_BYTES).joinToString("") { "%02x".format(it) }
    }
}
