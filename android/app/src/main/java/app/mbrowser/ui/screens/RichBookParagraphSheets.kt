package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.launch

internal data class SelectedParagraphTarget(
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val paragraph: BookParagraph,
)

internal data class EditingNoteTarget(
    val existingNote: BookNote?,
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val quote: String,
)

@Composable
internal fun BookParagraphActionsSheet(
    target: SelectedParagraphTarget,
    bookState: BookReadingState?,
    hasAddOrUpdateNote: Boolean,
    hasToggleBookmark: Boolean,
    hasNarrateFromPosition: Boolean,
    onAddNoteClick: () -> Unit,
    onEditNoteClick: (BookNote) -> Unit,
    onToggleBookmarkClick: () -> Unit,
    onNarrateClick: () -> Unit,
    onTranslateSnippet: (suspend (String) -> Result<String>)?,
    onAskAi: ((String) -> Unit)?,
    onCopyText: (AnnotatedString) -> Unit,
    onDismiss: () -> Unit,
    onLookupWord: ((String) -> Unit)? = null,
) {
    val c = MBrowserColors
    val scope = rememberCoroutineScope()
    val existingBookmark = bookState?.bookmarks?.firstOrNull {
        it.sectionIndex == target.sectionIndex && it.paragraphIndex == target.paragraphIndex
    }
    val existingNotes = bookState?.notes?.filter {
        it.sectionIndex == target.sectionIndex && it.paragraphIndex == target.paragraphIndex
    }.orEmpty()

    var translating by remember(target) { mutableStateOf(false) }
    var translatedText by remember(target) { mutableStateOf<String?>(null) }
    var translateError by remember(target) { mutableStateOf<String?>(null) }

    MBrowserBottomSheet(title = "Действия с абзацем", onDismiss = onDismiss) {
        SelectionContainer {
            Text(
                text = target.paragraph.text,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onLookupWord != null) {
            val words = remember(target.paragraph.text) {
                Regex("""[\p{L}]{2,32}""").findAll(target.paragraph.text).map { it.value }.distinct().take(8).toList()
            }
            if (words.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    words.forEach { w -> OfficeChip(label = w, active = false, onClick = { onLookupWord(w) }) }
                }
            }
        }
        existingNotes.forEach { n ->
            StatusBox(
                title = "Заметка (${BookNoteColor.fromWire(n.colorTag).label})",
                detail = n.noteText,
                tone = when (BookNoteColor.fromWire(n.colorTag)) {
                    BookNoteColor.WARNING -> SemanticTone.WARNING
                    BookNoteColor.POSITIVE -> SemanticTone.POSITIVE
                    else -> SemanticTone.NEUTRAL
                },
            )
        }
        if (translating) LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
        translatedText?.let { tr -> StatusBox(title = "Перевод", detail = tr, tone = SemanticTone.POSITIVE) }
        translateError?.let { err -> StatusBox(title = "Ошибка перевода", detail = err, tone = SemanticTone.ERROR) }

        MBrowserRuleList {
            if (hasAddOrUpdateNote) {
                RuleListRow(
                    title = if (existingNotes.isNotEmpty()) "Добавить ещё заметку" else "Добавить заметку",
                    leadingIcon = MBrowserIcons.Note,
                    onClick = onAddNoteClick,
                )
            }
            if (existingNotes.isNotEmpty()) {
                RuleListRow(
                    title = "Редактировать заметку",
                    leadingIcon = MBrowserIcons.Pencil,
                    onClick = { onEditNoteClick(existingNotes.first()) },
                )
            }
            if (hasToggleBookmark) {
                RuleListRow(
                    title = if (existingBookmark != null) "Убрать закладку" else "Поставить закладку",
                    leadingIcon = MBrowserIcons.Bookmark,
                    active = existingBookmark != null,
                    onClick = onToggleBookmarkClick,
                )
            }
            if (hasNarrateFromPosition) {
                RuleListRow(title = "Озвучить с этого места", leadingIcon = MBrowserIcons.Headphones, onClick = onNarrateClick)
            }
            if (onTranslateSnippet != null) {
                RuleListRow(
                    title = "Перевести абзац",
                    leadingIcon = MBrowserIcons.Lang,
                    onClick = {
                        translating = true
                        translateError = null
                        scope.launch {
                            onTranslateSnippet(target.paragraph.text)
                                .onSuccess { translatedText = it }
                                .onFailure { translateError = it.message ?: "Не удалось перевести" }
                            translating = false
                        }
                    },
                )
            }
            if (onAskAi != null) {
                RuleListRow(
                    title = "Спросить ассистента",
                    leadingIcon = MBrowserIcons.Agent,
                    onClick = {
                        onDismiss()
                        onAskAi(target.paragraph.text)
                    },
                )
            }
            RuleListRow(
                title = "Копировать текст",
                leadingIcon = MBrowserIcons.Copy,
                showBottomDivider = false,
                onClick = {
                    onCopyText(AnnotatedString(target.paragraph.text))
                    onDismiss()
                },
            )
        }
    }
}

@Composable
internal fun BookNoteEditorSheet(
    target: EditingNoteTarget,
    onSave: (noteText: String, colorTag: String) -> Unit,
    onDelete: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    var noteText by remember(target) { mutableStateOf(target.existingNote?.noteText.orEmpty()) }
    var colorTag by remember(target) { mutableStateOf(target.existingNote?.colorTag ?: BookNoteColor.ACCENT.wire) }

    MBrowserBottomSheet(
        title = if (target.existingNote == null) "Новая заметка" else "Редактировать заметку",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "«${target.quote.take(180)}${if (target.quote.length > 180) "…" else ""}»",
            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
            color = c.inkSecondary,
        )
        MBrowserTextField(
            label = "Текст заметки",
            value = noteText,
            onValueChange = { noteText = it },
            singleLine = false,
            placeholder = "Мысль, комментарий или тезис…",
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BookNoteColor.entries.forEach { tag ->
                val tagColor = noteTagColor(tag.wire, c)
                val selected = colorTag == tag.wire
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) c.accentQuiet else c.surfaceQuiet)
                        .border(1.dp, if (selected) tagColor else c.divider, RoundedCornerShape(10.dp))
                        .clickable { colorTag = tag.wire }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(tagColor))
                    Text(tag.label, style = MaterialTheme.typography.labelMedium, color = c.ink)
                }
            }
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Сохранить",
                enabled = noteText.isNotBlank(),
                onClick = { onSave(noteText.trim(), colorTag) },
            )
            if (target.existingNote != null && onDelete != null) {
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = { onDelete(target.existingNote.id) },
                )
            }
        }
    }
}

@Composable
internal fun BookFootnoteSheet(
    footnoteId: String,
    document: LocalDocument,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val body = document.bookMeta?.footnotes?.get(footnoteId)
        ?: document.bookMeta?.footnotes?.entries?.firstOrNull { it.key.equals(footnoteId, ignoreCase = true) }?.value
        ?: "Текст сноски #$footnoteId не найден в документе."
    MBrowserBottomSheet(title = "Сноска", onDismiss = onDismiss) {
        Text(text = body, style = MaterialTheme.typography.bodyMedium, color = c.ink)
    }
}
