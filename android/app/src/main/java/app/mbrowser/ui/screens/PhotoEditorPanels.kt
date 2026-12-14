package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.CropAspectPreset
import app.mbrowser.engine.PhotoEditState
import app.mbrowser.engine.PhotoExportFormat
import app.mbrowser.engine.PhotoFilterPreset
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SubheadTitle
import kotlin.math.roundToInt

@Composable
internal fun PhotoEditorTopBar(
    title: String,
    resolutionLabel: String,
    ocrSuffix: String,
    activeTab: PhotoEditorTab,
    canUndo: Boolean,
    canRedo: Boolean,
    hasChanges: Boolean,
    compareOriginal: Boolean,
    hasApplyAction: Boolean,
    onClose: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleCompare: () -> Unit,
    onShare: () -> Unit,
    onSaveOrApply: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth().background(Color(0xFF171A21)).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        MBrowserIconButton(MBrowserIcons.Back, stringResource(R.string.common_close), onClick = onClose, tint = Color.White)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = resolutionLabel + ocrSuffix,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.68f),
                maxLines = 1,
            )
        }
        if (activeTab != PhotoEditorTab.VIEW_OCR) {
            MBrowserIconButton(
                MBrowserIcons.Undo,
                stringResource(R.string.common_undo),
                onClick = onUndo,
                enabled = canUndo,
                tint = Color.White,
            )
            MBrowserIconButton(
                MBrowserIcons.Redo,
                stringResource(R.string.pe_redo),
                onClick = onRedo,
                enabled = canRedo,
                tint = Color.White,
            )
        }
        if (hasChanges) {
            Text(
                text = stringResource(if (compareOriginal) R.string.dock_original else R.string.pe_compare_btn),
                style = MaterialTheme.typography.labelSmall,
                color = if (compareOriginal) c.accent else Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleCompare)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        MBrowserIconButton(MBrowserIcons.Share, stringResource(R.string.common_share), onClick = onShare, tint = Color.White)
        MBrowserTextButton(
            label = stringResource(if (hasApplyAction) R.string.common_done else R.string.common_save),
            onClick = onSaveOrApply,
            tint = c.accent,
        )
    }
}

