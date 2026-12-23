package app.mbrowser.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale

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

private val MARKUP_LANGS = setOf("html", "htm", "xhtml", "mhtml", "mht", "xml", "svg")
private val HASH_OR_SLASH_COMMENT_LANGS = setOf("", "kt", "kotlin", "java", "js", "ts", "py", "python", "rs", "rust", "sh", "bash")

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
    val lang = language.lowercase(Locale.ROOT)
    if (lang in MARKUP_LANGS) {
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
    if (lang in HASH_OR_SLASH_COMMENT_LANGS) {
        for (m in COMMENT_REGEX.findAll(code)) {
            addStyle(SpanStyle(color = muted, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
        }
    }
}
