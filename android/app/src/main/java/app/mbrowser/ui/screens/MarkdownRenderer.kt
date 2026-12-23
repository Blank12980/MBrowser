package app.mbrowser.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlin.math.max

private const val FENCE_LEN = 3
private const val MAX_LIST_INDENT = 4
private const val GROUP_LINK_LABEL = 2
private const val GROUP_LINK_URL = 3
private const val GROUP_BOLD = 4
private const val GROUP_STRIKE = 5
private const val GROUP_CODE = 6
private const val GROUP_ITALIC = 7

private val DIVIDER_REGEX = Regex("""^([-*_])\1{2,}$""")
private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+)$""")
private val TASK_REGEX = Regex("""^(\s*)[-*+]\s+\[([ xX])]\s+(.*)$""")
private val BULLET_REGEX = Regex("""^(\s*)([-*+]|\d+\.)\s+(.*)$""")

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    val out = mutableListOf<MdBlock>()
    val para = mutableListOf<String>()
    var i = 0
    while (i < lines.size) {
        val next = tryConsumeStructuredBlock(lines, i, out, para)
        if (next != null) {
            i = next
        } else {
            para += lines[i].trim()
            i++
        }
    }
    flushParagraph(para, out)
    return out
}

private fun flushParagraph(para: MutableList<String>, out: MutableList<MdBlock>) {
    if (para.isNotEmpty()) {
        out += MdBlock.Paragraph(para.joinToString("\n"))
        para.clear()
    }
}

private fun tryConsumeStructuredBlock(
    lines: List<String>,
    index: Int,
    out: MutableList<MdBlock>,
    para: MutableList<String>,
): Int? {
    val line = lines[index]
    val trimmed = line.trim()
    val fenceResult = if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
        flushParagraph(para, out)
        consumeFencedCodeBlock(lines, index, trimmed, out)
    } else null
    return fenceResult ?: consumeSimpleLineOrBlock(lines, index, line, trimmed, out, para)
}

private fun consumeSimpleLineOrBlock(
    lines: List<String>,
    index: Int,
    line: String,
    trimmed: String,
    out: MutableList<MdBlock>,
    para: MutableList<String>,
): Int? {
    var nextIndex: Int? = null
    when {
        trimmed.isEmpty() -> {
            flushParagraph(para, out)
            nextIndex = index + 1
        }
        trimmed.matches(DIVIDER_REGEX) -> {
            flushParagraph(para, out)
            out += MdBlock.Divider
            nextIndex = index + 1
        }
        trimmed.contains('|') && index + 1 < lines.size && isMarkdownTableSeparator(lines[index + 1]) -> {
            flushParagraph(para, out)
            nextIndex = consumeTableBlock(lines, index, trimmed, out)
        }
        trimmed.startsWith(">") -> {
            flushParagraph(para, out)
            nextIndex = consumeQuoteBlock(lines, index, out)
        }
        else -> nextIndex = tryConsumeHeadingOrList(line, trimmed, index, out, para)
    }
    return nextIndex
}

private fun tryConsumeHeadingOrList(
    line: String,
    trimmed: String,
    index: Int,
    out: MutableList<MdBlock>,
    para: MutableList<String>,
): Int? {
    val headingMatch = HEADING_REGEX.find(trimmed)
    val taskMatch = TASK_REGEX.find(line)
    val bulletMatch = BULLET_REGEX.find(line)
    val block: MdBlock? = when {
        headingMatch != null -> MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim(), index)
        taskMatch != null -> MdBlock.TaskItem(
            indent = (taskMatch.groupValues[1].length / 2).coerceIn(0, MAX_LIST_INDENT),
            checked = taskMatch.groupValues[2].equals("x", ignoreCase = true),
            text = taskMatch.groupValues[3],
            lineIndex = index,
        )
        bulletMatch != null -> MdBlock.BulletItem(
            indent = (bulletMatch.groupValues[1].length / 2).coerceIn(0, MAX_LIST_INDENT),
            marker = bulletMatch.groupValues[2].let { if (it in setOf("-", "*", "+")) "•" else it },
            text = bulletMatch.groupValues[3],
        )
        else -> null
    }
    return block?.let {
        flushParagraph(para, out)
        out += it
        index + 1
    }
}

private fun consumeFencedCodeBlock(
    lines: List<String>,
    startIndex: Int,
    trimmedStart: String,
    out: MutableList<MdBlock>,
): Int {
    val fence = trimmedStart.take(FENCE_LEN)
    val lang = trimmedStart.drop(FENCE_LEN).trim()
    val codeLines = mutableListOf<String>()
    var i = startIndex + 1
    while (i < lines.size && !lines[i].trim().startsWith(fence)) {
        codeLines += lines[i]
        i++
    }
    out += MdBlock.CodeBlock(lang, codeLines.joinToString("\n"))
    return if (i < lines.size) i + 1 else i
}

private fun consumeTableBlock(
    lines: List<String>,
    startIndex: Int,
    headerTrimmed: String,
    out: MutableList<MdBlock>,
): Int {
    val headers = splitMarkdownTableRow(headerTrimmed)
    val rows = mutableListOf<List<String>>()
    var i = startIndex + 2
    while (i < lines.size) {
        val rTrim = lines[i].trim()
        if (rTrim.isEmpty() || !rTrim.contains('|')) break
        rows += splitMarkdownTableRow(rTrim)
        i++
    }
    out += MdBlock.Table(headers, rows)
    return i
}

private fun consumeQuoteBlock(
    lines: List<String>,
    startIndex: Int,
    out: MutableList<MdBlock>,
): Int {
    val qLines = mutableListOf<String>()
    var i = startIndex
    while (i < lines.size && lines[i].trim().startsWith(">")) {
        qLines += lines[i].trim().removePrefix(">").trimStart()
        i++
    }
    out += MdBlock.Quote(qLines.joinToString("\n"))
    return i
}

internal fun isMarkdownTableSeparator(line: String): Boolean {
    val clean = line.trim().removePrefix("|").removeSuffix("|")
    if (!clean.contains('-')) return false
    val parts = clean.split('|').map { it.trim() }
    return parts.isNotEmpty() && parts.all { it.matches(Regex("^:?-{2,}:?$")) }
}

internal fun splitMarkdownTableRow(line: String): List<String> =
    line.trim()
        .removePrefix("|")
        .removeSuffix("|")
        .split('|')
        .map { it.trim() }

@Composable
internal fun MarkdownContent(
    text: String,
    search: String = "",
    fontSizeSp: Int = 15,
    modifier: Modifier = Modifier,
    onOpenUrl: ((String) -> Unit)? = null,
    onToggleTaskCheckbox: ((lineIndex: Int, checked: Boolean) -> Unit)? = null,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val blocks = remember(text) { parseMarkdownBlocks(text) }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> (fontSizeSp + 7).sp
                        2 -> (fontSizeSp + 4).sp
                        3 -> (fontSizeSp + 2).sp
                        else -> (fontSizeSp + 1).sp
                    }
                    Text(
                        text = buildInlineAnnotated(block.text, c.ink, c.accent, c.surfaceQuiet),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = size, fontWeight = FontWeight.Bold),
                        color = c.ink,
                        modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                    )
                }
                is MdBlock.Divider -> {
                    HorizontalDivider(thickness = 1.dp, color = c.divider, modifier = Modifier.padding(vertical = 4.dp))
                }
                is MdBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.surfaceQuiet)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.width(3.dp).heightIn(min = 20.dp).background(c.accent, RoundedCornerShape(2.dp)))
                        MarkdownInlineText(
                            text = block.text,
                            fontSizeSp = fontSizeSp,
                            color = c.inkSecondary,
                            onOpenUrl = onOpenUrl,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.BulletItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indent * 16).dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = block.marker,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = fontSizeSp.sp, fontWeight = FontWeight.SemiBold),
                            color = c.accent,
                        )
                        MarkdownInlineText(
                            text = block.text,
                            fontSizeSp = fontSizeSp,
                            color = c.ink,
                            onOpenUrl = onOpenUrl,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.TaskItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.indent * 16).dp)
                            .let { m ->
                                if (onToggleTaskCheckbox != null) {
                                    m.clickable { onToggleTaskCheckbox(block.lineIndex, !block.checked) }
                                } else m
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Checkbox(
                            checked = block.checked,
                            onCheckedChange = if (onToggleTaskCheckbox != null) {
                                { checked -> onToggleTaskCheckbox(block.lineIndex, checked) }
                            } else null,
                            colors = CheckboxDefaults.colors(checkedColor = c.accent, uncheckedColor = c.inkSecondary),
                            modifier = Modifier.size(22.dp),
                        )
                        MarkdownInlineText(
                            text = block.text,
                            fontSizeSp = fontSizeSp,
                            color = if (block.checked) c.inkSecondary else c.ink,
                            strikeAll = block.checked,
                            onOpenUrl = onOpenUrl,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is MdBlock.CodeBlock -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(c.surfaceQuiet)
                            .border(1.dp, c.divider, RoundedCornerShape(10.dp)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(c.surface)
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = block.language.ifBlank { "code" },
                                style = MaterialTheme.typography.labelSmall,
                                color = c.inkSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText(appStr(R.string.md_code_label, "Code"), block.code))
                                        Toast.makeText(context, appStr(R.string.md_code_copied, "Code copied"), Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = MBrowserIcons.Copy,
                                    contentDescription = stringResource(R.string.md_copy_code),
                                    tint = c.accent,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(stringResource(R.string.common_copy), style = MaterialTheme.typography.labelSmall, color = c.accent)
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = c.divider)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            Text(
                                text = highlightSyntax(block.code, block.language, c.ink, c.accent, c.inkSecondary, c.positive),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = max(12, fontSizeSp - 2).sp,
                                    lineHeight = max(17, fontSizeSp + 3).sp,
                                ),
                            )
                        }
                    }
                }
                is MdBlock.Table -> {
                    val colCount = max(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, c.divider, RoundedCornerShape(10.dp))
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        Row(modifier = Modifier.background(c.surfaceQuiet)) {
                            for (cIdx in 0 until colCount) {
                                val cell = block.headers.getOrElse(cIdx) { "" }
                                Text(
                                    text = buildInlineAnnotated(cell, c.ink, c.accent, c.surfaceQuiet),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.ink,
                                    modifier = Modifier
                                        .widthIn(min = 90.dp, max = 240.dp)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                        }
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        block.rows.forEachIndexed { rIdx, row ->
                            Row(modifier = Modifier.background(if (rIdx % 2 == 1) c.surfaceQuiet.copy(alpha = 0.45f) else c.surface)) {
                                for (cIdx in 0 until colCount) {
                                    val cell = row.getOrElse(cIdx) { "" }
                                    Text(
                                        text = buildInlineAnnotated(cell, c.ink, c.accent, c.surfaceQuiet),
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = (fontSizeSp - 1).sp),
                                        color = c.ink,
                                        modifier = Modifier
                                            .widthIn(min = 90.dp, max = 240.dp)
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                            if (rIdx < block.rows.lastIndex) {
                                HorizontalDivider(thickness = 0.5.dp, color = c.divider)
                            }
                        }
                    }
                }
                is MdBlock.Paragraph -> {
                    MarkdownInlineText(
                        text = block.text,
                        fontSizeSp = fontSizeSp,
                        color = c.ink,
                        onOpenUrl = onOpenUrl,
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownInlineText(
    text: String,
    fontSizeSp: Int,
    color: Color,
    strikeAll: Boolean = false,
    onOpenUrl: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val annotated = remember(text, color, strikeAll) {
        buildInlineAnnotated(text, color, c.accent, c.surfaceQuiet, strikeAll)
    }
    val style = MaterialTheme.typography.bodyMedium.copy(
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp + 6).sp,
        color = color,
    )
    if (onOpenUrl != null) {
        @Suppress("DEPRECATION")
        ClickableText(
            text = annotated,
            style = style,
            modifier = modifier,
            onClick = { offset ->
                annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.let { ann ->
                    onOpenUrl(ann.item)
                }
            },
        )
    } else {
        Text(text = annotated, style = style, modifier = modifier)
    }
}

private val INLINE_TOKEN_REGEX = Regex(
    """(\[([^\]]+)\]\((https?://[^)\s]+)\)|\*\*(.+?)\*\*|~~(.+?)~~|`([^`]+)`|\*(.+?)\*)""",
)

internal fun buildInlineAnnotated(
    source: String,
    inkColor: Color,
    accentColor: Color,
    codeBg: Color,
    strikeAll: Boolean = false,
): AnnotatedString = buildAnnotatedString {
    if (strikeAll) pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
    var cursor = 0
    for (m in INLINE_TOKEN_REGEX.findAll(source)) {
        if (m.range.first > cursor) {
            append(source.substring(cursor, m.range.first))
        }
        when {
            m.groupValues[GROUP_LINK_LABEL].isNotEmpty() -> {
                val label = m.groupValues[GROUP_LINK_LABEL]
                val url = m.groupValues[GROUP_LINK_URL]
                pushStringAnnotation("URL", url)
                pushStyle(SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline))
                append(label)
                pop()
                pop()
            }
            m.groupValues[GROUP_BOLD].isNotEmpty() -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = inkColor))
                append(m.groupValues[GROUP_BOLD])
                pop()
            }
            m.groupValues[GROUP_STRIKE].isNotEmpty() -> {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                append(m.groupValues[GROUP_STRIKE])
                pop()
            }
            m.groupValues[GROUP_CODE].isNotEmpty() -> {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
                append(m.groupValues[GROUP_CODE])
                pop()
            }
            m.groupValues[GROUP_ITALIC].isNotEmpty() -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(m.groupValues[GROUP_ITALIC])
                pop()
            }
        }
        cursor = m.range.last + 1
    }
    if (cursor < source.length) {
        append(source.substring(cursor))
    }
    if (strikeAll) pop()
}

