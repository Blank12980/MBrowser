@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocumentWriters
import app.mbrowser.engine.appStr
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun DownloadsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
) {
    val c = MBrowserColors
    var showAddDownload by remember { mutableStateOf(false) }
    var showNewDocument by remember { mutableStateOf(false) }
    var downloadUrl by remember { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<DownloadTaskEntry?>(null) }
    val downloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { it?.let(viewModel.docs::openDocumentFromUri) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader(stringResource(R.string.screen_library)) }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.dl_add_link),
                    icon = MBrowserIcons.Plus,
                    onClick = { showAddDownload = true },
                )
                MBrowserSecondaryButton(
                    label = stringResource(R.string.dl_open_file),
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
                MBrowserTextButton(
                    label = stringResource(R.string.dl_new_doc),
                    icon = MBrowserIcons.Pencil,
                    onClick = { showNewDocument = true },
                )
            }
        }
        if (downloads.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Download,
                    title = stringResource(R.string.dl_empty_title),
                    detail = stringResource(R.string.dl_empty_sub),
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(downloads, key = { it.id }) { item ->
                RuleListRow(
                    title = item.filename,
                    detail = formatDownloadDetailLine(item),
                    leadingIcon = fileTypeIcon(item.filename, item.kind),
                    showBottomDivider = true,
                    onClick = { selectedItem = item },
                    onLongClick = { selectedItem = item },
                    trailing = {
                        DownloadStatusIndicator(
                            item = item,
                            onCancelOrResume = {
                                if (!item.completed && item.failedMessage == null) {
                                    viewModel.downloads.toggleDownloadPause(item)
                                } else if (item.failedMessage != null) {
                                    viewModel.downloads.retryDownload(item)
                                }
                            },
                        )
                    },
                )
            }
        }
    }

    selectedItem?.let { item ->
        DownloadItemActionsSheet(item = item, viewModel = viewModel, onDismiss = { selectedItem = null })
    }

    if (showAddDownload) {
        MBrowserBottomSheet(title = stringResource(R.string.dl_new_download), onDismiss = { showAddDownload = false }) {
            MBrowserTextField(
                label = stringResource(R.string.dl_file_url_label),
                value = downloadUrl,
                onValueChange = { downloadUrl = it },
                placeholder = "https://atlas.example/map.pdf",
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.dl_start_download),
                    enabled = downloadUrl.isNotBlank(),
                    onClick = {
                        viewModel.downloads.startDownload(downloadUrl)
                        downloadUrl = ""
                        showAddDownload = false
                    },
                )
            }
        }
    }

    if (showNewDocument) {
        NewLocalDocumentSheet(viewModel = viewModel, onDismiss = { showNewDocument = false })
    }
}

@Composable
private fun DownloadItemActionsSheet(
    item: DownloadTaskEntry,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val sizeSummary = if (item.totalBytes > 0L) formatFileSizeRu(item.totalBytes) else formatFileSizeRu(item.downloadedBytes)
    val extLabel = fileExtensionLabel(item.filename, item.kind)
    MBrowserBottomSheet(title = stringResource(R.string.dl_file_actions), onDismiss = onDismiss) {
        Text(item.filename, style = MaterialTheme.typography.titleMedium, color = c.ink)
        Text("$sizeSummary · $extLabel", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
        item.failedMessage?.let { err ->
            StatusBox(title = stringResource(R.string.download_notif_failed), detail = err, tone = SemanticTone.ERROR)
        }
        MBrowserActionsRow {
            DownloadPrimaryActionButtons(
                item = item,
                onRetry = {
                    viewModel.downloads.retryDownload(item)
                    onDismiss()
                },
                onTogglePause = {
                    viewModel.downloads.toggleDownloadPause(item)
                    onDismiss()
                },
            )
            if (item.completed) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.dl_open_file),
                    onClick = {
                        viewModel.downloads.openDownloadedArchiveInBrowser(item)
                        onDismiss()
                    },
                )
                if (supportsLocalDocument(item.filename)) {
                    MBrowserTextButton(
                        label = stringResource(R.string.dl_add_to_library),
                        icon = MBrowserIcons.Book,
                        onClick = {
                            viewModel.docs.addDownloadToLibrary(item)
                            onDismiss()
                        },
                    )
                }
                MBrowserTextButton(
                    label = stringResource(R.string.dl_send_in_chat),
                    icon = MBrowserIcons.Share,
                    onClick = {
                        viewModel.downloads.shareDownloadedFile(item)
                        onDismiss()
                    },
                )
                MBrowserTextButton(
                    label = stringResource(R.string.dl_attach_to_ai),
                    icon = MBrowserIcons.Agent,
                    onClick = {
                        viewModel.pointText.sendDownloadFileToAgent(item)
                        onDismiss()
                    },
                )
            }
            var confirmDelete by remember(item.id) { mutableStateOf(false) }
            MBrowserDangerButton(
                label = stringResource(R.string.common_delete),
                onClick = { confirmDelete = true },
            )
            if (confirmDelete) {
                ConfirmDeleteDialog(
                    title = stringResource(R.string.common_delete),
                    detail = item.filename,
                    onConfirm = {
                        viewModel.downloads.removeDownload(item.id)
                        onDismiss()
                    },
                    onDismiss = { confirmDelete = false },
                )
            }
        }
    }
}

