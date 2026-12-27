package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.PdfSearchHit
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.MBrowserColors
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlin.math.roundToInt

private const val PERCENT_MULTIPLIER = 100
private const val ZOOM_STEP = 0.5f
private const val ZOOM_MIN_DISABLE_THRESHOLD = 1.05f
private const val ZOOM_MAX_DISABLE_THRESHOLD = 4.9f

internal class PdfNarrationDeps(
    val ttsModels: List<AiModelConfig>,
    val availableVoices: (String) -> List<TtsVoice>,
    val resolvePipeline: (String?, String?) -> ResolvedBookTtsPipeline?,
    val onTelemetryLogs: (List<AiRequestTelemetryDto>) -> Unit,
    val onPersistBufferAhead: (String, Int) -> Unit,
    val onOpenModelsSettings: () -> Unit,
    val onOpenModelCatalog: () -> Unit,
)

@Composable
internal fun PdfTopAppBar(
    docTitle: String,
    activeSession: PdfViewerSession?,
    currentPageIndex: Int,
    hasNativeLayer: Boolean,
    isCurrentPageBookmarked: Boolean = false,
    onClose: () -> Unit,
    onToggleBookmark: (() -> Unit)? = null,
    onToggleSearch: () -> Unit,
    onOpenNav: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onRunOcr: () -> Unit,
    onShare: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MBrowserIconButton(MBrowserIcons.Back, stringResource(R.string.common_close), onClick = onClose)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = docTitle,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (activeSession != null) {
                val layerTag = stringResource(if (hasNativeLayer) R.string.pdf_text_ready else R.string.pdf_scan_ocr)
                Text(
                    text = stringResource(
                        R.string.pdf_page_counter_layer,
                        currentPageIndex + 1,
                        activeSession.pageCount,
                        layerTag,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                )
            }
        }
        MBrowserIconButton(MBrowserIcons.Search, stringResource(R.string.pdf_search_action), onClick = onToggleSearch)
        if (onToggleBookmark != null) {
            MBrowserIconButton(
                icon = MBrowserIcons.Bookmark,
                contentDescription = stringResource(
                    if (isCurrentPageBookmarked) R.string.pdf_remove_bookmark else R.string.pdf_bookmark_page,
                ),
                tint = if (isCurrentPageBookmarked) c.accent else c.ink,
                onClick = onToggleBookmark,
            )
        }
        MBrowserIconButton(MBrowserIcons.Layout, stringResource(R.string.pdf_toc_and_pages), onClick = onOpenNav)
        MBrowserIconButton(MBrowserIcons.Fullscreen, stringResource(R.string.pdf_fullscreen_reading), onClick = onEnterFullscreen)
        MBrowserIconButton(MBrowserIcons.TextScan, stringResource(R.string.ocr_sheet_title), onClick = onRunOcr)
        MBrowserIconButton(MBrowserIcons.Share, stringResource(R.string.pdf_share), onClick = onShare)
        MBrowserIconButton(MBrowserIcons.More, stringResource(R.string.pdf_file_menu), onClick = onOpenMenu)
    }
}

