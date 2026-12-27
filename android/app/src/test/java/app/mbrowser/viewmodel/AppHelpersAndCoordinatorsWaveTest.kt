package app.mbrowser.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AgentTurnResponseDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AppHelpersAndCoordinatorsWaveTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun fakeGateway(): AgentPlatformGateway = object : AgentPlatformGateway {
        override fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment =
            attachment.copy(localPath = File(tmp.root, attachment.filename).absolutePath)

        override fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment? = null

        override fun readMemoryAttachment(
            uri: Uri,
            isImage: Boolean,
            uncompressed: Boolean,
            maxBytes: Int,
        ): Result<AgentAttachment> = Result.failure(IllegalStateException("unused"))

        override suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String =
            "Extracted content for ${attachment.filename}".take(maxChars)

        override fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double> =
            Triple(Base64.encodeToString(rawBytes, Base64.NO_WRAP), "image/webp", 1.5)

        override fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto =
            AgentTurnResponseDto(answerText = "ok")
    }

    private fun sampleRuntime(id: String, name: String, role: AiModelRole): ResolvedAiModelRuntime = ResolvedAiModelRuntime(
        model = AiModelConfig(id, "m-$id", name, "k1", role),
        apiKey = AiApiKey("k1", "Key", "p1", secretKey = "sk-test"),
        provider = AiProvider("p1", "Demo", "https://api.example.com/v1"),
        effectiveBaseUrl = "https://api.example.com/v1",
        effectiveSecretKey = "sk-test",
        effectiveProxyProfileId = "direct",
        effectiveProxyUri = null,
    )

    @Test
    fun aiAgentCloudHelpersPrepareBuildReduceAndSaveImages() = runTest {
        val gateway = fakeGateway()
        val imgBytes = byteArrayOf(1, 2, 3, 4)
        val txtFile = File(tmp.root, "note.txt").apply { writeText("hello") }
        val attachments = listOf(
            AgentAttachment("pic.png", "mem", 4L, isImage = true, memoryBytes = imgBytes, uncompressed = true),
            AgentAttachment("comp.jpg", "mem2", 4L, isImage = true, memoryBytes = imgBytes, uncompressed = false),
            AgentAttachment("note.txt", txtFile.absolutePath, 5L, isImage = false),
        )
        val (imgs, txt) = AiAgentCloudHelpers.prepareCloudAttachments(attachments, ConcurrencyAndCacheSettings(), gateway)
        assertEquals(2, imgs.size)
        assertTrue(txt?.contains("Extracted content for note.txt") == true)

        val llm = sampleRuntime("1", "Primary", AiModelRole.LLM)
        val tab = BrowserTabState(id = "t1", profileId = "p1", title = "Page", url = "https://example.com")
        val conv = AgentConversation("c1", "Chat", messages = listOf(AgentChatMessage("m1", isUser = true, text = "Hi")))
        val st = MBrowserUiState(
            activeProfileId = "p1",
            activeTabId = "t1",
            tabs = listOf(tab),
            agentConversations = listOf(conv),
            activeAgentConversationId = "c1",
        )
        val payload = AiAgentCloudHelpers.buildCloudPayload(
            llm = llm,
            fallbackLlm = sampleRuntime("2", "Fallback", AiModelRole.LLM),
            decision = null,
            imgGen = null,
            cfg = ConcurrencyAndCacheSettings(),
            stNow = st,
            tab = tab,
            userPrompt = "Summarize",
            explicitMode = "chat",
            quote = AgentChatQuote("quoted text", "Src", "https://example.com"),
            allAttachments = attachments,
            attachmentImages = imgs,
            attachmentTextContent = txt,
            pageTextContext = "body text",
            pageDomSummary = "dom",
            includePageContext = true,
            retry = null,
        )
        assertTrue(payload.contains("Summarize"))
        assertTrue(payload.contains("Primary"))

        var live = AgentLiveReply("c1", startedAtMs = 100L)
        live = AiAgentCloudHelpers.reduceLiveAgentEvent(live, "c1", "phase", "Thinking", JSONObject().put("model", "m1"), "{}", 100L, 120L)
        live = AiAgentCloudHelpers.reduceLiveAgentEvent(live, "c1", "text", "Hello ", JSONObject(), "{}", 100L, 150L)
        live = AiAgentCloudHelpers.reduceLiveAgentEvent(live, "c1", "reasoning", "Plan", JSONObject(), "{}", 100L, 160L)
        live = AiAgentCloudHelpers.reduceLiveAgentEvent(
            live, "c1", "usage", "", JSONObject().put("tokens", 12).put("inputTokens", 50).put("outputTokens", 20), "{}", 100L, 170L,
        )
        live = AiAgentCloudHelpers.reduceLiveAgentEvent(
            live, "c1", "source", "", JSONObject().put("url", "https://example.com").put("title", "Ex"), "{}", 100L, 180L,
        )
        assertEquals("Hello ", live.text)
        assertEquals(50, live.inputTokens)
        assertEquals(1, live.sources.size)
        val reset = AiAgentCloudHelpers.reduceLiveAgentEvent(live, "c1", "reset", "Restart", JSONObject(), "{}", 100L, 200L)
        assertEquals("", reset.text)

        val pngUrl = "data:image/png;base64," + Base64.encodeToString(imgBytes, Base64.NO_WRAP)
        val savedMem = AiAgentCloudHelpers.saveGeneratedAgentImage(pngUrl, incognito = true, gateway = gateway)
        assertNotNull(savedMem.memoryBytes)
        val savedDisk = AiAgentCloudHelpers.saveGeneratedAgentImage(pngUrl, incognito = false, gateway = gateway)
        assertTrue(savedDisk.localPath.contains("Image."))

        val offlinePrompt = AiAgentCloudHelpers.buildOfflineTurnPrompt(
            userPrompt = "Help",
            quote = AgentChatQuote("Some quote", "Doc", "https://example.com"),
            allAttachments = attachments,
            gateway = gateway,
            maxChars = 500,
        )
        assertTrue(offlinePrompt.contains("Some quote"))
        assertTrue(offlinePrompt.contains("Extracted content"))
    }

    @Test
    fun offlineHelpersWebPageTranslationHelpersAndDownloadHelpersWork() = runTest {
        var tabsCreated = 0
        var openedSaved = 0
        val hooks = object : OfflineAgentNavHooks {
            override fun createTab(incognito: Boolean) { tabsCreated++ }
            override fun selectTab(tabId: String) { Unit }
            override fun closeTab(tabId: String) { Unit }
            override fun browserBack() { Unit }
            override fun goForward(tabId: String) { Unit }
            override fun openHistoryScreen() { Unit }
            override fun openOfflineReadingItem(item: ReadingListEntry) { openedSaved++ }
            override fun startDownload(url: String) { Unit }
            override fun navigateToUrl(url: String, replaceHistory: Boolean) { Unit }
        }
        val tab = BrowserTabState(id = "t1", profileId = "p1", title = "T", url = "https://example.com")
        val saved = ReadingListEntry("rl1", "https://example.com/1", "Saved One")
        val st = MBrowserUiState(activeProfileId = "p1", activeTabId = "t1", tabs = listOf(tab), readingList = listOf(saved))
        val ctx = OfflineBrowserContext(tab, listOf(tab), listOf(saved), null, "Alpha line\nBeta match here", "prompt")
        val sec = OfflineTurnSecurityState(untrustedContextLoaded = true)
        val obsFactory: (String, Boolean) -> OfflineObservation = { t, term -> OfflineObservation(t, term) }

        val deniedTab = handleOfflineNewTabHelper(tab, sec, hooks, { _, _ -> false }, obsFactory)
        assertTrue(deniedTab.terminal)
        assertEquals(0, tabsCreated)
        handleOfflineNewTabHelper(tab, sec, hooks, { _, _ -> true }, obsFactory)
        assertEquals(1, tabsCreated)

        assertFalse(openOfflineSavedByIdHelper(ctx, st, 5, sec, hooks, { _, _ -> true }, obsFactory).terminal)
        openOfflineSavedByIdHelper(ctx, st, 1, sec, hooks, { _, _ -> true }, obsFactory)
        assertEquals(1, openedSaved)

        val findHit = findTextOnOfflinePageHelper(st, ctx, "Beta", obsFactory)
        assertTrue(findHit.text.contains("Beta match"))
        val findNoCtx = findTextOnOfflinePageHelper(st.copy(agentUsePageContext = false), ctx, "Beta", obsFactory)
        assertTrue(findNoCtx.text.isNotBlank())

        val llm = sampleRuntime("1", "Model X", AiModelRole.LLM)
        assertTrue(WebPageTranslationHelpers.resolveTextEngineLabel(TranslationPipelineMode.HYBRID, TranslationSettings(), TranslationEngineKind.LLM, llm, false).contains("Model X"))
        assertTrue(WebPageTranslationHelpers.resolveTextEngineLabel(TranslationPipelineMode.OFFLINE, TranslationSettings(), TranslationEngineKind.MARIAN, null, true).isNotBlank())
        assertTrue(WebPageTranslationHelpers.resolveImageEngineLabel(TranslationMode.MODE_A_TEXT_CHUNKS, TranslationPipelineMode.HYBRID, TranslationSettings(), TranslationEngineKind.LLM, llm, null).isEmpty())
        assertTrue(WebPageTranslationHelpers.resolveImageEngineLabel(TranslationMode.MODE_B_TEXT_AND_BLOCKS, TranslationPipelineMode.CUSTOM, TranslationSettings(), TranslationEngineKind.LEGACY, llm, null).contains("Model X"))

        val langs = mutableMapOf<String, String>()
        val blocks = WebPageTranslationHelpers.parseExtractedPageBlocks(
            JSONArray().put(JSONObject().put("id", "b1").put("text", "Hello").put("language", "en")),
            langs,
        )
        assertEquals(1, blocks.size)
        assertEquals("en", langs["b1"])

        val imgsJson = JSONArray()
            .put(JSONObject().put("id", "i1").put("src", "https://example.com/1.png").put("kind", "img"))
            .put(JSONObject().put("id", "i2").put("src", "https://example.com/2.svg").put("kind", "svg"))
        assertEquals(2, WebPageTranslationHelpers.buildInitialImageStatuses(imgsJson, 2).size)
        val inputs = WebPageTranslationHelpers.buildUnifiedImageInputs(TranslationMode.MODE_B_TEXT_AND_BLOCKS, imgsJson, 2)
        assertTrue(inputs[1].isSvgOrBg)
        assertEquals(1, WebPageTranslationHelpers.buildWatchImagesArray(imgsJson, setOf("i1"), 10).length())

        val flagged = WebPageTranslationHelpers.updateTabTranslationFlags(tab, TranslationMode.MODE_B_TEXT_AND_BLOCKS, "ru", TranslationEngineKind.ML_KIT, TranslationEngineKind.LLM)
        assertTrue(flagged.translationUsesGoogle)
        val fin = WebPageTranslationHelpers.applyFinishedTranslationUiState(st, tab, error = null, banner = "Done", logs = emptyList(), stage = TranslationStage.READY)
        assertEquals(TranslationStage.READY, fin.translationStage)
        val ab = WebPageTranslationHelpers.applyAbortedTranslationUiState(st.copy(isTranslating = true), hasPending = true)
        assertEquals(TranslationStage.CANCELLED, ab.translationStage)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val holder = UiStateHolder(st)
        val checkpoints = mutableMapOf<String, Long>()
        var persisted = 0
        val dl = DownloadTaskEntry("d1", "file.bin", "https://example.com/file.bin", File(tmp.root, "d1/file.bin").absolutePath)
        upsertDownloadHelper(dl, holder, checkpoints, { Unit }, { persisted++ })
        assertEquals(1, holder.value.downloads.size)
        assertEquals(1, persisted)

        val dlEngine = DownloadManagerEngine(this, File(tmp.root, "dl-root"), { Unit })
        val restored = restoreFileDownloadHelper(dl.copy(totalBytes = 100L), dlEngine)
        assertTrue(restored.paused)

        val dataUrl = "data:image/png;base64," + Base64.encodeToString(byteArrayOf(1, 2, 3, 4), Base64.NO_WRAP)
        saveDataUrlImageTask("img", dataUrl, "p1", incognito = true, app.cacheDir, File(tmp.root, "dl"), app.contentResolver, holder) { Unit }
        assertTrue(holder.value.statusBanner?.isNotBlank() == true)
        var sharedFile: File? = null
        shareDataUrlImageTask("img", dataUrl, app.cacheDir, holder, Dispatchers.Main.immediate) { f, _ -> sharedFile = f }
        assertNotNull(sharedFile)
        val att = AgentAttachment("gen.png", "mem", 4L, isImage = true, memoryBytes = byteArrayOf(1, 2, 3, 4))
        saveAgentImageTask(att, "p1", incognito = true, app.cacheDir, File(tmp.root, "dl"), holder) { Unit }
        assertNull(holder.value.downloads.firstOrNull { it.id == "missing" })
    }
}
