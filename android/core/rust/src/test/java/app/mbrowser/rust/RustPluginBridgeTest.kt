package app.mbrowser.rust

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RustPluginBridgeTest {
    @Test
    fun hookMaskBitsAreDistinctPowersOfTwo() {
        val bits = listOf(
            PluginHookMask.BEFORE_REQUEST,
            PluginHookMask.RESPONSE_HEADERS,
            PluginHookMask.RESOLVE_PROXY,
            PluginHookMask.ADBLOCK_CHECK,
            PluginHookMask.CLEAN_URL,
            PluginHookMask.FINGERPRINT_POLICY,
            PluginHookMask.BEFORE_NAVIGATE,
            PluginHookMask.PAGE_EVENT,
            PluginHookMask.TAB_EVENT,
            PluginHookMask.DOWNLOAD_INTERCEPT,
            PluginHookMask.AI_PROMPT,
            PluginHookMask.AI_RESPONSE,
            PluginHookMask.AI_TOOL_CALL,
            PluginHookMask.TRANSLATE_BLOCKS,
            PluginHookMask.DOCUMENT_TEXT,
            PluginHookMask.UI_RENDER,
            PluginHookMask.UI_ACTION,
            PluginHookMask.SETTINGS_CHANGED,
            PluginHookMask.AI_MODEL_CATALOG,
            PluginHookMask.AI_ROUTE_SELECT,
            PluginHookMask.AI_LIST_TOOLS,
            PluginHookMask.AI_TRANSPORT_RESOLVE,
            PluginHookMask.AI_TOOL_INTERCEPT,
        )
        assertEquals(bits.size, bits.distinct().size)
        var acc = 0L
        bits.forEach { bit ->
            assertEquals(1, java.lang.Long.bitCount(bit))
            assertEquals(0L, acc and bit)
            acc = acc or bit
        }
    }

    @Test
    fun bridgeGracefullyHandlesMissingNativeLibrary() {
        RustPluginBridge.initDir("/tmp/plugins", "default")
        assertEquals(0L, RustPluginBridge.activeHookMask())
        assertEquals(0L, RustPluginBridge.stateVersion())
        RustPluginBridge.setNetworkPolicy("{}")
        assertFalse(RustPluginBridge.hasHook(PluginHookMask.BEFORE_REQUEST))
        assertTrue(RustPluginBridge.listPlugins().isEmpty())
        assertFalse(RustPluginBridge.inspectPackage(byteArrayOf(1, 2)).valid)
        assertFalse(RustPluginBridge.installPackage(byteArrayOf(1), listOf("storage.kv"), false, "test").ok)
        assertFalse(RustPluginBridge.uninstall("a.b"))
        assertFalse(RustPluginBridge.setState("a.b", PluginStatePatchDto(enabled = true)).ok)
        assertFalse(RustPluginBridge.updateSettings("a.b", JsonObject(mapOf("k" to JsonPrimitive("v")))).ok)
        assertFalse(RustPluginBridge.resetFaults("a.b"))
        assertFalse(RustPluginBridge.clearStorage("a.b"))
        assertEquals("{}", RustPluginBridge.dispatchHook("clean_url", "{}"))
        assertTrue(RustPluginBridge.logs("a.b").isEmpty())
        RustPluginBridge.updateBrowserSnapshot("")
        RustPluginBridge.updateBrowserSnapshot("{}")
        assertTrue(RustPluginBridge.listAiTools("chat", "example.org", false, false).isEmpty())
        assertEquals(PluginAiCatalogDto(), RustPluginBridge.getAiCatalog(false))
        assertNull(RustPluginBridge.resolveAiRoute(PluginAiRouteSelectEventDto(feature = "agent")))
        assertNull(RustPluginBridge.resolveAiTransport(PluginAiTransportEventDto(feature = "agent")))
    }

    @Test
    fun v2AiDtosRoundtripDefaultsAndPopulatedFields() {
        val json = RustBridge.json
        val provider = PluginAiProviderDto(
            id = "plugin:gw:cf",
            name = "CF Workers AI",
            baseUrl = "https://gw.example.workers.dev/v1",
            supportsSubProviders = true,
            defaultAuthMode = "bearer",
            notes = "Gateway",
            pluginId = "gw",
        )
        val model = PluginAiModelDto(
            id = "plugin:gw:m1",
            providerId = provider.id,
            modelName = "@cf/meta/llama-3.1-8b",
            displayName = "Llama 3.1",
            role = "llm",
            supportsVision = true,
            baseUrlOverride = "https://alt.example/v1",
            priority = 10,
            requiresApiKey = false,
            preferredSubProvider = "workers",
            reasoningEffort = "low",
            pluginId = "gw",
        )
        val localPack = PluginLocalLlmPackDto(
            id = "plugin:gw:gguf",
            displayName = "Tiny GGUF",
            description = "Compact model",
            repository = "org/repo",
            fileName = "tiny.gguf",
            downloadUrl = "https://models.example/tiny.gguf",
            sizeBytes = 4096L,
            sha256 = "a".repeat(64),
            license = "Apache-2.0",
            defaultCtxSize = 2048,
            capabilities = listOf("chat", "agent"),
            pluginId = "gw",
        )
        val transPack = PluginTranslationPackDto(
            id = "plugin:gw:en-ru",
            sourceLang = "en",
            targetLang = "ru",
            displayName = "EN-RU",
            downloadUrl = "https://models.example/en-ru.zip",
            sizeBytes = 2048L,
            sha256 = "b".repeat(64),
            format = "marian",
            pluginId = "gw",
        )
        val catalog = PluginAiCatalogDto(listOf(provider), listOf(model), listOf(localPack), listOf(transPack))
        assertEquals(catalog, json.decodeFromString<PluginAiCatalogDto>(json.encodeToString(catalog)))
        assertEquals(PluginAiCatalogDto(), json.decodeFromString<PluginAiCatalogDto>("{}"))
        assertEquals(PluginAiProviderDto(), json.decodeFromString<PluginAiProviderDto>("{}"))
        assertEquals(PluginAiModelDto(), json.decodeFromString<PluginAiModelDto>("{}"))
        assertEquals(PluginLocalLlmPackDto(), json.decodeFromString<PluginLocalLlmPackDto>("{}"))
        assertEquals(PluginTranslationPackDto(), json.decodeFromString<PluginTranslationPackDto>("{}"))

        val avail = PluginAiAvailableModelWireDto("m1", "gpt", "GPT", "llm", true, false, "OpenAI")
        val routeEv = PluginAiRouteSelectEventDto(
            feature = "agent",
            mode = "chat",
            promptPreview = "hi",
            pageHost = "example.org",
            hasImages = true,
            hasAttachments = true,
            isIncognito = false,
            offlineOnly = false,
            currentPrimaryModelId = "m1",
            currentFallbackModelId = "m2",
            availableModels = listOf(avail),
        )
        val routeDec = PluginAiRouteDecisionDto(
            primaryModelId = "m2",
            fallbackModelId = "m1",
            preferOffline = false,
            modeOverride = "summarize",
            useDecisionGate = true,
            disableServerWebTools = true,
            maxRounds = 4,
            maxTokens = 1024,
            temperature = 0.2f,
            cancelReason = null,
            reason = "test",
            decidedByPluginId = "gw",
        )
        assertEquals(routeEv, json.decodeFromString<PluginAiRouteSelectEventDto>(json.encodeToString(routeEv)))
        assertEquals(routeDec, json.decodeFromString<PluginAiRouteDecisionDto>(json.encodeToString(routeDec)))
        assertEquals(PluginAiRouteSelectEventDto(), json.decodeFromString<PluginAiRouteSelectEventDto>("{}"))
        assertEquals(PluginAiRouteDecisionDto(), json.decodeFromString<PluginAiRouteDecisionDto>("{}"))
        assertEquals(PluginAiAvailableModelWireDto(), json.decodeFromString<PluginAiAvailableModelWireDto>("{}"))

        val trEv = PluginAiTransportEventDto(
            feature = "agent",
            modelId = "m1",
            modelName = "gpt",
            role = "llm",
            providerName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            endpointPath = "/chat/completions",
            proxyLabel = "direct",
            isIncognito = false,
            hasApiKey = true,
        )
        val trDec = PluginAiTransportDecisionDto(
            baseUrlOverride = "https://gw.example/v1",
            endpointPathOverride = "/v2/chat",
            proxyUriOverride = "socks5h://127.0.0.1:9050",
            extraHeaders = mapOf("x-gw" to "1"),
            authMode = "replace",
            authHeaderName = "x-api-key",
            authHeaderValue = "tok",
            requestBodyPatch = JsonObject(mapOf("store" to JsonPrimitive(false))),
            timeoutSecs = 30L,
            cancelReason = null,
            gatewayLabel = "CF",
            appliedByPluginId = "gw",
            allowApiKeyForwarding = true,
        )
        val tool = PluginListedAiToolDto(
            pluginId = "gw",
            toolName = "status",
            qualifiedName = "plugin_gw__status",
            description = "Status",
            parametersSchema = JsonObject(mapOf("type" to JsonPrimitive("object"))),
        )
        assertEquals(trEv, json.decodeFromString<PluginAiTransportEventDto>(json.encodeToString(trEv)))
        assertEquals(trDec, json.decodeFromString<PluginAiTransportDecisionDto>(json.encodeToString(trDec)))
        assertEquals(tool, json.decodeFromString<PluginListedAiToolDto>(json.encodeToString(tool)))
        assertEquals(PluginAiTransportEventDto(), json.decodeFromString<PluginAiTransportEventDto>("{}"))
        assertEquals(PluginAiTransportDecisionDto(), json.decodeFromString<PluginAiTransportDecisionDto>("{}"))
        assertEquals(PluginListedAiToolDto(), json.decodeFromString<PluginListedAiToolDto>("{}"))
    }
}
