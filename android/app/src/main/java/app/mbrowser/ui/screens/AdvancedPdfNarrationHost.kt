package app.mbrowser.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfNarrationAdapter
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.computeBookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun AdvancedPdfNarrationHost(
    context: Context,
    source: LocalDocumentSource,
    password: String?,
    activeSession: PdfViewerSession?,
    showSheet: Boolean,
    deps: PdfNarrationDeps?,
    onJumpToPage: (Int) -> Unit,
    onDismissSheet: () -> Unit,
    onNotify: (String) -> Unit,
    isIncognito: Boolean = false,
) {
    if (deps == null || activeSession == null) return
    var narrationDoc by remember(source, password, activeSession) { mutableStateOf<LocalDocument?>(null) }
    var preparing by remember(source, password, activeSession) { mutableStateOf(false) }

    LaunchedEffect(showSheet, activeSession) {
        if (showSheet && narrationDoc == null && !preparing) {
            preparing = true
            try {
                val textSession = activeSession.getOrOpenTextSession(context, source)
                val doc = withContext(Dispatchers.IO) {
                    PdfNarrationAdapter.buildNarrationDocument(source.name, source, textSession)
                }
                narrationDoc = doc
                if (doc.sections.isEmpty()) {
                    onNotify(appStr(R.string.pdf_no_text_layer, "No text layer detected in PDF. Run OCR to recognize pages."))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: java.io.IOException) {
                onNotify(err.message ?: appStr(R.string.pdf_narration_extract_failed, "Failed to extract PDF text for narration"))
            } catch (err: IllegalStateException) {
                onNotify(err.message ?: appStr(R.string.pdf_narration_extract_failed, "Failed to extract PDF text for narration"))
            } finally {
                preparing = false
            }
        }
    }

    val safeDoc = narrationDoc ?: return
    if (safeDoc.sections.isEmpty()) return

    val audioStore = remember { BookAudioChunkStore(File(context.filesDir, "book_audio")) }
    val pdfId = remember(source, safeDoc) {
        val totalChars = safeDoc.bookMeta?.totalChars ?: safeDoc.sections.sumOf { it.charCount }
        computeBookId(source.name, source.path ?: source.uri?.toString().orEmpty(), source.name, totalChars)
    }
    val controller = remember(pdfId, safeDoc) {
        BookNarrationController(
            context = context,
            bookId = pdfId,
            bookTitle = source.name.ifBlank { appStr(R.string.pdf_document_title, "PDF document") },
            sections = safeDoc.sections,
            chunkStore = audioStore,
            resolvePipeline = deps.resolvePipeline,
            onTelemetryLogs = deps.onTelemetryLogs,
            onActiveSectionChanged = onJumpToPage,
            onPersistAudioPosition = { _, _, _, _ -> },
            onPersistBufferAheadMinutes = deps.onPersistBufferAhead,
            isIncognito = isIncognito,
        )
    }
    DisposableEffect(controller) { onDispose { controller.release() } }

    val narrationState by controller.state.collectAsStateWithLifecycle()
    val showMiniBar = narrationState.visible && narrationState.phase != BookNarrationPhase.IDLE
    var sheetOpenedFromMiniBar by remember { mutableStateOf(false) }

    if (showMiniBar) {
        BookNarrationMiniBar(
            narrationState = narrationState,
            sectionTitle = safeDoc.sections.getOrNull(narrationState.sectionIndex)?.title.orEmpty(),
            controller = controller,
            onOpenSheet = { sheetOpenedFromMiniBar = true },
            onCloseBar = { controller.stop() },
        )
    }

    if (showSheet || sheetOpenedFromMiniBar) {
        val activePipeline = remember(narrationState.selectedTtsModelId, narrationState.selectedVoiceEntityId, deps) {
            deps.resolvePipeline(narrationState.selectedTtsModelId, narrationState.selectedVoiceEntityId)
        }
        val voices = remember(activePipeline?.ttsModel?.id, deps) {
            activePipeline?.let { deps.availableVoices(it.ttsModel.id) }.orEmpty()
        }
        BookNarrationSheet(
            narrationState = narrationState,
            sectionTitle = safeDoc.sections.getOrNull(narrationState.sectionIndex)?.title.orEmpty(),
            currentSectionIndex = narrationState.sectionIndex,
            currentSectionTitle = safeDoc.sections.getOrNull(narrationState.sectionIndex)?.title.orEmpty(),
            currentParagraphIndex = 0,
            ttsModels = deps.ttsModels,
            availableVoices = voices,
            activePipeline = activePipeline,
            controller = controller,
            onOpenModelsSettings = deps.onOpenModelsSettings,
            onOpenModelCatalog = deps.onOpenModelCatalog,
            onDismiss = {
                sheetOpenedFromMiniBar = false
                onDismissSheet()
            },
        )
    }
}
