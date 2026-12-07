package app.mbrowser.rust

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AiLogImageBudgetTest {
    private fun log(id: String, promptImage: Int = 0, responseImage: Int = 0) = AiRequestTelemetryDto(
        id = id,
        timestampMs = 0,
        feature = "translate",
        provider = "p",
        modelName = "m",
        role = "vision",
        status = "ok",
        proxyUsed = "none",
        promptTextBlocks = listOf("текст запроса $id"),
        promptImages = if (promptImage > 0) listOf(PromptImageRefDto("prompt-$id", "a".repeat(promptImage), 1.5)) else emptyList(),
        responseImages = if (responseImage > 0) listOf(PromptImageRefDto("response-$id", "b".repeat(responseImage), 2.5)) else emptyList(),
    )

    @Test
    fun logsWithinTheBudgetAreReturnedUntouched() {
        val logs = listOf(log("new", promptImage = 40), log("old", promptImage = 50))
        assertSame(logs, logs.withinImageBudget(budgetChars = 100))
    }

    @Test
    fun newestLogsKeepImagesAndOlderOnesLoseOnlyThePayload() {
        val logs = listOf(
            log("newest", promptImage = 60, responseImage = 30),
            log("middle", promptImage = 50),
            log("oldest", responseImage = 20),
        )
        val trimmed = logs.withinImageBudget(budgetChars = 100)

        assertEquals(60, trimmed[0].promptImages.single().dataUrl.length)
        assertEquals(30, trimmed[0].responseImages.single().dataUrl.length)
        // 90 из 100 символов уже занято, 50 больше не помещается, 20 тоже.
        assertEquals("", trimmed[1].promptImages.single().dataUrl)
        assertEquals("", trimmed[2].responseImages.single().dataUrl)
    }

    @Test
    fun trimmedImagesKeepTheirLabelSizeAndTheRestOfTheLog() {
        val logs = listOf(log("a", promptImage = 90), log("b", promptImage = 90))
        val trimmed = logs.withinImageBudget(budgetChars = 100)

        val image = trimmed[1].promptImages.single()
        assertEquals("prompt-b", image.label)
        assertEquals(1.5, image.compressedKb, 0.0)
        assertEquals(listOf("текст запроса b"), trimmed[1].promptTextBlocks)
        assertEquals("b", trimmed[1].id)
    }

    @Test
    fun anOversizedNewestImageDoesNotBlockSmallerOlderOnes() {
        val logs = listOf(log("huge", promptImage = 500), log("small", promptImage = 10))
        val trimmed = logs.withinImageBudget(budgetChars = 100)
        assertEquals("", trimmed[0].promptImages.single().dataUrl)
        assertEquals(10, trimmed[1].promptImages.single().dataUrl.length)
    }

    @Test
    fun emptyAndImagelessLogsAreHandled() {
        assertEquals(emptyList<AiRequestTelemetryDto>(), emptyList<AiRequestTelemetryDto>().withinImageBudget(10))
        val logs = listOf(log("text-only"))
        assertSame(logs, logs.withinImageBudget(10))
    }
}
