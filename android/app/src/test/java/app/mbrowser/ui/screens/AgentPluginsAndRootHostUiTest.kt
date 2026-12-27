package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.RootBottomStatusOverlay
import app.mbrowser.ui.RootOverlaysHost
import app.mbrowser.ui.RootScreenRouter
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.MBrowserScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class AgentPluginsAndRootHostUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun agentPanelsPluginDetailPointImageAndRootHostsRender() = withReadyTestViewModel { _, vm ->
        val msgs = listOf(
            AgentChatMessage(id = "u1", isUser = true, text = "Summarize this page"),
            AgentChatMessage(id = "a1", isUser = false, text = "Here is the summary."),
        )
        val conv = AgentConversation(id = "conv-1", title = "Demo Chat", messages = msgs)
        val rawState = vm.uiState.value
        val baseState = rawState.copy(
            agentConversations = listOf(conv),
            activeAgentConversationId = "conv-1",
        )
        val pointImg = PointImageContextState(
            imageId = "img-1",
            imageUrl = "https://example.com/pic.png",
            contextId = "ctx-1",
            targetLanguage = "ru",
        )
        val downloadsFlow = MutableStateFlow(emptyList<app.mbrowser.data.DownloadTaskEntry>())
        val archiveFlow = MutableStateFlow(emptyMap<String, app.mbrowser.viewmodel.ArchiveProgress>())
        val modelDlFlow = MutableStateFlow(emptyMap<String, app.mbrowser.engine.translation.ModelTransferProgress>())
        val modelImpFlow = MutableStateFlow(emptyMap<String, app.mbrowser.engine.translation.ModelTransferProgress>())
        var step by mutableIntStateOf(0)
        var promptDraft by mutableStateOf("Hello agent")
        var historySearch by mutableStateOf("")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                val screenState = rememberSaveableStateHolder()
                val showMenu = remember { mutableStateOf(false) }
                val showProxy = remember { mutableStateOf(false) }
                val showTranslator = remember { mutableStateOf(false) }
                val showSiteInfo = remember { mutableStateOf(false) }
                val showReader = remember { mutableStateOf(false) }
                val showAiLogOpts = remember { mutableStateOf(false) }
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> AgentScreen(baseState, vm, onClose = { Unit })
                        1 -> AgentMessagesPane(
                            state = baseState,
                            viewModel = vm,
                            hostDomain = "example.com",
                            offlineAgentSelected = false,
                            expandedPatchId = null,
                            onTogglePatch = { Unit },
                            onPendingPatch = { Unit },
                            onPreviewImage = { Unit },
                            onPickAvatar = { Unit },
                            onNewChat = { Unit },
                        )
                        2 -> AgentHistoryPanel(baseState, vm, historySearch, { historySearch = it }, { Unit })
                        3 -> AgentModelPickerSheet(baseState, vm, baseState.aiModels, false, onDismiss = { Unit })
                        4 -> VoiceInlinePopup(onClose = { Unit }, onInsertText = { promptDraft = it })
                        5 -> PluginDetailScreen(vm, onBack = { Unit })
                        6 -> PointImageDialog(pointImg, vm)
                        7 -> RootScreenRouter(
                            state = baseState.copy(activeScreen = MBrowserScreen.SETTINGS_HUB),
                            viewModel = vm,
                            screenState = screenState,
                            onBack = { Unit },
                            onOpenSiteInfo = { Unit },
                            onOpenAiLogOptions = { Unit },
                        )
                        8 -> RootScreenRouter(
                            state = baseState.copy(activeScreen = MBrowserScreen.TABS),
                            viewModel = vm,
                            screenState = screenState,
                            onBack = { Unit },
                            onOpenSiteInfo = { Unit },
                            onOpenAiLogOptions = { Unit },
                        )
                        9 -> RootScreenRouter(
                            state = baseState.copy(activeScreen = MBrowserScreen.AI_HUB),
                            viewModel = vm,
                            screenState = screenState,
                            onBack = { Unit },
                            onOpenSiteInfo = { Unit },
                            onOpenAiLogOptions = { Unit },
                        )
                        10 -> RootOverlaysHost(
                            state = baseState,
                            viewModel = vm,
                            showMenuSheet = showMenu,
                            showProxySiteDialog = showProxy,
                            showTranslatorSheet = showTranslator,
                            showSiteInfoSheet = showSiteInfo,
                            showReaderSettings = showReader,
                            showAiLogOptionsSheet = showAiLogOpts,
                        )
                        11 -> RootBottomStatusOverlay(
                            state = baseState.copy(statusBanner = "Status ready"),
                            downloadsFlow = downloadsFlow,
                            archiveProgressFlow = archiveFlow,
                            modelDownloadFlow = modelDlFlow,
                            modelImportFlow = modelImpFlow,
                            onOpenDownloads = { Unit },
                            onOpenTranslationModels = { Unit },
                            onUndo = { Unit },
                            onDismissUndo = { Unit },
                            onDismissBanner = { Unit },
                        )
                    }
                }
            }
        }
        (0..11).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(promptDraft.isNotBlank())
        assertTrue(composeRule.onAllNodesWithText("Status ready", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
