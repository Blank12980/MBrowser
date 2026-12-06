package app.mbrowser.engine.translation

import app.mbrowser.engine.agent.OfflineAgentNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val NUMBERED_LINE_REGEX = Regex("""^\[(\d+)]\s*(.+)$""")
private const val CONTEXT_TAIL_LIMIT = 3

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
internal fun parseNumberedSlmOutput(raw: String, expectedCount: Int): Map<Int, String> {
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

/** Local GGUF translator (Hy-MT2-1.8B) backed by on-device llama.cpp JNI. */
internal object LocalSlmTranslator {
    suspend fun translateWithHyMt2(
        blocks: List<TranslationBlock>,
        targetLanguage: String,
        modelFile: File,
        glossary: Map<String, String> = emptyMap(),
        windowSize: Int = 14,
    ): List<String> = withContext(Dispatchers.Default) {
        if (blocks.isEmpty()) return@withContext emptyList()
        val job = checkNotNull(currentCoroutineContext()[Job])
        val deadline = System.nanoTime() + 120_000_000_000L
        val cancel = OfflineAgentNative.Cancellation(job, deadline)
        val tName = LANG_DISPLAY_NAMES[targetLanguage.substringBefore('-').lowercase(Locale.ROOT)] ?: targetLanguage
        val results = Array(blocks.size) { blocks[it].text }
        val glossaryHeader = if (glossary.isNotEmpty()) {
            val items = glossary.entries.take(20).joinToString(", ") { "${it.key}=${it.value}" }
            "Reference terminology: $items" + System.lineSeparator()
        } else ""

        OfflineMlRuntimePool.withLocalSlm(modelFile, cancel) { handle ->
            val prevTail = ArrayDeque<String>(CONTEXT_TAIL_LIMIT + 1)
            val safeWin = windowSize.coerceAtLeast(1)
            for (start in blocks.indices step safeWin) {
                currentCoroutineContext().ensureActive()
                val end = minOf(blocks.size, start + safeWin)
                val win = blocks.subList(start, end)
                val ctxHeader = if (prevTail.isNotEmpty()) {
                    buildString {
                        appendLine("Previous context:")
                        prevTail.forEach { appendLine("- $it") }
                        appendLine()
                    }
                } else ""
                val promptBody = buildPrompt(win, tName, glossaryHeader, ctxHeader)
                val chatPrompt = buildString {
                    appendLine("<|im_start|>user")
                    append(promptBody)
                    appendLine("<|im_end|>")
                    appendLine("<|im_start|>assistant")
                }
                val stats = LongArray(5)
                val rawBytes = OfflineAgentNative.completeText(
                    handle = handle,
                    prompt = chatPrompt.toByteArray(Charsets.UTF_8),
                    maxTokens = if (win.size == 1) 256 else 1024,
                    temperature = 0.3f,
                    cancellation = cancel,
                    stats = stats,
                )
                val rawText = rawBytes?.toString(Charsets.UTF_8).orEmpty().trim()
                if (rawText.isNotEmpty()) {
                    if (win.size == 1) {
                        results[start] = rawText.removePrefix("[0]").trim().ifEmpty { win[0].text }
                    } else {
                        val parsed = parseNumberedSlmOutput(rawText, win.size)
                        for (i in win.indices) {
                            results[start + i] = parsed[i] ?: win[i].text
                        }
                    }
                }
                for (idx in start until end) {
                    if (prevTail.size >= CONTEXT_TAIL_LIMIT) prevTail.removeFirst()
                    prevTail.addLast(results[idx])
                }
            }
        }
        results.toList()
    }

    private fun buildPrompt(
        win: List<TranslationBlock>,
        targetName: String,
        glossaryHeader: String,
        ctxHeader: String,
    ): String {
        if (win.size == 1) {
            return "${glossaryHeader}${ctxHeader}Translate the following text into $targetName. " +
                "Output ONLY the translated result without commentary:\n\n${win[0].text.trim()}"
        }
        val numbered = win.mapIndexed { idx, b -> "[$idx] ${b.text.trim()}" }.joinToString("\n")
        return "${glossaryHeader}${ctxHeader}Translate the following numbered lines into $targetName. " +
            "Keep every [n] prefix exact and output ONLY translated lines:\n\n$numbered"
    }
}
