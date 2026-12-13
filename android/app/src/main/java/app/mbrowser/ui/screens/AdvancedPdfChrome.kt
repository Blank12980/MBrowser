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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.PdfSearchHit
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.ui.theme.MBrowserColors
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
        MBrowserIconButton(MBrowserIcons.Back, "Закрыть", onClick = onClose)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = docTitle,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (activeSession != null) {
                val layerTag = if (hasNativeLayer) "Текст готов" else "Скан / OCR"
                Text(
                    text = "Стр. ${currentPageIndex + 1} / ${activeSession.pageCount} · $layerTag",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                )
            }
        }
        MBrowserIconButton(MBrowserIcons.Search, "Поиск по PDF", onClick = onToggleSearch)
        if (onToggleBookmark != null) {
            MBrowserIconButton(
                icon = MBrowserIcons.Bookmark,
                contentDescription = if (isCurrentPageBookmarked) "Убрать закладку" else "Закладка страницы",
                tint = if (isCurrentPageBookmarked) c.accent else c.ink,
                onClick = onToggleBookmark,
            )
        }
        MBrowserIconButton(MBrowserIcons.Layout, "Оглавление и страницы", onClick = onOpenNav)
        MBrowserIconButton(MBrowserIcons.Fullscreen, "Полноэкранное чтение", onClick = onEnterFullscreen)
        MBrowserIconButton(MBrowserIcons.TextScan, "Распознать текст (OCR)", onClick = onRunOcr)
        MBrowserIconButton(MBrowserIcons.Share, "Поделиться PDF", onClick = onShare)
        MBrowserIconButton(MBrowserIcons.More, "Меню файла", onClick = onOpenMenu)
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
                label = when {
                    pageTranslationActive -> "Остановить перевод"
                    currentResult && showTranslatedPage -> "Оригинал"
                    currentResult -> "Перевод"
                    translationUsesGoogle -> "Перевести с помощью Google"
                    else -> "Перевести страницу"
                },
                enabled = true,
                onClick = onTranslateOrToggle,
            )
            if (currentResult && showTranslatedPage && translationUsesGoogle) GoogleTranslationAttribution()
            PdfToolChip("Сохранить перевод PDF", !pageTranslationActive) { onExportPdf(false) }
            PdfToolChip("Сохранить упрощённый PDF", !pageTranslationActive) { onExportPdf(true) }
        }
        PdfToolChip("OCR стр.", !ocrBusyOnCurrent) { onRunOcr(false) }
        PdfToolChip("Markdown VLM", !ocrBusyOnCurrent) { onRunOcr(true) }
        PdfToolChip(if (activeTool == PdfAnnotationTool.HIGHLIGHT) "Выделение ✓" else "Маркер", true) {
            onSelectTool(PdfAnnotationTool.HIGHLIGHT)
        }
        PdfToolChip(if (activeTool == PdfAnnotationTool.PEN) "Перо ✓" else "Перо", true) { onSelectTool(PdfAnnotationTool.PEN) }
        PdfToolChip(if (activeTool == PdfAnnotationTool.NOTE) "Заметка ✓" else "Заметка", true) { onSelectTool(PdfAnnotationTool.NOTE) }
        if (annotationsCount > 0) {
            PdfToolChip("Отменить ($annotationsCount)", true, onClick = onUndoAnnotation)
            PdfToolChip("Сохранить PDF", true, onClick = onSaveAnnotated)
        }
        val filterLabel = if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else "Фильтр: ${colorFilter.label}"
        PdfToolChip(filterLabel, true, onClick = onOpenFilterSheet)
        PdfToolChip("На весь экран", true, onClick = onEnterFullscreen)
        PdfToolChip("−", zoom > ZOOM_MIN_DISABLE_THRESHOLD) { onZoomChange(zoom - ZOOM_STEP) }
        PdfToolChip("${(zoom * PERCENT_MULTIPLIER).roundToInt()}%", true) { onZoomChange(1f) }
        PdfToolChip("+", zoom < ZOOM_MAX_DISABLE_THRESHOLD) { onZoomChange(zoom + ZOOM_STEP) }
        PdfToolChip("Печать", activeSession != null, onClick = onPrint)
        if (onNarrate != null) PdfToolChip("Озвучка", activeSession != null, onClick = onNarrate)
        PdfToolChip("OCR движок", true, onClick = onOpenOcrSettings)
        if (hasAddToLibrary) {
            PdfToolChip(if (isInLibrary) "В библиотеке ✓" else "В библиотеку", !isInLibrary, onClick = onAddToLibrary)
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
            placeholder = "Поиск по всему PDF...",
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
        MBrowserIconButton(MBrowserIcons.Back, "Предыдущее", onClick = onPrevHit)
        MBrowserIconButton(MBrowserIcons.Next, "Следующее", onClick = onNextHit)
        MBrowserIconButton(MBrowserIcons.Close, "Закрыть поиск", onClick = onClose)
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
            title = if (wrongPasswordAttempted) "Неверный пароль" else "Документ защищён паролем",
            detail = "Введите пароль PDF для расшифровки и просмотра.",
            tone = if (wrongPasswordAttempted) SemanticTone.ERROR else SemanticTone.NEUTRAL,
        )
        MBrowserTextField(
            label = "Пароль PDF",
            value = passwordInput,
            onValueChange = onPasswordInputChange,
            placeholder = "Введите пароль",
        )
        MBrowserPrimaryButton(
            label = "Открыть документ",
            modifier = Modifier.fillMaxWidth(),
            enabled = passwordInput.isNotEmpty(),
            onClick = onSubmit,
        )
    }
}
