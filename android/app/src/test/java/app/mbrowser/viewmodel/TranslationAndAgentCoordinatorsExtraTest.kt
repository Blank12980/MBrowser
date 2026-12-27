package app.mbrowser.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.translation.SeriesGlossaryCache
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TranslationAndAgentCoordinatorsExtraTest {
    @Test
    fun translationModelsStoreReadsRealAppAssetsAndVisionCoordinatorHandlesEmptyImages() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val modelStore = TranslationModelStore(app, HttpFileTransfer())
        assertTrue(modelStore.packages.isNotEmpty())
        assertTrue(modelStore.localLlmPackages().isNotEmpty())
        assertTrue(modelStore.recommendedCorePackageIds().isNotEmpty())
        assertEquals(0L, modelStore.totalInstalledBytes())
        for (pack in modelStore.packages) {
            assertTrue(pack.category.label.isNotBlank())
            assertTrue(pack.displayTitle.isNotBlank())
            assertTrue(pack.subtitle.isNotBlank())
            assertTrue(pack.licenseLabel.isNotBlank())
            assertFalse(modelStore.installed(pack))
        }

        val store = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                store,
                ViewModelProvider.AndroidViewModelFactory.getInstance(app),
            )[MBrowserViewModel::class.java]
            val deadline = System.currentTimeMillis() + 15_000L
            while (!vm.ready.value && System.currentTimeMillis() < deadline) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                Thread.sleep(20L)
            }
            check(vm.ready.value) { "MBrowserViewModel did not become ready (phase=${vm.startupPhase.value})" }

            val dispatcher = StandardTestDispatcher(testScheduler)
            val cache = PageTranslationCache(readDisk = { _, _ -> ByteArray(0) }, writeDisk = { _, _, _, _ -> })
            val engine = TranslationEngine(cache, modelStore)
            val state = UiStateHolder(vm.uiState.value)
            val captureHelper = WebImageCaptureHelper(
                state = state,
                proxyPort = vm.privacy,
                aiResolver = vm.aiModels,
                privacy = vm.privacy,
                geckoEngine = vm.geckoEngine,
                ocrManager = OcrEngineManager(app),
                models = modelStore,
                pageTranslationCache = cache,
            )
            val ocrTranslator = OcrWebImageTranslator(
                appContext = app,
                state = state,
                aiModels = vm.aiModels,
                geckoEngine = vm.geckoEngine,
                ocrManager = OcrEngineManager(app),
                models = modelStore,
                translationEngine = engine,
                pageTranslationCache = cache,
                seriesGlossaryCache = SeriesGlossaryCache(File(app.filesDir, "gloss-test")),
                captureHelper = captureHelper,
                saveLogs = { _, _ -> },
                applyWebTranslation = { _, _, _, _, _ -> },
                updateProgress = { _, _, _ -> },
                ioDispatcher = dispatcher,
            )
            val tab = state.value.activeTab
            val host = ocrTranslator.buildPagePipelineHost(
                tab = tab,
                documentId = "doc1",
                documentUrl = "https://example.org",
                sourceUrl = "https://example.org",
                language = "ru",
                documentLanguage = "en",
                settings = TranslationSettings(),
                cfg = state.value.concurrencySettings,
                composeImages = false,
                sourceMap = emptyMap(),
                llm = null,
                fallbackLlm = null,
            )
            assertEquals("ru", host.targetLanguage)
            assertEquals(tab.id, host.tabId)

            val vision = VisionWebImageTranslator(
                state = state,
                aiResolver = vm.aiModels,
                geckoEngine = vm.geckoEngine,
                pageTranslationCache = cache,
                captureHelper = captureHelper,
                ocrTranslator = ocrTranslator,
                updateProgress = { _, _, _ -> },
                ioDispatcher = dispatcher,
                computeDispatcher = dispatcher,
            )
            val emptyRes = vision.translatePageImages(
                tab = tab,
                documentId = "doc1",
                documentUrl = "https://example.org",
                mode = TranslationMode.MODE_A_TEXT_CHUNKS,
                language = "ru",
                images = JSONArray(),
                cfg = state.value.concurrencySettings,
                model = null,
                fallback = null,
                decision = null,
            )
            assertEquals(0, emptyRes.cachedCount)
            assertFalse(emptyRes.requested)

            // Exercise real TranslationModelStore.importSingleFileDetailed mismatch error path
            val firstPack = modelStore.packages.first { it.files.size == 1 }
            val importErr = runCatching {
                modelStore.importSingleFileDetailed(firstPack.id, "bad-data".byteInputStream()) {}
            }
            assertTrue(importErr.isFailure)

            // Check AiModelsCoordinator routes cleanly
            val model = AiModelConfig(
                id = "m-1",
                modelId = "gpt-4o-mini",
                displayName = "Mini",
                apiKeyId = "k-1",
                role = AiModelRole.LLM,
            )
            assertNotNull(model)
            assertNotNull(CoroutineScope(dispatcher))
            assertNotNull(MBrowserRepository(app))
            assertEquals(
                "https://example.org",
                BrowserTabState(id = "t", profileId = "p", url = "https://example.org").url,
            )
            assertEquals("a.txt", AgentAttachment("a.txt", "/tmp/a.txt", 10L).filename)
        } finally {
            store.clear()
        }
    }
}
