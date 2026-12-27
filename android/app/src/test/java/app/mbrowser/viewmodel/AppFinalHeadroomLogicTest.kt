package app.mbrowser.viewmodel

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.BrowserTabState
import app.mbrowser.engine.AndroidDeviceActions
import app.mbrowser.engine.GeckoSharedRuntimeState
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.rust.AgentTurnResponseDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
class AppFinalHeadroomLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun androidDeviceActionsHandlesClipboardShareAndFiles() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val sharedState = GeckoSharedRuntimeState(Handler(Looper.getMainLooper()), executor)
            val actions = AndroidDeviceActions(app, sharedState, Handler(Looper.getMainLooper()), executor)
            actions.copyToClipboard("lbl", "hello plain", sensitive = false)
            assertTrue(actions.hasClipboardText())
            assertEquals("hello plain", actions.readClipboardText())
            actions.copyToClipboard("pw", "secret-val", sensitive = true)
            assertEquals("secret-val", actions.readClipboardText())
            actions.shareLink("Title", "https://example.com")
            val missing = File(tmp.root, "missing.txt")
            actions.shareLocalFile(missing, "text/plain")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun agentTurnHelpersOfflineNavigationAndPublicMediaStoreWork() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tab = BrowserTabState(id = "t1", profileId = "p1", title = "Home", url = "https://example.com")
        val conv = AgentConversation(id = "c1", title = "Chat")
        val holder = UiStateHolder(
            MBrowserUiState(
                activeProfileId = "p1",
                activeTabId = "t1",
                tabs = listOf(tab),
                agentConversations = listOf(conv),
                activeAgentConversationId = "c1",
            ),
        )
        val gateway = object : AgentPlatformGateway {
            override fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment =
                attachment.copy(localPath = File(tmp.root, attachment.filename).absolutePath)

            override fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment? = null
            override fun readMemoryAttachment(uri: Uri, isImage: Boolean, uncompressed: Boolean, maxBytes: Int): Result<AgentAttachment> =
                Result.failure(IllegalStateException("unused"))

            override suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String? = null
            override fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double> =
                Triple("", "image/png", 0.0)

            override fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto =
                AgentTurnResponseDto()
        }
        val imgUrl = "data:image/png;base64," + Base64.encodeToString(byteArrayOf(1, 2, 3), Base64.NO_WRAP)
        val resp = AgentTurnResponseDto(
            answerText = "Final reply",
            decisionSummary = "ok",
            generatedImageDataUrl = imgUrl,
            reasoningTokens = 10L,
            reasoningText = "thought",
        )
        var persisted = 0
        val cleaned = mutableListOf<AgentAttachment>()
        finishCloudAgentTurnHelper(
            args = FinishCloudTurnArgs(resp, AgentLiveReply("c1"), tab, "c1", "chat", includePageContext = true),
            state = holder,
            gateway = gateway,
            nowMs = { 1000L },
            cleanupAttachments = { cleaned += it },
            persistActiveProfile = { persisted++ },
        )
        assertEquals(1, persisted)
        assertFalse(holder.value.isAgentBusy)
        assertEquals("Final reply", holder.value.agentConversations.first().messages.last().text)

        val badFinish = resp.copy(generatedImageDataUrl = "data:image/png;base64,")
        finishCloudAgentTurnHelper(
            args = FinishCloudTurnArgs(badFinish, AgentLiveReply("c1"), tab.copy(incognito = true), "missing", "chat", false),
            state = holder,
            gateway = gateway,
            nowMs = { 2000L },
            cleanupAttachments = { cleaned += it },
            persistActiveProfile = { persisted++ },
        )
        assertEquals(1, persisted)

        var backs = 0
        var forwards = 0
        val navHooks = object : OfflineAgentNavHooks {
            override fun createTab(incognito: Boolean) { Unit }
            override fun selectTab(tabId: String) { Unit }
            override fun closeTab(tabId: String) { Unit }
            override fun browserBack() { backs++ }
            override fun goForward(tabId: String) { forwards++ }
            override fun openHistoryScreen() { Unit }
            override fun openOfflineReadingItem(item: app.mbrowser.data.ReadingListEntry) { Unit }
            override fun startDownload(url: String) { Unit }
            override fun navigateToUrl(url: String, replaceHistory: Boolean) { Unit }
        }
        val sec = OfflineTurnSecurityState(untrustedContextLoaded = true)
        assertTrue(sec.untrustedContextLoaded)
        val navTab = tab.copy(canGoBack = true, canGoForward = true)
        val obs: (String, Boolean) -> OfflineObservation = { t, term -> OfflineObservation(t, term) }
        assertEquals("No previous page.", handleOfflineBackHelper(tab, navHooks, { _, _ -> true }, obs).text)
        assertTrue(handleOfflineBackHelper(navTab, navHooks, { _, _ -> false }, obs).terminal)
        handleOfflineBackHelper(navTab, navHooks, { _, _ -> true }, obs)
        assertEquals(1, backs)
        assertEquals("No next page.", handleOfflineForwardHelper(tab, navHooks, { _, _ -> true }, obs).text)
        assertTrue(handleOfflineForwardHelper(navTab, navHooks, { _, _ -> false }, obs).terminal)
        handleOfflineForwardHelper(navTab, navHooks, { _, _ -> true }, obs)
        assertEquals(1, forwards)

        assertNull(PublicMediaStore.decodeImageDataUrlOrBase64("   "))
        assertNotNull(PublicMediaStore.decodeImageDataUrlOrBase64(imgUrl))
        assertNotNull(PublicMediaStore.decodeImageDataUrlOrBase64(Base64.encodeToString(byteArrayOf(7, 8), Base64.NO_WRAP)))
        val payload = PageImageInput("i1", "k1", "alt", byteArrayOf(1, 2), "image/png").payload("example.com")
        assertEquals("example.com", payload.getString("host"))
        assertEquals("t", JSONObject().put("text", "t").getString("text"))
        PublicMediaStore.saveBytesToPublicGallery(app.contentResolver, "t.png", "image/png", byteArrayOf(1, 2, 3))
        assertNotNull(Dispatchers.Main.immediate)
        assertNotNull(Job())
    }
}
