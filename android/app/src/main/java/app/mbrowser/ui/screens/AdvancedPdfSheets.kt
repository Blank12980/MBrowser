package app.mbrowser.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfBookmark
import app.mbrowser.engine.PdfOutlineEntry
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

private const val THUMB_RENDER_WIDTH_PX = 220
private const val OUTLINE_INDENT_BASE_DP = 8
private const val OUTLINE_INDENT_STEP_DP = 14
private const val DEFAULT_PAGE_ASPECT_RATIO = 0.707f

internal fun copyPdfTextToClipboard(context: Context, text: String, onNotify: (String) -> Unit) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("PDF текст", text))
    onNotify("Текст скопирован")
}

internal suspend fun sharePdfDocument(
    context: Context,
    activeSession: PdfViewerSession?,
    source: LocalDocumentSource,
    onNotify: (String) -> Unit,
) {
    val file = activeSession?.activeFile ?: withContext(Dispatchers.IO) {
        val dest = File(context.cacheDir, "share_${source.name.ifBlank { "document.pdf" }}")
        val bytes = source.bytes ?: source.uri?.let { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }
        if (bytes != null) {
            dest.writeBytes(bytes)
            dest
        } else null
    }
    if (file == null || !file.isFile) {
        onNotify("Не удалось подготовить PDF для отправки")
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, source.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun printPdfDocument(
    context: Context,
    activeSession: PdfViewerSession?,
    source: LocalDocumentSource,
    onNotify: (String) -> Unit,
) {
    val file = activeSession?.activeFile
    val mgr = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
    if (file == null && source.bytes == null && source.uri == null) {
        onNotify("Печать недоступна для этого файла")
        return
    }
    val adapter = buildPdfPrintAdapter(context, file, source, activeSession?.pageCount)
    mgr.print(source.name.ifBlank { "PDF документ" }, adapter, null)
}

private fun buildPdfPrintAdapter(
    context: Context,
    file: File?,
    source: LocalDocumentSource,
    pageCount: Int?,
): PrintDocumentAdapter = object : PrintDocumentAdapter() {
    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback?,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback?.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder(source.name.ifBlank { "document.pdf" })
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(pageCount ?: PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
            .build()
        callback?.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor?,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback?,
    ) {
        if (destination == null) {
            callback?.onWriteFailed("Нет дескриптора печати")
            return
        }
        runCatching {
            FileOutputStream(destination.fileDescriptor).use { out ->
                val srcBytes = source.bytes
                val srcUri = source.uri
                when {
                    file != null && file.isFile -> file.inputStream().use { it.copyTo(out) }
                    srcBytes != null -> out.write(srcBytes)
                    srcUri != null -> context.contentResolver.openInputStream(srcUri)?.use { it.copyTo(out) }
                }
            }
            callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        }.onFailure { err ->
            callback?.onWriteFailed(err.message ?: "Ошибка печати")
        }
    }
}

@Composable
internal fun PdfNavigationSheet(
    activeSession: PdfViewerSession,
    outlineEntries: List<PdfOutlineEntry>,
    currentPageIndex: Int,
    colorFilter: ReaderColorFilter,
    onJumpToPage: (Int) -> Unit,
    onDismiss: () -> Unit,
    bookmarks: List<PdfBookmark> = emptyList(),
    annotationsCount: Int = 0,
    onToggleBookmark: (() -> Unit)? = null,
    onDeleteBookmark: ((String) -> Unit)? = null,
) {
    val c = MBrowserColors
    var navTab by remember { mutableIntStateOf(if (outlineEntries.isNotEmpty()) 0 else 1) }
    MBrowserBottomSheet(title = "Навигация по PDF", onDismiss = onDismiss) {
        ActionTabRow(
            tabs = listOf("Оглавление", "Страницы (${activeSession.pageCount})", "Закладки (${bookmarks.size})"),
            selectedIndex = navTab,
            onSelect = { navTab = it },
        )
        if (navTab == 0) {
            if (outlineEntries.isEmpty()) {
                Text("В этом PDF нет встроенного оглавления.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            } else {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    LazyColumn {
                        items(outlineEntries.size) { idx ->
                            val item = outlineEntries[idx]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onJumpToPage(item.pageIndex)
                                    }
                                    .padding(
                                        start = (OUTLINE_INDENT_BASE_DP + item.level * OUTLINE_INDENT_STEP_DP).dp,
                                        end = 8.dp,
                                        top = 10.dp,
                                        bottom = 10.dp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.title,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text("стр. ${item.pageIndex + 1}", style = MaterialTheme.typography.labelSmall, color = c.inkSecondary)
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = c.divider)
                        }
                    }
                }
            }
        } else if (navTab == 1) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(96.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 400.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items((0 until activeSession.pageCount).toList()) { pIdx ->
                    var thumb by remember(activeSession, pIdx) {
                        mutableStateOf(activeSession.getCachedPage(pIdx, THUMB_RENDER_WIDTH_PX))
                    }
                    LaunchedEffect(activeSession, pIdx) {
                        thumb = runCatching { activeSession.renderThumbnail(pIdx, THUMB_RENDER_WIDTH_PX) }.getOrNull()
                    }
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                width = if (pIdx == currentPageIndex) 2.dp else 1.dp,
                                color = if (pIdx == currentPageIndex) c.accent else c.divider,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable {
                                onDismiss()
                                onJumpToPage(pIdx)
                            }
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(activeSession.pageAspectRatios.getOrElse(pIdx) { DEFAULT_PAGE_ASPECT_RATIO })
                                .background(colorFilter.pageBackground(Color.White), RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            thumb?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Миниатюра ${pIdx + 1}",
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                    colorFilter = colorFilter.toComposeColorFilter(),
                                )
                            }
                        }
                        Text(
                            text = "${pIdx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = c.ink,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        } else {
            val isBookmarkedHere = bookmarks.any { it.pageIndex == currentPageIndex }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (annotationsCount > 0) {
                    Text(
                        "Сохранено аннотаций в документе: $annotationsCount",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.accent,
                    )
                }
                if (onToggleBookmark != null) {
                    MBrowserPrimaryButton(
                        label = if (isBookmarkedHere) {
                            "Убрать закладку со стр. ${currentPageIndex + 1}"
                        } else {
                            "Поставить закладку на стр. ${currentPageIndex + 1}"
                        },
                        onClick = onToggleBookmark,
                    )
                }
                if (bookmarks.isEmpty()) {
                    Text(
                        "Закладок пока нет. Нажмите на иконку закладки на верхней панели.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(bookmarks.size, key = { bookmarks[it].id }) { idx ->
                            val bm = bookmarks[idx]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onJumpToPage(bm.pageIndex)
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = bm.label.ifBlank { "Страница ${bm.pageIndex + 1}" },
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text("стр. ${bm.pageIndex + 1}", style = MaterialTheme.typography.labelSmall, color = c.inkSecondary)
                                if (onDeleteBookmark != null) {
                                    MBrowserIconButton(MBrowserIcons.Trash, "Удалить закладку", onClick = { onDeleteBookmark(bm.id) })
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = c.divider)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PdfNoteInputSheet(
    pageIndex: Int,
    noteDraft: String,
    onNoteDraftChange: (String) -> Unit,
    onAddNote: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = "Заметка на стр. ${pageIndex + 1}", onDismiss = onDismiss) {
        MBrowserTextField(
            label = "Текст заметки",
            value = noteDraft,
            onValueChange = onNoteDraftChange,
            placeholder = "Введите комментарий",
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton("Отмена", onClick = onDismiss)
            MBrowserPrimaryButton("Добавить", enabled = noteDraft.isNotBlank(), onClick = onAddNote)
        }
    }
}

@Composable
internal fun PdfMarkdownResultSheet(
    title: String,
    body: String,
    onCopy: () -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = title, onDismiss = onDismiss) {
        SelectionContainer { Text(text = body, style = MaterialTheme.typography.bodySmall, color = c.ink) }
        MBrowserActionsRow {
            MBrowserSecondaryButton("Копировать", icon = MBrowserIcons.Copy, onClick = onCopy)
            MBrowserPrimaryButton("В чат ИИ", icon = MBrowserIcons.Agent, onClick = onAskAi)
        }
    }
}

@Composable
internal fun PdfTranslationSheet(
    sourceText: String,
    translationBusy: Boolean,
    translationResult: String?,
    onCopyTranslation: () -> Unit,
    onAskAi: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = "Перевод выделенного текста", onDismiss = onDismiss) {
        SubheadTitle("Оригинал")
        SelectionContainer { Text(sourceText, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
        SubheadTitle("Перевод")
        if (translationBusy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                Text("Переводим...", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
        } else {
            SelectionContainer {
                Text(text = translationResult.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = c.ink)
            }
        }
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Копировать перевод",
                icon = MBrowserIcons.Copy,
                enabled = !translationBusy && !translationResult.isNullOrBlank(),
                onClick = onCopyTranslation,
            )
            MBrowserPrimaryButton("В чат ИИ", icon = MBrowserIcons.Agent, onClick = onAskAi)
        }
    }
}

@Composable
internal fun PdfFileMenuSheet(
    isInLibrary: Boolean,
    colorFilter: ReaderColorFilter,
    onAddToLibrary: (() -> Unit)?,
    onNotifyAlreadyInLibrary: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onPrint: () -> Unit,
    onShare: () -> Unit,
    onOpenOcrSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = "Меню файла", onDismiss = onDismiss) {
        MBrowserRuleList {
            if (onAddToLibrary != null) {
                RuleListRow(
                    title = if (isInLibrary) "В библиотеке" else "Добавить в библиотеку",
                    leadingIcon = MBrowserIcons.Book,
                    active = isInLibrary,
                    onClick = {
                        onDismiss()
                        if (!isInLibrary) onAddToLibrary() else onNotifyAlreadyInLibrary()
                    },
                )
            }
            RuleListRow(
                title = "Фильтр чтения",
                detail = colorFilter.label,
                leadingIcon = MBrowserIcons.Filter,
                onClick = {
                    onDismiss()
                    onOpenFilterSheet()
                },
            )
            RuleListRow(
                title = "На весь экран",
                leadingIcon = MBrowserIcons.Fullscreen,
                onClick = {
                    onDismiss()
                    onEnterFullscreen()
                },
            )
            RuleListRow(
                title = "Печать",
                leadingIcon = MBrowserIcons.Print,
                onClick = {
                    onDismiss()
                    onPrint()
                },
            )
            RuleListRow(
                title = "Поделиться PDF",
                leadingIcon = MBrowserIcons.Share,
                onClick = {
                    onDismiss()
                    onShare()
                },
            )
            RuleListRow(
                title = "OCR движок",
                leadingIcon = MBrowserIcons.TextScan,
                showBottomDivider = false,
                onClick = {
                    onDismiss()
                    onOpenOcrSettings()
                },
            )
        }
    }
}
