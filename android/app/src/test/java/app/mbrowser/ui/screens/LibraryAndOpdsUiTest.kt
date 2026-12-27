package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsLink
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.LibrarySubTab
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class LibraryAndOpdsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun libraryScreenSectionsAndOpdsSheetsRenderPopulatedState() = withReadyTestViewModel { _, vm ->
        val sampleBook = LibraryBookEntry(
            id = "bk-1",
            title = "Clean Kotlin",
            author = "Author One",
            filename = "clean.epub",
            format = "EPUB",
            localPath = "/tmp/clean.epub",
            fileSizeBytes = 204_800L,
            progressFraction = 0.42f,
            currentLocationLabel = "Ch 2",
        )
        val sampleReading = ReadingListEntry(
            id = "rl-1",
            title = "Saved Guide",
            url = "https://example.com/guide",
            savedScrollPct = 65,
        )
        val sampleHistory = HistoryEntry(
            id = "h-1",
            title = "Example Home",
            url = "https://example.com/",
            host = "example.com",
            visitedAtMs = System.currentTimeMillis(),
        )
        val sampleDownload = DownloadTaskEntry(
            id = "dl-1",
            filename = "archive.zip",
            sourceUrl = "https://example.com/archive.zip",
            localPath = "/tmp/archive.zip",
            totalBytes = 10_000L,
            downloadedBytes = 5_000L,
        )
        val samplePass = PasswordVaultEntry(
            id = "pw-1",
            domain = "example.com",
            username = "alice",
            password = "secret",
        )
        val baseState = vm.uiState.value.copy(
            libraryBooks = listOf(sampleBook),
            readingList = listOf(sampleReading),
            history = listOf(sampleHistory),
            downloads = listOf(sampleDownload),
            passwords = listOf(samplePass),
        )
        val opdsEntry = OpdsEntry(
            id = "opds-1",
            title = "Public Domain Novel",
            authors = listOf("Classic Author"),
            summary = "A public domain classic ready to download.",
            acquisitionLinks = listOf(
                OpdsLink("https://example.org/book.epub", type = "application/epub+zip"),
            ),
        )
        val tabLabels = LibrarySubTab.entries.map { it.name }
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> LibraryScreen(baseState.copy(activeLibraryTab = LibrarySubTab.BOOKMARKS), vm, onBack = { Unit })
                        1 -> LibraryBooksSection(baseState, vm, 16.dp, tabLabels, 1, { Unit }, { Unit })
                        2 -> LibraryOpdsSection(baseState, vm, 16.dp, tabLabels, 2, { Unit }, false, { Unit }, { Unit })
                        3 -> ReadingListSection(baseState, vm, 16.dp, tabLabels, 3, { Unit })
                        4 -> HistorySection(baseState, vm, 16.dp, tabLabels, 4, { Unit }, emptySet(), { Unit }, false, { Unit })
                        5 -> DownloadsSection(baseState, vm, 16.dp, tabLabels, 5, { Unit })
                        6 -> PasswordsSection(baseState, vm, 16.dp, tabLabels, 6, { Unit }, false, { Unit })
                        7 -> AddOpdsCatalogSheet(onAdd = { _, _, _, _ -> Unit }, onDismiss = { Unit })
                        8 -> OpdsCredentialsSheet("Demo OPDS", onSave = { _, _ -> Unit }, onDismiss = { Unit })
                        9 -> OpdsEntryDetailSheet(opdsEntry, downloadingHref = null, onDownload = { _, _, _ -> Unit }, onDismiss = { Unit })
                    }
                }
            }
        }
        (0..9).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(composeRule.onAllNodesWithText("Public Domain Novel", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
