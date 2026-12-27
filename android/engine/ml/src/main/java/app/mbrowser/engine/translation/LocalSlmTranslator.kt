package app.mbrowser.engine.translation

import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.agent.OfflineAgentNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val NUMBERED_LINE_REGEX = Regex("""^\[(\d+)]\s*(.+)$""")
private const val CONTEXT_TAIL_LIMIT = 3
private const val DEFAULT_MAX_WINDOW_PROMPT_BYTES = 6_144
private const val HY_MT2_DEADLINE_NS = 120_000_000_000L
private const val SINGLE_MAX_TOKENS = 256
private const val BATCH_MAX_TOKENS = 1024
private const val SLM_TEMPERATURE = 0.3f
private const val STATS_SLOTS = 5
private const val MAX_GLOSSARY_TERMS = 20

private val LANG_DISPLAY_NAMES = mapOf(
    "ru" to "Russian",
    "en" to "English",
    "ja" to "Japanese",
    "ko" to "Korean",
    "zh" to "Chinese",
    "fr" to "French",
    "de" to "German",
    "es" to "Spanish",
    "it" to "Italian",
)

/** Parses `[0] translated line` responses returned by Hy-MT2 sliding windows. */
fun parseNumberedSlmOutput(raw: String, expectedCount: Int): Map<Int, String> {
    val parsed = LinkedHashMap<Int, String>(expectedCount)
    for (line in raw.lineSequence()) {
        val match = NUMBERED_LINE_REGEX.matchEntire(line.trim())
        val idx = match?.groupValues?.get(1)?.toIntOrNull()
        val text = match?.groupValues?.get(2)?.trim().orEmpty()
        if (idx != null && idx in 0 until expectedCount && text.isNotEmpty()) {
            parsed[idx] = text
        }
    }
    return parsed
}

data class SlmPolishResult(
    val texts: List<String>,
    val unpolishedIndices: Set<Int>,
)

/** Local GGUF translator (Hy-MT2-1.8B) backed by on-device llama.cpp JNI. */
object LocalSlmTranslator {
    suspend fun translateWithHyMt2(
        blocks: List<TranslationBlock>,
        targetLanguage: String,
        modelFile: File,
        glossary: Map<String, String> = emptyMap(),
        windowSize: Int = 14,
        incognito: Boolean = false,
        maxWindowPromptBytes: Int = DEFAULT_MAX_WINDOW_PROMPT_BYTES,
        onUnpolishedIndices: (Set<Int>) -> Unit = {},
    ): List<String> {
        val result = polishWithHyMt2(
            blocks = blocks,
            targetLanguage = targetLanguage,
            modelFile = modelFile,
            glossary = glossary,
            windowSize = windowSize,
            incognito = incognito,
            maxWindowPromptBytes = maxWindowPromptBytes,
        )
        if (result.unpolishedIndices.isNotEmpty()) onUnpolishedIndices(result.unpolishedIndices)
        return result.texts
    }

    suspend fun polishWithHyMt2(
        blocks: List<TranslationBlock>,
        targetLanguage: String,
        modelFile: File,
        glossary: Map<String, String> = emptyMap(),
        windowSize: Int = 14,
        incognito: Boolean = false,
        maxWindowPromptBytes: Int = DEFAULT_MAX_WINDOW_PROMPT_BYTES,
    ): SlmPolishResult = withContext(Dispatchers.IO) {
        if (blocks.isEmpty()) return@withContext SlmPolishResult(emptyList(), emptySet())
        val job = checkNotNull(currentCoroutineContext()[Job])
        val deadline = System.nanoTime() + HY_MT2_DEADLINE_NS
        val cancel = OfflineAgentNative.Cancellation(job, deadline)
        val tName = LANG_DISPLAY_NAMES[targetLanguage.substringBefore('-').lowercase(Locale.ROOT)] ?: targetLanguage
        val results = Array(blocks.size) { blocks[it].text }
        val unpolished = LinkedHashSet<Int>()
        val glossaryHeader = buildGlossaryHeader(glossary)
        val safeBudget = maxWindowPromptBytes.coerceAtLeast(SINGLE_MAX_TOKENS)
        val safeWin = windowSize.coerceAtLeast(1)

        try {
            OfflineMlRuntimePool.withLocalSlm(modelFile, cancel) { handle ->
                val prevTail = ArrayDeque<String>(CONTEXT_TAIL_LIMIT + 1)
                var start = 0
                while (start < blocks.size) {
                    currentCoroutineContext().ensureActive()
                    val end = computeBudgetedWindowEnd(blocks, start, safeWin, safeBudget, glossaryHeader)
                    val win = blocks.subList(start, end)
                    val (translated, missed) = translateWindow(handle, win, tName, glossaryHeader, prevTail, cancel)
                    for (i in win.indices) {
                        val value = translated[i]
                        results[start + i] = value
                        if (i in missed) unpolished += start + i
                        if (prevTail.size >= CONTEXT_TAIL_LIMIT) prevTail.removeFirst()
                        prevTail.addLast(value)
                    }
                    start = end
                }
            }
        } finally {
            if (incognito) {
                withContext(NonCancellable) {
                    OfflineMlRuntimePool.clearLocalSlm()
                }
            }
        }
        SlmPolishResult(results.toList(), unpolished)
    }

