package app.mbrowser.data

import app.mbrowser.engine.FlatWebChoiceRow
import app.mbrowser.engine.HttpProxyAuthentication
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.TransferRate
import app.mbrowser.engine.WebAllowPromptKind
import app.mbrowser.engine.WebChoiceOption
import app.mbrowser.engine.WebChoiceType
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.collectInitiallySelectedChoiceIds
import app.mbrowser.engine.countSelectableWebChoices
import app.mbrowser.engine.estimateTransferSeconds
import app.mbrowser.engine.filterWebChoices
import app.mbrowser.engine.flattenWebChoices
import app.mbrowser.engine.formatIsoDateTimeLocal
import app.mbrowser.engine.formatIsoMonth
import app.mbrowser.engine.formatIsoTime
import app.mbrowser.engine.formatIsoWeek
import app.mbrowser.engine.formatTransferTime
import app.mbrowser.engine.formatUtcMillisToIsoDate
import app.mbrowser.engine.isIsoWeekWithinBounds
import app.mbrowser.engine.isUtcDateWithinBounds
import app.mbrowser.engine.isYearMonthWithinBounds
import app.mbrowser.engine.isoWeekCountInYear
import app.mbrowser.engine.isoWeekDateRange
import app.mbrowser.engine.normalizeHexColor
import app.mbrowser.engine.parseIsoDateTimeLocal
import app.mbrowser.engine.parseIsoDateToUtcMillis
import app.mbrowser.engine.parseIsoMonth
import app.mbrowser.engine.parseIsoTime
import app.mbrowser.engine.parseIsoWeek
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.viewmodel.ChromeVisibilityPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale

