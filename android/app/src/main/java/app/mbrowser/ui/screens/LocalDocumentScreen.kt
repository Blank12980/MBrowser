@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.mbrowser.engine.*
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun LocalDocumentScreen(
    source: LocalDocumentSource,
    overlayKeyboard: Boolean,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val c = MBrowserColors
    val scope = rememberCoroutineScope()

    if (source.extension in setOf("cbz", "cbr")) {
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            LocalComicViewer(source, viewModel::translateComicPage, onClose)
        }
        return
    }

    if (source.extension == "pdf") {
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            DialogKeyboardMode(overlayKeyboard)
            AdvancedPdfViewer(
                source = source,
                ocrManager = viewModel.ocrManager,
                ocrSettings = state.ocrSettings,
                ocrProxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                    viewModel.resolveOcrJavaProxy()
                },
                visionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                    viewModel.resolveOcrVisionFallback()
                },
                onTranslateSnippet = viewModel::translateSnippetQuick,
                onTranslatePage = viewModel::translatePdfPage,
                onExportTranslation = viewModel::exportTranslatedPdf,
                translationUsesGoogle = listOf(state.translationSettings.engine(false), state.translationSettings.engine(true))
                    .contains(app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT),
                onAskAi = viewModel::openAgentWithSnippet,
                onOpenOcrSettings = viewModel::openOcrSettings,
                onNotify = viewModel::notifyStatus,
                onClose = onClose,
            )
        }
        return
    }

    var document by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var page by rememberSaveable(source.name) { mutableIntStateOf(0) }
    var readerFontSizeSp by rememberSaveable { mutableIntStateOf(16) }
    var editMode by remember(source) { mutableStateOf(source.startInEditMode) }
    var draft by remember(source) { mutableStateOf(TextFieldValue()) }
    var savedText by remember(source) { mutableStateOf("") }
    var editableSections by remember(source) { mutableStateOf<List<DocumentSection>>(emptyList()) }
    var sectionsDirty by remember(source) { mutableStateOf(false) }
    var search by remember(source) { mutableStateOf("") }
    var showSearch by remember(source) { mutableStateOf(false) }
    var showContents by remember(source) { mutableStateOf(false) }
    var fullscreen by remember(source) { mutableStateOf(false) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var saveMessage by remember(source) { mutableStateOf<String?>(null) }
    var confirmClose by remember(source) { mutableStateOf(false) }
    var translatedFile by remember(source) { mutableStateOf<File?>(null) }
    var translatedDocument by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var showTranslation by remember(source) { mutableStateOf(false) }
    var translationJob by remember(source) { mutableStateOf<Job?>(null) }
    val translatable = source.extension in setOf("docx", "epub")
    DisposableEffect(translatedFile) {
        val file = translatedFile
        onDispose { file?.delete() }
    }
    val translationMime = if (source.extension == "epub") "application/epub+zip"
        else "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    val saveTranslation = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(translationMime)) { uri ->
        val file = translatedFile
        if (uri != null && file != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri)).use { output ->
                        file.inputStream().use { input -> input.copyTo(output) }
                    }
                }
            }
            saveMessage = if (result.isSuccess) "Переведённая копия сохранена" else "Не удалось сохранить копию"
        }
    }

    val hasUnsaved = (document?.sourceText != null && draft.text != savedText) || sectionsDirty
    val close = { if (hasUnsaved) confirmClose = true else onClose() }

    LaunchedEffect(source) {
        val result = withContext(Dispatchers.IO) { runCatching { readLocalDocument(context, source) } }
        result.onSuccess { doc ->
            document = doc
            savedText = doc.sourceText.orEmpty()
            draft = TextFieldValue(savedText)
            editableSections = doc.sections
            sectionsDirty = false
        }.onFailure { err ->
            error = err.message ?: "Не удалось прочитать файл"
        }
    }

    fun buildBytesForSave(doc: LocalDocument): ByteArray {
        val ext = source.extension
        return when {
            ext == "xlsx" || ext == "xlsm" -> LocalDocumentWriters.writeXlsxBytes(editableSections)
            ext == "docx" || ext == "docm" -> LocalDocumentWriters.writeDocxBytes(editableSections)
            ext == "pptx" || ext == "pptm" -> LocalDocumentWriters.writePptxBytes(editableSections)
            ext in setOf("csv", "tsv", "tab") -> {
                val content = if (sectionsDirty) {
                    LocalDocumentWriters.serializeSeparatedRows(
                        editableSections.firstOrNull()?.rows.orEmpty(),
                        tsv = ext != "csv",
                    )
                } else {
                    draft.text
                }
                content.toByteArray(Charsets.UTF_8)
            }
            else -> draft.text.toByteArray(Charsets.UTF_8)
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            when (source.extension) {
                "csv" -> "text/csv"
                "tsv", "tab" -> "text/tab-separated-values"
                "md", "mdown", "markdown", "mdx" -> "text/markdown"
                "json" -> "application/json"
                "html", "htm" -> "text/html"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                else -> "text/plain"
            }
        )
    ) { uri ->
        val doc = document ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = buildBytesForSave(doc)
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                }
                if (res.isSuccess) {
                    savedText = draft.text
                    sectionsDirty = false
                    saveMessage = "Копия сохранена"
                } else {
                    saveMessage = "Не удалось записать копию"
                }
            }
        }
    }

    fun saveInPlaceOrCopy() {
        val doc = document ?: return
        val localFile = source.path?.let(::File)?.takeIf { it.isFile && it.canWrite() }
        if (localFile != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = buildBytesForSave(doc)
                        val tmp = File(localFile.parentFile, "${localFile.name}.tmp")
                        tmp.writeBytes(bytes)
                        if (localFile.exists()) localFile.delete()
                        check(tmp.renameTo(localFile)) { "Ошибка перезаписи" }
                    }
                }
                if (res.isSuccess) {
                    savedText = draft.text
                    sectionsDirty = false
                    saveMessage = "Изменения сохранены в ${localFile.name}"
                } else {
                    saveCopyLauncher.launch(source.name)
                }
            }
        } else {
            saveCopyLauncher.launch(source.name)
        }
    }

    fun shareDocument() {
        val doc = document ?: return
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(context.cacheDir, "share_docs").apply { mkdirs() }
                        .let { File(it, source.name.ifBlank { "document.txt" }) }
                    out.writeBytes(buildBytesForSave(doc))
                    out
                }.getOrNull()
            }
            if (file == null || !file.isFile) {
                saveMessage = "Не удалось подготовить файл для отправки"
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, source.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun exportAsPdf() {
        val doc = document ?: return
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val baseName = source.name.substringBeforeLast('.').ifBlank { "document" }
                    val outDir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "exported_pdf")
                    val outFile = File(outDir, "${baseName}_${System.currentTimeMillis() % 10000}.pdf")
                    val textBody = if (doc.sourceText != null) draft.text else editableSections.joinToString("\n\n") { s ->
                        val header = if (s.title.isNotBlank()) s.title + "\n" else ""
                        val rowsTxt = if (s.rows.isNotEmpty()) s.rows.joinToString("\n") { it.joinToString(" | ") } else s.text
                        header + rowsTxt
                    }
                    LocalDocumentWriters.exportTextDocumentToPdf(outFile, source.name, textBody)
                }
            }
            res.onSuccess { pdfFile ->
                saveMessage = "PDF сохранён: ${pdfFile.name}"
            }.onFailure { err ->
                saveMessage = "Ошибка экспорта PDF: ${err.message}"
            }
        }
    }

    val isEditableFormat = remember(document, source) {
        val ext = source.extension
        document?.sourceText != null || ext in setOf("docx", "xlsx", "pptx")
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogKeyboardMode(overlayKeyboard)
        DialogImmersiveFullscreen(fullscreen && !editMode)
        val filteredColors = remember(c, colorFilter, editMode) {
            if (editMode) c else colorFilter.applyToPalette(c)
        }
        val doc = if (showTranslation && !editMode) translatedDocument ?: document else document
        val count = doc?.sections?.size ?: 0
        val index = page.coerceIn(0, (count - 1).coerceAtLeast(0))
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (fullscreen && !editMode) filteredColors.canvas else c.canvas),
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(if (fullscreen && !editMode) filteredColors.canvas else c.canvas)
                .then(
                    if (fullscreen && !editMode) Modifier
                    else Modifier
                        .statusBarsPadding()
                        .then(if (overlayKeyboard) Modifier else Modifier.imePadding())
                        .navBarBottomUnlessIme(overlayKeyboard)
                ),
        ) {
            if (!fullscreen || editMode) {
                MBrowserCompactTopBar(source.name, onBack = close, trailing = {
                    if (document != null && !editMode) {
                        MBrowserIconButton(MBrowserIcons.Filter, "Фильтр чтения", onClick = { showFilterSheet = true })
                        MBrowserIconButton(MBrowserIcons.Fullscreen, "На весь экран", onClick = { fullscreen = true })
                    }
                    if (document != null) {
                        MBrowserIconButton(MBrowserIcons.Search, "Найти в документе", onClick = { showSearch = !showSearch })
                    }
                    if ((document?.sections?.size ?: 0) > 1 || document?.format == DocumentFormat.MARKDOWN) {
                        MBrowserIconButton(MBrowserIcons.Book, "Разделы и оглавление", onClick = { showContents = true })
                    }
                    if (document != null) {
                        MBrowserIconButton(MBrowserIcons.Share, "Поделиться файлом", onClick = ::shareDocument)
                    }
                })
            }

            if (translatable && document != null && !editMode && !fullscreen) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = when {
                        translationJob != null -> "Остановить перевод"
                        showTranslation -> "Оригинал"
                        translatedFile != null -> "Перевод"
                        else -> "Перевести документ"
                    }
                    MBrowserTextButton(label, onClick = {
                        if (translationJob != null) {
                            translationJob?.cancel()
                        } else if (translatedDocument != null) {
                            showTranslation = !showTranslation
                        } else {
                            translationJob = scope.launch {
                                try {
                                    viewModel.translatePackagedDocument(source).onSuccess { file ->
                                        translatedFile = file
                                        translatedDocument = withContext(Dispatchers.IO) {
                                            readLocalDocument(context, LocalDocumentSource(source.name, path = file.absolutePath))
                                        }
                                        showTranslation = true
                                    }.onFailure { error ->
                                        saveMessage = error.message ?: "Не удалось перевести документ"
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    saveMessage = failure.message ?: "Не удалось открыть перевод"
                                    translatedFile = null
                                } finally {
                                    translationJob = null
                                }
                            }
                        }
                    }, enabled = !hasUnsaved)
                    if (translatedDocument != null) {
                        MBrowserTextButton("Сохранить копию", onClick = {
                            saveTranslation.launch(source.name.substringBeforeLast('.') + "-translated." + source.extension)
                        })
                    }
                }
                if (showTranslation && listOf(state.translationSettings.engine(false), state.translationSettings.engine(true))
                        .contains(app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT)
                ) GoogleTranslationAttribution(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }

            if (showSearch && (!fullscreen || editMode)) {
                val searchable = if (doc?.sourceText != null) draft.text else doc?.sections?.getOrNull(index)?.let { section ->
                    section.text.ifBlank { section.rows.joinToString("\n") { it.joinToString("\t") } }
                }.orEmpty()
                val matchCount = remember(searchable, search) {
                    if (search.isBlank()) 0 else Regex(Regex.escape(search), RegexOption.IGNORE_CASE).findAll(searchable).count()
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    MBrowserTextField(value = search, label = "Поиск в документе", onValueChange = { search = it })
                    if (search.isNotBlank()) {
                        Text("Совпадений: $matchCount", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                    }
                }
                HorizontalDivider(color = c.divider)
            }

            CompositionLocalProvider(LocalMBrowserColors provides filteredColors) {
            when {
                error != null -> Box(Modifier.weight(1f).padding(20.dp)) {
                    StatusBox("Не удалось открыть файл", error.orEmpty(), SemanticTone.ERROR)
                }
                doc == null -> Box(Modifier.weight(1f).padding(20.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
                }
                doc.format == DocumentFormat.SPREADSHEET -> {
                    SpreadsheetViewerEditor(
                        initialSheets = editableSections,
                        editable = editMode || source.extension in setOf("csv", "tsv", "tab", "xlsx"),
                        searchQuery = search.takeIf { showSearch }.orEmpty(),
                        onSheetsChanged = { updated ->
                            editableSections = updated
                            sectionsDirty = true
                            if (source.extension in setOf("csv", "tsv", "tab")) {
                                val nextCsv = LocalDocumentWriters.serializeSeparatedRows(
                                    updated.firstOrNull()?.rows.orEmpty(),
                                    tsv = source.extension != "csv",
                                )
                                draft = TextFieldValue(nextCsv, TextRange(nextCsv.length))
                            }
                            saveMessage = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                editMode && doc.sourceText != null -> {
                    CodeAndTextEditor(
                        extension = source.extension,
                        value = draft,
                        onValueChange = { next ->
                            draft = next
                            saveMessage = null
                        },
                        onError = { msg -> saveMessage = msg },
                        modifier = Modifier.weight(1f),
                    )
                }
                doc.format == DocumentFormat.BOOK || doc.format == DocumentFormat.PRESENTATION || doc.format == DocumentFormat.WORD_DOC -> {
                    RichBookAndOfficeViewer(
                        docName = source.name,
                        document = doc,
                        currentSectionIdx = index,
                        onSectionChange = { page = it },
                        editMode = editMode,
                        editableSections = editableSections,
                        onEditableSectionsChange = { next ->
                            editableSections = next
                            sectionsDirty = true
                            saveMessage = null
                        },
                        onOpenImage = { img ->
                            viewModel.openLocalMedia(
                                LocalMediaSource(
                                    title = img.caption.ifBlank { "Иллюстрация" },
                                    bytes = img.bytes,
                                )
                            )
                        },
                        modifier = Modifier.weight(1f),
                        colorFilter = colorFilter,
                        fullscreen = fullscreen,
                    )
                }
                else -> {
                    // Markdown, Code, JSON, HTML, Plain Text reading view
                    val section = doc.sections[index]
                    val currentText = if (doc.sourceText != null) draft.text else section.text
                    SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
                            contentPadding = PaddingValues(vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (doc.markdown) {
                                item {
                                    MarkdownContent(
                                        text = currentText,
                                        search = search.takeIf { showSearch }.orEmpty(),
                                        fontSizeSp = readerFontSizeSp,
                                        onOpenUrl = { url ->
                                            viewModel.navigateToInput(url)
                                            close()
                                        },
                                        onToggleTaskCheckbox = { lineIndex, checked ->
                                            val lines = currentText.replace("\r\n", "\n").split('\n').toMutableList()
                                            if (lineIndex in lines.indices) {
                                                lines[lineIndex] = if (checked) {
                                                    lines[lineIndex].replaceFirst(Regex("\\[ ]"), "[x]")
                                                } else {
                                                    lines[lineIndex].replaceFirst(Regex("\\[[xX]]"), "[ ]")
                                                }
                                                val updated = lines.joinToString("\n")
                                                draft = TextFieldValue(updated, TextRange(updated.length))
                                            }
                                        },
                                    )
                                }
                            } else if (doc.format == DocumentFormat.CODE || doc.format == DocumentFormat.JSON) {
                                item {
                                    Text(
                                        text = highlightSyntax(
                                            currentText,
                                            source.extension,
                                            filteredColors.ink,
                                            filteredColors.accent,
                                            filteredColors.inkSecondary,
                                            filteredColors.positive,
                                        ),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontSize = (readerFontSizeSp - 2).coerceAtLeast(11).sp,
                                            lineHeight = (readerFontSizeSp + 4).sp,
                                        ),
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    )
                                }
                            } else {
                                val blocks = currentText.split(Regex("\\n\\s*\\n")).flatMap { it.chunked(4000) }
                                itemsIndexed(blocks) { _, block ->
                                    Text(
                                        text = highlighted(block, search.takeIf { showSearch }.orEmpty(), filteredColors.accent, filteredColors.accentQuiet),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = readerFontSizeSp.sp,
                                            lineHeight = (readerFontSizeSp + 7).sp,
                                        ),
                                        color = filteredColors.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            } // end CompositionLocalProvider(LocalMBrowserColors)

            if (doc != null && (!fullscreen || editMode)) {
                HorizontalDivider(color = c.divider)
                MBrowserActionsRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    if (count > 1) {
                        MBrowserTextButton("Назад", enabled = index > 0, onClick = { page = index - 1 })
                        Text("${index + 1} / $count", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        MBrowserTextButton("Далее", enabled = index + 1 < count, onClick = { page = index + 1 })
                    }
                    if (!editMode) {
                        MBrowserTextButton(
                            if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else colorFilter.label,
                            onClick = { showFilterSheet = true },
                        )
                        MBrowserTextButton("Весь экран", onClick = { fullscreen = true })
                    }
                    if (isEditableFormat && doc.format != DocumentFormat.SPREADSHEET) {
                        MBrowserTextButton(if (editMode) "Просмотр" else "Редактировать", onClick = {
                            fullscreen = false
                            editMode = !editMode
                        })
                    }
                    if (!editMode && doc.format in setOf(DocumentFormat.MARKDOWN, DocumentFormat.PLAIN_TEXT, DocumentFormat.CODE, DocumentFormat.JSON)) {
                        MBrowserTextButton("A−", enabled = readerFontSizeSp > 12, onClick = { readerFontSizeSp -= 1 })
                        MBrowserTextButton("A+", enabled = readerFontSizeSp < 24, onClick = { readerFontSizeSp += 1 })
                    }
                    if (isEditableFormat && (hasUnsaved || editMode)) {
                        MBrowserPrimaryButton("Сохранить", onClick = ::saveInPlaceOrCopy)
                    }
                    MBrowserSecondaryButton("Копия", onClick = { saveCopyLauncher.launch(source.name) })
                    MBrowserTextButton("В PDF", onClick = ::exportAsPdf)
                }
            }
            saveMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.positive,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        if (fullscreen && !editMode && doc != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp),
                shape = CircleShape,
                color = Color(0xCC181A20),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (count > 1 && index > 0) {
                        Text(
                            text = "‹",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { page = index - 1 }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { showFilterSheet = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text(
                            text = if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else colorFilter.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (count > 1 && index + 1 < count) {
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { page = index + 1 }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { fullscreen = false }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("Выйти", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                }
            }
        }
        }
    }

    if (showFilterSheet) {
        ReaderFilterSelectorSheet(
            current = colorFilter,
            onSelect = {
                colorFilter = it
                saveReaderColorFilter(context, it)
            },
            onDismiss = { showFilterSheet = false },
        )
    }

    if (showContents && document != null) {
        val doc = document!!
        MBrowserBottomSheet(title = "Содержание и разделы", onDismiss = { showContents = false }) {
            if (doc.format == DocumentFormat.MARKDOWN) {
                val mdHeadings = remember(draft.text) {
                    parseMarkdownBlocks(draft.text).filterIsInstance<MdBlock.Heading>()
                }
                if (mdHeadings.isEmpty()) {
                    Text("Заголовки Markdown не найдены.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                } else {
                    mdHeadings.forEach { h ->
                        RuleListRow(
                            title = "${"#".repeat(h.level)} ${h.text}",
                            onClick = { showContents = false },
                        )
                    }
                }
            } else {
                doc.sections.forEachIndexed { idx, item ->
                    RuleListRow(
                        title = item.title.ifBlank { "Раздел ${idx + 1}" },
                        active = idx == page,
                        onClick = {
                            page = idx
                            showContents = false
                        },
                    )
                }
            }
        }
    }

    if (confirmClose) {
        AgentActionDialog(
            title = "Закрыть без сохранения?",
            detail = "Внесённые правки будут потеряны.",
            onDismiss = { confirmClose = false },
            onConfirm = onClose,
            confirmLabel = "Закрыть",
        )
    }
}

private fun highlighted(
    text: String,
    query: String,
    accent: androidx.compose.ui.graphics.Color,
    accentQuiet: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val builder = AnnotatedString.Builder(text)
    val highlight = SpanStyle(background = accentQuiet, color = accent)
    Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(text).forEach { match ->
        builder.addStyle(highlight, match.range.first, match.range.last + 1)
    }
    return builder.toAnnotatedString()
}
