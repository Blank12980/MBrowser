package app.mbrowser.ui.screens

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class BooksAndNarrationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun samplePngBytes(): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
    }

    private fun sampleBook(): LocalDocument {
        val png = samplePngBytes()
        val sec1 = DocumentSection(
            title = "Chapter One",
            text = "Opening line of the story. Second line for reading.",
            level = 0,
            id = "c1",
            paragraphs = listOf(
                BookParagraph("Chapter Title", BookParagraphKind.SUBTITLE),
                BookParagraph("Opening line of the story.", BookParagraphKind.NORMAL, footnoteIds = listOf("fn1")),
                BookParagraph("An epigraph quote.", BookParagraphKind.EPIGRAPH),
                BookParagraph("", BookParagraphKind.IMAGE, imageId = "img1"),
                BookParagraph("Second line of prose.", BookParagraphKind.NORMAL),
            ),
        )
        val sec2 = DocumentSection(
            title = "Chapter Two",
            text = "Another chapter starts here.",
            level = 1,
            id = "c2",
            paragraphs = listOf(
                BookParagraph("Another chapter starts here.", BookParagraphKind.NORMAL),
            ),
        )
        return LocalDocument(
            sections = listOf(sec1, sec2),
            format = DocumentFormat.BOOK,
            images = listOf(DocumentImage("img1", png, "Illustration")),
            bookMeta = BookMetadata(
                title = "Sample Novel",
                authors = listOf("Ada Writer"),
                annotation = "A concise test novel annotation.",
                coverImageId = "img1",
                language = "en",
                sequenceName = "Test Series",
                sequenceNumber = "1",
                footnotes = mapOf("fn1" to "Footnote explanation text."),
                totalChars = 240,
            ),
        )
    }

    private fun sampleBookState(): BookReadingState = BookReadingState(
        bookId = "sample-book",
        bookTitle = "Sample Novel",
        lastSectionIndex = 0,
        lastParagraphIndex = 1,
        overallProgressFraction = 0.35f,
        bookmarks = listOf(BookBookmark("bm1", 0, "Chapter One", 1, "Opening line of the story.")),
        notes = listOf(BookNote("n1", 0, "Chapter One", 1, "Opening line", "Key motif", "accent")),
    )

    @Test
    fun richBookViewerParagraphAndDictionarySheetsRenderAndInteract() {
        val doc = sampleBook()
        val state = sampleBookState()
        val officeDoc = LocalDocument(
            sections = listOf(DocumentSection("Section A", "Report paragraph text.", rows = listOf(listOf("H1", "H2"), listOf("V1", "V2")))),
            format = DocumentFormat.WORD_DOC,
        )
        var step by mutableIntStateOf(0)
        var savedNote = false
        var toggledBookmark = false
        val paraTarget = SelectedParagraphTarget(0, "Chapter One", 1, doc.sections[0].paragraphs[1])
        val noteTarget = EditingNoteTarget(state.notes.first(), 0, "Chapter One", 1, "Opening line")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> RichBookAndOfficeViewer(
                            docName = "novel.epub",
                            document = doc,
                            currentSectionIdx = 0,
                            onSectionChange = { Unit },
                            editMode = false,
                            editableSections = doc.sections,
                            onEditableSectionsChange = { Unit },
                            onOpenImage = { Unit },
                            readingMode = BookReadingMode.CONTINUOUS_FEED,
                            bookState = state,
                            searchQuery = "Opening",
                            activeNarrationSectionIdx = 0,
                            activeNarrationParagraphs = 1..1,
                        )
                        1 -> RichBookAndOfficeViewer(
                            docName = "novel.epub",
                            document = doc,
                            currentSectionIdx = 0,
                            onSectionChange = { Unit },
                            editMode = false,
                            editableSections = doc.sections,
                            onEditableSectionsChange = { Unit },
                            onOpenImage = { Unit },
                            readingMode = BookReadingMode.BY_CHAPTER,
                            readerTheme = BookReaderTheme.SEPIA,
                            serifFont = false,
                            dictionaryTapMode = true,
                            bookState = state,
                        )
                        2 -> RichBookAndOfficeViewer(
                            docName = "report.docx",
                            document = officeDoc,
                            currentSectionIdx = 0,
                            onSectionChange = { Unit },
                            editMode = false,
                            editableSections = officeDoc.sections,
                            onEditableSectionsChange = { Unit },
                            onOpenImage = { Unit },
                        )
                        3 -> BookParagraphActionsSheet(
                            target = paraTarget,
                            bookState = state,
                            hasAddOrUpdateNote = true,
                            hasToggleBookmark = true,
                            hasNarrateFromPosition = true,
                            onAddNoteClick = { Unit },
                            onEditNoteClick = { Unit },
                            onToggleBookmarkClick = { toggledBookmark = true },
                            onNarrateClick = { Unit },
                            onTranslateSnippet = { Result.success("Перевод") },
                            onAskAi = { Unit },
                            onCopyText = { Unit },
                            onDismiss = { Unit },
                            onLookupWord = { Unit },
                        )
                        4 -> BookNoteEditorSheet(
                            target = noteTarget,
                            onSave = { _, _ -> savedNote = true },
                            onDelete = { Unit },
                            onDismiss = { Unit },
                        )
                        5 -> BookFootnoteSheet("fn1", doc, onDismiss = { Unit })
                        6 -> BookWordDictionarySheet(
                            word = "story",
                            onTranslateSnippet = { Result.success("история") },
                            onAskAi = { Unit },
                            onCopyWord = { Unit },
                            onDismiss = { Unit },
                        )
                    }
                }
            }
        }
        composeRule.advanceStep { step = 0 }
        assertTrue(composeRule.onAllNodesWithText("Opening line", substring = true).fetchSemanticsNodes().isNotEmpty())
        composeRule.advanceStep { step = 1 }
        composeRule.advanceStep { step = 2 }
        composeRule.advanceStep { step = 3 }
        composeRule.advanceStep { step = 4 }
        composeRule.onNodeWithText("Save").performClick()
        assertTrue(savedNote)
        composeRule.advanceStep { step = 5 }
        assertTrue(composeRule.onAllNodesWithText("Footnote explanation text.", substring = true).fetchSemanticsNodes().isNotEmpty())
        composeRule.advanceStep { step = 6 }
    }

    @Test
    fun narrationSheetsAndBookNavigationSettingsRenderAllStates() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val doc = sampleBook()
        val state = sampleBookState()
        val prefs = app.getSharedPreferences("test_book_prefs", Context.MODE_PRIVATE)
        val chunkStore = BookAudioChunkStore(app.cacheDir)
        val ttsModel = AiModelConfig(
            id = "tts-1",
            modelId = "tts-model",
            displayName = "Test TTS",
            apiKeyId = "k1",
            role = AiModelRole.TTS,
        )
        val voice = TtsVoice(id = "v1", name = "Nova", voiceId = "nova", supportedModelIds = listOf("tts-1"))
        val pipeline = ResolvedBookTtsPipeline(
            ttsModel = ttsModel,
            ttsEndpoint = TtsEndpointConfig("OpenAI", "https://api.example.com/v1", "k", "tts-model", voiceId = "nova"),
            llmEndpoint = null,
            skillName = "Default",
            skillContent = "",
            chunkMinChars = 100,
            chunkMaxChars = 400,
            voice = voice,
            effectiveVoiceLabel = "Nova",
        )
        val controller = BookNarrationController(
            context = app,
            bookId = "sample-book",
            bookTitle = "Sample Novel",
            sections = doc.sections,
            chunkStore = chunkStore,
            resolvePipeline = { _, _ -> pipeline },
            onTelemetryLogs = { Unit },
            onActiveSectionChanged = { Unit },
            onPersistAudioPosition = { _, _, _, _ -> Unit },
        )
        var step by mutableIntStateOf(0)
        try {
            val mdDoc = LocalDocument(
                sections = listOf(DocumentSection("Notes", "# Heading 1\n## Heading 2\nBody")),
                format = DocumentFormat.MARKDOWN,
            )
            composeRule.mainClock.autoAdvance = false
            composeRule.setContent {
                MBrowserTheme(preference = ThemePreference.LIGHT) {
                    Box(Modifier.fillMaxSize()) {
                        when (step) {
                            0 -> BookNarrationSheet(
                                narrationState = BookNarrationState(phase = BookNarrationPhase.IDLE),
                                sectionTitle = "Chapter One",
                                currentParagraphIndex = 0,
                                ttsModels = emptyList(),
                                activePipeline = null,
                                controller = controller,
                                onOpenModelsSettings = { Unit },
                                onDismiss = { Unit },
                                onOpenModelCatalog = { Unit },
                            )
                            1 -> BookNarrationSheet(
                                narrationState = BookNarrationState(
                                    phase = BookNarrationPhase.PLAYING,
                                    visible = true,
                                    sectionIndex = 0,
                                    chunkIndex = 1,
                                    totalChunksInSection = 4,
                                    positionMs = 15_000L,
                                    durationMs = 60_000L,
                                    bufferedAheadMs = 90_000L,
                                    bufferedAheadChunks = 3,
                                    currentChunkRawText = "Raw chunk line",
                                    currentChunkMarkedText = "[calm] Raw chunk line",
                                    currentChunkEmotion = "calm",
                                    totalBookCachedChunks = 2,
                                    totalBookCachedBytes = 128_000L,
                                ),
                                sectionTitle = "Chapter One",
                                currentParagraphIndex = 1,
                                ttsModels = listOf(ttsModel),
                                availableVoices = listOf(voice),
                                activePipeline = pipeline,
                                controller = controller,
                                onOpenModelsSettings = { Unit },
                                onDismiss = { Unit },
                            )
                            2 -> BookNarrationMiniBar(
                                narrationState = BookNarrationState(
                                    phase = BookNarrationPhase.PLAYING,
                                    visible = true,
                                    positionMs = 5_000L,
                                    durationMs = 30_000L,
                                    totalChunksInSection = 3,
                                ),
                                sectionTitle = "Chapter One",
                                controller = controller,
                                onOpenSheet = { Unit },
                                onCloseBar = { Unit },
                            )
                            3 -> LocalBookNavigationSheet(
                                doc = doc,
                                sourceName = "novel.epub",
                                bookState = state,
                                currentPage = 0,
                                visibleBookPara = 0,
                                contentsInitialTab = 0,
                                onJumpTo = { _, _ -> Unit },
                                onToggleBookmarkAt = { _, _, _, _ -> Unit },
                                onDeleteBookmark = { Unit },
                                onDeleteNote = { Unit },
                                onShareNotes = { Unit },
                                onDismiss = { Unit },
                            )
                            4 -> LocalBookNavigationSheet(
                                doc = doc,
                                sourceName = "novel.epub",
                                bookState = state,
                                currentPage = 0,
                                visibleBookPara = 0,
                                contentsInitialTab = 1,
                                onJumpTo = { _, _ -> Unit },
                                onToggleBookmarkAt = { _, _, _, _ -> Unit },
                                onDeleteBookmark = { Unit },
                                onDeleteNote = { Unit },
                                onShareNotes = { Unit },
                                onDismiss = { Unit },
                            )
                            5 -> LocalBookNavigationSheet(
                                doc = doc,
                                sourceName = "novel.epub",
                                bookState = state,
                                currentPage = 0,
                                visibleBookPara = 0,
                                contentsInitialTab = 2,
                                onJumpTo = { _, _ -> Unit },
                                onToggleBookmarkAt = { _, _, _, _ -> Unit },
                                onDeleteBookmark = { Unit },
                                onDeleteNote = { Unit },
                                onShareNotes = { Unit },
                                onDismiss = { Unit },
                            )
                            6 -> LocalDocumentTocSheet(mdDoc, "# Heading 1\n## Heading 2\nBody", 0, { Unit }, { Unit }, { Unit })
                            7 -> LocalBookReaderSettingsSheet(
                                doc = doc,
                                index = 0,
                                visibleBookPara = 0,
                                bookState = state,
                                bookReadingMode = BookReadingMode.CONTINUOUS_FEED,
                                bookReaderTheme = BookReaderTheme.SYSTEM,
                                bookFontSizeSp = 18,
                                bookSerifFont = true,
                                colorFilter = ReaderColorFilter.ORIGINAL,
                                showSearch = false,
                                inLibrary = false,
                                bookPrefs = prefs,
                                onChangeReadingMode = { Unit },
                                onChangeReaderTheme = { Unit },
                                onChangeSerifFont = { Unit },
                                onChangeFontSizeSp = { Unit },
                                onAddToLibrary = { Unit },
                                onToggleSearch = { Unit },
                                onToggleBookmarkAt = { _, _, _, _ -> Unit },
                                onOpenFilterSheet = { Unit },
                                onEnterFullscreen = { Unit },
                                onShare = { Unit },
                                onDismiss = { Unit },
                            )
                        }
                    }
                }
            }
            (0..7).forEach { next -> composeRule.advanceStep { step = next } }
            assertTrue(formatAudioMs(65_000L) == "1:05")
            assertTrue(formatBytesCompact(512L).isNotBlank())
            assertTrue(formatBytesCompact(2048L).isNotBlank())
            assertTrue(formatBytesCompact(2_500_000L).isNotBlank())
            val store = BookStateStore(app.filesDir)
            assertTrue(runCatching { shareBookNotesMarkdown(app, store, doc, "novel.epub", state.notes) }.isSuccess)
        } finally {
            controller.release()
        }
    }
}
