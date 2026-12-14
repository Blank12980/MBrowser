package app.mbrowser.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLlmAndRoutingModelsTest {

    @Test
    fun localLlmRoutingHelpersAndSerializationRoundTripWork() {
        assertEquals(OFFLINE_AGENT_MODEL_ID, LocalLlmEntry.toLocalRoutingId(OFFLINE_AGENT_MODEL_ID))
        assertEquals("local:qwen3-1.7b", LocalLlmEntry.toLocalRoutingId("qwen3-1.7b"))
        assertEquals("local:qwen3-1.7b", LocalLlmEntry.toLocalRoutingId("local:qwen3-1.7b"))

        assertEquals("qwen3-1.7b", LocalLlmEntry.stripRoutingPrefix("local:qwen3-1.7b"))
        assertEquals(OFFLINE_AGENT_MODEL_ID, LocalLlmEntry.stripRoutingPrefix(OFFLINE_AGENT_MODEL_ID))

        assertTrue(LocalLlmEntry.isLocalRoutingId(OFFLINE_AGENT_MODEL_ID))
        assertTrue(LocalLlmEntry.isLocalRoutingId("local:custom-123"))
        assertFalse(LocalLlmEntry.isLocalRoutingId("openrouter:gpt-5"))
        assertFalse(LocalLlmEntry.isLocalRoutingId(null))
        assertFalse(LocalLlmEntry.isLocalRoutingId("  "))

        val entry = LocalLlmEntry(
            id = "custom-1",
            displayName = "Custom Qwen",
            fileName = "qwen.gguf",
            localPath = "/data/user/0/app.mbrowser/files/local_llms/weights/custom-1.gguf",
            sizeBytes = 123_456_789L,
            sha256 = "a".repeat(64),
            source = LocalLlmSource.IMPORTED,
            architecture = "qwen3",
            contextLength = 8192,
            parameterLabel = "Q4_K_M",
            hasChatTemplate = true,
            capabilities = setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT, LocalLlmCapability.TRANSLATE),
            enabled = true,
            config = LocalLlmConfig(
                ctxSize = 8192,
                threads = 4,
                maxTokens = 1024,
                temperature = 0.7f,
                topP = 0.92f,
                repeatPenalty = 1.1f,
            ),
        )
        assertEquals("local:custom-1", entry.routingId)

        val json = Json { encodeDefaults = true }
        val decoded = json.decodeFromString<LocalLlmEntry>(json.encodeToString(entry))
        assertEquals(entry, decoded)

        val catalogItem = LocalLlmCatalogItem(
            id = "local-llm-gemma3-1b",
            displayName = "Gemma 3 1B",
            description = "Compact model",
            repository = "bartowski/google_gemma-3-1b-it-GGUF",
            fileName = "gemma-3-1b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/example/model.gguf",
            sizeBytes = 815_000_000L,
            sha256 = "b".repeat(64),
            license = "gemma",
            defaultCtxSize = 8192,
            capabilities = setOf(LocalLlmCapability.CHAT, LocalLlmCapability.AGENT),
        )
        assertEquals("local:local-llm-gemma3-1b", LocalLlmEntry.toLocalRoutingId(catalogItem.id))
    }

    @Test
    fun proxyProfileUriEncodingAndDefaultDataPresetsAreValid() {
        val direct = ProxyProfile("direct", "Direct", ProxyProtocol.DIRECT, "", 0)
        assertNull(direct.toUri())

        val socksIpv6 = ProxyProfile(
            id = "tor",
            name = "Tor",
            protocol = ProxyProtocol.SOCKS5,
            host = "::1",
            port = 9050,
            username = "alice bob",
            password = "p@ss:word",
        )
        assertEquals("socks5h://alice%20bob:p%40ss%3Aword@[::1]:9050", socksIpv6.toUri())

        val httpNoAuth = ProxyProfile("http1", "HTTP", ProxyProtocol.HTTP, "proxy.example.org", 8080)
        assertEquals("http://proxy.example.org:8080", httpNoAuth.toUri())

        assertTrue(DefaultData.defaultProfiles.size >= 3)
        assertTrue(DefaultData.defaultSearchEngines.any { it.id == "duckduckgo" && it.isBuiltIn })
        assertEquals(6, DefaultData.accentPresets.size)
        assertEquals(6, DefaultData.accentPresetsForTheme(isDark = true, isHighContrast = false).size)
        assertEquals(6, DefaultData.accentPresetsForTheme(isDark = true, isHighContrast = true).size)
        assertEquals(6, DefaultData.accentPresetsForTheme(isDark = false, isHighContrast = true).size)
    }
}