class CoreModelCoverageTest {
    @Test
    fun defaultDataAndThemePresetsCoverAllCombinations() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val profiles = DefaultData.defaultProfiles
            assertEquals(3, profiles.size)
            val state = DefaultData.initialProfileState(profiles.first())
            assertEquals(1, state.tabs.size)
            assertEquals(state.tabs.first().id, state.activeTabId)
            assertTrue(state.bookmarks.isNotEmpty())
            assertEquals(4, DefaultData.defaultProxyProfiles.size)
            assertEquals(4, DefaultData.defaultSearchEngines.size)
            assertEquals(6, DefaultData.accentPresets.size)
            assertEquals(6, DefaultData.accentPresetsForTheme(isDark = false, isHighContrast = false).size)
            assertEquals(6, DefaultData.accentPresetsForTheme(isDark = false, isHighContrast = true).size)
            assertEquals(6, DefaultData.accentPresetsForTheme(isDark = true, isHighContrast = false).size)
            assertEquals(6, DefaultData.accentPresetsForTheme(isDark = true, isHighContrast = true).size)
            assertTrue(DefaultData.defaultAiProviders().isEmpty())
            assertTrue(DefaultData.defaultAiApiKeys().isEmpty())
            assertTrue(DefaultData.defaultAiModels().isEmpty())
            assertTrue(DefaultData.defaultAdGuardRules.isNotEmpty())
            assertTrue(DefaultData.defaultUBlockRules.isNotEmpty())
            assertTrue(DefaultData.providerPresets.isNotEmpty())
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun ttsVoicesModelRoutingAndHistoryGroupingWork() {
        val tts1 = AiModelConfig(
            id = "tts-1",
            apiKeyId = "k1",
            modelId = "fish/s1",
            displayName = "TTS 1",
            role = AiModelRole.TTS,
            ttsConfig = TtsModelConfig(defaultVoiceEntityId = "v2"),
        )
        val tts2 = AiModelConfig(
            id = "tts-2",
            apiKeyId = "k1",
            modelId = "fish/s2",
            displayName = "TTS 2",
            role = AiModelRole.TTS,
            ttsConfig = TtsModelConfig(voiceId = "raw-voice"),
        )
        val decider = AiModelConfig(
            id = "dec-1",
            apiKeyId = "k1",
            modelId = "typesafe/jev-router",
            displayName = "Decider",
            role = AiModelRole.LLM,
            priority = 2,
        )
        val llm = AiModelConfig(
            id = "llm-1",
            apiKeyId = "k1",
            modelId = "gpt-5-mini",
            displayName = "LLM",
            role = AiModelRole.LLM,
            supportsVision = true,
            priority = 1,
        )
        val disabled = llm.copy(id = "llm-off", enabled = false)
        val models = listOf(tts1, tts2, decider, llm, disabled)

        val voices = listOf(
            TtsVoice(id = "v1", name = "Voice 1", voiceId = "id-1", supportedModelIds = listOf("tts-1", "deleted")),
            TtsVoice(id = "v2", name = "Voice 2", voiceId = "id-2", supportedModelIds = listOf("tts-1", "tts-1")),
        )
        val pruned = pruneTtsVoices(voices, models)
        assertEquals(listOf("tts-1"), pruned[0].supportedModelIds)
        assertEquals(listOf("tts-1"), pruned[1].supportedModelIds)
        assertEquals(2, voicesForTtsModel(pruned, "tts-1").size)
        assertEquals("id-1", resolveEffectiveTtsVoice(tts1, pruned, "v1").effectiveVoiceId)
        assertEquals("id-2", resolveEffectiveTtsVoice(tts1, pruned, null).effectiveVoiceId)
        assertEquals("raw-voice", resolveEffectiveTtsVoice(tts2, pruned, null).effectiveVoiceId)
        assertEquals("id-1", resolveEffectiveTtsVoice(tts1.copy(ttsConfig = TtsModelConfig()), pruned).effectiveVoiceId)

        assertTrue(isDecisionOnlySlug("typesafe/jev-mini"))
        assertTrue(isDecisionOnlySlug("cloudflare/clef-1"))
        assertTrue(isDecisionOnlySlug("open/foo-decider"))
        assertFalse(isDecisionOnlySlug("gpt-5-mini"))
        assertFalse(isModelSelectableForFeature(AiRoutingFeature.AGENT, decider))
        assertTrue(isModelSelectableForFeature(AiRoutingFeature.DECISION_GATE, decider))
        assertTrue(isModelSelectableForFeature(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION, llm))
        assertFalse(isModelSelectableForFeature(AiRoutingFeature.AGENT, disabled))

        val decSelectable = selectableModelsForFeature(AiRoutingFeature.DECISION_GATE, models)
        assertEquals(2, decSelectable.size)
        val route = resolveFeatureModelConfigs(
            feature = AiRoutingFeature.AGENT,
            models = models,
            routing = mapOf(AiRoutingFeature.AGENT.wire to "llm-off"),
        )
        assertTrue(route.configuredModelDisabled)
        assertEquals("llm-1", route.primary?.id)

        val hist = listOf(
            HistoryEntry("h1", "A", "https://a.test", "a.test", 1L),
            HistoryEntry("h2", "A", "https://a.test", "a.test", 2L),
            HistoryEntry("h3", "B", "https://b.test", "b.test", 3L),
        )
        val grouped = hist.consecutiveVisits()
        assertEquals(2, grouped.size)
        assertEquals(2, grouped[0].size)
        assertEquals(1, grouped[1].size)
    }

