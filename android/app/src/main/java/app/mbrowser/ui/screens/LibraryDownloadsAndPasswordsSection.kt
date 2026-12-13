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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocumentWriters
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
        item { SectionIntroHeader("Библиотека") }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Добавить ссылку",
                    icon = MBrowserIcons.Plus,
                    onClick = { showAddDownload = true },
                )
                MBrowserSecondaryButton(
                    label = "Открыть файл",
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
                MBrowserTextButton(
                    label = "Новый документ",
                    icon = MBrowserIcons.Pencil,
                    onClick = { showNewDocument = true },
                )
            }
        }
        if (downloads.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Download,
                    title = "Загрузок пока нет",
                    detail = "Сохранённые архивы и файлы появятся здесь.",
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
        MBrowserBottomSheet(title = "Новая загрузка", onDismiss = { showAddDownload = false }) {
            MBrowserTextField(
                label = "Адрес файла",
                value = downloadUrl,
                onValueChange = { downloadUrl = it },
                placeholder = "https://atlas.example/map.pdf",
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Начать загрузку",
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
    MBrowserBottomSheet(title = "Действия с файлом", onDismiss = onDismiss) {
        Text(item.filename, style = MaterialTheme.typography.titleMedium, color = c.ink)
        Text("$sizeSummary · $extLabel", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
        item.failedMessage?.let { err ->
            StatusBox(title = "Ошибка загрузки", detail = err, tone = SemanticTone.ERROR)
        }
        MBrowserActionsRow {
            val canPauseOrResume = item.kind == "file" && (item.resumable || item.paused)
            if (item.failedMessage != null) {
                val retryLabel = if (item.kind == "file" && item.resumable && item.downloadedBytes > 0) {
                    "Продолжить"
                } else "Повторить"
                MBrowserPrimaryButton(
                    label = retryLabel,
                    icon = MBrowserIcons.Refresh,
                    onClick = {
                        viewModel.downloads.retryDownload(item)
                        onDismiss()
                    },
                )
            } else if (!item.completed && canPauseOrResume) {
                MBrowserSecondaryButton(
                    label = if (item.paused) "Продолжить" else "Приостановить",
                    onClick = {
                        viewModel.downloads.toggleDownloadPause(item)
                        onDismiss()
                    },
                )
            }
            if (item.completed) {
                MBrowserSecondaryButton(
                    label = "Открыть файл",
                    onClick = {
                        viewModel.downloads.openDownloadedArchiveInBrowser(item)
                        onDismiss()
                    },
                )
                if (supportsLocalDocument(item.filename)) {
                    MBrowserTextButton(
                        label = "Добавить в библиотеку",
                        icon = MBrowserIcons.Book,
                        onClick = {
                            viewModel.docs.addDownloadToLibrary(item)
                            onDismiss()
                        },
                    )
                }
                MBrowserTextButton(
                    label = "Отправить в чат",
                    icon = MBrowserIcons.Share,
                    onClick = {
                        viewModel.downloads.shareDownloadedFile(item)
                        onDismiss()
                    },
                )
                MBrowserTextButton(
                    label = "Вложить в ИИ-чат",
                    icon = MBrowserIcons.Agent,
                    onClick = {
                        viewModel.pointText.sendDownloadFileToAgent(item)
                        onDismiss()
                    },
                )
            }
            MBrowserDangerButton(
                label = "Удалить",
                onClick = {
                    viewModel.downloads.removeDownload(item.id)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun NewLocalDocumentSheet(
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = "Новый документ", onDismiss = onDismiss) {
        RuleListRow(
            title = "Markdown-документ (.md)",
            detail = "Заголовки, списки, код и предпросмотр",
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument("Документ.md", "# Заголовок\n\n")
            },
        )
        RuleListRow(
            title = "Текстовая заметка (.txt)",
            detail = "Простой текстовый документ",
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument("Заметка.txt", "")
            },
        )
        RuleListRow(
            title = "Таблица (.csv)",
            detail = "Строки и колонки с просмотром сетки",
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument("Таблица.csv", "Колонка 1,Колонка 2\nЗначение 1,Значение 2\n")
            },
        )
        RuleListRow(
            title = "JSON-файл (.json)",
            detail = "Структурированные данные с форматированием",
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                viewModel.docs.openNewLocalDocument(
                    "Данные.json",
                    """
                    {
                      "key": "value"
                    }
                    """.trimIndent() + "\n",
                )
            },
        )
        RuleListRow(
            title = "Веб-страница (.html)",
            detail = "HTML-разметка с живым предпросмотром",
            leadingIcon = MBrowserIcons.Code,
            onClick = {
                onDismiss()
                val starterHtml = """
                    <!DOCTYPE html>
                    <html>
                    <body>
                      <h1>Заголовок</h1>
                      <p>Текст документа</p>
                    </body>
                    </html>
                """.trimIndent() + "\n"
                viewModel.docs.openNewLocalDocument("Страница.html", starterHtml)
            },
        )
        RuleListRow(
            title = "Документ Word (.docx)",
            detail = "OOXML-документ с разделами",
            leadingIcon = MBrowserIcons.File,
            onClick = {
                onDismiss()
                val bytes = LocalDocumentWriters.writeDocxBytes(
                    listOf(DocumentSection("Новый документ", "Начните ввод текста здесь.")),
                )
                viewModel.docs.openNewLocalDocument("Документ.docx", "", initialBytes = bytes)
            },
        )
        RuleListRow(
            title = "Таблица Excel (.xlsx)",
            detail = "Книга с листами и ячейками",
            leadingIcon = MBrowserIcons.Table,
            onClick = {
                onDismiss()
                val sheetRows = listOf(listOf("Заголовок 1", "Заголовок 2"), listOf("", ""))
                val bytes = LocalDocumentWriters.writeXlsxBytes(
                    listOf(DocumentSection("Лист 1", rows = sheetRows)),
                )
                viewModel.docs.openNewLocalDocument("Таблица.xlsx", "", initialBytes = bytes)
            },
        )
        RuleListRow(
            title = "Презентация (.pptx)",
            detail = "Слайды 16:9 с редактированием",
            leadingIcon = MBrowserIcons.Layout,
            showBottomDivider = false,
            onClick = {
                onDismiss()
                val bytes = LocalDocumentWriters.writePptxBytes(
                    listOf(DocumentSection("Титульный слайд", "Подзаголовок презентации")),
                )
                viewModel.docs.openNewLocalDocument("Презентация.pptx", "", initialBytes = bytes)
            },
        )
    }
}

@Composable
internal fun PasswordsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    showAddSheet: Boolean,
    onDismissAddSheet: () -> Unit,
) {
    val c = MBrowserColors
    var editTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }
    var detailTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader("Библиотека") }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Записи текущего профиля · Keystore AES-256",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            Spacer(Modifier.height(10.dp))
        }
        if (state.passwords.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Key,
                    title = "Паролей пока нет",
                    detail = "Добавьте запись вручную для подстановки на сайтах.",
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.passwords, key = { it.id }) { pwd ->
                RuleListRow(
                    title = pwd.domain,
                    detail = pwd.username.ifBlank { "Сохранённый логин" },
                    leadingIcon = MBrowserIcons.Key,
                    onClick = { detailTarget = pwd },
                )
            }
        }
    }

    detailTarget?.let { pwd ->
        var revealPassword by remember(pwd.id) { mutableStateOf(false) }
        MBrowserBottomSheet(title = "Действия с паролем", onDismiss = { detailTarget = null }) {
            Text(pwd.domain, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            if (pwd.username.isNotBlank()) {
                Text("Логин: ${pwd.username}", style = MaterialTheme.typography.bodyMedium, color = c.ink)
            }
            MBrowserTextField(
                label = "Пароль",
                value = pwd.password,
                onValueChange = {},
                readOnly = true,
                visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    MBrowserTextButton(
                        label = if (revealPassword) "Скрыть" else "Показать",
                        onClick = { revealPassword = !revealPassword },
                    )
                },
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Подставить",
                    onClick = {
                        viewModel.library.autofillPassword(pwd)
                        detailTarget = null
                    },
                )
                MBrowserTextButton(
                    label = "Копировать",
                    onClick = { viewModel.geckoEngine.actions.copyToClipboard("Пароль", pwd.password, sensitive = true) },
                )
                MBrowserTextButton(
                    label = "Редактировать",
                    onClick = {
                        editTarget = pwd
                        detailTarget = null
                    },
                )
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = {
                        viewModel.library.deletePassword(pwd.id)
                        detailTarget = null
                    },
                )
            }
        }
    }

    if (showAddSheet || editTarget != null) {
        var domain by remember(editTarget) { mutableStateOf(editTarget?.domain ?: "") }
        var user by remember(editTarget) { mutableStateOf(editTarget?.username ?: "") }
        var pass by remember(editTarget) { mutableStateOf(editTarget?.password ?: "") }
        var note by remember(editTarget) { mutableStateOf(editTarget?.note ?: "") }

        MBrowserBottomSheet(
            title = "Запись пароля",
            onDismiss = {
                editTarget = null
                onDismissAddSheet()
            },
        ) {
            MBrowserTextField(label = "Домен", value = domain, onValueChange = { domain = it })
            MBrowserTextField(label = "Логин", value = user, onValueChange = { user = it })
            MBrowserTextField(
                label = "Пароль",
                value = pass,
                onValueChange = { pass = it },
                visualTransformation = PasswordVisualTransformation(),
            )
            MBrowserTextField(label = "Заметка", value = note, onValueChange = { note = it })
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = domain.isNotBlank() && pass.isNotBlank(),
                    onClick = {
                        viewModel.library.savePassword(domain, user, pass, note, editTarget?.id)
                        editTarget = null
                        onDismissAddSheet()
                    },
                )
            }
        }
    }
}
