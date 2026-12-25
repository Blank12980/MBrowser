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
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.VaultStore
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.TranslatedBlockResultDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PointTextAudioCoordinatorTest {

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

    private class StubProxyPort : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options = HttpFileTransfer.Options()
        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    private class FakeAiResolver : AiRuntimeResolverPort {
        private val provider = AiProvider("prov-1", "Stub", "https://api.example/v1")
        private val key = AiApiKey("key-1", "prov-1", "default", "secret")
        private val model = AiModelConfig("mod-1", "prov-1", "stub-llm", "Stub", AiModelRole.LLM)
        private val runtime = ResolvedAiModelRuntime(model, key, provider, provider.baseUrl, "secret", "", null)
        override fun resolveModelRuntime(model: AiModelConfig, state: MBrowserUiState): ResolvedAiModelRuntime = runtime
        override fun resolveFeatureModels(
            feature: AiRoutingFeature,
            state: MBrowserUiState,
        ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> = runtime to null
        override fun resolveJavaProxyForRuntime(rt: ResolvedAiModelRuntime): Pair<Proxy, HttpProxyCredentials?> = Proxy.NO_PROXY to null
    }

    private fun buildCoordinator(
        state: UiStateHolder,
        scope: TestScope,
        translateSnippetQuick: suspend (String, Boolean, String) -> Result<QuickSnippetTranslation> = { text, _, lang ->
            Result.success(QuickSnippetTranslation("$lang:$text", fromCache = false))
        },
        requestTabCommand: suspend (String, String, Long, JSONObject.() -> Unit) -> JSONObject? = { _, _, _, _ ->
            JSONObject().put("ok", true)
        },
        legacyTranslateChunks: (String) -> TextTranslationBatchResponseDto = {
            TextTranslationBatchResponseDto(blocks = listOf(TranslatedBlockResultDto("sel-0", "legacy-ok")))
        },
    ): PointTextAudioCoordinator {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val disk = ConcurrentHashMap<String, ByteArray>()
        return PointTextAudioCoordinator(
            appContext = app,
            state = state,
            repo = MBrowserRepository(app, InMemoryVault()),
            persistence = FakePersistence(),
            proxyPort = StubProxyPort(),
            aiResolver = FakeAiResolver(),
            pageTranslationCache = PageTranslationCache(
                readDisk = { host, key -> disk["$host::$key"] ?: ByteArray(0) },
                writeDisk = { host, key, _, bytes -> disk["$host::$key"] = bytes },
            ),
            geckoEngine = MBrowserGeckoEngine(app),
            translateSnippetQuick = translateSnippetQuick,
            upsertDownload = {},
            scope = scope,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            requestTabCommand = requestTabCommand,
            legacyTranslateChunks = legacyTranslateChunks,
        )
    }

    @Test
    fun bug020ApplyAndRestoreRequirePositiveExtensionAck() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "profile-personal", url = "https://example.com", targetLanguage = "ru")
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "profile-personal",
                tabs = listOf(tab),
                activeTabId = "t1",
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LLM,
                ),
            ),
        )
        val responses = ArrayDeque(listOf(true, true, false))
        val coord = buildCoordinator(
            state = state,
            scope = this,
            requestTabCommand = { _, _, _, _ -> JSONObject().put("ok", responses.removeFirst()) },
        )

        coord.openPointTextTranslation("Hello")
        coord.translatePointText(false)
        advanceUntilIdle()
        assertEquals("ru:Hello", state.value.pointTextState?.translatedText)

        coord.applyOrRestorePointTextInPage()
        advanceUntilIdle()
        assertTrue(state.value.pointTextState!!.appliedInPage)
        assertNull(state.value.pointTextState!!.errorMessage)

        coord.applyOrRestorePointTextInPage()
        advanceUntilIdle()
        assertFalse(state.value.pointTextState!!.appliedInPage)
        assertNull(state.value.pointTextState!!.errorMessage)

        // Third command returns ok=false: must NOT flip appliedInPage to true and must show error
        coord.applyOrRestorePointTextInPage()
        advanceUntilIdle()
        assertFalse(state.value.pointTextState!!.appliedInPage)
        assertNotNull(state.value.pointTextState!!.errorMessage)
    }

    @Test
    fun bug021SelectedSnippetLanguagePropagatesWithoutChangingTabLanguage() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.com", targetLanguage = "ru")
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(tab),
                activeTabId = "t1",
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LLM,
                ),
            ),
        )
        val capturedLangs = mutableListOf<String>()
        val coord = buildCoordinator(
            state = state,
            scope = this,
            translateSnippetQuick = { text, _, lang ->
                capturedLangs += lang
                Result.success(QuickSnippetTranslation("$lang:$text", fromCache = false))
            },
        )

        coord.openPointTextTranslation("Good morning")
        coord.setPointTextTargetLanguage("DE")
        advanceUntilIdle()

        assertEquals(listOf("de"), capturedLangs)
        assertEquals("de", state.value.pointTextState?.targetLanguage)
        assertEquals("de:Good morning", state.value.pointTextState?.translatedText)
        assertEquals("ru", state.value.activeTab.targetLanguage)
    }

    @Test
    fun bug022StaleResponseOrErrorDoesNotOverwriteNewerFragmentOrLanguage() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "profile-personal", url = "https://example.com", targetLanguage = "ru")
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "profile-personal",
                tabs = listOf(tab),
                activeTabId = "t1",
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LLM,
                ),
            ),
        )
        val gates = mutableMapOf<String, CompletableDeferred<Result<QuickSnippetTranslation>>>()
        val coord = buildCoordinator(
            state = state,
            scope = this,
            translateSnippetQuick = { text, _, lang ->
                val key = "$text:$lang"
                withContext(NonCancellable) {
                    gates.getOrPut(key) { CompletableDeferred() }.await()
                }
            },
        )

        coord.openPointTextTranslation("First")
        coord.translatePointText(false)
        advanceUntilIdle()
        coord.dismissPointText()
        coord.openPointTextTranslation("Second")
        coord.translatePointText(false)
        advanceUntilIdle()

        // Complete second first, then fail first with an error and later check language switch race
        gates["Second:ru"]!!.complete(Result.success(QuickSnippetTranslation("Второй", fromCache = false)))
        advanceUntilIdle()
        gates["First:ru"]!!.complete(Result.failure(IllegalStateException("late error")))
        advanceUntilIdle()

        assertEquals("Second", state.value.pointTextState?.originalText)
        assertEquals("Второй", state.value.pointTextState?.translatedText)
        assertFalse(state.value.pointTextState!!.loading)
        assertNull(state.value.pointTextState?.errorMessage)

        // Rapid language switch race: German finishes before late French value
        coord.setPointTextTargetLanguage("fr")
        advanceUntilIdle()
        coord.setPointTextTargetLanguage("de")
        advanceUntilIdle()
        gates["Second:de"]!!.complete(Result.success(QuickSnippetTranslation("Zweite", fromCache = false)))
        advanceUntilIdle()
        gates["Second:fr"]!!.complete(Result.success(QuickSnippetTranslation("Deuxieme", fromCache = false)))
        advanceUntilIdle()

        assertEquals("de", state.value.pointTextState?.targetLanguage)
        assertEquals("Zweite", state.value.pointTextState?.translatedText)
    }

    @Test
    fun bug023FreshTranslationsAreNotMarkedCachedAndLegacyPopulatesCacheForNextOpen() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "profile-personal", url = "https://example.com", targetLanguage = "ru")
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "profile-personal",
                tabs = listOf(tab),
                activeTabId = "t1",
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LLM,
                ),
            ),
        )
        var nextFromCache = false
        val coord = buildCoordinator(
            state = state,
            scope = this,
            translateSnippetQuick = { text, useCache, lang ->
                Result.success(QuickSnippetTranslation("$lang:$text:$useCache", fromCache = nextFromCache))
            },
        )

        coord.openPointTextTranslation("Fresh line")
        coord.translatePointText(forceRegenerate = true)
        advanceUntilIdle()
        assertFalse(state.value.pointTextState!!.cached)

        nextFromCache = true
        coord.openPointTextTranslation("Cached line")
        coord.translatePointText(forceRegenerate = false)
        advanceUntilIdle()
        assertTrue(state.value.pointTextState!!.cached)

        // Switch to LEGACY: first fresh translation has cached=false, then next lookup gets cached=true
        state.update {
            it.copy(
                translationSettings = TranslationSettings(
                    pipelineMode = TranslationPipelineMode.CUSTOM,
                    nativeEngine = TranslationEngineKind.LEGACY,
                ),
            )
        }
        coord.openPointTextTranslation("Legacy sentence")
        coord.translatePointText(forceRegenerate = false)
        advanceUntilIdle()
        assertEquals("legacy-ok", state.value.pointTextState?.translatedText)
        assertFalse(state.value.pointTextState!!.cached)

        coord.openPointTextTranslation("Legacy sentence")
        advanceUntilIdle()
        assertTrue(state.value.pointTextState!!.cached)
        assertEquals("legacy-ok", state.value.pointTextState?.translatedText)
    }

    @Test
    fun offlineOnlyDoesNotFallOpenToCloudAsrOrTts() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "profile-personal", url = "https://example.com", targetLanguage = "ru")
        val state = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "profile-personal",
                tabs = listOf(tab),
                activeTabId = "t1",
                translationSettings = TranslationSettings(offlineOnly = true),
                audioTranscriptState = app.mbrowser.data.AudioTranscriptState(
                    audioUrl = "https://example.com/a.mp3",
                    title = "Clip",
                    transcript = "hello world",
                ),
            ),
        )
        val coord = buildCoordinator(state = state, scope = this, translateSnippetQuick = { _, _, _ -> Result.failure(IllegalStateException()) })
        coord.transcribeActiveAudio()
        advanceUntilIdle()
        assertFalse(state.value.audioTranscriptState!!.loading)
        assertTrue(state.value.statusBanner.orEmpty().isNotBlank())

        state.update { it.copy(statusBanner = null) }
        coord.synthesizeTranscriptSpeech()
        advanceUntilIdle()
        assertTrue(state.value.statusBanner.orEmpty().isNotBlank())
    }
}
