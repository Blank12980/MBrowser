package app.mbrowser.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalDocumentWriters
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.RuleListRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val PLAIN_TEXT_BLOCK_CHUNK = 4000

internal fun buildLocalDocumentSaveBytes(
    extension: String,
    editableSections: List<DocumentSection>,
    sectionsDirty: Boolean,
    draftText: String,
): ByteArray = when {
    extension == "xlsx" || extension == "xlsm" -> LocalDocumentWriters.writeXlsxBytes(editableSections)
    extension == "docx" || extension == "docm" -> LocalDocumentWriters.writeDocxBytes(editableSections)
    extension == "pptx" || extension == "pptm" -> LocalDocumentWriters.writePptxBytes(editableSections)
    extension in setOf("csv", "tsv", "tab") -> {
        val content = if (sectionsDirty) {
            LocalDocumentWriters.serializeSeparatedRows(
                editableSections.firstOrNull()?.rows.orEmpty(),
                tsv = extension != "csv",
            )
        } else {
            draftText
        }
        content.toByteArray(Charsets.UTF_8)
    }
    else -> draftText.toByteArray(Charsets.UTF_8)
}

internal fun mimeForLocalDocumentExtension(extension: String): String = when (extension) {
    "csv" -> "text/csv"
    "tsv", "tab" -> "text/tab-separated-values"
    "md", "mdown", "markdown", "mdx" -> "text/markdown"
    "json" -> "application/json"
    "html", "htm", "mhtml", "mht" -> "text/html"
    "xhtml" -> "application/xhtml+xml"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    else -> "text/plain"
}

internal suspend fun writeLocalDocumentToUri(
    context: Context,
    uri: android.net.Uri,
    bytes: ByteArray,
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }
}

internal suspend fun overwriteLocalDocumentFile(
    localFile: File,
    bytes: ByteArray,
): Result<Unit> = withContext(Dispatchers.IO) {
    var tmp: File? = null
    try {
        val parent = requireNotNull(localFile.parentFile) {
            appStr(R.string.doc_overwrite_error, "Overwrite error")
        }
        if (!parent.exists()) parent.mkdirs()
        val tempFile = File.createTempFile(".${localFile.name.take(32)}.", ".tmp", parent)
        tmp = tempFile
        java.io.FileOutputStream(tempFile).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        val targetPath = localFile.toPath()
        val tempPath = tempFile.toPath()
        try {
            java.nio.file.Files.move(
                tempPath,
                targetPath,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(
                tempPath,
                targetPath,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: UnsupportedOperationException) {
            java.nio.file.Files.move(
                tempPath,
                targetPath,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }
        tmp = null
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: java.io.IOException) {
        Result.failure(e)
    } catch (e: IllegalArgumentException) {
        Result.failure(e)
    } catch (e: SecurityException) {
        Result.failure(e)
    } finally {
        tmp?.let { if (it.exists()) it.delete() }
    }
}

private const val MAX_SAFE_SHARE_FILENAME_LEN = 120
private val UNSAFE_SHARE_FILENAME_CHARS = Regex("[^A-Za-z0-9._-]")

internal fun sanitizeShareFileName(raw: String, fallback: String): String {
    val leaf = raw.replace('\\', '/').substringAfterLast('/').trim()
    val cleaned = leaf.replace(UNSAFE_SHARE_FILENAME_CHARS, "_").trim('.')
    if (cleaned.isBlank() || cleaned == "." || cleaned == "..") return fallback
    val truncated = if (cleaned.length <= MAX_SAFE_SHARE_FILENAME_LEN) {
        cleaned
    } else {
        val ext = cleaned.substringAfterLast('.', "").take(12)
        if (ext.isNotEmpty() && cleaned.contains('.')) {
            val baseLen = (MAX_SAFE_SHARE_FILENAME_LEN - ext.length - 1).coerceAtLeast(1)
            "${cleaned.substringBeforeLast('.').take(baseLen)}.$ext"
        } else {
            cleaned.take(MAX_SAFE_SHARE_FILENAME_LEN)
        }
    }
    return truncated.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: fallback
}

internal fun safeChildFile(dir: File, rawFileName: String, fallback: String): File {
    dir.mkdirs()
    val safeName = sanitizeShareFileName(rawFileName, fallback)
    val candidate = File(dir, safeName)
    val canonicalDir = dir.canonicalFile
    val canonicalCandidate = candidate.canonicalFile
    check(canonicalCandidate.parentFile == canonicalDir) { "Unsafe target file path" }
    return canonicalCandidate
}

internal suspend fun sharePreparedDocument(
    context: Context,
    sourceName: String,
    bytes: ByteArray,
    onFailureMessage: (String) -> Unit,
) {
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val shareDir = File(context.cacheDir, "shared")
            val out = safeChildFile(shareDir, sourceName, "document.txt")
            out.writeBytes(bytes)
            out
        }.getOrNull()
    }
    if (file == null || !file.isFile) {
        onFailureMessage(appStr(R.string.doc_share_prep_failed, "Failed to prepare file for sharing"))
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        onFailureMessage(appStr(R.string.doc_share_prep_failed, "Failed to prepare file for sharing"))
    }
}

internal suspend fun exportLocalDocumentToPdf(
    context: Context,
    sourceName: String,
    doc: LocalDocument,
    draftText: String,
    editableSections: List<DocumentSection>,
): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
        val baseRaw = sourceName.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.')
        val baseName = sanitizeShareFileName(baseRaw, "document")
        val pdfDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val outDir = File(pdfDir, "exported_pdf")
        val outFile = safeChildFile(
            outDir,
            "${baseName}_${UUID.randomUUID().toString().take(8)}.pdf",
            "document.pdf",
        )
        val textBody = if (doc.sourceText != null) draftText else editableSections.joinToString("\n\n") { s ->
            val header = if (s.title.isNotBlank()) s.title + "\n" else ""
            val rowsTxt = if (s.rows.isNotEmpty()) s.rows.joinToString("\n") { it.joinToString(" | ") } else s.text
            header + rowsTxt
        }
        LocalDocumentWriters.exportTextDocumentToPdf(outFile, sourceName, textBody)
    }
}

