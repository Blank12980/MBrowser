package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelMetadata
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ModelBenchmarkDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class AiModelsCoordinatorTest {

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var persistCount = 0
        override fun persistActiveProfile(immediate: Boolean) { persistCount++ }
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeGateway : AiModelsGateway {
        var lookupResult = ModelBenchmarkDto(provider = "OpenRouter", mmluPro = 78.5, arenaElo = 1350.0)
        var onlineResult = ModelBenchmarkDto(provider = "OpenRouter", mmluPro = 81.0, arenaElo = 1390.0)
        var onlineFetchCount = 0
        val deletedSkills = mutableListOf<String>()
        var skillFiles = mutableMapOf<String, String>()

        override fun lookupBenchmarks(modelId: String, roleWire: String): ModelBenchmarkDto = lookupResult
        override fun fetchBenchmarksOnline(modelId: String, roleWire: String, baseUrl: String, proxyUri: String?): ModelBenchmarkDto {
            onlineFetchCount++
            return onlineResult
        }
        override fun deleteTtsSkillFile(path: String) { deletedSkills += path }
        override fun importTtsSkillFromUri(uri: Uri): Pair<String, String>? = "custom.md" to "/tmp/custom.md"
        override fun readTtsSkillContent(path: String, inlineFallback: String): String = skillFiles[path] ?: inlineFallback
        override fun saveTtsSkillText(name: String, content: String): String {
            val path = "/tmp/$name"
            skillFiles[path] = content
            return path
        }
    }

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        gateway: FakeGateway = FakeGateway(),
    ): Pair<AiModelsCoordinator, FakeGateway> {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val coord = AiModelsCoordinator(
            state = state,
            persistence = FakePersistence(),
            gateway = gateway,
            scope = scope,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        return coord to gateway
    }

    @Test
    fun providerKeyModelCrudRoutingAndRuntimeResolution() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, _) = build(state, this)

        coord.addOrUpdateProvider(
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1/",
            defaultProxyProfileId = "direct",
            supportsSubProviders = true,
            notes = "main",
        )
        val provId = state.value.aiProviders.single().id
        coord.addOrUpdateApiKey("Main key", provId, "sk-secret", baseUrlOverride = null, proxyProfileIdOverride = null)
        val keyId = state.value.aiApiKeys.single().id
        coord.addOrUpdateAiModel(
            modelId = "openai/gpt-4o-mini",
            displayName = "GPT-4o mini",
            apiKeyId = keyId,
            role = AiModelRole.LLM,
            supportsVision = true,
            preferredSubProvider = "openai",
            priority = 1,
            proxyProfileIdOverride = null,
            metadata = AiModelMetadata(contextWindow = "128k", maxOutputTokens = 4096),
        )
        advanceUntilIdle()

        val model = state.value.aiModels.single()
        assertEquals("https://openrouter.ai/api/v1", state.value.aiProviders.single().baseUrl)
        assertEquals(81.0, model.benchmark.mmluPro ?: 0.0, 0.01)

        coord.refreshModelBenchmarks(model.id)
        advanceUntilIdle()
        assertEquals(81.0, state.value.aiModels.single().benchmark.mmluPro ?: 0.0, 0.01)

        coord.setAiFeatureRoute(AiRoutingFeature.TEXT_TRANSLATION, model.id)
        val (primary, fallback) = coord.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION, state.value)
        assertNotNull(primary)
        assertNull(fallback)
        assertEquals("openai/gpt-4o-mini", primary?.model?.modelId)
        assertTrue(AiModelsCoordinator.resolvedToDtoJson(primary!!).contains("https://openrouter.ai/api/v1"))

        coord.toggleAiModelEnabled(model.id)
        assertFalse(state.value.aiModels.single().enabled)
        assertNull(coord.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION, state.value).first)

        coord.clearAllAiFeatureRoutes()
        assertTrue(state.value.aiFeatureRouting.isEmpty())

        coord.deleteProvider(provId)
        assertTrue(state.value.aiProviders.isEmpty())
        assertTrue(state.value.aiModels.isEmpty())
    }

    @Test
    fun ttsSkillAndAiLogManagementRespectPrivateFlagsAndLimits() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (coord, gw) = build(state, this)

        val (savedName, path) = coord.tts.saveTtsSkillMarkdown("style.md", "# Tone")
        assertEquals("style.md", savedName)
        assertEquals("/tmp/style.md", path)
        assertEquals("# Tone", coord.tts.readTtsSkillMarkdown(TtsModelConfig(skillFilePath = path, skillContent = "fallback")))

        coord.recordBookAiTelemetry(
            listOf(
                AiRequestTelemetryDto(
                    id = "log-1",
                    timestampMs = 1L,
                    feature = "book",
                    provider = "OpenRouter",
                    modelName = "m1",
                    role = "llm",
                    status = "ok",
                    proxyUsed = "direct",
                    responsePreview = "ans",
                ),
            ),
        )
        assertEquals(1, state.value.aiLogs.size)
        coord.clearAiLogs()
        assertTrue(state.value.aiLogs.isEmpty())

        coord.tts.addOrUpdateTtsVoice(
            name = "Ru Voice",
            description = "Russian voice",
            voiceId = "ru-RU-Standard-A",
            supportedModelIds = emptyList(),
            existingId = "v1",
        )
        assertEquals(1, state.value.ttsVoices.size)
        coord.tts.deleteTtsVoice("v1")
        assertTrue(state.value.ttsVoices.isEmpty())
        assertTrue(gw.deletedSkills.isEmpty())
    }

    @Test
    fun modelRoutingFollowsGlobalSiteRulesAndKillSwitch() = runTest {
        val socks = ProxyProfile("socks-1", "NL", ProxyProtocol.SOCKS5, "[2001:db8::1]", 1080)
        val state = UiStateHolder(
            MBrowserUiState(
                proxyProfiles = listOf(socks),
                globalProxyId = "direct",
                siteProxyRules = listOf(SiteProxyRule("r1", "openrouter.ai", "socks-1")),
                proxyKillSwitch = true,
            ),
        )
        val (coord, gateway) = build(state, this)
        coord.addOrUpdateProvider("OpenRouter", "https://openrouter.ai/api/v1", "global", false, "")
        val provId = state.value.aiProviders.single().id
        coord.addOrUpdateApiKey("Key", provId, "sk-1", null, null)
        val keyId = state.value.aiApiKeys.single().id
        coord.addOrUpdateAiModel("m1", "M1", keyId, AiModelRole.LLM, false, "", 1, null, metadata = AiModelMetadata())
        advanceUntilIdle()
        assertEquals(1, gateway.onlineFetchCount)

        val rt = requireNotNull(coord.resolveModelRuntime(state.value.aiModels.single()))
        assertEquals("socks5h://[2001:db8::1]:1080", rt.effectiveProxyUri)
        val (javaProxy, _) = coord.resolveJavaProxyForRuntime(rt)
        assertEquals(Proxy.Type.SOCKS, javaProxy.type())
        assertEquals("2001:db8::1", (javaProxy.address() as InetSocketAddress).hostString)

        state.update { it.copy(siteProxyRules = listOf(SiteProxyRule("r1", "openrouter.ai", "missing"))) }
        coord.refreshModelBenchmarks(state.value.aiModels.single().id)
        advanceUntilIdle()
        assertEquals(1, gateway.onlineFetchCount)
        val blockedRt = requireNotNull(coord.resolveModelRuntime(state.value.aiModels.single()))
        assertEquals("blocked://kill-switch", blockedRt.effectiveProxyUri)
        val (blockedProxy, _) = coord.resolveJavaProxyForRuntime(blockedRt)
        assertEquals(Proxy.Type.SOCKS, blockedProxy.type())
        assertEquals(1, (blockedProxy.address() as InetSocketAddress).port)

        state.update { it.copy(proxyKillSwitch = false) }
        val directRt = requireNotNull(coord.resolveModelRuntime(state.value.aiModels.single()))
        assertNull(directRt.effectiveProxyUri)
        assertEquals(Proxy.NO_PROXY, coord.resolveJavaProxyForRuntime(directRt).first)
    }
}