    private fun computeBudgetedWindowEnd(
        blocks: List<TranslationBlock>,
        start: Int,
        maxCount: Int,
        maxPromptBytes: Int,
        glossaryHeader: String,
    ): Int {
        var usedBytes = glossaryHeader.toByteArray(Charsets.UTF_8).size
        val upper = minOf(blocks.size, start + maxCount)
        var end = start
        while (end < upper) {
            val lineBytes = blocks[end].text.toByteArray(Charsets.UTF_8).size + 16
            if (end > start && usedBytes + lineBytes > maxPromptBytes) break
            usedBytes += lineBytes
            end++
        }
        return end.coerceAtLeast(start + 1)
    }

    private fun buildGlossaryHeader(glossary: Map<String, String>): String {
        if (glossary.isEmpty()) return ""
        val items = glossary.entries.take(MAX_GLOSSARY_TERMS).joinToString(", ") {
            val k = AgentSecretRedactor.neutralizeModelControlTokens(it.key)
            val v = AgentSecretRedactor.neutralizeModelControlTokens(it.value)
            "$k=$v"
        }
        return "Reference terminology: $items" + System.lineSeparator()
    }

    private fun translateWindow(
        handle: Long,
        win: List<TranslationBlock>,
        tName: String,
        glossaryHeader: String,
        prevTail: ArrayDeque<String>,
        cancel: OfflineAgentNative.Cancellation,
    ): Pair<List<String>, Set<Int>> {
        val ctxHeader = if (prevTail.isNotEmpty()) {
            buildString {
                appendLine("Previous context:")
                prevTail.forEach { appendLine("- ${AgentSecretRedactor.neutralizeModelControlTokens(it)}") }
                appendLine()
            }
        } else ""
        val chatPrompt = buildString {
            appendLine("<|im_start|>user")
            append(buildPrompt(win, tName, glossaryHeader, ctxHeader))
            appendLine("<|im_end|>")
            appendLine("<|im_start|>assistant")
        }
        val rawBytes = OfflineAgentNative.completeText(
            handle = handle,
            prompt = chatPrompt.toByteArray(Charsets.UTF_8),
            maxTokens = if (win.size == 1) SINGLE_MAX_TOKENS else BATCH_MAX_TOKENS,
            temperature = SLM_TEMPERATURE,
            cancellation = cancel,
            stats = LongArray(STATS_SLOTS),
        )
        val rawText = rawBytes?.toString(Charsets.UTF_8).orEmpty().trim()
        if (rawText.isEmpty()) return win.map { it.text } to win.indices.toSet()
        if (win.size == 1) {
            val cleaned = rawText.removePrefix("[0]").trim()
            return if (cleaned.isEmpty()) listOf(win[0].text) to setOf(0) else listOf(cleaned) to emptySet()
        }
        val parsed = parseNumberedSlmOutput(rawText, win.size)
        val missed = LinkedHashSet<Int>()
        val mapped = win.indices.map { i ->
            val hit = parsed[i]
            if (hit == null) {
                missed += i
                win[i].text
            } else {
                hit
            }
        }
        return mapped to missed
    }

    private fun buildPrompt(
        win: List<TranslationBlock>,
        targetName: String,
        glossaryHeader: String,
        ctxHeader: String,
    ): String {
        if (win.size == 1) {
            val safeText = AgentSecretRedactor.neutralizeModelControlTokens(win[0].text.trim())
            return "${glossaryHeader}${ctxHeader}Translate the following text into $targetName. " +
                "Output ONLY the translated result without commentary:\n\n$safeText"
        }
        val numbered = win.mapIndexed { idx, b ->
            "[$idx] ${AgentSecretRedactor.neutralizeModelControlTokens(b.text.trim())}"
        }.joinToString("\n")
        return "${glossaryHeader}${ctxHeader}Translate the following numbered lines into $targetName. " +
            "Keep every [n] prefix exact and output ONLY translated lines:\n\n$numbered"
    }
}
