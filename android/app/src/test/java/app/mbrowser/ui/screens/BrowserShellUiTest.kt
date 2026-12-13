package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.ThemePreference
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.WebAllowPromptKind
import app.mbrowser.engine.WebChoiceOption
import app.mbrowser.engine.WebChoiceType
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.StartupPhase
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrowserShellUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bottomBrowserDockAndTranslationStripDispatchAllCallbacks() {
        val activeTab = BrowserTabState(
            id = "t1",
            profileId = "default",
            url = "https://example.org/news",
            title = "Новости",
            translationMode = TranslationMode.MODE_A_TEXT_CHUNKS,
            targetLanguage = "ru",
        )
        val state = MBrowserUiState(
            tabs = listOf(activeTab),
            activeTabId = "t1",
            showNewTabHome = false,
        )
        var addressClicks = 0
        var siteInfoClicks = 0
        var reloadClicks = 0
        var tabsClicks = 0
        var agentClicks = 0
        var menuClicks = 0
        var toggleOrigClicks = 0
        var openTranslatorClicks = 0
        var hideBarClicks = 0

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                BottomBrowserDock(
                    state = state,
                    isOffline = false,
                    isLoading = false,
                    pageProgress = MutableStateFlow(50),
                    translationProgress = MutableStateFlow(state.translationProgress),
                    overlayKeyboard = false,
                    onOpenAddressEditor = { addressClicks += 1 },
                    onOpenSiteInfo = { siteInfoClicks += 1 },
                    onReloadOrStop = { reloadClicks += 1 },
                    onBack = {},
                    onForward = {},
                    onOpenTabs = { tabsClicks += 1 },
                    onOpenAgent = { agentClicks += 1 },
                    onOpenMenu = { menuClicks += 1 },
                    onToggleTranslationOriginal = { toggleOrigClicks += 1 },
                    onOpenTranslator = { openTranslatorClicks += 1 },
                    onAbortTranslation = {},
                    onHideTranslationBar = { hideBarClicks += 1 },
                )
            }
        }

        composeRule.onNodeWithTag(MBrowserTestTags.BOTTOM_DOCK).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.TRANSLATION_BAR_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_ADDRESS_PILL).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_SITE_INFO_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_RELOAD_OR_STOP_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_TABS_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_AGENT_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_MENU_BUTTON).performClick()
        composeRule.onNodeWithText("Оригинал").performClick()
        composeRule.onNodeWithContentDescription("Параметры перевода").performClick()
        composeRule.onNodeWithContentDescription("Свернуть плашку перевода").performClick()

        assertEquals(1, addressClicks)
        assertEquals(1, siteInfoClicks)
        assertEquals(1, reloadClicks)
        assertEquals(1, tabsClicks)
        assertEquals(1, agentClicks)
        assertEquals(1, menuClicks)
        assertEquals(1, toggleOrigClicks)
        assertEquals(1, openTranslatorClicks)
        assertEquals(1, hideBarClicks)
    }

    @Test
    fun offlineSleepingIncognitoAndErrorOverlaysRenderAndTriggerActions() {
        var mode by mutableStateOf("missing")
        var retryClicks = 0
        var proxySettingsClicks = 0
        var cachedClicks = 0
        var resumeClicks = 0
        var originalClicks = 0

        val errorTab = BrowserTabState(
            id = "err",
            profileId = "default",
            url = "https://unreachable.test/page",
            lastLoadError = "PR_CONNECT_RESET_ERROR",
            lastErrorIsProxy = true,
        )

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                when (mode) {
                    "missing" -> MissingOfflineStateView(
                        entry = ReadingListEntry(id = "r1", url = "https://example.com", title = "Архив"),
                        onOpenOriginal = { originalClicks += 1 },
                        onBack = {},
                    )
                    "incognito" -> IncognitoNewTabStateView(visibleDockDp = 56.dp)
                    "sleeping" -> SleepingTabStateView(
                        title = "Спящая статья",
                        visibleDockDp = 56.dp,
                        onResume = { resumeClicks += 1 },
                    )
                    else -> TabLoadErrorOverlay(
                        activeTab = errorTab,
                        visibleDockDp = 56.dp,
                        onRetry = { retryClicks += 1 },
                        onOpenProxySettings = { proxySettingsClicks += 1 },
                        onOpenCached = { cachedClicks += 1 },
                    )
                }
            }
        }

        composeRule.onNodeWithText("Файл копии недоступен").assertIsDisplayed()
        composeRule.onNodeWithText("Открыть оригинал").performClick()
        assertEquals(1, originalClicks)

        mode = "incognito"
        composeRule.onNodeWithText("Новая вкладка инкогнито").assertIsDisplayed()

        mode = "sleeping"
        composeRule.onNodeWithText("Спящая вкладка").assertIsDisplayed()
        composeRule.onNodeWithText("Возобновить").performClick()
        assertEquals(1, resumeClicks)

        mode = "error"
        composeRule.onNodeWithText("Прокси недоступен").assertIsDisplayed()
        composeRule.onNodeWithText("Повторить").performClick()
        composeRule.onNodeWithText("Настройки прокси").performClick()
        assertEquals(1, retryClicks)
        assertEquals(1, proxySettingsClicks)
        assertEquals(0, cachedClicks)
    }

    @Test
    fun textSelectionReaderModeBrandAndWallpapersRenderCleanly() {
        var translateClicks = 0
        var copyClicks = 0
        var pasteClicks = 0
        var exitReaderClicks = 0
        val readerState = MBrowserUiState(
            readerArticle = app.mbrowser.data.ReaderArticleContent(
                title = "Заголовок статьи",
                url = "https://news.example.org/story",
                blocks = listOf("Первый абзац текста.", "Второй абзац текста."),
            ),
        )

        composeRule.setContent {
            MBrowserTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    MBrowserMark(modifier = Modifier.size(32.dp))
                    Box(modifier = Modifier.size(120.dp)) {
                        BrowserStartup(phase = StartupPhase.PROFILE)
                    }
                    CoastThumbnail(modifier = Modifier.size(48.dp))
                    TextSelectionActionsBar(
                        selection = ActiveTextSelection(text = "Sample text", isEditable = true),
                        visibleDockDp = 0.dp,
                        overlayKeyboard = false,
                        onTranslate = { translateClicks += 1 },
                        onAskAgent = {},
                        onCopy = { copyClicks += 1 },
                        onPaste = { pasteClicks += 1 },
                        onClear = {},
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        ReaderModeSurface(
                            state = readerState,
                            onExitReader = { exitReaderClicks += 1 },
                            onOpenSettings = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Перевести").performClick()
        composeRule.onNodeWithText("Копировать").performClick()
        composeRule.onNodeWithText("Вставить").performClick()
        assertEquals(1, translateClicks)
        assertEquals(1, copyClicks)
        assertEquals(1, pasteClicks)

        composeRule.onNodeWithTag(MBrowserTestTags.READER_MODE_SURFACE).assertIsDisplayed()
        composeRule.onNodeWithText("Заголовок статьи").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Назад").performClick()
        assertEquals(1, exitReaderClicks)
    }

    @Test
    fun pageLoaderOverlayAndWebPromptsHandleUserActions() {
        var confirmed = false
        var dismissedId = ""
        val promptFlow = MutableStateFlow<WebPromptRequest?>(
            WebPromptRequest.Confirm(
                id = "p1",
                tabId = "t1",
                title = "Подтвердите действие",
                message = "Открыть внешний ресурс?",
                onConfirm = { confirmed = it },
                onDismiss = { dismissedId = "p1" },
            ),
        )
        val loadFlow = MutableStateFlow<PageLoadState?>(
            PageLoadState(
                tabId = "t1",
                targetUrl = "https://example.com",
                host = "example.com",
                routeLabel = "Прямой",
                startedAtMs = 1_000L,
                progress = 40,
            ),
        )
        var revealed = false

        composeRule.setContent {
            MBrowserTheme {
                ActivePageLoadOverlay(
                    loadFlow = loadFlow,
                    onStop = {},
                    onRetry = {},
                    onRevealPage = { revealed = true },
                )
                WebPromptHost(
                    promptFlow = promptFlow,
                    onClearPrompt = { dismissedId = it },
                )
            }
        }

        composeRule.onNodeWithTag(MBrowserTestTags.PAGE_LOADER_OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.PAGE_LOADER_SHOW_NOW_BUTTON).performClick()
        assertTrue(revealed)

        composeRule.onNodeWithText("Подтвердите действие").assertIsDisplayed()
        composeRule.onNodeWithText("Подтвердить").performClick()
        assertTrue(confirmed)
        assertEquals("p1", dismissedId)

        promptFlow.value = WebPromptRequest.Choice(
            id = "p2",
            tabId = "t1",
            title = "Выберите вариант",
            message = "",
            type = WebChoiceType.SINGLE,
            choices = listOf(WebChoiceOption(id = "c1", label = "Пункт Альфа", selected = true)),
            onConfirmSingle = {},
            onConfirmMultiple = {},
            onDismiss = {},
        )
        composeRule.onNodeWithText("Пункт Альфа").assertIsDisplayed()

        promptFlow.value = WebPromptRequest.Color(
            id = "p3",
            tabId = "t1",
            title = "Цвет акцента",
            defaultValue = "#155b5d",
            predefinedValues = listOf("#155b5d", "#dc2626"),
            onConfirm = {},
            onDismiss = {},
        )
        composeRule.onNodeWithText("Цвет акцента").assertIsDisplayed()

        promptFlow.value = WebPromptRequest.AllowOrDenyPrompt(
            id = "p4",
            tabId = "t1",
            kind = WebAllowPromptKind.POPUP,
            title = "Запрос разрешения",
            message = "Разрешить доступ?",
            targetUri = "https://example.com",
            onDecision = {},
            onDismiss = {},
        )
        composeRule.onNodeWithText("Запрос разрешения").assertIsDisplayed()
    }
}
