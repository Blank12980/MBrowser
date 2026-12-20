package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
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

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithTag(MBrowserTestTags.BOTTOM_DOCK).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.TRANSLATION_BAR_STRIP).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_ADDRESS_PILL).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_SITE_INFO_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_RELOAD_OR_STOP_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_TABS_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_AGENT_BUTTON).performClick()
        composeRule.onNodeWithTag(MBrowserTestTags.DOCK_MENU_BUTTON).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.dock_original)).performClick()
        composeRule.onNodeWithContentDescription(ctx.getString(R.string.dock_translation_settings)).performClick()
        composeRule.onNodeWithContentDescription(ctx.getString(R.string.dock_collapse_translation_bar)).performClick()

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

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.strip_copy_missing_title)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.strip_open_original)).performClick()
        assertEquals(1, originalClicks)

        mode = "incognito"
        composeRule.onNodeWithText(ctx.getString(R.string.strip_new_incognito_tab)).assertIsDisplayed()

        mode = "sleeping"
        composeRule.onNodeWithText(ctx.getString(R.string.strip_sleeping_tab)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.common_resume)).performClick()
        assertEquals(1, resumeClicks)

        mode = "error"
        composeRule.onNodeWithText(ctx.getString(R.string.strip_route_unavailable)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.common_retry)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.strip_proxy_settings)).performClick()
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
            activeTabId = "t1",
            readerArticlesByTab = mapOf(
                "t1" to app.mbrowser.data.ReaderArticleContent(
                    title = "Заголовок статьи",
                    url = "https://news.example.org/story",
                    blocks = listOf("Первый абзац текста.", "Второй абзац текста."),
                ),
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

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.strip_translate_action)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.common_copy)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.addr_paste_short)).performClick()
        assertEquals(1, translateClicks)
        assertEquals(1, copyClicks)
        assertEquals(1, pasteClicks)

        composeRule.onNodeWithTag(MBrowserTestTags.READER_MODE_SURFACE).assertIsDisplayed()
        composeRule.onNodeWithText("Заголовок статьи").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(ctx.getString(R.string.common_back)).performClick()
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

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithTag(MBrowserTestTags.PAGE_LOADER_OVERLAY).assertIsDisplayed()
        composeRule.onNodeWithTag(MBrowserTestTags.PAGE_LOADER_SHOW_NOW_BUTTON).performClick()
        assertTrue(revealed)

        composeRule.onNodeWithText("Подтвердите действие").assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.common_confirm)).performClick()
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

    @Test
    fun browserMenuUsesUnifiedTranslateTileOnHomeAndWebPagesWithoutSpeechRow() {
        val webTab = BrowserTabState(
            id = "t-manga",
            profileId = "default",
            url = "https://example.org/manga",
            title = "Манга",
        )
        var isHome by mutableStateOf(false)
        var translatorClicks = 0

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                BrowserMenuSheetContent(
                    state = MBrowserUiState(
                        tabs = listOf(webTab),
                        activeTabId = webTab.id,
                        showNewTabHome = isHome,
                    ),
                    dubbingActive = false,
                    siteZoomPct = 100,
                    callbacks = BrowserMenuCallbacks(onOpenTranslator = { translatorClicks += 1 }),
                )
            }
        }

        composeRule.onNodeWithTag(MBrowserTestTags.MENU_TRANSLATE_TILE).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Speech translation").assertDoesNotExist()
        assertEquals(1, translatorClicks)

        isHome = true
        composeRule.onNodeWithTag(MBrowserTestTags.MENU_TRANSLATE_TILE).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Speech translation").assertDoesNotExist()
        assertEquals(2, translatorClicks)
    }

    @Test
    fun translatorSheetSwitchesThreeTabsAndRunsQuickTextAndFileActions() {
        assertEquals(0, defaultTranslatorTabIndex(showNewTabHome = false, dubbingActive = false))
        assertEquals(1, defaultTranslatorTabIndex(showNewTabHome = true, dubbingActive = false))
        assertEquals(1, defaultTranslatorTabIndex(showNewTabHome = false, dubbingActive = true))

        var copiedResult = ""
        var agentQuote = ""
        var imagePickerClicks = 0
        var docPickerClicks = 0

        composeRule.setContent {
            var activeTab by remember { mutableIntStateOf(0) }
            var lang by remember { mutableStateOf("ru") }
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                TranslatorSheetContainer(
                    title = "Перевод",
                    showSettingsAction = true,
                    activeTab = activeTab,
                    onSelectTab = { activeTab = it },
                    onOpenTranslationSettings = {},
                    onDismiss = {},
                ) {
                    when (activeTab) {
                        0 -> Text("Превью страницы")
                        1 -> DubbingForm(
                            state = MBrowserUiState(),
                            file = false,
                            onStart = { _, _ -> },
                            onCatalog = {},
                        )
                        else -> TranslatorQuickTextAndFilesContent(
                            defaultTargetLanguage = "ru",
                            lang = lang,
                            onLangChange = { lang = it },
                            onTranslateSnippet = { _, _ -> Result.success("Привет, мир") },
                            onReadClipboard = { "" },
                            onCopyResult = { copiedResult = it },
                            onAskAgent = { agentQuote = it },
                            onPickImage = { imagePickerClicks += 1 },
                            onPickDocument = { docPickerClicks += 1 },
                        )
                    }
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithTag(MBrowserTestTags.TRANSLATOR_SHEET).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_tab_page)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_tab_speech)).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_tab_text_files)).assertIsDisplayed()

        composeRule.onNodeWithText(ctx.getString(R.string.tr_tab_speech)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_mode_offline)).assertIsDisplayed()

        composeRule.onNodeWithText(ctx.getString(R.string.tr_tab_text_files)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextInput("Hello world")
        composeRule.onNodeWithText(ctx.getString(R.string.tr_quick_translate_btn)).performScrollTo().performClick()
        composeRule.onNodeWithText("Привет, мир").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(ctx.getString(R.string.common_copy)).performScrollTo().performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.strip_to_chat)).performScrollTo().performClick()
        assertEquals("Привет, мир", copiedResult)
        assertEquals("Привет, мир", agentQuote)

        composeRule.onNodeWithText(ctx.getString(R.string.tr_translate_photo_comic)).performScrollTo().performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.tr_open_doc_book)).performScrollTo().performClick()
        assertEquals(1, imagePickerClicks)
        assertEquals(1, docPickerClicks)
    }

    @Test
    fun findInPageBarDistinguishesMatchesZeroMatchesAndErrorState() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var findState by mutableStateOf(
            app.mbrowser.viewmodel.FindInPageState(visible = true, query = "needle", current = 1, total = 5, found = true),
        )
        composeRule.setContent {
            MBrowserTheme {
                BrowserFindInPageBar(
                    findState = findState,
                    onQueryChange = {},
                    onNext = {},
                    onPrev = {},
                    onToggleCase = {},
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithTag(MBrowserTestTags.FIND_IN_PAGE_COUNT).assertTextEquals("1/5")

        findState = findState.copy(current = 0, total = 0, found = false, failed = false)
        composeRule.onNodeWithTag(MBrowserTestTags.FIND_IN_PAGE_COUNT).assertTextEquals("0/0")

        findState = findState.copy(current = 0, total = 0, found = false, failed = true)
        composeRule.onNodeWithTag(MBrowserTestTags.FIND_IN_PAGE_COUNT).assertTextEquals(ctx.getString(R.string.common_error))
    }
}