private val KEYWORD_REGEX = Regex(
    """\b(fun|val|var|class|object|interface|return|if|else|when|for|while|import|""" +
        """package|const|let|function|async|await|def|from|true|false|null|None|public|private|internal)\b""",
)
private val STRING_REGEX = Regex("""("([^"\\]|\\.)*"|'([^'\\]|\\.)*')""")
private val COMMENT_REGEX = Regex("""(//.*$|#.*$)""", RegexOption.MULTILINE)
private val NUMBER_REGEX = Regex("""\b\d+(\.\d+)?\b""")

private val HTML_TAG_NAME_REGEX = Regex("""</?[a-zA-Z][a-zA-Z0-9:-]*|/?>""")
private val HTML_ATTR_NAME_REGEX = Regex("""\s([a-zA-Z_:][a-zA-Z0-9_.:-]*)(?=\s*=)""")
private val HTML_COMMENT_REGEX = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
private val HTML_DOCTYPE_REGEX = Regex("""<!DOCTYPE\b[^>]*>""", RegexOption.IGNORE_CASE)

internal fun highlightSyntax(
    code: String,
    language: String,
    ink: Color,
    accent: Color,
    muted: Color,
    stringColor: Color,
): AnnotatedString = buildAnnotatedString {
    append(code)
    addStyle(SpanStyle(color = ink), 0, code.length)
    val lang = language.lowercase()
    if (lang in setOf("html", "htm", "xhtml", "mhtml", "mht", "xml", "svg")) {
        for (m in HTML_TAG_NAME_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
        }
        for (m in HTML_ATTR_NAME_REGEX.findAll(code)) {
            val g = m.groups[1] ?: continue
            addStyle(SpanStyle(color = muted, fontWeight = FontWeight.Medium), g.range.first, g.range.last + 1)
        }
        for (m in STRING_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = stringColor), m.range.first, m.range.last + 1)
        }
        for (m in HTML_DOCTYPE_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = muted, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
        }
        for (m in HTML_COMMENT_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = muted, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
        return@buildAnnotatedString
    }
    for (m in KEYWORD_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
    }
    for (m in NUMBER_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = accent), m.range.first, m.range.last + 1)
    }
    for (m in STRING_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = stringColor), m.range.first, m.range.last + 1)
    }
    if (lang in setOf("", "kt", "kotlin", "java", "js", "ts", "py", "python", "rs", "rust", "sh", "bash")) {
        for (m in COMMENT_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = muted, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }
}
