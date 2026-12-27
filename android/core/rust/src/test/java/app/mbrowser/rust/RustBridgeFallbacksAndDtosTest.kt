package app.mbrowser.rust

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RustBridgeFallbacksAndDtosTest {
    @Test
    fun kotlinBenchmarkFallbackCoversAllProvidersAndRoles() {
        val decision = RustBridge.kotlinBenchmarkFallback("custom-model", "decision")
        assertEquals("Decision Router", decision.provider)
        assertEquals(48L, decision.medianTtftMs)

        val decisionByName = RustBridge.kotlinBenchmarkFallback("my-Decision-gate", "llm")
        assertEquals("Decision Router", decisionByName.provider)

        val gemini = RustBridge.kotlinBenchmarkFallback("gemini-2.5-flash", "llm")
        assertEquals("Google Gemini", gemini.provider)
        assertEquals("1M", gemini.contextWindow)

        val claude = RustBridge.kotlinBenchmarkFallback("Claude-Sonnet-4", "llm")
        assertEquals("Anthropic", claude.provider)
        assertEquals("200k", claude.contextWindow)

        val fallback = RustBridge.kotlinBenchmarkFallback("qwen-local", "llm")
        assertEquals("OpenAI-Compatible", fallback.provider)
    }

    @Test
    fun kotlinCleanUrlFallbackStripsTrackingEncodedAndPreservesFragments() {
        val raw = "https://example.org/p?utm_source=x&gclid=1&keep=2&fbclid=3&%75%74%6d_medium=y#top"
        val cleaned = RustBridge.kotlinCleanUrlFallback(raw)
        assertEquals("https://example.org/p?keep=2#top", cleaned.cleanUrl)
        assertEquals(4, cleaned.removedParams.size)

        val allRemoved = RustBridge.kotlinCleanUrlFallback("https://example.org/p?si=abc&ref=def#frag")
        assertEquals("https://example.org/p#frag", allRemoved.cleanUrl)
        assertEquals(2, allRemoved.removedParams.size)

        val untouched = RustBridge.kotlinCleanUrlFallback("https://example.org/p?page=1#frag")
        assertEquals("https://example.org/p?page=1#frag", untouched.cleanUrl)
        assertTrue(untouched.removedParams.isEmpty())

        val noQuery = RustBridge.kotlinCleanUrlFallback("https://example.org/p#a?utm_source=1")
        assertEquals("https://example.org/p#a?utm_source=1", noQuery.cleanUrl)
    }

    @Test
    fun nonNativeFallbacksReturnSafeDefaults() = runBlocking {
        assertFalse(RustBridge.isNativeLoaded)
        assertEquals(0L, RustBridge.initKernel(emptyList(), emptyList(), true, true, 100L, 50L, null))
        assertFalse(RustBridge.checkAdblock("https://a.test", "https://a.test", "script", true).blocked)
        assertEquals("", RustBridge.cosmeticResourcesForUrl("https://a.test", false).css)
        assertEquals("", RustBridge.cosmeticResourcesForUrl("", false).css)
        RustBridge.reloadAdblockRules(emptyList(), emptyList(), true, false)
        RustBridge.reloadAdblockFromFiles(RustBridge.AdBlockFilesReloadRequest(emptyList(), emptyList()))
        assertEquals("direct", RustBridge.resolveProxy("{}").reason)
        assertTrue(RustBridge.testProxy("socks5://127.0.0.1:9050").reachable)
        assertEquals("", RustBridge.compressImage(byteArrayOf(1), 100, 80).dataBase64)
        assertEquals("", RustBridge.compressImageWithOptions(byteArrayOf(1), 100, 80, true, "webp").dataBase64)
        assertEquals(0, RustBridge.archivePageZip("{}").size)
        assertEquals(-1L, RustBridge.MediaOps.archivePageZipToFile("{}", "/tmp/out.zip"))
        assertNull(RustBridge.MediaOps.inpaintRgba(byteArrayOf(), byteArrayOf(), 0, 0))
        assertNull(RustBridge.MediaOps.inpaintRgba(byteArrayOf(1, 2, 3, 4), byteArrayOf(1), 1, 1))
        RustBridge.cachePut("example.org", "k", "img", byteArrayOf(1))
        assertEquals(0, RustBridge.cacheGet("example.org", "k", 0L).size)
        assertEquals(0, RustBridge.cacheGet("example.org", "k", 1000L).size)
        RustBridge.switchCacheDir("/tmp/cache", 1000L, 500L)
        assertEquals(0L, RustBridge.cacheStats().totalBytes)
        RustBridge.cacheClearSite("example.org")
        RustBridge.cacheClearAll()
        RustBridge.updateCacheBudgets(1000L, 500L)
        assertEquals("", RustBridge.exportBookmarks(emptyList()))
        assertTrue(RustBridge.importBookmarks("<html></html>").isEmpty())
        assertEquals("", RustBridge.buildAntiFingerprintJs("{}", false))

        assertEquals("Google Gemini", RustBridge.lookupBenchmarks("gemini", "llm").provider)
        assertEquals("Anthropic", RustBridge.fetchBenchmarksOnline("claude", "llm").provider)
        assertTrue(RustBridge.translateChunks("{}").blocks.isEmpty())
        assertTrue(RustBridge.translateImageBlocks("{}").results.isEmpty())
        assertTrue(RustBridge.translateImageRedraw("{}").results.isEmpty())
        assertEquals("", RustBridge.transcribeAudio(byteArrayOf(), "a.wav", "{}", "{}", 1).transcript)
        assertEquals("", RustBridge.synthesizeSpeech("hi", "{}").audioBase64)

        setRustUiLanguage("ru")
        val ruAgentErr = RustBridge.runAgent("{}", AgentEventCallback { null })
        assertTrue(ruAgentErr.error!!.contains("недоступен"))
        val ruTrErr = RustBridge.translateBatch("{}")
        assertTrue(ruTrErr.error!!.contains("недоступно"))
        setRustUiLanguage("en")
        assertTrue(RustBridge.runAgent("{}", AgentEventCallback { null }).error!!.contains("unavailable"))
        assertTrue(RustBridge.translateBatch("{}").error!!.contains("unavailable"))
        assertNull(RustSpeechBridge.russianToIpa("привет"))
        assertEquals("https://example.org/", RustBridge.cleanUrl("https://example.org/?utm_source=1", true).cleanUrl)
    }

    @Test
    fun allRustAndPluginDtosRoundTripThroughJson() {
        val json = RustBridge.json
        val telemetry = AiRequestTelemetryDto(
            id = "t1",
            timestampMs = 1_700_000_000_000L,
            feature = "chat",
            provider = "OpenAI",
            modelName = "gpt",
            role = "llm",
            status = "ok",
            proxyUsed = "socks5://user:pass@127.0.0.1:9050",
            promptTextBlocks = listOf("hi"),
            promptImages = listOf(PromptImageRefDto("p", "data:image/png;base64,abc", 1.2)),
            providedTools = listOf(AiToolSpecDto("tool", "desc")),
            calledTools = listOf(AiToolCallRecordDto("tool", "desc", "{}", "ok")),
            responsePreview = "hello",
            responseImages = listOf(PromptImageRefDto("r", "data:image/png;base64,def", 0.5)),
            stageTimings = listOf(StageTimingDto("llm", 120L)),
            errorMessage = "err",
        )
        assertEquals(telemetry, json.decodeFromString<AiRequestTelemetryDto>(json.encodeToString(telemetry)))

        val redacted = listOf(telemetry).withoutPrivatePayload(incognito = true).single()
        assertTrue(redacted.redacted)
        assertFalse(redacted.proxyUsed.contains("user:pass"))
        assertTrue(redacted.promptImages.isEmpty())
        assertTrue(redacted.responseImages.isEmpty())
        assertEquals(listOf(telemetry), listOf(telemetry).withoutPrivatePayload(incognito = false))

        val adBlock = AdBlockDecisionDto(blocked = true, engine = "AdGuard", matchedRule = "||ads^")
        assertEquals(adBlock, json.decodeFromString<AdBlockDecisionDto>(json.encodeToString(adBlock)))
        val cosmetic = CosmeticResourcesDto(css = ".ad{}", injectedScript = "x()", generichide = true, siteSelectors = listOf(".ad"))
        assertEquals(cosmetic, json.decodeFromString<CosmeticResourcesDto>(json.encodeToString(cosmetic)))
        val proxy = ResolvedProxyRouteDto(
            proxyUri = "socks5://127.0.0.1:9050",
            reason = "site",
            isolateAllSubresources = true,
            parsed = ParsedProxyConfigDto("socks5", "127.0.0.1", 9050, "u", "p", true),
            blocked = false,
        )
        assertEquals(proxy, json.decodeFromString<ResolvedProxyRouteDto>(json.encodeToString(proxy)))
        val comp = CompressedImageResultDto("abc", "image/webp", 10, 20, 100L, 50L)
        assertEquals(comp, json.decodeFromString<CompressedImageResultDto>(json.encodeToString(comp)))
        val stats = CacheStatsDto(10L, 1, listOf(SiteStorageUsageDto("a.test", 10L, 1)), mapOf("img" to 10L))
        assertEquals(stats, json.decodeFromString<CacheStatsDto>(json.encodeToString(stats)))
        val bm = NativeBookmarkDto("1", "Title", "https://ex.org", "Tech", listOf("tag"), "note", 10L)
        assertEquals(bm, json.decodeFromString<NativeBookmarkDto>(json.encodeToString(bm)))
        val trBatch = TextTranslationBatchResponseDto(listOf(TranslatedBlockResultDto("1", "ok")), listOf(telemetry), true, null)
        assertEquals(trBatch, json.decodeFromString<TextTranslationBatchResponseDto>(json.encodeToString(trBatch)))
        val imgBatch = ImageOverlayBatchResponseDto(
            listOf(ImageOverlayItemResultDto("i1", listOf(ImageOverlayBlockDto("b1", 0.1, 0.2, 0.3, 0.4, "a", "b")), true)),
            emptyList(),
        )
        assertEquals(imgBatch, json.decodeFromString<ImageOverlayBatchResponseDto>(json.encodeToString(imgBatch)))
        val redraw = ImageRedrawBatchResponseDto(listOf(ImageRedrawItemResultDto("i1", "data:", 10L, 5L, true)), emptyList())
        assertEquals(redraw, json.decodeFromString<ImageRedrawBatchResponseDto>(json.encodeToString(redraw)))
        val comic = ComicPagesDto(listOf(ComicPageDto(0, "001.png")), null)
        assertEquals(comic, json.decodeFromString<ComicPagesDto>(json.encodeToString(comic)))
        val input = TextBlockInputDto("id", "txt")
        assertEquals(input, json.decodeFromString<TextBlockInputDto>(json.encodeToString(input)))
        val turn = AgentTurnResponseDto(
            answerText = "ok",
            decisionSummary = "sum",
            sources = listOf(AgentSourceItemDto("s", "https://s.test")),
            toolEvents = listOf(AgentToolEventDto("tool", "id", "name", "done", "txt")),
            reasoningTokens = 5L,
        )
        assertEquals(turn, json.decodeFromString<AgentTurnResponseDto>(json.encodeToString(turn)))

        val pluginSnap = PluginUiSnapshotWireDto(
            menuItems = listOf(PluginMenuItemWireDto("p", "a", "L", "Л", "S", "С", "i", "1")),
            widgets = listOf(PluginWidgetCardWireDto("p", "w", "T", "Т", "B", "Б", "b", "a", "A", "А")),
            themeOverride = PluginThemeOverrideWireDto("#112233", "p"),
            extraCosmeticCss = ".x{}",
            proxyRules = listOf(PluginProxyRuleWireDto("a.test", "socks5://127.0.0.1:9050", true, "p")),
        )
        assertEquals(pluginSnap, json.decodeFromString<PluginUiSnapshotWireDto>(json.encodeToString(pluginSnap)))
        val installed = InstalledPluginDto(
            id = "p",
            name = "P",
            version = "1.0",
            settingsSchema = listOf(PluginSettingFieldDto("k", options = listOf(PluginSettingOptionDto("v", "L", "Л")))),
            settings = mapOf("k" to JsonPrimitive("v")),
            aiTools = listOf(PluginAiToolDeclDto("t", "d", JsonObject(emptyMap()))),
            telemetry = PluginTelemetryDto(1L, 2L, 3L, 4L, 1, false, "e"),
        )
        assertEquals(installed, json.decodeFromString<InstalledPluginDto>(json.encodeToString(installed)))
        val insp = PluginPackageInspectionDto(true, null, PluginManifestDto(id = "p"), "a", "b", 8, true, listOf("storage.kv"))
        assertEquals(insp, json.decodeFromString<PluginPackageInspectionDto>(json.encodeToString(insp)))
        val mut = PluginMutationResponseDto(true, null, installed)
        assertEquals(mut, json.decodeFromString<PluginMutationResponseDto>(json.encodeToString(mut)))
        val log = PluginLogEntryDto(10L, "INFO", "hi")
        assertEquals(log, json.decodeFromString<PluginLogEntryDto>(json.encodeToString(log)))
    }
}
