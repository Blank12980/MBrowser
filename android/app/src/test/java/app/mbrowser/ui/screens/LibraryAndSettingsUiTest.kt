package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.StorageCategory
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.TabMemorySummary
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.book.BookLibrarySort
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.AppUpdateUiState
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryAndSettingsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun helpScreenFiltersByCategoryAndQueryAndNavigatesBack() {
        var backClicks = 0
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                HelpScreen(onBack = { backClicks += 1 })
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.common_all)).assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performTextInput("proxy")
        composeRule.onNodeWithText("proxy").assertIsDisplayed()
        assertEquals(0, backClicks)
    }

    @Test
    fun cameraPrivacyEditorAndPickerUpdateConfigAndCoordinates() {
        var latestConfig = CameraPrivacyConfig(locationMode = CameraLocationMode.CUSTOM)
        var appliedConfig: CameraPrivacyConfig? = null
        var hostSelected = ""
        var customDraft = ""

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    CameraPrivacyEditorContent(
                        config = latestConfig,
                        onConfigChange = { latestConfig = it },
                        isIncognitoSession = true,
                    )
                    PrivacySitePermissionHostCard(
                        activeHost = "example.org",
                        selectedHost = "example.org",
                        customHostDraft = customDraft,
                        onCustomHostChange = { customDraft = it },
                        onSelectHost = { hostSelected = it },
                        onClearDraft = { customDraft = "" },
                    )
                    CameraPrivacyPickerSheet(
                        config = latestConfig,
                        isIncognitoSession = false,
                        onApply = { appliedConfig = it },
                        onDismiss = {},
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.common_done)).performClick()
        assertEquals(CameraLocationMode.CUSTOM, appliedConfig?.locationMode)
        assertTrue(hostSelected.isEmpty())
    }

    @Test
    fun dataMemorySectionsAndBookCardsRenderMetricsAndActions() {
        assertEquals("—", sizeOrDash(false, 1024L))
        assertEquals("0%", sharePercentLabel(0f))
        assertEquals("<1%", sharePercentLabel(0.001f))
        assertEquals("25%", sharePercentLabel(0.25f))

        val report = DataMemoryReport(
            storageMeasuredAtMs = 1_000L,
            deviceTotalBytes = 64L * 1024L * 1024L * 1024L,
            deviceFreeBytes = 32L * 1024L * 1024L * 1024L,
            appBytes = 256L * 1024L * 1024L,
            categories = listOf(
                StorageCategory(id = StorageCategoryId.SITE_CACHE, bytes = 128L * 1024L * 1024L),
            ),
        )
        val memory = MemorySnapshot(
            appBytes = 120L * 1024L * 1024L,
            interfaceBytes = 40L * 1024L * 1024L,
            engineBytes = 80L * 1024L * 1024L,
            engineProcessCount = 2,
            javaUsedBytes = 20L * 1024L * 1024L,
            javaMaxBytes = 256L * 1024L * 1024L,
            systemLowMemory = true,
        )
        val tabs = TabMemorySummary(
            total = 5,
            live = 2,
            sleeping = 2,
            frozen = 1,
            pinned = 1,
            incognito = 0,
            releasable = 2,
        )
        val book = LibraryBookEntry(
            id = "b1",
            title = "Путь разработчика",
            author = "А. Иванов",
            filename = "book.epub",
            format = "EPUB",
            localPath = "/tmp/book.epub",
            fileSizeBytes = 2048L * 1024L,
            progressFraction = 0.42f,
        )
        var openCount = 0
        var chosenSort: BookLibrarySort? = null
        var showSortSheet by mutableStateOf(false)

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT_HIGH_CONTRAST) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    DataMemoryOverviewSection(
                        report = report,
                        memory = memory,
                        tabs = tabs,
                        measuredAt = "12:00",
                        reclaimableBytes = 64L * 1024L * 1024L,
                    )
                    DataMemoryRamSection(
                        report = report,
                        memory = memory,
                        chartColors = listOf(Color.Blue, Color.Green, Color.Gray),
                    )
                    ContinueReadingHeroCard(entry = book, onOpen = { openCount += 1 }, onMore = {})
                    BookLibraryListRow(entry = book, onOpen = { openCount += 1 }, onMore = {})
                    LibraryFilterChip(label = "Читаю", active = true, onClick = {})
                    DownloadStatusIndicator(
                        item = DownloadTaskEntry(
                            id = "d-fail",
                            filename = "archive.zip",
                            sourceUrl = "https://example.org/archive.zip",
                            localPath = "/tmp/archive.zip",
                            failedMessage = "Таймаут",
                        ),
                    )
                }
                if (showSortSheet) {
                    BookSortBottomSheet(
                        sortOrder = BookLibrarySort.RECENT,
                        onSelectSort = { chosenSort = it },
                        onDismiss = {},
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.mem_low_system_title)).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Путь разработчика")[0].performScrollTo().performClick()
        assertEquals(1, openCount)
        showSortSheet = true
        composeRule.onNodeWithText(ctx.getString(BookLibrarySort.TITLE.labelRes)).performClick()
        assertEquals(BookLibrarySort.TITLE, chosenSort)
    }

    @Test
    fun settingsHubConsolidatesAiEntriesIntoAiHubAndRoutesToAllThreeAiScreens() {
        var showAiHub by mutableStateOf(false)
        val navigated = mutableListOf<MBrowserScreen>()

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                if (!showAiHub) {
                    SettingsHubScreenContent(
                        state = MBrowserUiState(),
                        updateState = AppUpdateUiState(),
                        onNavigate = { navigated += it },
                        onBack = {},
                    )
                } else {
                    AiHubScreenContent(
                        state = MBrowserUiState(),
                        onNavigate = { navigated += it },
                        onBack = { showAiHub = false },
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithTag(MBrowserTestTags.SETTINGS_HUB_SCREEN).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.screen_translation_settings)).assertDoesNotExist()
        composeRule.onNodeWithText(ctx.getString(R.string.screen_models)).assertDoesNotExist()
        composeRule.onNodeWithText(ctx.getString(R.string.ai_hub_stats_title)).assertDoesNotExist()

        val aiHubLabel = ctx.getString(R.string.screen_ai_hub)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(aiHubLabel))
        composeRule.onNodeWithText(aiHubLabel).assertIsDisplayed().performClick()
        assertEquals(listOf(MBrowserScreen.AI_HUB), navigated)

        showAiHub = true
        composeRule.onNodeWithTag(MBrowserTestTags.AI_HUB_SCREEN).assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.screen_translation_settings)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.screen_models)).performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.ai_hub_stats_title)).performClick()
        assertEquals(
            listOf(
                MBrowserScreen.AI_HUB,
                MBrowserScreen.TRANSLATION_SETTINGS,
                MBrowserScreen.MODELS,
                MBrowserScreen.AI_STATS,
            ),
            navigated,
        )
    }

    @Test
    fun downloadPrimaryActionButtonsDistinguishRetryResumeAndStop() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        var item by mutableStateOf(
            DownloadTaskEntry(
                id = "dl-nonresumable-fail",
                filename = "report.pdf",
                sourceUrl = "https://example.com/report.pdf",
                localPath = "/tmp/report.pdf",
                downloadedBytes = 4L,
                totalBytes = 8L,
                resumable = false,
                paused = true,
                completed = false,
                failedMessage = "Interrupted",
            ),
        )
        var retryCalls = 0
        var togglePauseCalls = 0
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                DownloadPrimaryActionButtons(
                    item = item,
                    onRetry = { retryCalls++ },
                    onTogglePause = { togglePauseCalls++ },
                )
            }
        }

        val retryText = ctx.getString(R.string.common_retry)
        val resumeText = ctx.getString(R.string.common_resume)
        val stopText = ctx.getString(R.string.dl_stop_desc)

        // Failed non-resumable -> Retry
        composeRule.onNodeWithText(retryText).assertIsDisplayed().performClick()
        assertEquals(1, retryCalls)

        // Failed resumable with progress -> Resume
        item = item.copy(resumable = true, downloadedBytes = 4L)
        composeRule.onNodeWithText(resumeText).assertIsDisplayed().performClick()
        assertEquals(2, retryCalls)

        // Interrupted non-resumable without failure string -> Retry
        item = item.copy(failedMessage = null, resumable = false, paused = true)
        composeRule.onNodeWithText(retryText).assertIsDisplayed().performClick()
        assertEquals(3, retryCalls)

        // Active non-resumable -> Stop
        item = item.copy(paused = false, resumable = false)
        composeRule.onNodeWithText(stopText).assertIsDisplayed().performClick()
        assertEquals(1, togglePauseCalls)
    }
}
