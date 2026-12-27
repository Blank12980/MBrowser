package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.VaultStore
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.translation.SeriesGlossaryCache
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.CleanUrlResultDto
import app.mbrowser.rust.ProxyTestResultDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WebPageDiscoveryTranslatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryVault : VaultStore {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun exportAllEntries(): Map<String, String> = map.toMap()
        override fun replaceAllEntries(entries: Map<String, String>) {
            map.clear()
            map.putAll(entries)
        }
    }

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class NoopPrivacyEnginePort : PrivacyEnginePort {
        override fun syncEngineConfig() = Unit
        override fun syncBrowserTransport(state: MBrowserUiState) = Unit
        override fun reloadActivePage() = Unit
        override fun bumpNetworkEpoch(reason: String) = Unit
        override fun toggleIncognitoProxy(tabId: String) = Unit
        override fun copyToClipboard(label: String, text: String) = Unit
        override fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long) = Unit
        override fun testProxy(uri: String): ProxyTestResultDto = ProxyTestResultDto(false, 0L, "noop")
        override fun cleanUrl(rawUrl: String, isIncognito: Boolean): CleanUrlResultDto = CleanUrlResultDto(rawUrl, emptyList())
        override fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)? = null
    }

    private data class Harness(
        val translator: WebPageDiscoveryTranslator,
        val sentCommands: MutableList<Triple<String, String, JSONObject>>,
        val maxConcurrent: AtomicInteger,
    )

    private fun buildHarness(
        state: UiStateHolder,
        scope: TestScope,
        executor: (suspend (String) -> TextTranslationBatchResponseDto)? = null,
    ): Harness {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val repo = MBrowserRepository(app, InMemoryVault())
        val persistence = FakePersistence()
        val geckoEngine = MBrowserGeckoEngine(app)
        val aiModels = AiModelsCoordinator(
            state = state,
            persistence = persistence,
            gateway = RepoAiModelsGateway(repo),
            scope = scope,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )
        val privacy = PrivacyProxyCoordinator(
            state = state,
            persistence = persistence,
            enginePort = NoopPrivacyEnginePort(),
            scope = scope,
            ioDispatcher = dispatcher,
        )
        val modelStore = TranslationModelStore(app)
        val cache = PageTranslationCache()
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val engine = TranslationEngine(
            cache = cache,
            models = modelStore,
            llmBatchExecutor = { payloadJson ->
                val cur = active.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                try {
                    executor?.invoke(payloadJson) ?: run {
                        val obj = RustBridge.json.parseToJsonElement(payloadJson) as JsonObject
                        val items = obj["items"] as JsonArray
                        val blocks = items.map { el ->
                            val item = el as JsonObject
                            TranslatedBlockResultDto(
                                (item["id"] as JsonPrimitive).content,
                                "TR:${(item["text"] as JsonPrimitive).content}",
                            )
                        }
                        TextTranslationBatchResponseDto(blocks = blocks)
                    }
                } finally {
                    active.decrementAndGet()
                }
            },
        )
        val ocrManager = OcrEngineManager(app)
        val captureHelper = WebImageCaptureHelper(
            state = state,
            proxyPort = privacy,
            aiResolver = aiModels,
            privacy = privacy,
            geckoEngine = geckoEngine,
            ocrManager = ocrManager,
            models = modelStore,
            pageTranslationCache = cache,
        )
        val ocrTranslator = OcrWebImageTranslator(
            appContext = app,
            state = state,
            aiModels = aiModels,
            geckoEngine = geckoEngine,
            ocrManager = ocrManager,
            models = modelStore,
            translationEngine = engine,
            pageTranslationCache = cache,
            seriesGlossaryCache = SeriesGlossaryCache(tempFolder.newFolder("glossary")),
            captureHelper = captureHelper,
            saveLogs = { _, _ -> },
            applyWebTranslation = { _, _, _, _, _ -> },
            updateProgress = { _, _, _ -> },
            ioDispatcher = dispatcher,
        )
        val visionTranslator = VisionWebImageTranslator(
            state = state,
            aiResolver = aiModels,
            geckoEngine = geckoEngine,
            pageTranslationCache = cache,
            captureHelper = captureHelper,
            ocrTranslator = ocrTranslator,
            updateProgress = { _, _, _ -> },
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
        )
        val logger = object : AppEventLogger {
            override fun log(category: String, level: String, message: String, metadata: Map<String, String>) = Unit
            override fun notifyStatus(message: String) = Unit
        }
        val sentCommands = mutableListOf<Triple<String, String, JSONObject>>()
        val translator = WebPageDiscoveryTranslator(
            state = state,
            logger = logger,
            aiModels = aiModels,
            geckoEngine = geckoEngine,
            pageTranslationCache = cache,
            translationEngine = engine,
            captureHelper = captureHelper,
            ocrTranslator = ocrTranslator,
            visionTranslator = visionTranslator,
            translationResult = { block -> runCatching { block() } },
            saveTranslationLogs = { _, _ -> },
            scope = scope,
            ioDispatcher = dispatcher,
            elapsedRealtimeMs = { 0L },
            applyWebTranslation = { _, _, _, _, _ -> },
            updateTranslationProgress = { _, _, _ -> },
            sendTabCommand = { cmd, tabId, fill ->
                sentCommands += Triple(cmd, tabId, JSONObject().apply(fill))
            },
        )
        return Harness(translator, sentCommands, maxConcurrent)
    }

    private fun configuredLlmState(tabs: List<BrowserTabState>, activeTabId: String, parallel: Int = 4): MBrowserUiState {
        val provider = AiProvider(id = "prov-1", name = "Stub", baseUrl = "https://api.example/v1")
        val key = AiApiKey(id = "key-1", label = "default", providerId = "prov-1", secretKey = "secret")
        val model = AiModelConfig(
            id = "mod-1",
            modelId = "stub-llm",
            displayName = "Stub",
            apiKeyId = "key-1",
            role = AiModelRole.LLM,
        )
        return MBrowserUiState(
            activeProfileId = "profile-personal",
            tabs = tabs,
            activeTabId = activeTabId,
            aiProviders = listOf(provider),
            aiApiKeys = listOf(key),
            aiModels = listOf(model),
            aiFeatureRouting = mapOf(AiRoutingFeature.TEXT_TRANSLATION.wire to model.id),
            translationSettings = TranslationSettings(
                pipelineMode = TranslationPipelineMode.CUSTOM,
                nativeEngine = TranslationEngineKind.LLM,
            ),
            concurrencySettings = ConcurrencyAndCacheSettings(maxParallelAiRequests = parallel),
        )
    }

    @Test
    fun bug027SkippedInactiveTabAndQueuedTabSwitchAckSendSkippedAndFailedBlockIds() = runTest {
        val tabA = BrowserTabState(
            id = "tab-a",
            profileId = "profile-personal",
            url = "https://a.example",
            targetLanguage = "ru",
            translationMode = TranslationMode.MODE_A_TEXT_CHUNKS,
        )
        val tabB = BrowserTabState(
            id = "tab-b",
            profileId = "profile-personal",
            url = "https://b.example",
            targetLanguage = "ru",
            translationMode = TranslationMode.MODE_A_TEXT_CHUNKS,
        )
        val gate1 = CompletableDeferred<TextTranslationBatchResponseDto>()
        val state = UiStateHolder(configuredLlmState(listOf(tabA, tabB), activeTabId = "tab-b"))
        val h = buildHarness(state, this) { payloadJson ->
            val obj = RustBridge.json.parseToJsonElement(payloadJson) as JsonObject
            val items = obj["items"] as JsonArray
            gate1.await()
            val blocks = items.map { el ->
                val item = el as JsonObject
                TranslatedBlockResultDto((item["id"] as JsonPrimitive).content, "TR")
            }
            TextTranslationBatchResponseDto(blocks = blocks)
        }

        // Case 1: discovery from inactive tab A while active tab is B
        val blocksA1 = listOf(JSONObject().put("id", "b1").put("text", "First"), JSONObject().put("id", "b2").put("text", "Second"))
        val skippedJob = h.translator.handleDiscoveredTranslationText("tab-a", "doc-a", "https://a.example", "rep-1", blocksA1)
        assertNull(skippedJob)
        h.translator.acknowledgeTranslationDiscovery("tab-a", "doc-a", "https://a.example", "rep-1", null)

        val disableWatch = h.sentCommands.firstOrNull { it.first == "watchTextTranslation" && it.second == "tab-a" }
        assertNotNull(disableWatch)
        assertEquals(false, disableWatch!!.third.optBoolean("enabled", true))

        val ack1 = h.sentCommands.first { it.first == "ackTranslationDiscovery" && it.third.optString("reportId") == "rep-1" }
        assertTrue(ack1.third.optBoolean("skipped"))
        assertEquals(JSONArray(listOf("b1", "b2")).toString(), ack1.third.getJSONArray("failedBlockIds").toString())

        // Case 2: queued job on A sees tab switch to B before starting -> skipped ack with failedBlockIds
        state.update { it.copy(activeTabId = "tab-a") }
        val job1 = h.translator.handleDiscoveredTranslationText(
            "tab-a", "doc-a", "https://a.example", "rep-2", listOf(JSONObject().put("id", "b3").put("text", "Third")),
        )
        val job2 = h.translator.handleDiscoveredTranslationText(
            "tab-a", "doc-a", "https://a.example", "rep-3", listOf(JSONObject().put("id", "b4").put("text", "Fourth")),
        )
        assertNotNull(job1)
        assertNotNull(job2)
        h.translator.acknowledgeTranslationDiscovery("tab-a", "doc-a", "https://a.example", "rep-2", job1)
        h.translator.acknowledgeTranslationDiscovery("tab-a", "doc-a", "https://a.example", "rep-3", job2)

        state.update { it.copy(activeTabId = "tab-b") }
        gate1.complete(TextTranslationBatchResponseDto(blocks = listOf(TranslatedBlockResultDto("b3", "TR3"))))
        advanceUntilIdle()

        val ack3 = h.sentCommands.first { it.first == "ackTranslationDiscovery" && it.third.optString("reportId") == "rep-3" }
        assertTrue(ack3.third.optBoolean("skipped"))
        assertEquals(JSONArray(listOf("b4")).toString(), ack3.third.getJSONArray("failedBlockIds").toString())
    }

    @Test
    fun bug079DiscoveredTranslationHonorsSingleParallelRequestLimit() = runTest {
        val tabA = BrowserTabState(
            id = "tab-a",
            profileId = "profile-personal",
            url = "https://a.example",
            targetLanguage = "ru",
            translationMode = TranslationMode.MODE_A_TEXT_CHUNKS,
        )
        val state = UiStateHolder(configuredLlmState(listOf(tabA), activeTabId = "tab-a", parallel = 1))
        val h = buildHarness(state, this) { payloadJson ->
            delay(20)
            val obj = RustBridge.json.parseToJsonElement(payloadJson) as JsonObject
            val items = obj["items"] as JsonArray
            val blocks = items.map { el ->
                val item = el as JsonObject
                TranslatedBlockResultDto((item["id"] as JsonPrimitive).content, "TR")
            }
            TextTranslationBatchResponseDto(blocks = blocks)
        }

        // Large enough blocks to split into multiple batches inside TranslationEngine
        val bigText = "Word ".repeat(900)
        val blocks = (0 until 6).map { i -> JSONObject().put("id", "blk-$i").put("text", "$bigText$i") }
        val job = h.translator.handleDiscoveredTranslationText("tab-a", "doc-a", "https://a.example", "rep-par", blocks)
        assertNotNull(job)
        advanceUntilIdle()

        assertEquals(1, h.maxConcurrent.get())
    }
}
