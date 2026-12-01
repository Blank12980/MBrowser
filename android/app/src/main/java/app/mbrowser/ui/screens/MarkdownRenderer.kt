package app.mbrowser.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlin.math.max

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String, val lineIndex: Int) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class BulletItem(val indent: Int, val marker: String, val text: String) : MdBlock
    data class TaskItem(val indent: Int, val checked: Boolean, val text: String, val lineIndex: Int) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    val out = mutableListOf<MdBlock>()
    var i = 0
    val para = mutableListOf<String>()

    fun flushPara() {
        if (para.isNotEmpty()) {
            out += MdBlock.Paragraph(para.joinToString("\n"))
            para.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            flushPara()
            val fence = trimmed.take(3)
            val lang = trimmed.drop(3).trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                codeLines += lines[i]
                i++
            }
            if (i < lines.size) i++
            out += MdBlock.CodeBlock(lang, codeLines.joinToString("\n"))
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        // Divider
        if (trimmed.matches(Regex("^([-*_])\\1{2,}$"))) {
            flushPara()
            out += MdBlock.Divider
            i++
            continue
        }

        // GFM Table: header line with '|', followed by separator line '|---|...|'
        if (trimmed.contains('|') && i + 1 < lines.size && isMarkdownTableSeparator(lines[i + 1])) {
            flushPara()
            val headers = splitMarkdownTableRow(trimmed)
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size) {
                val rTrim = lines[i].trim()
                if (rTrim.isEmpty() || !rTrim.contains('|')) break
                rows += splitMarkdownTableRow(rTrim)
                i++
            }
            out += MdBlock.Table(headers, rows)
            continue
        }

        // Heading
        val headingMatch = Regex("^(#{1,6})\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            flushPara()
            out += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim(), i)
            i++
            continue
        }

        // Blockquote
        if (trimmed.startsWith(">")) {
            flushPara()
            val qLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                qLines += lines[i].trim().removePrefix(">").trimStart()
                i++
            }
            out += MdBlock.Quote(qLines.joinToString("\n"))
            continue
        }

        // Task item
        val taskMatch = Regex("^(\\s*)[-*+]\\s+\\[([ xX])]\\s+(.*)$").find(line)
        if (taskMatch != null) {
            flushPara()
            val indent = (taskMatch.groupValues[1].length / 2).coerceIn(0, 4)
            val checked = taskMatch.groupValues[2].equals("x", ignoreCase = true)
            out += MdBlock.TaskItem(indent, checked, taskMatch.groupValues[3], i)
            i++
            continue
        }

        // Bullet / Ordered item
        val bulletMatch = Regex("^(\\s*)([-*+]|\\d+\\.)\\s+(.*)$").find(line)
        if (bulletMatch != null) {
            flushPara()
            val indent = (bulletMatch.groupValues[1].length / 2).coerceIn(0, 4)
            val marker = bulletMatch.groupValues[2].let { if (it in setOf("-", "*", "+")) "•" else it }
            out += MdBlock.BulletItem(indent, marker, bulletMatch.groupValues[3])
            i++
            continue
        }

        para += trimmed
        i++
    }
    flushPara()
    return out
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
                                        cm.setPrimaryClip(ClipData.newPlainText("Код", block.code))
                                        Toast.makeText(context, "Код скопирован", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(MBrowserIcons.Copy, contentDescription = "Копировать код", tint = c.accent, modifier = Modifier.size(14.dp))
                                Text("Копировать", style = MaterialTheme.typography.labelSmall, color = c.accent)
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
    "(\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)|\\*\\*(.+?)\\*\\*|~~(.+?)~~|`([^`]+)`|\\*(.+?)\\*)"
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
            m.groupValues[2].isNotEmpty() -> {
                val label = m.groupValues[2]
                val url = m.groupValues[3]
                pushStringAnnotation("URL", url)
                pushStyle(SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline))
                append(label)
                pop()
                pop()
            }
            m.groupValues[4].isNotEmpty() -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = inkColor))
                append(m.groupValues[4])
                pop()
            }
            m.groupValues[5].isNotEmpty() -> {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                append(m.groupValues[5])
                pop()
            }
            m.groupValues[6].isNotEmpty() -> {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg))
                append(m.groupValues[6])
                pop()
            }
            m.groupValues[7].isNotEmpty() -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(m.groupValues[7])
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
    "\\b(fun|val|var|class|object|interface|return|if|else|when|for|while|import|package|const|let|function|async|await|def|from|true|false|null|None|public|private|internal)\\b"
)
private val STRING_REGEX = Regex("(\"([^\"\\\\]|\\\\.)*\"|'([^'\\\\]|\\\\.)*')")
private val COMMENT_REGEX = Regex("(//.*$|#.*$)", RegexOption.MULTILINE)
private val NUMBER_REGEX = Regex("\\b\\d+(\\.\\d+)?\\b")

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
    for (m in KEYWORD_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
    }
    for (m in NUMBER_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = accent), m.range.first, m.range.last + 1)
    }
    for (m in STRING_REGEX.findAll(code)) {
        addStyle(SpanStyle(color = stringColor), m.range.first, m.range.last + 1)
    }
    if (language.lowercase() in setOf("", "kt", "kotlin", "java", "js", "ts", "py", "python", "rs", "rust", "sh", "bash")) {
        for (m in COMMENT_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = muted, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }
}
