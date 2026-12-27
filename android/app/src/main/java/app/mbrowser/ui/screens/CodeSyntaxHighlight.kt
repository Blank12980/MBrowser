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

/**
 * RFC 8259 token-preserving JSON formatter/minifier:
 * - preserves duplicate keys, key order, and arbitrary-precision integers verbatim
 * - does not escape `/`
 * - accepts root primitives (strings, numbers, booleans, null)
 */
internal fun formatJsonPreservingTokens(raw: String, pretty: Boolean): String? {
    val formatter = JsonTokenFormatter(raw, pretty)
    return formatter.formatOrNull()
}

private const val JSON_UNICODE_HEX_LEN = 4
private const val JSON_MIN_PRINTABLE_ASCII = 0x20

private class JsonTokenFormatter(private val src: String, private val pretty: Boolean) {
    private var pos = 0
    private val out = StringBuilder(src.length + if (pretty) 32 else 0)

    fun formatOrNull(): String? {
        skipWs()
        if (!writeValue(0)) return null
        skipWs()
        return if (pos == src.length) out.toString() else null
    }

    private fun skipWs() {
        while (pos < src.length && src[pos] in " \t\r\n") pos++
    }

    private fun writeIndent(depth: Int) {
        if (!pretty) return
        out.append('\n')
        repeat(depth) { out.append("  ") }
    }

    private fun peek(expected: Char): Boolean = pos < src.length && src[pos] == expected

    private fun consume(expected: Char): Boolean {
        val matched = peek(expected)
        if (matched) pos++
        return matched
    }

    private fun writeValue(depth: Int): Boolean {
        if (pos >= src.length) return false
        return when (src[pos]) {
            '{' -> writeObject(depth)
            '[' -> writeArray(depth)
            '"' -> writeString()
            't' -> writeLiteral("true")
            'f' -> writeLiteral("false")
            'n' -> writeLiteral("null")
            '-', in '0'..'9' -> writeNumber()
            else -> false
        }
    }

    private fun writeObject(depth: Int): Boolean {
        out.append('{')
        pos++
        skipWs()
        if (consume('}')) {
            out.append('}')
            return true
        }
        var ok = true
        var done = false
        while (ok && !done) {
            writeIndent(depth + 1)
            skipWs()
            ok = peek('"') && writeString() && run { skipWs(); consume(':') }
            if (ok) {
                out.append(if (pretty) ": " else ":")
                skipWs()
                ok = writeValue(depth + 1)
            }
            if (ok) {
                skipWs()
                if (consume(',')) {
                    out.append(',')
                } else {
                    ok = consume('}')
                    if (ok) {
                        writeIndent(depth)
                        out.append('}')
                    }
                    done = true
                }
            }
        }
        return ok
    }

    private fun writeArray(depth: Int): Boolean {
        out.append('[')
        pos++
        skipWs()
        if (consume(']')) {
            out.append(']')
            return true
        }
        var ok = true
        var done = false
        while (ok && !done) {
            writeIndent(depth + 1)
            skipWs()
            ok = writeValue(depth + 1)
            if (ok) {
                skipWs()
                if (consume(',')) {
                    out.append(',')
                } else {
                    ok = consume(']')
                    if (ok) {
                        writeIndent(depth)
                        out.append(']')
                    }
                    done = true
                }
            }
        }
        return ok
    }

    private fun writeString(): Boolean {
        val start = pos
        pos++
        var valid = false
        var failed = false
        while (pos < src.length && !valid && !failed) {
            val ch = src[pos++]
            if (ch == '"') {
                out.append(src, start, pos)
                valid = true
            } else {
                failed = if (ch == '\\') !consumeEscapeSequence() else ch.code < JSON_MIN_PRINTABLE_ASCII
            }
        }
        return valid && !failed
    }

    private fun consumeEscapeSequence(): Boolean {
        if (pos >= src.length) return false
        val esc = src[pos++]
        if (esc != 'u') return esc in "\"\\/bfnrt"
        if (pos + JSON_UNICODE_HEX_LEN > src.length) return false
        val slice = src.substring(pos, pos + JSON_UNICODE_HEX_LEN)
        pos += JSON_UNICODE_HEX_LEN
        return slice.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    private fun writeLiteral(lit: String): Boolean {
        if (!src.startsWith(lit, pos)) return false
        out.append(lit)
        pos += lit.length
        return true
    }

    private fun consumeDigits(): Boolean {
        val start = pos
        while (pos < src.length && src[pos] in '0'..'9') pos++
        return pos > start
    }

    private fun consumeFraction(): Boolean {
        if (!consume('.')) return true
        return consumeDigits()
    }

    private fun consumeExponent(): Boolean {
        if (!consume('e') && !consume('E')) return true
        if (!consume('+')) consume('-')
        return consumeDigits()
    }

    private fun writeNumber(): Boolean {
        val start = pos
        consume('-')
        val intOk = consume('0') || consumeDigits()
        val ok = intOk && consumeFraction() && consumeExponent()
        if (ok) out.append(src, start, pos)
        return ok
    }
}