@Composable
private fun NewLocalDocumentSheet(
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = stringResource(R.string.dl_new_doc), onDismiss = onDismiss) {
        RuleListRow(
            title = stringResource(R.string.newdoc_md_title),
            detail = stringResource(R.string.newdoc_md_sub),
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument(
                    appStr(R.string.newdoc_md_filename, "Document.md"),
                    appStr(R.string.newdoc_md_starter, "# Heading\n\n"),
                )
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_txt_title),
            detail = stringResource(R.string.newdoc_txt_sub),
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument(appStr(R.string.newdoc_txt_filename, "Note.txt"), "")
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_csv_title),
            detail = stringResource(R.string.newdoc_csv_sub),
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument(
                    appStr(R.string.newdoc_csv_filename, "Table.csv"),
                    appStr(R.string.newdoc_csv_starter, "Column 1,Column 2\nValue 1,Value 2\n"),
                )
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_json_title),
            detail = stringResource(R.string.newdoc_json_sub),
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument(
                    appStr(R.string.newdoc_json_filename, "Data.json"),
                    """
                    {
                      "key": "value"
                    }
                    """.trimIndent() + "\n",
                )
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_html_title),
            detail = stringResource(R.string.newdoc_html_sub),
            leadingIcon = MBrowserIcons.Code,
            onClick = {
                onDismiss()
                val htmlHeading = appStr(R.string.newdoc_html_heading, "Heading")
                val htmlBody = appStr(R.string.newdoc_html_body, "Document text")
                val starterHtml = """
                    <!DOCTYPE html>
                    <html>
                    <body>
                      <h1>$htmlHeading</h1>
                      <p>$htmlBody</p>
                    </body>
                    </html>
                """.trimIndent() + "\n"
                viewModel.docs.openNewLocalDocument(appStr(R.string.newdoc_html_filename, "Page.html"), starterHtml)
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_docx_title),
            detail = stringResource(R.string.newdoc_docx_sub),
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                val docTitle = appStr(R.string.dl_new_doc, "New document")
                val docHint = appStr(R.string.newdoc_docx_starter, "Start typing here.")
                val bytes = LocalDocumentWriters.writeDocxBytes(listOf(DocumentSection(docTitle, docHint)))
                viewModel.docs.openNewLocalDocument(appStr(R.string.newdoc_docx_filename, "Document.docx"), "", initialBytes = bytes)
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_xlsx_title),
            detail = stringResource(R.string.newdoc_xlsx_sub),
            leadingIcon = MBrowserIcons.Table,
            onClick = {
                onDismiss()
                val col1 = appStr(R.string.newdoc_xlsx_col1, "Header 1")
                val col2 = appStr(R.string.newdoc_xlsx_col2, "Header 2")
                val sheetName = appStr(R.string.newdoc_xlsx_sheet1, "Sheet 1")
                val bytes = LocalDocumentWriters.writeXlsxBytes(
                    listOf(DocumentSection(sheetName, rows = listOf(listOf(col1, col2), listOf("", "")))),
                )
                viewModel.docs.openNewLocalDocument(appStr(R.string.newdoc_xlsx_filename, "Spreadsheet.xlsx"), "", initialBytes = bytes)
            },
        )
        RuleListRow(
            title = stringResource(R.string.newdoc_pptx_title),
            detail = stringResource(R.string.newdoc_pptx_sub),
            leadingIcon = MBrowserIcons.Layout,
            showBottomDivider = false,
            onClick = {
                onDismiss()
                val slideTitle = appStr(R.string.newdoc_pptx_slide_title, "Title slide")
                val slideSub = appStr(R.string.newdoc_pptx_slide_sub, "Presentation subtitle")
                val bytes = LocalDocumentWriters.writePptxBytes(listOf(DocumentSection(slideTitle, slideSub)))
                viewModel.docs.openNewLocalDocument(appStr(R.string.newdoc_pptx_filename, "Presentation.pptx"), "", initialBytes = bytes)
            },
        )
    }
}

@Composable
internal fun DownloadPrimaryActionButtons(
    item: DownloadTaskEntry,
    onRetry: () -> Unit,
    onTogglePause: () -> Unit,
) {
    if (item.failedMessage != null) {
        val retryLabel = stringResource(
            if (item.kind == "file" && item.resumable && item.downloadedBytes > 0) {
                R.string.common_resume
            } else {
                R.string.common_retry
            },
        )
        MBrowserPrimaryButton(
            label = retryLabel,
            icon = MBrowserIcons.Refresh,
            onClick = onRetry,
        )
    } else if (!item.completed && item.kind == "file") {
        when {
            item.paused && !item.resumable -> MBrowserPrimaryButton(
                label = stringResource(R.string.common_retry),
                icon = MBrowserIcons.Refresh,
                onClick = onRetry,
            )
            item.paused -> MBrowserSecondaryButton(
                label = stringResource(R.string.common_resume),
                onClick = onTogglePause,
            )
            item.resumable -> MBrowserSecondaryButton(
                label = stringResource(R.string.tabs_suspend),
                onClick = onTogglePause,
            )
            else -> MBrowserSecondaryButton(
                label = stringResource(R.string.dl_stop_desc),
                onClick = onTogglePause,
            )
        }
    }
}
