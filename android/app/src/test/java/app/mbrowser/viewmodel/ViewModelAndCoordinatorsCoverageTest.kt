package app.mbrowser.viewmodel

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ViewModelAndCoordinatorsCoverageTest {
    private inline fun withReadyViewModel(block: (Application, MBrowserViewModel) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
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
            block(app, vm)
        } finally {
            store.clear()
        }
    }

    @Test
    fun viewModelStartupStateFlowsAndCoordinatorsRespondCleanly() = withReadyViewModel { app, vm ->
        assertTrue(vm.ready.value)
        assertEquals(StartupPhase.READY, vm.startupPhase.value)
        assertNotNull(vm.stableUiState.value)
        assertNotNull(vm.pageLoadStatus.value)
        assertTrue(vm.pageProgress.value in 0..100)
        assertNotNull(vm.downloadsFlow.value)
        assertTrue(vm.totalBlockedCount.value >= 0L)
        assertNotNull(vm.translationProgress.value)
        assertNotNull(vm.imageTranslationStatuses.value)
        assertNull(vm.agentLiveReply.value)
        assertNotNull(vm.appLogs.value)
        assertNotNull(vm.blockedEvents.value)
        assertNotNull(vm.archiveProgress.value)

        vm.onAppForegrounded()
        vm.onAppBackgrounded()

        // Chrome navigation & reveal mode cycle
        vm.chrome.navigateScreen(MBrowserScreen.SETTINGS_HUB)
        assertEquals(MBrowserScreen.SETTINGS_HUB, vm.uiState.value.activeScreen)
        vm.chrome.navigateScreen(MBrowserScreen.PLUGINS)
        assertEquals(MBrowserScreen.PLUGINS, vm.uiState.value.activeScreen)
        vm.chrome.navigateBack()
        assertEquals(MBrowserScreen.SETTINGS_HUB, vm.uiState.value.activeScreen)
        vm.chrome.openAddressEditor()
        assertEquals(MBrowserScreen.ADDRESS_EDITOR, vm.uiState.value.activeScreen)
        vm.chrome.restoreChrome()
        vm.chrome.restoreChromeFromPageGesture()
        vm.chrome.onBrowserVerticalScroll(vm.uiState.value.activeTabId, scrollingDown = true)
        vm.chrome.onBrowserPageSingleTap(vm.uiState.value.activeTabId)
        vm.chrome.onBrowserPageMultiTap(2)
        val beforeMode = vm.uiState.value.customization.chromeRevealMode
        vm.chrome.cycleChromeRevealMode()
        assertTrue(vm.uiState.value.customization.chromeRevealMode != beforeMode)

        // Privacy / AdBlock / Proxy mutations
        vm.privacy.addCustomAdBlockRule("||tracker.example^")
        assertTrue(vm.uiState.value.adBlockConfig.customRules.contains("||tracker.example^"))
        vm.privacy.addProxyProfile(
            name = "Loopback HTTP",
            protocol = ProxyProtocol.HTTP,
            host = "127.0.0.1",
            port = 8080,
            user = "",
            pass = "",
            country = "LOCAL",
        )
        assertTrue(vm.uiState.value.proxyProfiles.any { it.name == "Loopback HTTP" })
        vm.privacy.updateAdBlock { copy(adGuardEnabled = true) }

        // Translation settings & real bundled translation-models.json catalog check
        vm.translation.setTranslationPipelineMode(TranslationPipelineMode.OFFLINE)
        assertEquals(TranslationPipelineMode.OFFLINE, vm.uiState.value.translationSettings.pipelineMode)
        vm.translation.updateTranslationSettings(TranslationSettings(pipelineMode = TranslationPipelineMode.HYBRID))
        assertEquals(TranslationPipelineMode.HYBRID, vm.uiState.value.translationSettings.pipelineMode)
        assertFalse(vm.translation.isOfflineAgentInstalled())
        vm.translation.clearSeriesGlossaries()
        vm.translation.pauseModelTransfer("nonexistent")
        vm.pageTranslation.abortTranslation()
        vm.pageTranslation.clearDiscoveryOutcomes()
        vm.pageTranslation.trimDiscoveryOutcomesIfNeeded()
        assertFalse(vm.pageTranslation.hasActiveJobs())

        // Point media & text actions state methods
        vm.pointActions.setPointImageTargetLanguage("en")
        vm.pointActions.dismissPointImageContext()
        vm.pointActions.dismissPointLinkContext()
        vm.pointActions.copyPointLink("https://example.org")
        vm.pointText.openPointTextTranslation("Hello browser")
        assertNotNull(vm.uiState.value.pointTextState)
        vm.pointText.setPointTextTargetLanguage("de")
        assertEquals("de", vm.uiState.value.pointTextState?.targetLanguage)
        vm.pointText.togglePointTextOriginal()
        vm.pointText.dismissPointText()
        assertNull(vm.uiState.value.pointTextState)
        vm.pointText.dismissAudioTranscript()
        assertNull(vm.pointText.decodeImageDataUrlOrBase64(""))
        assertNotNull(vm.pointText.decodeImageDataUrlOrBase64("data:image/png;base64,AA=="))

        // Agent UI conversation management
        vm.agent.openAgentSheet()
        assertTrue(vm.uiState.value.showAgentSheet)
        vm.agent.openAgentHistory()
        vm.agent.closeAgentHistory()
        vm.agent.startNewAgentConversation()
        vm.agent.clearAgentChat()
        vm.agent.consumeAgentDraftSeed()
        vm.agent.closeAgentSheet()
        assertFalse(vm.uiState.value.showAgentSheet)

        // Archive / downloads non-network helpers
        vm.downloads.clearMissingOfflineEntry()
        assertFalse(vm.downloads.isArchiveInProgress("missing"))
        assertTrue(vm.downloads.activeArchiveDownloadIds().isEmpty())
        vm.downloads.openModelCatalogFromNotification()
        vm.downloads.consumeModelCatalogOpenRequest(1)

        // AndroidAgentPlatformGateway file I/O & validation paths
        val repo = MBrowserRepository(app)
        val gateway = AndroidAgentPlatformGateway(app, repo)
        val txt = File(app.cacheDir, "agent-sample.md").apply { writeText("# Heading\nSome markdown body") }
        val memRes = gateway.readMemoryAttachment(android.net.Uri.fromFile(txt), isImage = false, uncompressed = false, maxBytes = 1024)
        assertTrue(memRes.isSuccess)
        val extracted = runBlocking { gateway.extractAttachmentText(memRes.getOrThrow(), 500) }
        assertTrue(extracted.orEmpty().contains("Heading"))

        val empty = File(app.cacheDir, "agent-empty.txt").apply { writeBytes(ByteArray(0)) }
        assertTrue(gateway.readMemoryAttachment(android.net.Uri.fromFile(empty), false, false, 1024).isFailure)
        assertTrue(gateway.readMemoryAttachment(android.net.Uri.fromFile(txt), false, false, 4).isFailure)

        val rawAtt = AgentAttachment("note.txt", txt.absolutePath, txt.length(), isImage = false)
        assertTrue(runBlocking { gateway.extractAttachmentText(rawAtt, 100) }.orEmpty().contains("Heading"))

        // Context state DTO check
        assertEquals("img-1", PointImageContextState(imageId = "img-1", imageUrl = "https://example.org/a.png").imageId)
        assertEquals("https://example.org/l", PointLinkContextState(url = "https://example.org/l", title = "Link").url)
        assertEquals("txt", PointTextTranslationState(originalText = "txt").originalText)
    }
}