@Composable
internal fun PdfSecondaryActionStrip(
    activeSession: PdfViewerSession?,
    currentPageIndex: Int,
    translatedPage: Pair<Int, Bitmap>?,
    showTranslatedPage: Boolean,
    pageTranslationActive: Boolean,
    translationUsesGoogle: Boolean,
    ocrBusyOnCurrent: Boolean,
    activeTool: PdfAnnotationTool,
    annotationsCount: Int,
    colorFilter: ReaderColorFilter,
    zoom: Float,
    isInLibrary: Boolean,
    hasAddToLibrary: Boolean,
    onTranslateOrToggle: () -> Unit,
    onExportPdf: (raster: Boolean) -> Unit,
    onRunOcr: (markdown: Boolean) -> Unit,
    onSelectTool: (PdfAnnotationTool) -> Unit,
    onUndoAnnotation: () -> Unit,
    onSaveAnnotated: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onPrint: () -> Unit,
    onNarrate: (() -> Unit)? = null,
    onOpenOcrSettings: () -> Unit,
    onAddToLibrary: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceQuiet)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (activeSession != null) {
            val currentResult = translatedPage?.first == currentPageIndex
            PdfToolChip(
                label = stringResource(
                    when {
                        pageTranslationActive -> R.string.tr_stop_translation
                        currentResult && showTranslatedPage -> R.string.dock_original
                        currentResult -> R.string.tr_sheet_title
                        translationUsesGoogle -> R.string.tr_translate_with_google
                        else -> R.string.tr_translate_page_btn
                    },
                ),
                enabled = true,
                onClick = onTranslateOrToggle,
            )
            if (currentResult && showTranslatedPage && translationUsesGoogle) GoogleTranslationAttribution()
            PdfToolChip(stringResource(R.string.pdf_save_translated), !pageTranslationActive) { onExportPdf(false) }
            PdfToolChip(stringResource(R.string.pdf_save_flattened), !pageTranslationActive) { onExportPdf(true) }
        }
        PdfToolChip(stringResource(R.string.pdf_ocr_page_short), !ocrBusyOnCurrent) { onRunOcr(false) }
        PdfToolChip("Markdown VLM", !ocrBusyOnCurrent) { onRunOcr(true) }
        PdfToolChip(
            stringResource(
                if (activeTool == PdfAnnotationTool.HIGHLIGHT) R.string.pdf_highlight_checked else R.string.pdf_highlight_marker,
            ),
            true,
        ) {
            onSelectTool(PdfAnnotationTool.HIGHLIGHT)
        }
        PdfToolChip(
            stringResource(if (activeTool == PdfAnnotationTool.PEN) R.string.pdf_pen_checked else R.string.pdf_pen),
            true,
        ) { onSelectTool(PdfAnnotationTool.PEN) }
        PdfToolChip(
            stringResource(if (activeTool == PdfAnnotationTool.NOTE) R.string.pdf_note_checked else R.string.pdf_note),
            true,
        ) { onSelectTool(PdfAnnotationTool.NOTE) }
        if (annotationsCount > 0) {
            PdfToolChip(stringResource(R.string.pdf_undo_count, annotationsCount), true, onClick = onUndoAnnotation)
            PdfToolChip(stringResource(R.string.pdf_save_pdf), true, onClick = onSaveAnnotated)
        }
        val filterLabel = if (colorFilter == ReaderColorFilter.ORIGINAL) {
            stringResource(R.string.pdf_filter)
        } else {
            stringResource(R.string.pdf_filter_named, colorFilter.label)
        }
        PdfToolChip(filterLabel, true, onClick = onOpenFilterSheet)
        PdfToolChip(stringResource(R.string.pdf_fullscreen_short), true, onClick = onEnterFullscreen)
        PdfToolChip("−", zoom > ZOOM_MIN_DISABLE_THRESHOLD) { onZoomChange(zoom - ZOOM_STEP) }
        PdfToolChip("${(zoom * PERCENT_MULTIPLIER).roundToInt()}%", true) { onZoomChange(1f) }
        PdfToolChip("+", zoom < ZOOM_MAX_DISABLE_THRESHOLD) { onZoomChange(zoom + ZOOM_STEP) }
        PdfToolChip(stringResource(R.string.pdf_print), activeSession != null, onClick = onPrint)
        if (onNarrate != null) PdfToolChip(stringResource(R.string.pdf_narration), activeSession != null, onClick = onNarrate)
        PdfToolChip(stringResource(R.string.pdf_ocr_engine), true, onClick = onOpenOcrSettings)
        if (hasAddToLibrary) {
            PdfToolChip(
                stringResource(if (isInLibrary) R.string.pdf_in_library_checked else R.string.pdf_to_library),
                !isInLibrary,
                onClick = onAddToLibrary,
            )
        }
    }
}

@Composable
internal fun PdfSearchBarRow(
    searchQuery: String,
    indexingAllPages: Boolean,
    searchHits: List<PdfSearchHit>,
    searchHitIdx: Int,
    onQueryChange: (String) -> Unit,
    onPrevHit: () -> Unit,
    onNextHit: () -> Unit,
    onClose: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MBrowserTextField(
            label = "",
            value = searchQuery,
            onValueChange = onQueryChange,
            placeholder = stringResource(R.string.pdf_search_hint),
            modifier = Modifier.weight(1f),
        )
        if (indexingAllPages) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
        } else {
            Text(
                text = if (searchHits.isEmpty()) "0/0" else "${searchHitIdx + 1}/${searchHits.size}",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
        }
        MBrowserIconButton(MBrowserIcons.Back, stringResource(R.string.common_previous), onClick = onPrevHit)
        MBrowserIconButton(MBrowserIcons.Next, stringResource(R.string.common_next), onClick = onNextHit)
        MBrowserIconButton(MBrowserIcons.Close, stringResource(R.string.pdf_close_search), onClick = onClose)
    }
}

@Composable
internal fun PdfPasswordGate(
    wrongPasswordAttempted: Boolean,
    passwordInput: String,
    onPasswordInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(modifier = Modifier.widthIn(max = 360.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusBox(
            title = stringResource(if (wrongPasswordAttempted) R.string.pdf_wrong_password else R.string.pdf_password_protected),
            detail = stringResource(R.string.pdf_enter_password_sub),
            tone = if (wrongPasswordAttempted) SemanticTone.ERROR else SemanticTone.NEUTRAL,
        )
        MBrowserTextField(
            label = stringResource(R.string.pdf_password_label),
            value = passwordInput,
            onValueChange = onPasswordInputChange,
            placeholder = stringResource(R.string.pdf_enter_password_hint),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
        )
        MBrowserPrimaryButton(
            label = stringResource(R.string.pdf_open_document),
            modifier = Modifier.fillMaxWidth(),
            enabled = passwordInput.isNotEmpty(),
            onClick = onSubmit,
        )
    }
}
