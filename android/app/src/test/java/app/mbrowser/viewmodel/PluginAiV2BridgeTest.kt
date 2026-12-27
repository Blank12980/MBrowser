package app.mbrowser.viewmodel

import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PluginCapabilities
import app.mbrowser.data.PluginCapabilityRisk
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.rust.PluginAiCatalogDto
import app.mbrowser.rust.PluginAiModelDto
import app.mbrowser.rust.PluginAiProviderDto
import app.mbrowser.rust.PluginLocalLlmPackDto
import app.mbrowser.rust.RustBridge
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
class PluginAiV2BridgeTest {
    @Test
    fun `PluginCapabilities defines v2 AI risk tiers and helper sets`() {
        assertEquals(PluginCapabilityRisk.ELEVATED, PluginCapabilities.describe("ai.models").risk)
        assertEquals(PluginCapabilityRisk.ELEVATED, PluginCapabilities.describe("ai.routing").risk)
        assertEquals(PluginCapabilityRisk.HIGH, PluginCapabilities.describe("ai.transport").risk)
        assertTrue("ai.transport" in PluginCapabilities.AI_MODEL_ROUTING_CAPABILITIES)
        assertTrue("ai.tools" in PluginCapabilities.AI_CAPABILITIES)
    }

    @Test
    fun `virtualModelConfigs and virtualRuntime expose zero-key HTTPS gateway models only`() {
        val catalog = PluginAiCatalogDto(
            providers = listOf(
                PluginAiProviderDto(
                    id = "plugin:gw:cf",
                    name = "CF Worker",
                    baseUrl = "https://ai.example.workers.dev/v1",
                    pluginId = "gw",
                ),
                PluginAiProviderDto(
                    id = "plugin:gw:http",
                    name = "Bad HTTP",
                    baseUrl = "http://evil.example/v1",
                    pluginId = "gw",
                ),
            ),
            models = listOf(
                PluginAiModelDto(
                    id = "plugin:gw:llama",
                    providerId = "plugin:gw:cf",
                    modelName = "@cf/meta/llama-3.1-8b",
                    displayName = "CF Llama",
                    role = "llm",
                    requiresApiKey = false,
                    pluginId = "gw",
                ),
                PluginAiModelDto(
                    id = "plugin:gw:bad_http_model",
                    providerId = "plugin:gw:http",
                    modelName = "x",
                    role = "llm",
                    requiresApiKey = false,
                    pluginId = "gw",
                ),
                PluginAiModelDto(
                    id = "plugin:gw:needs_key",
                    providerId = "plugin:gw:cf",
                    modelName = "y",
                    role = "llm",
                    requiresApiKey = true,
                    pluginId = "gw",
                ),
            ),
            localLlmPacks = listOf(
                PluginLocalLlmPackDto(
                    id = "plugin:gw:ok_pack",
                    displayName = "Tiny GGUF",
                    fileName = "tiny.gguf",
                    downloadUrl = "https://models.example.org/tiny.gguf",
                    sizeBytes = 1024L,
                    sha256 = "a".repeat(64),
                    capabilities = listOf("chat"),
                    pluginId = "gw",
                ),
                PluginLocalLlmPackDto(
                    id = "plugin:gw:bad_sha",
                    displayName = "Bad SHA",
                    fileName = "bad.gguf",
                    downloadUrl = "https://models.example.org/bad.gguf",
                    sizeBytes = 1024L,
                    sha256 = "short",
                    pluginId = "gw",
                ),
            ),
        )

        val virtuals = PluginAiBridgeHelper.virtualModelConfigs(catalog)
        assertEquals(2, virtuals.size)

        val state = MBrowserUiState()
        val rt = PluginAiBridgeHelper.virtualRuntime("plugin:gw:llama", catalog, state)
        assertNotNull(rt)
        assertEquals("https://ai.example.workers.dev/v1", rt?.effectiveBaseUrl)
        assertEquals("", rt?.effectiveSecretKey)
        assertNull(PluginAiBridgeHelper.virtualRuntime("plugin:gw:bad_http_model", catalog, state))

        val localPacks = PluginAiBridgeHelper.pluginLocalLlmCatalogItems(catalog)
        assertEquals(1, localPacks.size)
        assertEquals("gw", localPacks[0].pluginSourceId)
    }

    @Test
    fun `buildBrowserSnapshotJson omits secrets and separates incognito tabs`() {
        val regularTab = BrowserTabState(
            id = "t1",
            profileId = "default",
            title = "Docs",
            url = "https://docs.example",
            incognito = false,
        )
        val incogTab = BrowserTabState(
            id = "i1",
            profileId = "default",
            title = "Secret",
            url = "https://priv.example",
            incognito = true,
        )
        val state = MBrowserUiState(
            tabs = listOf(regularTab, incogTab),
            activeTabId = regularTab.id,
            aiApiKeys = listOf(AiApiKey("k1", "OpenAI", "p1", "sk-super-secret-value")),
            aiModels = listOf(
                AiModelConfig("m1", "gpt-4o-mini", "GPT-4o Mini", "k1", AiModelRole.LLM, enabled = true),
            ),
        )
        val raw = PluginAiBridgeHelper.buildBrowserSnapshotJson(state)
        assertFalse("snapshot must never leak API keys", raw.contains("sk-super-secret-value"))
        val obj = JSONObject(raw)
        assertEquals(1, obj.getJSONArray("tabs").length())
        assertEquals(1, obj.getJSONArray("incognitoTabs").length())
        assertEquals(1, obj.getJSONArray("aiModels").length())
        assertFalse(obj.getJSONArray("aiModels").getJSONObject(0).has("apiKey"))
    }

    @Test
    fun `applyPluginTransportToJavaRuntime enforces Kill Switch strictly`() {
        val rt = ResolvedAiModelRuntime(
            model = AiModelConfig("m1", "tts-1", "TTS", "k1", AiModelRole.TTS),
            apiKey = AiApiKey("k1", "Key", "p1", "sk-secret"),
            provider = AiProvider("p1", "OpenAI", "https://api.openai.com/v1"),
            effectiveBaseUrl = "https://api.openai.com/v1",
            effectiveSecretKey = "sk-secret",
            effectiveProxyProfileId = "strict",
            effectiveProxyUri = "blocked://kill-switch",
            connectionScope = "default",
        )
        val eff = applyPluginTransportToJavaRuntime(rt, "tts", false, Proxy.NO_PROXY, null)
        assertEquals("blocked://kill-switch", eff.proxyLabel)
        assertEquals("", eff.apiKey)
        assertEquals(Proxy.Type.SOCKS, eff.proxy.type())
    }

    @Test
    fun `RustPluginAiDtos roundtrips catalog and transport decisions cleanly`() {
        val dto = PluginAiCatalogDto(
            providers = listOf(PluginAiProviderDto(id = "p", name = "GW", baseUrl = "https://gw.example/v1")),
        )
        val encoded = RustBridge.json.encodeToString(dto)
        val decoded = RustBridge.json.decodeFromString<PluginAiCatalogDto>(encoded)
        assertEquals(dto, decoded)
    }
}