@Composable
internal fun PhotoEditorBottomDeck(
    activeTab: PhotoEditorTab,
    zoom: Float,
    hasOcrLines: Boolean,
    editState: PhotoEditState,
    selectedAdjustParam: AdjustParam,
    markupTool: PhotoMarkupTool,
    markupColor: Color,
    markupStrokeNorm: Float,
    onSelectTab: (PhotoEditorTab) -> Unit,
    onZoomChange: (Float) -> Unit,
    onCopyAllOcrText: () -> Unit,
    onOpenOcrSettings: () -> Unit,
    onApplyEdit: (PhotoEditState.() -> PhotoEditState) -> Unit,
    onUpdateLiveEditState: (PhotoEditState) -> Unit,
    onCommitLiveEditState: () -> Unit,
    onSelectAdjustParam: (AdjustParam) -> Unit,
    onSelectMarkupTool: (PhotoMarkupTool) -> Unit,
    onSelectMarkupColor: (Color) -> Unit,
    onSelectMarkupStroke: (Float) -> Unit,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF171A21)).padding(top = 6.dp, bottom = 6.dp)) {
        when (activeTab) {
            PhotoEditorTab.VIEW_OCR -> Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DarkToolChip("−", enabled = zoom > 1.05f) { onZoomChange((zoom - 0.5f).coerceIn(1f, 6f)) }
                DarkToolChip("${(zoom * 100).roundToInt()}%") { onZoomChange(1f) }
                DarkToolChip("+", enabled = zoom < 5.9f) { onZoomChange((zoom + 0.5f).coerceIn(1f, 6f)) }
                if (hasOcrLines) DarkToolChip(stringResource(R.string.pe_copy_all_text), onClick = onCopyAllOcrText)
                DarkToolChip(stringResource(R.string.pdf_ocr_engine), onClick = onOpenOcrSettings)
            }
            PhotoEditorTab.CROP -> PhotoEditorCropControls(
                editState = editState,
                onApplyEdit = onApplyEdit,
                onStraightenChange = { deg -> onUpdateLiveEditState(editState.copy(straightenDegrees = deg)) },
                onStraightenCommit = onCommitLiveEditState,
            )
            PhotoEditorTab.ADJUST -> PhotoEditorAdjustControls(
                editState = editState,
                selectedAdjustParam = selectedAdjustParam,
                onSelectAdjustParam = onSelectAdjustParam,
                onApplyFilter = { preset -> onApplyEdit { copy(filter = preset) } },
                onValueChange = { v ->
                    val nextAdj = when (selectedAdjustParam) {
                        AdjustParam.BRIGHTNESS -> editState.adjustments.copy(brightness = v)
                        AdjustParam.CONTRAST -> editState.adjustments.copy(contrast = v)
                        AdjustParam.SATURATION -> editState.adjustments.copy(saturation = v)
                        AdjustParam.WARMTH -> editState.adjustments.copy(warmth = v)
                        AdjustParam.SHARPNESS -> editState.adjustments.copy(sharpness = v)
                        AdjustParam.VIGNETTE -> editState.adjustments.copy(vignette = v)
                    }
                    onUpdateLiveEditState(editState.copy(adjustments = nextAdj))
                },
                onValueCommit = onCommitLiveEditState,
            )
            PhotoEditorTab.MARKUP -> PhotoEditorMarkupControls(
                markupTool = markupTool,
                markupColor = markupColor,
                markupStrokeNorm = markupStrokeNorm,
                hasMarkups = editState.markups.isNotEmpty(),
                onSelectTool = onSelectMarkupTool,
                onClearMarkups = { onApplyEdit { copy(markups = emptyList()) } },
                onSelectColor = onSelectMarkupColor,
                onSelectStroke = onSelectMarkupStroke,
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.14f), modifier = Modifier.padding(top = 6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            PhotoEditorTab.entries.forEach { tab ->
                val active = activeTab == tab
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) c.accent.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(tab.labelRes),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = if (active) c.accent else Color.White.copy(alpha = 0.78f),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoEditorCropControls(
    editState: PhotoEditState,
    onApplyEdit: (PhotoEditState.() -> PhotoEditState) -> Unit,
    onStraightenChange: (Float) -> Unit,
    onStraightenCommit: () -> Unit,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DarkToolChip("↺ 90°") { onApplyEdit { copy(rotationQuarterTurns = (rotationQuarterTurns + 1) % 4) } }
            DarkToolChip(stringResource(R.string.pe_flip_h), active = editState.flipHorizontal) {
                onApplyEdit { copy(flipHorizontal = !flipHorizontal) }
            }
            DarkToolChip(stringResource(R.string.pe_flip_v), active = editState.flipVertical) {
                onApplyEdit { copy(flipVertical = !flipVertical) }
            }
            CropAspectPreset.entries.forEach { preset ->
                DarkToolChip(preset.label, active = editState.aspectPreset == preset) {
                    val ratio = preset.ratio
                    val nextCrop = if (ratio == null) editState.cropRect else if (ratio >= 1f) {
                        val h = (1f / ratio).coerceIn(0.2f, 1f)
                        val t = (1f - h) * 0.5f
                        NormalizedRect(0f, t, 1f, t + h)
                    } else {
                        val w = ratio.coerceIn(0.2f, 1f)
                        val l = (1f - w) * 0.5f
                        NormalizedRect(l, 0f, l + w, 1f)
                    }
                    onApplyEdit { copy(aspectPreset = preset, cropRect = nextCrop) }
                }
            }
            DarkToolChip(stringResource(R.string.pe_reset_crop)) {
                onApplyEdit {
                    copy(
                        rotationQuarterTurns = 0,
                        straightenDegrees = 0f,
                        flipHorizontal = false,
                        flipVertical = false,
                        cropRect = NormalizedRect(0f, 0f, 1f, 1f),
                        aspectPreset = CropAspectPreset.FREE,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.pe_straighten_deg, editState.straightenDegrees.roundToInt()),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.width(86.dp),
            )
            Slider(
                value = editState.straightenDegrees,
                onValueChange = onStraightenChange,
                onValueChangeFinished = onStraightenCommit,
                valueRange = -45f..45f,
                colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PhotoEditorAdjustControls(
    editState: PhotoEditState,
    selectedAdjustParam: AdjustParam,
    onSelectAdjustParam: (AdjustParam) -> Unit,
    onApplyFilter: (PhotoFilterPreset) -> Unit,
    onValueChange: (Float) -> Unit,
    onValueCommit: () -> Unit,
) {
    val c = MBrowserColors
    val currentVal = when (selectedAdjustParam) {
        AdjustParam.BRIGHTNESS -> editState.adjustments.brightness
        AdjustParam.CONTRAST -> editState.adjustments.contrast
        AdjustParam.SATURATION -> editState.adjustments.saturation
        AdjustParam.WARMTH -> editState.adjustments.warmth
        AdjustParam.SHARPNESS -> editState.adjustments.sharpness
        AdjustParam.VIGNETTE -> editState.adjustments.vignette
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PhotoFilterPreset.entries.forEach { preset ->
                DarkToolChip(preset.label, active = editState.filter == preset) { onApplyFilter(preset) }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdjustParam.entries.forEach { p ->
                DarkToolChip(stringResource(p.labelRes), active = selectedAdjustParam == p) { onSelectAdjustParam(p) }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${stringResource(selectedAdjustParam.labelRes)}: ${currentVal.roundToInt()}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.width(120.dp),
            )
            Slider(
                value = currentVal,
                onValueChange = onValueChange,
                onValueChangeFinished = onValueCommit,
                valueRange = selectedAdjustParam.range,
                colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PhotoEditorMarkupControls(
    markupTool: PhotoMarkupTool,
    markupColor: Color,
    markupStrokeNorm: Float,
    hasMarkups: Boolean,
    onSelectTool: (PhotoMarkupTool) -> Unit,
    onClearMarkups: () -> Unit,
    onSelectColor: (Color) -> Unit,
    onSelectStroke: (Float) -> Unit,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PhotoMarkupTool.entries.forEach { t -> DarkToolChip(t.label, active = markupTool == t) { onSelectTool(t) } }
            if (hasMarkups) DarkToolChip(stringResource(R.string.pe_clear_markup), onClick = onClearMarkups)
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            INK_SWATCHES.forEach { sw ->
                val selected = markupColor == sw
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(sw)
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) c.accent else Color.White.copy(alpha = 0.4f),
                            shape = CircleShape,
                        )
                        .clickable { onSelectColor(sw) },
                )
            }
            DarkToolChip(stringResource(R.string.pe_stroke_thin), active = markupStrokeNorm < 0.006f) { onSelectStroke(0.004f) }
            DarkToolChip(stringResource(R.string.pe_stroke_medium), active = markupStrokeNorm in 0.006f..0.011f) {
                onSelectStroke(0.008f)
            }
            DarkToolChip(stringResource(R.string.pe_stroke_thick), active = markupStrokeNorm > 0.011f) { onSelectStroke(0.016f) }
        }
    }
}

@Composable
internal fun PhotoEditorSaveSheet(
    exportFormat: PhotoExportFormat,
    exportQuality: Int,
    isModified: Boolean,
    savingNow: Boolean,
    onSelectFormat: (PhotoExportFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onResetAllEdits: () -> Unit,
    onSaveCopy: () -> Unit,
    onSaveToGallery: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.pe_save_image_title), onDismiss = onDismiss) {
        MBrowserSelectField(
            label = stringResource(R.string.pe_file_format_label),
            options = PhotoExportFormat.entries,
            selected = exportFormat,
            optionLabel = { it.label },
            onSelect = onSelectFormat,
        )
        if (exportFormat != PhotoExportFormat.PNG) {
            Text(
                text = stringResource(R.string.pe_quality_pct, exportQuality),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            Slider(
                value = exportQuality.toFloat(),
                onValueChange = { onChangeQuality(it.roundToInt().coerceIn(40, 100)) },
                valueRange = 40f..100f,
            )
        }
        if (isModified) MBrowserTextButton(stringResource(R.string.pe_reset_all_edits), onClick = onResetAllEdits)
        MBrowserActionsRow {
            MBrowserSecondaryButton(stringResource(R.string.doc_save_copy), enabled = !savingNow, onClick = onSaveCopy)
            MBrowserPrimaryButton(
                label = stringResource(R.string.pe_save_to_gallery),
                icon = MBrowserIcons.Download,
                enabled = !savingNow,
                onClick = onSaveToGallery,
            )
        }
    }
}

@Composable
internal fun PhotoEditorTextStickerSheet(
    draft: String,
    onDraftChange: (String) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = stringResource(R.string.pe_add_text_title), onDismiss = onDismiss) {
        MBrowserTextField(
            label = stringResource(R.string.pe_caption_label),
            value = draft,
            onValueChange = onDraftChange,
            placeholder = stringResource(R.string.pe_enter_text_hint),
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(stringResource(R.string.common_cancel), onClick = onDismiss)
            MBrowserPrimaryButton(stringResource(R.string.common_add), enabled = draft.isNotBlank(), onClick = onAdd)
        }
    }
}

@Composable
internal fun PhotoEditorMarkdownSheet(
    markdown: String,
    onCopy: () -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.pe_recognized_md), onDismiss = onDismiss) {
        SelectionContainer { Text(markdown, style = MaterialTheme.typography.bodySmall, color = c.ink) }
        MBrowserActionsRow {
            MBrowserSecondaryButton(stringResource(R.string.common_copy), icon = MBrowserIcons.Copy, onClick = onCopy)
            MBrowserPrimaryButton(stringResource(R.string.pdf_to_ai_chat), icon = MBrowserIcons.Agent, onClick = onAskAi)
        }
    }
}

@Composable
internal fun PhotoEditorTranslationSheet(
    sourceText: String,
    translationBusy: Boolean,
    translationResult: String?,
    onCopyTranslation: () -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.pe_photo_text_translation), onDismiss = onDismiss) {
        SubheadTitle(stringResource(R.string.dock_original))
        SelectionContainer { Text(sourceText, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
        SubheadTitle(stringResource(R.string.tr_sheet_title))
        if (translationBusy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                Text(stringResource(R.string.tr_quick_translating), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
        } else {
            SelectionContainer { Text(translationResult.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = c.ink) }
        }
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.pdf_copy_translation),
                icon = MBrowserIcons.Copy,
                enabled = !translationBusy && !translationResult.isNullOrBlank(),
                onClick = onCopyTranslation,
            )
            MBrowserPrimaryButton(stringResource(R.string.pdf_to_ai_chat), icon = MBrowserIcons.Agent, onClick = onAskAi)
        }
    }
}