    @Test
    fun webPromptModelsAndDateTimeHelpersCoverBranches() {
        val choices = listOf(
            WebChoiceOption("", "", separator = true),
            WebChoiceOption("g1", "Fruits", isGroup = true, children = listOf(
                WebChoiceOption("a", "Apple", selected = true),
                WebChoiceOption("", "", separator = true),
                WebChoiceOption("b", "Banana", disabled = true),
                WebChoiceOption("g2", "Citrus", isGroup = true, children = listOf(
                    WebChoiceOption("o", "Orange"),
                )),
            )),
            WebChoiceOption("", "", separator = true),
            WebChoiceOption("c", "Carrot"),
            WebChoiceOption("", "", separator = true),
        )
        val flat = flattenWebChoices(choices)
        assertTrue(flat.first() !is FlatWebChoiceRow.Separator)
        assertTrue(flat.last() !is FlatWebChoiceRow.Separator)
        assertEquals(4, countSelectableWebChoices(choices))
        assertEquals(setOf("a"), collectInitiallySelectedChoiceIds(choices))
        assertTrue(filterWebChoices(choices, "  ").size == flat.size)
        assertTrue(filterWebChoices(choices, "Fruits").any { it is FlatWebChoiceRow.Option && it.id == "b" })
        assertTrue(filterWebChoices(choices, "Citrus").any { it is FlatWebChoiceRow.Option && it.id == "o" })
        assertTrue(filterWebChoices(choices, "Orange").any { it is FlatWebChoiceRow.Option && it.id == "o" })
        assertTrue(filterWebChoices(choices, "Carrot").any { it is FlatWebChoiceRow.Option && it.id == "c" })

        val noop = {}
        val prompts = listOf(
            WebPromptRequest.Choice("1", "t", "T", "M", WebChoiceType.SINGLE, choices, {}, {}, noop),
            WebPromptRequest.DateTime("2", "t", "T", WebDateTimeType.DATE, "", "", "", "", {}, noop),
            WebPromptRequest.Color("3", "t", "T", "#fff", listOf("#000"), {}, noop),
            WebPromptRequest.Alert("4", "t", "T", "M", noop),
            WebPromptRequest.Confirm("5", "t", "T", "M", {}, noop),
            WebPromptRequest.TextInput("6", "t", "T", "M", "def", {}, noop),
            WebPromptRequest.Auth("7", "t", "T", "M", "h", true, false, false, "u", "p", {}, { _, _ -> }, noop),
            WebPromptRequest.AllowOrDenyPrompt("8", "t", WebAllowPromptKind.POPUP, "T", "M", "u", {}, noop),
        )
        assertEquals(8, prompts.size)

        val dateMs = parseIsoDateToUtcMillis("2026-05-15T10:30")!!
        assertEquals("2026-05-15", formatUtcMillisToIsoDate(dateMs))
        assertNull(parseIsoDateToUtcMillis(""))
        assertEquals(10 to 30, parseIsoTime("2026-05-15T10:30"))
        assertNull(parseIsoTime("bad"))
        assertEquals("09:05", formatIsoTime(9, 5))
        assertEquals(Triple(dateMs, 0, 0), parseIsoDateTimeLocal("2026-05-15"))
        assertEquals(Triple(dateMs, 10, 30), parseIsoDateTimeLocal("2026-05-15T10:30"))
        assertNull(parseIsoDateTimeLocal("  "))
        assertEquals("2026-05-15T10:30", formatIsoDateTimeLocal(dateMs, 10, 30))
        assertEquals(2026 to 5, parseIsoMonth("2026-05"))
        assertEquals("2026-05", formatIsoMonth(2026, 5))
        assertTrue(isoWeekCountInYear(2026) in 52..53)
        val range = isoWeekDateRange(2026, 1)
        assertTrue(!range.second.isBefore(range.first))
        assertEquals(2026 to 2, parseIsoWeek("2026-W02"))
        assertNull(parseIsoWeek("2026-W99"))
        assertEquals("2026-W02", formatIsoWeek(2026, 2))
        assertTrue(isUtcDateWithinBounds(dateMs, "2026-05-01", "2026-05-31"))
        assertFalse(isUtcDateWithinBounds(dateMs, "2026-06-01", ""))
        assertTrue(isYearMonthWithinBounds(2026, 5, "2026-01", "2026-12"))
        assertFalse(isYearMonthWithinBounds(2026, 1, "2026-02", ""))
        assertTrue(isIsoWeekWithinBounds(2026, 5, "2026-W01", "2026-W10"))
        assertFalse(isIsoWeekWithinBounds(2026, 12, "", "2026-W10"))
        assertEquals("#aabbcc", normalizeHexColor("#abc"))
        assertEquals("#112233", normalizeHexColor("112233"))
        assertNull(normalizeHexColor("#xyz"))
    }

