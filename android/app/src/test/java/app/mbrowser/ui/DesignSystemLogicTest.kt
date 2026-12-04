package app.mbrowser.ui

import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DefaultData
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.PageLoadLogEntry
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.consecutiveVisits
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.serialization.encodeToString
import app.mbrowser.ui.screens.computeScaledDimensions
import app.mbrowser.ui.screens.toggleSetItem
import app.mbrowser.ui.theme.AccentContrastValidator
import app.mbrowser.ui.theme.DefaultDarkExtended
import app.mbrowser.ui.theme.DefaultDarkHighContrastExtended
import app.mbrowser.ui.theme.DefaultLightExtended
import app.mbrowser.ui.theme.DefaultLightHighContrastExtended
import app.mbrowser.ui.theme.analyticsChartColors
import app.mbrowser.ui.theme.resolveThemePalette
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemLogicTest {
    @Test
    fun historyGroupsOnlyAdjacentVisitsToTheSameUrl() {
        fun entry(id: String, page: String, time: Long) =
            HistoryEntry(id, "Page", "https://example.org/$page", "example.org", time)
        val groups = listOf(
            entry("4", "a", 400),
            entry("3", "a", 300),
            entry("2", "b", 200),
            entry("1", "a", 100),
        ).consecutiveVisits()
        assertEquals(listOf(listOf("4", "3"), listOf("2"), listOf("1")), groups.map { group -> group.map { it.id } })
        assertEquals(300L, groups.first().last().visitedAtMs)
        assertEquals(400L, groups.first().first().visitedAtMs)
    }

    @Test
    fun wcagAccentValidationEnforcesContrastOnLightAndDarkSurfaces() {
        val validLight = AccentContrastValidator.validateCustomAccent("#155B5D", isDark = false)
        assertTrue(validLight.valid)

        // White on light canvas #F7F6F1 fails 4.5:1 contrast and must be rejected
        val invalidLight = AccentContrastValidator.validateCustomAccent("#FFFFFF", isDark = false)
        assertFalse(invalidLight.valid)

        val validDark = AccentContrastValidator.validateCustomAccent("#A2DDD4", isDark = true)
        assertTrue(validDark.valid)

        // Near-black on dark canvas #171917 fails 4.5:1 contrast and must be rejected
        val invalidDark = AccentContrastValidator.validateCustomAccent("#171917", isDark = true)
        assertFalse(invalidDark.valid)

        // High-contrast themes enforce >= 7.0:1 against canvas/surface
        val emptyLightHc = AccentContrastValidator.validateCustomAccent("", isDark = false, isHighContrast = true)
        assertTrue(emptyLightHc.valid)
        val weakLightHc = AccentContrastValidator.validateCustomAccent("#5E8A8B", isDark = false, isHighContrast = true)
        assertFalse(weakLightHc.valid)

        val emptyDarkHc = AccentContrastValidator.validateCustomAccent("", isDark = true, isHighContrast = true)
        assertTrue(emptyDarkHc.valid)
        val weakDarkHc = AccentContrastValidator.validateCustomAccent("#43736C", isDark = true, isHighContrast = true)
        assertFalse(weakDarkHc.valid)
    }

    @Test
    fun allFourThemePalettesMeetContrastRequirements() {
        assertEquals(5, ThemePreference.entries.size)
        assertEquals(DefaultLightExtended, resolveThemePalette(ThemePreference.LIGHT, systemDark = true))
        assertEquals(DefaultLightHighContrastExtended, resolveThemePalette(ThemePreference.LIGHT_HIGH_CONTRAST, systemDark = true))
        assertEquals(DefaultDarkExtended, resolveThemePalette(ThemePreference.DARK, systemDark = false))
        assertEquals(DefaultDarkHighContrastExtended, resolveThemePalette(ThemePreference.DARK_HIGH_CONTRAST, systemDark = false))
        assertEquals(DefaultLightExtended, resolveThemePalette(ThemePreference.SYSTEM, systemDark = false))
        assertEquals(DefaultDarkExtended, resolveThemePalette(ThemePreference.SYSTEM, systemDark = true))

        listOf(DefaultLightExtended, DefaultDarkExtended).forEach { p ->
            assertTrue(AccentContrastValidator.contrastRatio(p.ink, p.canvas) >= 4.5)
            assertTrue(AccentContrastValidator.contrastRatio(p.inkSecondary, p.canvas) >= 4.5)
            assertTrue(AccentContrastValidator.contrastRatio(p.accent, p.surface) >= 4.5)
            assertTrue(AccentContrastValidator.contrastRatio(p.onAccent, p.accent) >= 4.5)
            assertTrue(AccentContrastValidator.contrastRatio(p.controlOutline, p.surface) >= 3.0)
        }

        listOf(DefaultLightHighContrastExtended, DefaultDarkHighContrastExtended).forEach { p ->
            assertTrue(AccentContrastValidator.contrastRatio(p.ink, p.canvas) >= 7.0)
            assertTrue(AccentContrastValidator.contrastRatio(p.inkSecondary, p.canvas) >= 7.0)
            assertTrue(AccentContrastValidator.contrastRatio(p.accent, p.surface) >= 7.0)
            assertTrue(AccentContrastValidator.contrastRatio(p.onAccent, p.accent) >= 7.0)
            assertTrue(AccentContrastValidator.contrastRatio(p.controlOutline, p.surface) >= 4.5)
        }

        // Dark High Contrast must be pure black with strictly neutral gray surfaces/dividers (no green cast)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), DefaultDarkHighContrastExtended.canvas)
        listOf(
            DefaultDarkHighContrastExtended.canvas,
            DefaultDarkHighContrastExtended.surface,
            DefaultDarkHighContrastExtended.surfaceQuiet,
            DefaultDarkHighContrastExtended.ink,
            DefaultDarkHighContrastExtended.inkSecondary,
            DefaultDarkHighContrastExtended.divider,
            DefaultDarkHighContrastExtended.controlOutline,
        ).forEach { neutral ->
            assertEquals(neutral.red, neutral.green, 0.0001f)
            assertEquals(neutral.green, neutral.blue, 0.0001f)
        }

        listOf(
            DefaultLightExtended,
            DefaultLightHighContrastExtended,
            DefaultDarkExtended,
            DefaultDarkHighContrastExtended,
        ).forEach { palette ->
            assertEquals(7, analyticsChartColors(palette).distinct().size)
        }
    }

    @Test
    fun allThemeAccentPresetsPassWcagValidation() {
        val combos = listOf(
            false to false,
            false to true,
            true to false,
            true to true,
        )
        combos.forEach { (isDark, isHc) ->
            val presets = DefaultData.accentPresetsForTheme(isDark, isHc)
            assertEquals(6, presets.size)
            presets.forEach { preset ->
                val res = AccentContrastValidator.validateCustomAccent(preset.hex, isDark, isHc)
                assertTrue(
                    "Preset ${preset.name} (${preset.hex}) failed for isDark=$isDark isHc=$isHc: ${res.errorMessage}",
                    res.valid,
                )
            }
            listOf("#0A66C2", "#FF2222", "#33CC77", "#111111", "#EEEEEE").forEach { rawHex ->
                val adapted = AccentContrastValidator.adaptAccentForTheme(rawHex, isDark, isHc)
                assertTrue("Expected adaptAccentForTheme to accept $rawHex", adapted.valid)
                val mainTarget = if (isHc) 7.0 else 4.5
                val palette = resolveThemePalette(
                    when {
                        isDark && isHc -> ThemePreference.DARK_HIGH_CONTRAST
                        isDark -> ThemePreference.DARK
                        isHc -> ThemePreference.LIGHT_HIGH_CONTRAST
                        else -> ThemePreference.LIGHT
                    },
                    systemDark = false,
                )
                assertTrue(
                    "Adapted color for $rawHex should pass $mainTarget:1 on canvas",
                    AccentContrastValidator.contrastRatio(adapted.accentColor, palette.canvas) >= mainTarget,
                )
            }
        }
    }

    @Test
    fun defaultSearchEnginesIncludeBingAndSupportBothPlaceholders() {
        val bing = DefaultData.defaultSearchEngines.firstOrNull { it.name.equals("Bing", ignoreCase = true) }
        assertTrue("Bing must be present in default search engines", bing != null)

        val queryEngine = SearchEngineEntry(id = "q", name = "Q", urlTemplate = "https://search.example/?q={query}")
        assertEquals("https://search.example/?q=rust%20android", queryEngine.buildSearchUrl("rust android", "rust%20android"))

        val percentEngine = SearchEngineEntry(id = "p", name = "P", urlTemplate = "https://search.example/?q=%s")
        assertEquals("https://search.example/?q=kotlin", percentEngine.buildSearchUrl("kotlin", "kotlin"))
    }

    @Test
    fun aiLogVisibilityPresetsToggleContentFieldsProperly() {
        val all = AiLogVisibilityConfig.allFields()
        assertTrue(all.showPromptTextBlocks)
        assertTrue(all.showPromptImages)
        assertTrue(all.showResponseImages)
        assertTrue(all.showReasoning)
        assertTrue(all.showCalledTools)

        val metricsOnly = AiLogVisibilityConfig.metricsOnly()
        assertTrue(metricsOnly.showCost)
        assertTrue(metricsOnly.showTokens)
        assertFalse(metricsOnly.showPromptTextBlocks)
        assertFalse(metricsOnly.showPromptImages)
        assertFalse(metricsOnly.showResponseImages)
        assertFalse(metricsOnly.showReasoning)
        assertFalse(metricsOnly.showCalledTools)
    }

    @Test
    fun defaultsUseLowReasoningAuthenticUaAndImageTargetLanguage() {
        val model = AiModelConfig(
            id = "m1",
            modelId = "google/gemini-2.5-flash",
            displayName = "Gemini 2.5 Flash",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
        )
        assertEquals("low", model.reasoningEffort)
        assertEquals("", FingerprintConfig().customUserAgent)
        val imgCtx = PointImageContextState(imageId = "1", imageUrl = "https://example.com/a.png")
        assertEquals("ru", imgCtx.targetLanguage)
        assertFalse(imgCtx.useCachedImagesEnabled)
        assertFalse(imgCtx.isCachedLocally)
        assertFalse(imgCtx.isRefreshingImage)
        assertTrue(PersistedProfileState().siteCachedImageHosts.isEmpty())
    }

    @Test
    fun expandedAdblockRulesLinkModalQrMatrixAndTabSecurityDefaultsWork() {
        assertTrue(DefaultData.defaultAdGuardRules.size >= 50)
        assertTrue(DefaultData.defaultUBlockRules.size >= 40)
        assertTrue(DefaultData.defaultAdGuardRules.any { it.startsWith("##") })

        val tab = BrowserTabState(id = "t1", profileId = "p1")
        assertTrue(tab.isConnectionSecure)
        assertEquals(null, tab.insecureConnectionWarning)
        assertEquals(null, tab.savedSessionState)

        val link = PointLinkContextState(url = "https://example.org/path?a=1", title = "Example", text = "Open")
        assertEquals("https://example.org/path?a=1", link.url)

        val matrix = QRCodeWriter().encode(
            link.url,
            BarcodeFormat.QR_CODE,
            256,
            256,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 2),
        )
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)

        val load = PageLoadState(
            tabId = "t1",
            targetUrl = "http://example.org",
            host = "example.org",
            routeLabel = "Прямое соединение",
            startedAtMs = 1000L,
            isInsecureWarning = true,
            logs = listOf(PageLoadLogEntry(elapsedMs = 15L, stage = "HTTPS", message = "Fallback", isWarning = true)),
        )
        assertTrue(load.isInsecureWarning)
        assertEquals(1, load.logs.size)
        assertEquals(5, ConcurrencyAndCacheSettings().autoSleepTabsMinutes)
    }

    @Test
    fun attachmentPickerScalingAndCompressionToggleWork() {
        assertEquals(1600 to 1200, computeScaledDimensions(4000, 3000, 1600))
        assertEquals(800 to 1600, computeScaledDimensions(1500, 3000, 1600))
        assertEquals(800 to 600, computeScaledDimensions(800, 600, 1600))

        // Default compressed -> long-press "Отменить сжатие" -> repeat "Применить сжатие"
        val initial = emptySet<String>()
        val afterCancel = toggleSetItem(initial, "photo_1")
        assertTrue("photo_1" in afterCancel)
        val afterReapply = toggleSetItem(afterCancel, "photo_1")
        assertFalse("photo_1" in afterReapply)

        // Legacy AgentAttachment JSON without `uncompressed` defaults to false (compressed)
        val legacy = Json { ignoreUnknownKeys = true }.decodeFromString<AgentAttachment>(
            """{"filename":"a.jpg","localPath":"/tmp/a.jpg","sizeBytes":1024,"isImage":true}"""
        )
        assertEquals(false, legacy.uncompressed)
    }

    @Test
    fun featureRoutingAssignsSpecificModelWithoutBreakingFallbackOrOtherFeatures() {
        val mainLlm = AiModelConfig(
            id = "m-main",
            modelId = "openai/gpt-4o",
            displayName = "GPT-4o",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            supportsVision = true,
            priority = 1,
        )
        val translateLlm = AiModelConfig(
            id = "m-translate",
            modelId = "deepseek/deepseek-chat",
            displayName = "DeepSeek Chat",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            supportsVision = false,
            priority = 1,
        )
        val reserveLlm = AiModelConfig(
            id = "m-reserve",
            modelId = "google/gemini-2.5-flash",
            displayName = "Gemini Flash",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            supportsVision = true,
            priority = 2,
        )
        val models = listOf(mainLlm, translateLlm, reserveLlm)
        val routing = mapOf(AiRoutingFeature.TEXT_TRANSLATION.wire to translateLlm.id)

        // Routed feature gets DeepSeek as primary and still keeps Gemini (reserve) as fallback
        val textRes = resolveFeatureModelConfigs(AiRoutingFeature.TEXT_TRANSLATION, models, routing)
        assertEquals(translateLlm.id, textRes.primary?.id)
        assertEquals(reserveLlm.id, textRes.fallback?.id)
        assertTrue(textRes.usingExplicitRoute)

        // Unrouted AGENT keeps default priority-1 primary and reserve fallback
        val agentRes = resolveFeatureModelConfigs(AiRoutingFeature.AGENT, models, routing)
        assertEquals(mainLlm.id, agentRes.primary?.id)
        assertEquals(reserveLlm.id, agentRes.fallback?.id)
        assertFalse(agentRes.usingExplicitRoute)

        // Vision layout translation ignores non-vision text route and picks Vision LLMs
        val overlayRes = resolveFeatureModelConfigs(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION, models, routing)
        assertEquals(mainLlm.id, overlayRes.primary?.id)
        assertEquals(reserveLlm.id, overlayRes.fallback?.id)

        // Routing directly to the reserve model must never self-fallback (fallback becomes mainLlm)
        val reserveRoute = mapOf(AiRoutingFeature.TEXT_TRANSLATION.wire to reserveLlm.id)
        val reserveAsPrimary = resolveFeatureModelConfigs(
            AiRoutingFeature.TEXT_TRANSLATION,
            listOf(mainLlm, reserveLlm),
            reserveRoute,
        )
        assertEquals(reserveLlm.id, reserveAsPrimary.primary?.id)
        assertEquals(mainLlm.id, reserveAsPrimary.fallback?.id)

        // Per-chat agent override also avoids self-fallback
        val chatOverride = resolveFeatureModelConfigs(
            AiRoutingFeature.AGENT,
            listOf(mainLlm, reserveLlm),
            routing = emptyMap(),
            explicitOverrideModelId = reserveLlm.id,
        )
        assertEquals(reserveLlm.id, chatOverride.primary?.id)
        assertEquals(mainLlm.id, chatOverride.fallback?.id)

        // Disabling global fallback disables fallback even when routed
        val noFallback = resolveFeatureModelConfigs(
            AiRoutingFeature.TEXT_TRANSLATION,
            models,
            routing,
            enableFallbackModel = false,
        )
        assertEquals(translateLlm.id, noFallback.primary?.id)
        assertEquals(null, noFallback.fallback)

        // Disabled routed model falls back gracefully to auto primary + valid fallback
        val disabledModels = listOf(mainLlm, translateLlm.copy(enabled = false), reserveLlm)
        val disabledRoute = resolveFeatureModelConfigs(AiRoutingFeature.TEXT_TRANSLATION, disabledModels, routing)
        assertEquals(mainLlm.id, disabledRoute.primary?.id)
        assertEquals(reserveLlm.id, disabledRoute.fallback?.id)
        assertTrue(disabledRoute.configuredModelDisabled)

        // Decision gate stays null in auto mode without DECISION models, but allows explicit LLM routing
        assertEquals(null, resolveFeatureModelConfigs(AiRoutingFeature.DECISION_GATE, models, emptyMap()).primary)
        val decisionRouted = resolveFeatureModelConfigs(
            AiRoutingFeature.DECISION_GATE,
            models,
            mapOf(AiRoutingFeature.DECISION_GATE.wire to reserveLlm.id),
        )
        assertEquals(reserveLlm.id, decisionRouted.primary?.id)
        assertTrue(selectableModelsForFeature(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION, models).none { !it.supportsVision })

        // PersistedProfileState round-trips aiFeatureRouting and tolerates legacy JSON without it
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val encoded = codec.encodeToString(PersistedProfileState(aiFeatureRouting = routing))
        val decoded = codec.decodeFromString<PersistedProfileState>(encoded)
        assertEquals(routing, decoded.aiFeatureRouting)
        val legacyProfile = codec.decodeFromString<PersistedProfileState>("""{"activeTabId":"t1"}""")
        assertTrue(legacyProfile.aiFeatureRouting.isEmpty())
    }

    @Test
    fun perOperationTranslationSettingsDecodeSafelyAndOverrideImageModels() {
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacySettings = codec.decodeFromString<TranslationSettings>(
            """{"nativeEngine":"LLM","imageEngine":"MARIAN","sourceLanguage":"ko","modelId":"opus-mt_tiny_kor-eng"}"""
        )
        assertEquals("", legacySettings.imageModelId)
        assertEquals("", legacySettings.imageLlmModelId)
        assertEquals("", legacySettings.paddleRecPackageId)
        assertEquals("opus-mt_tiny_kor-eng", legacySettings.effectiveMarianModelId(images = true))
        assertEquals("paddle-v5-ko", legacySettings.effectivePaddleRecPack())

        val customized = legacySettings.copy(
            imageModelId = "opus-mt_tiny_eng-rus",
            imageLlmModelId = "m-img-llm",
            paddleRecPackageId = "paddle-v5-cyrillic",
        )
        assertEquals("opus-mt_tiny_eng-rus", customized.effectiveMarianModelId(images = true))
        assertEquals("opus-mt_tiny_kor-eng", customized.effectiveMarianModelId(images = false))
        assertEquals("paddle-v5-cyrillic", customized.effectivePaddleRecPack())

        val roundTrip = codec.decodeFromString<TranslationSettings>(codec.encodeToString(customized))
        assertEquals(customized, roundTrip)

        val manhwaProfile = customized.withProfile(TranslationContentProfile.MANHWA)
        assertEquals("", manhwaProfile.paddleRecPackageId)
        assertEquals("paddle-v5-ko", manhwaProfile.effectivePaddleRecPack())

        val textLlm = AiModelConfig(
            id = "m-text",
            modelId = "deepseek/deepseek-chat",
            displayName = "DeepSeek",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            priority = 1,
        )
        val imageLlm = AiModelConfig(
            id = "m-img-llm",
            modelId = "google/gemini-2.5-flash",
            displayName = "Gemini Flash",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            supportsVision = true,
            priority = 2,
        )
        val models = listOf(textLlm, imageLlm)
        val routing = mapOf(AiRoutingFeature.TEXT_TRANSLATION.wire to textLlm.id)

        val textResolution = resolveFeatureModelConfigs(AiRoutingFeature.TEXT_TRANSLATION, models, routing)
        assertEquals(textLlm.id, textResolution.primary?.id)

        val imageResolution = resolveFeatureModelConfigs(
            feature = AiRoutingFeature.TEXT_TRANSLATION,
            models = models,
            routing = routing,
            explicitOverrideModelId = customized.imageLlmModelId.takeIf(String::isNotBlank),
        )
        assertEquals(imageLlm.id, imageResolution.primary?.id)
        assertEquals(textLlm.id, imageResolution.fallback?.id)
    }
}
