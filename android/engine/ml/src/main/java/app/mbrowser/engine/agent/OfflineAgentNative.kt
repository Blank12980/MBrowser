package app.mbrowser.engine.agent

import androidx.annotation.Keep
import kotlinx.coroutines.Job

@Keep
object OfflineAgentNative {
    init { System.loadLibrary("mbrowser_offline_llm") }

    @Keep
    class Cancellation(private val job: Job, private val deadlineNs: Long) {
        fun active(): Boolean = job.isActive && System.nanoTime() < deadlineNs
    }

    @Keep
    fun interface TokenSink {
        fun onToken(piece: ByteArray, generated: Int, ttftMs: Long)
    }

    @Keep
    class StreamRunBridge(
        @JvmField val cancellation: Cancellation,
        @JvmField val tokenSink: TokenSink,
        @JvmField val stats: LongArray,
    )

    external fun open(path: String, threads: Int, cancellation: Cancellation): Long
    external fun openEx(
        path: String,
        intParams: IntArray,
        kvQuantized: Boolean,
        cancellation: Cancellation,
    ): Long
    /**
     * Returns null when cancelled and an empty array when the prompt does not fit the context.
     * [stats] receives prompt tokens, output tokens, prefill, first token and total time in ms.
     */
    external fun complete(handle: Long, prompt: ByteArray, grammar: String, cancellation: Cancellation, stats: LongArray): ByteArray?
    external fun completeStreaming(
        handle: Long,
        prompt: ByteArray,
        grammar: String,
        cancellation: Cancellation,
        tokenSink: TokenSink,
        stats: LongArray,
    ): ByteArray?
    external fun completeStreamingEx(
        handle: Long,
        prompt: ByteArray,
        grammar: String?,
        params: FloatArray,
        bridge: StreamRunBridge,
    ): ByteArray?
    external fun completeText(
        handle: Long,
        prompt: ByteArray,
        maxTokens: Int,
        temperature: Float,
        cancellation: Cancellation,
        stats: LongArray,
    ): ByteArray?
    external fun inspectModel(path: String): String?
    external fun formatChat(handle: Long, roles: Array<String>, contents: Array<String>, addGenerationPrompt: Boolean): String?
    external fun cancel(handle: Long)
    external fun clearMemory(handle: Long)
    external fun close(handle: Long)
}
