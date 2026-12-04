package app.mbrowser.engine.agent

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SmallTest
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class OfflineAgentDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @SmallTest
    @Test
    fun cpuRuntimeLoadsAndReportsMissingWeights() {
        val job = Job()
        try {
            assertThrows(IllegalStateException::class.java) {
                OfflineAgentNative.open(File(context.cacheDir, "no-offline-model.gguf").absolutePath, 2,
                    OfflineAgentNative.Cancellation(job, Long.MAX_VALUE))
            }
        } finally {
            job.cancel()
        }
    }

    private fun installedWeights(): File {
        val store = TranslationModelStore(context)
        val pack = store.packages.single { it.id == OFFLINE_AGENT_ID }
        val directory = store.installedPath(pack.id)
        assumeTrue("The optional Qwen weights must be installed", directory != null)
        return File(checkNotNull(directory), pack.files.single().name)
    }

    @Test
    fun deadlineStopsTheModelInsideALongPrefill() {
        val weights = installedWeights()
        val job = Job()
        val handle = OfflineAgentNative.open(weights.absolutePath, 4, OfflineAgentNative.Cancellation(job, Long.MAX_VALUE))
        try {
            val page = "Каталог товаров и подробные характеристики. ".repeat(80)
            val prompt = offlinePrompt("Перескажи страницу", "summarize", "", page, emptyList(), compact = false)
            val stats = LongArray(5)
            val started = System.nanoTime()
            val output = OfflineAgentNative.complete(
                handle, prompt.text.encodeToByteArray(), "root ::= \"{\" \"}\"",
                OfflineAgentNative.Cancellation(job, started + 300_000_000L), stats,
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertNull(output)
            assertTrue("Stopped after $elapsedMs ms", elapsedMs < 1_500)
        } finally {
            OfflineAgentNative.close(handle)
            job.cancel()
        }
    }

    @Test
    fun installedQwenAnswersWithTheBrowserContext() = runBlocking {
        val weights = installedWeights()
        val inferences = mutableListOf<OfflineInference>()
        val answer = OfflineAgent().run(
            model = weights,
            goal = "Какой номер заказа указан в тексте страницы? Ответь только номером.",
            mode = "summarize",
            history = "",
            context = { object : OfflineAgentContext {
                override val scope = "fixture"
                override val promptData = "Page text: Номер заказа 314159. Статус заказа: доставляется."
            } },
            execute = { action, _, _ -> error("Expected an answer, got $action") },
            onTool = { _, _, _ -> },
            onPhase = {},
            onInference = { synchronized(inferences) { inferences += it } },
        )
        assertTrue(answer, "314159" in answer)
        val inference = synchronized(inferences) { inferences.single() }
        assertNull(inference.error)
        assertEquals(OfflineAction.DONE, inference.command?.validated())
        assertTrue(inference.toString(), inference.promptTokens > 100 && inference.outputTokens > 0)
        assertTrue(inference.toString(), inference.loadMs > 0 && inference.ttftMs >= inference.prefillMs &&
            inference.inferenceMs >= inference.ttftMs)
    }
}
