@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

@Composable
internal fun CodeAndTextEditor(
    extension: String,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val undoStack = remember { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember { mutableStateListOf<TextFieldValue>() }
    var showLineNumbers by remember { mutableStateOf(true) }
    var wordWrap by remember { mutableStateOf(true) }
    var showFindReplace by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var htmlLivePreview by remember { mutableStateOf(false) }

    fun pushEdit(next: TextFieldValue) {
        if (next.text != value.text) {
            if (undoStack.size >= 100) undoStack.removeAt(0)
            undoStack.add(value)
            redoStack.clear()
        }
        onValueChange(next)
    }

    fun insertSnippet(prefix: String, suffix: String = "") {
        val text = value.text
        val start = value.selection.min.coerceIn(0, text.length)
        val end = value.selection.max.coerceIn(start, text.length)
        val selected = text.substring(start, end)
        val replacement = prefix + selected + suffix
        val nextText = text.substring(0, start) + replacement + text.substring(end)
        val cursor = if (selected.isEmpty()) start + prefix.length else start + replacement.length
        pushEdit(TextFieldValue(nextText, TextRange(cursor)))
    }

    val isHtml = extension in setOf("html", "htm", "xhtml", "mhtml", "mht", "svg")
    val isMarkdown = extension in setOf("md", "mdown", "markdown", "mdx")
    val isJson = extension == "json"

    val syntaxTransformation = remember(extension, c.ink, c.accent, c.inkSecondary, c.positive) {
        VisualTransformation { annotated ->
            val highlighted = highlightSyntax(
                code = annotated.text,
                language = extension,
                ink = c.ink,
                accent = c.accent,
                muted = c.inkSecondary,
                stringColor = c.positive,
            )
            TransformedText(highlighted, OffsetMapping.Identity)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Editor toolbar strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceQuiet)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditorIconPill(MBrowserIcons.Undo, stringResource(R.string.common_undo), enabled = undoStack.isNotEmpty()) {
                if (undoStack.isNotEmpty()) {
                    redoStack.add(value)
                    val prev = undoStack.removeAt(undoStack.lastIndex)
                    onValueChange(prev)
                }
            }
            EditorIconPill(MBrowserIcons.Redo, stringResource(R.string.common_retry), enabled = redoStack.isNotEmpty()) {
                if (redoStack.isNotEmpty()) {
                    undoStack.add(value)
                    val next = redoStack.removeAt(redoStack.lastIndex)
                    onValueChange(next)
                }
            }
            EditorActionChip(
                stringResource(if (showLineNumbers) R.string.ed_line_numbers_on else R.string.ed_line_numbers),
            ) { showLineNumbers = !showLineNumbers }
            EditorActionChip(
                stringResource(if (wordWrap) R.string.ed_wrap_on else R.string.ed_wrap_off),
            ) { wordWrap = !wordWrap }
            EditorActionChip(stringResource(R.string.ed_find_replace)) { showFindReplace = !showFindReplace }

            if (isHtml) {
                EditorActionChip(
                    stringResource(if (htmlLivePreview) R.string.ed_code_editor else R.string.ed_html_preview),
                ) {
                    htmlLivePreview = !htmlLivePreview
                }
            }
            if (isMarkdown) {
                EditorActionChip(stringResource(R.string.ed_md_heading)) { insertSnippet("# ") }
                EditorActionChip(stringResource(R.string.ed_md_bold)) { insertSnippet("**", "**") }
                EditorActionChip(stringResource(R.string.ed_md_task)) { insertSnippet("- [ ] ") }
                EditorActionChip(stringResource(R.string.ed_md_code)) { insertSnippet("```\n", "\n```") }
                val tableSnippet = stringResource(R.string.ed_md_table_snippet)
                EditorActionChip(stringResource(R.string.ed_md_table)) {
                    insertSnippet(tableSnippet)
                }
            } else if (isJson) {
                EditorActionChip(stringResource(R.string.ed_format_btn)) {
                    val pretty = runCatching {
                        val t = value.text.trim()
                        if (t.startsWith("[")) JSONArray(t).toString(2) else JSONObject(t).toString(2)
                    }.getOrNull()
                    if (pretty != null) pushEdit(TextFieldValue(pretty, TextRange(pretty.length)))
                    else onError(appStr(R.string.ed_invalid_json, "Invalid JSON syntax"))
                }
                EditorActionChip(stringResource(R.string.ed_minify_btn)) {
                    val compact = runCatching {
                        val t = value.text.trim()
                        if (t.startsWith("[")) JSONArray(t).toString() else JSONObject(t).toString()
                    }.getOrNull()
                    if (compact != null) pushEdit(TextFieldValue(compact, TextRange(compact.length)))
                    else onError(appStr(R.string.ed_invalid_json, "Invalid JSON syntax"))
                }
            } else {
                EditorActionChip("Tab") { insertSnippet("    ") }
                EditorActionChip("{ }") { insertSnippet("{", "}") }
                EditorActionChip("( )") { insertSnippet("(", ")") }
            }
        }

        // Find & Replace Bar
        if (showFindReplace && !htmlLivePreview) {
            val matchCount = remember(value.text, findQuery) {
                if (findQuery.isBlank()) 0 else Regex(Regex.escape(findQuery), RegexOption.IGNORE_CASE).findAll(value.text).count()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    MBrowserTextField(
                        label = "",
                        value = findQuery,
                        onValueChange = { findQuery = it },
                        placeholder = stringResource(R.string.ed_find_label),
                        modifier = Modifier.weight(1f),
                    )
                    MBrowserTextField(
                        label = "",
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        placeholder = stringResource(R.string.ed_replace_label),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.ed_matches_count, matchCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    MBrowserTextButton(stringResource(R.string.ed_find_next), enabled = matchCount > 0, onClick = {
                        val from = value.selection.max.coerceAtLeast(0)
                        val idx = value.text.indexOf(findQuery, from, ignoreCase = true)
                            .takeIf { it >= 0 } ?: value.text.indexOf(findQuery, ignoreCase = true)
                        if (idx >= 0) {
                            onValueChange(value.copy(selection = TextRange(idx, idx + findQuery.length)))
                        }
                    })
                    MBrowserTextButton(stringResource(R.string.ed_replace_all), enabled = matchCount > 0, onClick = {
                        val updated = value.text.replace(findQuery, replaceQuery, ignoreCase = true)
                        pushEdit(TextFieldValue(updated, TextRange(updated.length.coerceAtMost(value.selection.start))))
                    })
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = c.divider)

        if (isHtml && htmlLivePreview) {
            val preparedPreview = remember(value.text) {
                app.mbrowser.engine.prepareHtmlForViewer(
                    value.text,
                    app.mbrowser.engine.HtmlRenderOptions(allowJavaScript = false),
                )
            }
            var lastLoadedHtml by remember { mutableStateOf<String?>(null) }
            var previewWebView by remember { mutableStateOf<WebView?>(null) }
            DisposableEffect(Unit) {
                onDispose {
                    previewWebView?.let { web ->
                        web.stopLoading()
                        web.loadUrl(SANDBOX_BASE_URL)
                        web.destroy()
                    }
                    previewWebView = null
                }
            }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth().background(androidx.compose.ui.graphics.Color.White),
                factory = { ctx ->
                    WebView(ctx).apply {
                        configureSandboxedHtmlWebView(
                            webView = this,
                            allowJavaScript = false,
                            viewportMode = app.mbrowser.engine.HtmlViewportMode.MOBILE,
                            zoomPercent = 100,
                        )
                        webViewClient = SandboxedHtmlWebViewClient()
                        previewWebView = this
                    }
                },
                update = { web ->
                    if (lastLoadedHtml != preparedPreview) {
                        lastLoadedHtml = preparedPreview
                        web.loadDataWithBaseURL(SANDBOX_BASE_URL, preparedPreview, "text/html", "UTF-8", null)
                    }
                },
            )
        } else {
            val vScroll = rememberScrollState()
            val hScroll = rememberScrollState()
            val linesCount = remember(value.text) {
                if (value.text.isEmpty()) 1 else value.text.count { it == '\n' } + 1
            }
            val codeStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = c.ink,
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(vScroll)
                    .background(c.surface)
                    .padding(vertical = 8.dp),
            ) {
                if (showLineNumbers) {
                    val gutterText = remember(linesCount) { (1..linesCount).joinToString("\n") }
                    Text(
                        text = gutterText,
                        style = codeStyle.copy(color = c.inkSecondary),
                        modifier = Modifier
                            .background(c.surfaceQuiet.copy(alpha = 0.65f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .let { m -> if (wordWrap) m else m.horizontalScroll(hScroll) }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = ::pushEdit,
                        textStyle = codeStyle,
                        cursorBrush = SolidColor(c.accent),
                        visualTransformation = syntaxTransformation,
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 360.dp),
                    )
                }
            }
        }

        // Bottom metrics footer
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        val totalLines = remember(value.text) { if (value.text.isEmpty()) 0 else value.text.count { it == '\n' } + 1 }
        val wordCount = remember(value.text) {
            value.text.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.size ?: 0
        }
        val caretPos = value.selection.start.coerceIn(0, value.text.length)
        val curLine = remember(value.text, caretPos) {
            value.text.substring(0, caretPos).count { it == '\n' } + 1
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceQuiet)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.ed_status_bar, curLine, totalLines, wordCount, value.text.length),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}

@Composable
private fun EditorActionChip(label: String, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(c.surface)
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = c.ink, maxLines = 1)
    }
}

@Composable
private fun EditorIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(c.surface)
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) c.ink else c.inkSecondary.copy(alpha = 0.4f),
            modifier = Modifier.size(16.dp),
        )
    }
}
