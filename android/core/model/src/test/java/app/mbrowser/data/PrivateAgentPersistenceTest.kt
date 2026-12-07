package app.mbrowser.data

import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PRIVATE_AI_PAYLOAD
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.StageTimingDto
import app.mbrowser.rust.withoutPrivatePayload
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateAgentPersistenceTest {
    @Test
    fun privateLogRetainsMetricsWithoutPayload() {
        val log = AiRequestTelemetryDto(
            id = "request", timestampMs = 1, feature = "agent", provider = "provider",
            modelName = "model", role = "llm", status = "error", proxyUsed = "direct",
            promptTextBlocks = listOf("PRIVATE_PROMPT"), reasoningBlock = "PRIVATE_REASONING",
            responsePreview = "PRIVATE_RESPONSE", errorMessage = "PRIVATE_ERROR",
            promptImages = listOf(PromptImageRefDto("PRIVATE_IMAGE", "PRIVATE_BYTES")),
            outputTokens = 42, stageTimings = listOf(StageTimingDto("TTFT", 500)),
        )
        val redacted = listOf(log).withoutPrivatePayload(true).single()
        assertTrue(redacted.redacted)
        assertEquals(listOf(PRIVATE_AI_PAYLOAD), redacted.promptTextBlocks)
        assertEquals(PRIVATE_AI_PAYLOAD, redacted.responsePreview)
        assertEquals(log.outputTokens, redacted.outputTokens)
        assertEquals(log.stageTimings, redacted.stageTimings)
        assertFalse(RustBridge.json.encodeToString(redacted).contains("PRIVATE_"))
        assertEquals(log, listOf(log).withoutPrivatePayload(false).single())
    }

    @Test
    fun privateAttachmentBytesAreNeverSerialized() {
        val attachment = AgentAttachment("photo", "memory:id", 4, isImage = true, memoryBytes = byteArrayOf(1, 2, 3, 4))
        assertFalse(RustBridge.json.encodeToString(attachment).contains("memoryBytes"))
    }
}
