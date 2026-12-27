package app.mbrowser.engine

import app.mbrowser.core.data.R
import org.json.JSONArray
import java.util.Locale

data class AgentPatchValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null,
)

/**
 * Validates declarative agent page modifications (CSS and typed DOM operations)
 * and unconditionally rejects arbitrary JavaScript execution.
 */
object AgentPatchValidator {
    private const val MAX_DOM_OPS = 40
    private val ALLOWED_ACTIONS = setOf("hide", "remove", "set_text", "set_style", "insert_html")
    private val ALLOWED_CSS_PROPERTIES = setOf(
        "color", "background", "background-color", "display", "visibility", "opacity",
        "font-size", "font-family", "font-weight", "line-height", "margin", "margin-top",
        "margin-right", "margin-bottom", "margin-left", "padding", "padding-top",
        "padding-right", "padding-bottom", "padding-left", "border", "border-radius",
        "width", "max-width", "min-width", "height", "max-height", "min-height",
        "text-align", "position", "top", "right", "bottom", "left", "z-index",
        "flex", "gap", "overflow", "filter", "zoom",
    )
    private val UNSAFE_CSS_REGEX = Regex(
        """(?i)url\s*\(|image-set\s*\(|var\s*\(|@import|expression\s*\(|""" +
            """javascript:|vbscript:|behavior\s*:|-moz-binding|\\|<\s*/?\s*style\b""",
    )
    private val DANGEROUS_TARGET_TAG_REGEX = Regex(
        """(?i)(?:^|[\s>+~,(])(?:style|script|title|noscript|textarea|iframe|""" +
            """object|embed|meta|link|base|head|html|:root)(?=$|[\s>+~,.:#\[)])""",
    )

    fun validate(css: String?, domOpsJson: String?, js: String?): AgentPatchValidationResult {
        val cleanCss = css.orEmpty()
        val opsRaw = domOpsJson?.trim().orEmpty()
        val error = when {
            !js.isNullOrBlank() -> dataStr(
                R.string.agent_patch_js_disabled,
                "JS patch contains disallowed operations: arbitrary script execution is disabled",
            )
            cleanCss.isNotBlank() && UNSAFE_CSS_REGEX.containsMatchIn(cleanCss) -> dataStr(
                R.string.agent_patch_css_unsafe,
                "CSS patch contains disallowed external or executable constructs",
            )
            cleanCss.any { it == '\u0000' } -> dataStr(
                R.string.agent_patch_css_chars,
                "CSS patch contains invalid characters",
            )
            opsRaw.isNotEmpty() -> validateDomOps(opsRaw)
            else -> null
        }
        return AgentPatchValidationResult(isValid = error == null, errorMessage = error)
    }

    private fun validateDomOps(rawJson: String): String? {
        val arr = runCatching { JSONArray(rawJson) }.getOrNull()
            ?: return dataStr(R.string.agent_patch_dom_json, "Invalid DOM operations JSON")
        if (arr.length() > MAX_DOM_OPS) {
            return dataStr(
                R.string.agent_patch_dom_too_many,
                "DOM operations exceed maximum limit (%1\$d)",
                MAX_DOM_OPS,
            )
        }
        return (0 until arr.length()).firstNotNullOfOrNull { i -> validateDomOp(arr.optJSONObject(i), i) }
    }

    private fun validateDomOp(obj: org.json.JSONObject?, index: Int): String? {
        if (obj == null) {
            return dataStr(R.string.agent_patch_dom_op, "Invalid DOM operation #%1\$d", index)
        }
        val action = if (obj.isNull("action")) "" else obj.optString("action").trim()
        val selector = if (obj.isNull("selector")) "" else obj.optString("selector").trim()
        val selectorBad = selector.isEmpty() || '<' in selector || '>' in selector || '\u0000' in selector
        return when {
            action !in ALLOWED_ACTIONS ->
                dataStr(R.string.agent_patch_dom_action, "Disallowed DOM action: %1\$s", action)
            selectorBad ->
                dataStr(R.string.agent_patch_css_selector, "Invalid CSS selector")
            (action == "set_text" || action == "insert_html") && isDangerousTargetSelector(selector) ->
                dataStr(R.string.agent_patch_unsafe_target, "Disallowed target element selector for %1\$s", action)
            action == "set_style" -> {
                val styleVal = if (obj.isNull("value")) "" else obj.optString("value")
                validateStyleDeclarations(styleVal)
            }
            else -> null
        }
    }

    private fun isDangerousTargetSelector(selector: String): Boolean =
        selector == "*" || DANGEROUS_TARGET_TAG_REGEX.containsMatchIn(selector)

    private fun validateStyleDeclarations(rawStyle: String): String? = when {
        rawStyle.isBlank() -> dataStr(R.string.agent_patch_style_empty, "Empty set_style value")
        UNSAFE_CSS_REGEX.containsMatchIn(rawStyle) -> dataStr(
            R.string.agent_patch_style_unsafe,
            "set_style contains disallowed constructs",
        )
        else -> splitDeclarationsQuoteAware(rawStyle)
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .firstNotNullOfOrNull(::validateSingleStyleDecl)
    }

    private fun splitDeclarationsQuoteAware(raw: String): List<String> {
        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (ch in raw) {
            when {
                escaped -> {
                    buf.append(ch)
                    escaped = false
                }
                ch == '\\' && quote != null -> {
                    buf.append(ch)
                    escaped = true
                }
                quote != null && ch == quote -> {
                    buf.append(ch)
                    quote = null
                }
                quote == null && (ch == '\'' || ch == '"') -> {
                    buf.append(ch)
                    quote = ch
                }
                quote == null && ch == ';' -> {
                    out += buf.toString()
                    buf.setLength(0)
                }
                else -> buf.append(ch)
            }
        }
        if (buf.isNotEmpty()) out += buf.toString()
        return out
    }

    private fun validateSingleStyleDecl(clean: String): String? {
        val colon = clean.indexOf(':')
        val prop = if (colon > 0) clean.substring(0, colon).trim().lowercase(Locale.ROOT) else ""
        val valPart = if (colon > 0) clean.substring(colon + 1).trim() else ""
        return when {
            colon <= 0 -> dataStr(R.string.agent_patch_style_decl, "Invalid CSS declaration in set_style")
            prop !in ALLOWED_CSS_PROPERTIES ->
                dataStr(R.string.agent_patch_style_prop, "CSS property is not allowed in set_style: %1\$s", prop)
            valPart.isEmpty() || UNSAFE_CSS_REGEX.containsMatchIn(valPart) ->
                dataStr(R.string.agent_patch_style_val, "Unsafe CSS value in set_style")
            else -> null
        }
    }

    fun isSafeStylePropertyList(rawStyle: String): Boolean = validateStyleDeclarations(rawStyle) == null
}