@Composable
internal fun LocalDocumentTextReaderBody(
    doc: LocalDocument,
    source: LocalDocumentSource,
    sectionIndex: Int,
    draftText: String,
    searchQuery: String,
    readerFontSizeSp: Int,
    filteredColors: MBrowserExtendedColors,
    onOpenUrl: (String) -> Unit,
    onUpdateDraftText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val section = doc.sections.getOrNull(sectionIndex) ?: DocumentSection("")
    val currentText = if (doc.sourceText != null) draftText else section.text
    SelectionContainer(modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (doc.markdown) {
                item {
                    MarkdownContent(
                        text = currentText,
                        search = searchQuery,
                        fontSizeSp = readerFontSizeSp,
                        onOpenUrl = onOpenUrl,
                        onToggleTaskCheckbox = { lineIndex, checked ->
                            val lines = currentText.replace("\r\n", "\n").split('\n').toMutableList()
                            if (lineIndex in lines.indices) {
                                lines[lineIndex] = if (checked) {
                                    lines[lineIndex].replaceFirst(Regex("\\[ ]"), "[x]")
                                } else {
                                    lines[lineIndex].replaceFirst(Regex("\\[[xX]]"), "[ ]")
                                }
                                onUpdateDraftText(lines.joinToString("\n"))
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
                            fontFamily = FontFamily.Monospace,
                            fontSize = (readerFontSizeSp - 2).coerceAtLeast(11).sp,
                            lineHeight = (readerFontSizeSp + 4).sp,
                        ),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    )
                }
            } else {
                val blocks = currentText.split(Regex("""\n\s*\n""")).flatMap { it.chunked(PLAIN_TEXT_BLOCK_CHUNK) }
                itemsIndexed(blocks) { _, block ->
                    Text(
                        text = highlighted(block, searchQuery, filteredColors.accent, filteredColors.accentQuiet),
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

@Composable
internal fun LocalDocumentMenuSheet(
    inLibrary: Boolean,
    onAddToLibrary: () -> Unit,
    onSaveCopy: () -> Unit,
    onExportPdf: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = androidx.compose.ui.res.stringResource(R.string.pdf_file_menu), onDismiss = onDismiss) {
        MBrowserRuleList {
            RuleListRow(
                title = androidx.compose.ui.res.stringResource(
                    if (inLibrary) R.string.doc_in_library else R.string.doc_add_to_library,
                ),
                leadingIcon = MBrowserIcons.Book,
                active = inLibrary,
                onClick = {
                    onDismiss()
                    onAddToLibrary()
                },
            )
            RuleListRow(
                title = androidx.compose.ui.res.stringResource(R.string.doc_save_copy),
                leadingIcon = MBrowserIcons.Download,
                onClick = {
                    onDismiss()
                    onSaveCopy()
                },
            )
            RuleListRow(
                title = androidx.compose.ui.res.stringResource(R.string.doc_export_pdf),
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    onDismiss()
                    onExportPdf()
                },
            )
            RuleListRow(
                title = androidx.compose.ui.res.stringResource(R.string.book_share_file),
                leadingIcon = MBrowserIcons.Share,
                showBottomDivider = false,
                onClick = {
                    onDismiss()
                    onShare()
                },
            )
        }
    }
}