    @Test
    fun translationSettingsTransferRateProxyAuthAndChromePolicyWork() {
        assertTrue(TranslationPipelineMode.entries.all { it.label.isNotBlank() && it.shortLabel.isNotBlank() && it.subtitle.isNotBlank() })
        assertTrue(TranslationEngineKind.entries.all { it.label.isNotBlank() })
        assertTrue(TranslationOcr.entries.all { it.label.isNotBlank() })
        assertTrue(TranslationRetouch.entries.all { it.label.isNotBlank() })
        assertTrue(TranslationComposition.entries.all { it.label.isNotBlank() })
        assertTrue(ComicSoundEffects.entries.all { it.label.isNotBlank() })
        assertTrue(TranslationContentProfile.entries.all { it.label.isNotBlank() })

        val s = TranslationSettings(
            offlineOnly = true,
            pipelineMode = TranslationPipelineMode.HYBRID,
            modelId = "marian-en-ru",
            imageModelId = "marian-ja-ru",
            ocr = TranslationOcr.PADDLE_VL,
            sourceLanguage = "ko-KR",
        )
        assertEquals(TranslationPipelineMode.OFFLINE, s.effectivePipelineMode())
        assertEquals(TranslationEngineKind.MARIAN, s.engine(images = false))
        assertEquals(TranslationEngineKind.MARIAN, s.engine(images = true))
        assertEquals("marian-ja-ru", s.effectiveMarianModelId(images = true))
        assertEquals(TranslationOcr.PADDLE, s.effectiveOcr())
        assertEquals("paddle-v5-ko", s.effectivePaddleRecPack())
        assertEquals("paddle-v5-cyrillic", s.copy(sourceLanguage = "ru").effectivePaddleRecPack())
        assertEquals("paddle-v6-tiny-rec", s.copy(sourceLanguage = "en", ocr = TranslationOcr.PADDLE_TINY).effectivePaddleRecPack())
        assertEquals(TranslationRetouch.FILL, s.withProfile(TranslationContentProfile.DOCUMENTS).retouch)
        assertTrue(s.withProfile(TranslationContentProfile.COMICS).comicDetector)
        assertEquals("ko", s.withProfile(TranslationContentProfile.MANHWA).sourceLanguage)

        val rate = TransferRate()
        assertEquals(0L, rate.update(0L, 0L))
        assertTrue(rate.update(1_000L, 1_000L) > 0L)
        assertTrue(rate.update(12_000L, 12_000L) > 0L)
        assertEquals(0L, rate.update(12_500L, 100L))
        assertEquals(2L, estimateTransferSeconds(150L, 100L))
        assertNull(estimateTransferSeconds(0L, 100L))
        assertTrue(formatTransferTime(3_700L).isNotBlank())
        assertTrue(formatTransferTime(125L).isNotBlank())
        assertTrue(formatTransferTime(5L).isNotBlank())

        val creds = HttpProxyCredentials("user", "pass")
        assertTrue(creds.basicHeader().startsWith("Basic "))
        val badUser = runCatching { HttpProxyCredentials("u:1", "p") }
        assertTrue(badUser.isFailure)
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 8080))
        HttpProxyAuthentication.use(proxy, creds).use {
            val auth = Authenticator.requestPasswordAuthentication(
                "127.0.0.1",
                InetAddress.getLoopbackAddress(),
                8080,
                "http",
                "realm",
                "basic",
                null,
                Authenticator.RequestorType.PROXY,
            )
            assertNotNull(auth)
            assertEquals("user", auth!!.userName)
            val miss = Authenticator.requestPasswordAuthentication(
                "other.example",
                null,
                9999,
                "http",
                "realm",
                "basic",
                null,
                Authenticator.RequestorType.PROXY,
            )
            assertNull(miss)
        }

        val cfg = CustomizationConfig(
            autoHideChrome = true,
            chromePinned = false,
            chromeHideOnSingleTap = true,
            chromeToggleCooldownMs = 500,
            chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            keepChromeHiddenOnSameHostNavigation = true,
        )
        assertTrue(ChromeVisibilityPolicy.shouldHideOnScrollDown(cfg, currentlyHidden = false, nowMs = 1_000L, lastTransitionMs = 0L))
        assertFalse(ChromeVisibilityPolicy.shouldHideOnScrollDown(cfg, currentlyHidden = false, nowMs = 200L, lastTransitionMs = 0L))
        assertTrue(ChromeVisibilityPolicy.shouldShowOnScrollUp(cfg, currentlyHidden = true, manuallyHidden = false, nowMs = 1_000L, lastTransitionMs = 0L))
        assertTrue(ChromeVisibilityPolicy.shouldHideOnSingleTap(cfg, currentlyHidden = false, nowMs = 2_000L, lastTransitionMs = 0L, lastMultiTapMs = 0L))
        assertTrue(ChromeVisibilityPolicy.shouldShowOnMultiTap(cfg, currentlyHidden = true, tapCount = 2, nowMs = 2_000L, lastTransitionMs = 0L))
        assertTrue(ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(cfg, currentlyHidden = true, manuallyHidden = false, previousUrl = "https://www.example.com/a", nextUrl = "https://example.com/b"))
        assertTrue(ChromeVisibilityPolicy.nextRevealMode(ChromeRevealMode.SCROLL_OR_DOUBLE_TAP) != ChromeRevealMode.SCROLL_OR_DOUBLE_TAP)
    }
}
