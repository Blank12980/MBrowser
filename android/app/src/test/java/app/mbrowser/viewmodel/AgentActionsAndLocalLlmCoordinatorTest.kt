package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.LOCAL_LLM_PREFIX
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentActionsAndLocalLlmCoordinatorTest {

    private class FakeLogger : AppEventLogger {
        val statuses = mutableListOf<String>()
        override fun log(category: String, level: String, message: String, metadata: Map<String, String>) = Unit
        override fun notifyStatus(message: String) { statuses += message }
    }

    private class FakeProxyPort : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null

        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options =
            HttpFileTransfer.Options()

        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    @Test
    fun agentActionsHandlerApprovesDeclinesAndValidatesSettingsAndIncognito() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.org", incognito = false)
        var currentTheme = ThemePreference.SYSTEM
        val stateHolder = UiStateHolder(
            MBrowserUiState(tabs = listOf(tab), activeTabId = tab.id, activeProfileId = "default", showAgentSheet = true),
        )
        val hooks = object : AgentSettingsHooks {
            override fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig) {
                stateHolder.update { st -> st.copy(customization = st.customization.update()) }
                currentTheme = stateHolder.value.customization.theme
            }
            override fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences) = Unit
            override fun restoreChrome() = Unit
            override fun syncEngineConfig() = Unit
        }
        val handler = AgentActionsHandler(stateHolder, MBrowserGeckoEngine(app), hooks)

        val settings = handler.agentSettings()
        assertEquals("system", settings.getString("theme"))
        assertTrue(settings.getJSONArray("availableSearchEngines").length() >= 3)

        val job = Job()
        val deferred = async {
            handler.handleAgentAction(
                event = JSONObject().put("kind", "confirmFetch").put("url", "https://93.184.216.34/doc"),
                tab = tab,
                job = job,
            )
        }
        runCurrent()
        val reqId = assertNotNull(stateHolder.value.agentConfirmation?.id).let { stateHolder.value.agentConfirmation!!.id }
        handler.decideAgentAction(reqId, allowed = true)
        assertTrue(deferred.await().getBoolean("allowed"))
        assertNull(stateHolder.value.agentConfirmation)

        val themeDeferred = async {
            handler.handleAgentAction(
                event = JSONObject()
                    .put("kind", "setSetting")
                    .put("args", JSONObject().put("setting", "theme").put("value", "dark")),
                tab = tab,
                job = job,
            )
        }
        runCurrent()
        handler.decideAgentAction(stateHolder.value.agentConfirmation!!.id, allowed = true)
        val applied = themeDeferred.await()
        assertEquals("applied", applied.getString("status"))
        assertEquals(ThemePreference.DARK, currentTheme)

        val invalid = handler.handleAgentAction(
            event = JSONObject().put("kind", "setSetting").put("args", JSONObject().put("setting", "bad").put("value", "1")),
            tab = tab,
            job = job,
        )
        assertEquals("invalid", invalid.getString("status"))

        val staleTab = tab.copy(incognito = true)
        val declined = handler.handleAgentAction(
            event = JSONObject().put("kind", "confirmFetch").put("url", "https://example.org"),
            tab = staleTab,
            job = job,
        )
        assertEquals("declined", declined.getString("status"))
    }

    @Test
    fun localLlmCoordinatorExposesCatalogAndBlocksDeletingBusySelectedModel() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val coordScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val logger = FakeLogger()
            val stateHolder = UiStateHolder(
                MBrowserUiState(
                    isAgentBusy = true,
                    agentSelectedModelId = "${LOCAL_LLM_PREFIX}local-llm-gemma3-1b",
                ),
            )
            val coordinator = LocalLlmCoordinator(
                appContext = app,
                state = stateHolder,
                logger = logger,
                proxyPort = FakeProxyPort(),
                translationModels = TranslationModelStore(app),
                scope = coordScope,
                ioDispatcher = Dispatchers.IO,
            )

            assertEquals(7, coordinator.catalogPackages().size)
            assertTrue(coordinator.installedModels().isEmpty())
            assertNull(coordinator.resolveModel("${LOCAL_LLM_PREFIX}missing"))

            coordinator.deleteModel("${LOCAL_LLM_PREFIX}local-llm-gemma3-1b")
            assertTrue(logger.statuses.any { it == app.getString(R.string.local_llm_stop_agent_before_delete) })

            stateHolder.update { it.copy(isAgentBusy = false) }
            coordinator.updateConfig("local-llm-gemma3-1b", LocalLlmConfig(ctxSize = 4096, threads = 2))
            val savedText = app.getString(R.string.local_llm_config_saved)
            withTimeout(5_000L) {
                while (savedText !in logger.statuses) delay(10L)
            }
            assertTrue(savedText in logger.statuses)
            assertFalse(coordinator.transfers.value.isNotEmpty())
            assertEquals(CompletableDeferred(true).isCompleted, true)
        } finally {
            coordScope.cancel()
        }
    }
}
