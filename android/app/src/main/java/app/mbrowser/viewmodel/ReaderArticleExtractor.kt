package app.mbrowser.viewmodel

/**
 * Pure HTML article extraction helper for Reader Mode fallback when DOM extraction is unavailable.
 */
internal object ReaderArticleExtractor {
    private const val MIN_TAG_BLOCK_LEN = 12
    private const val MAX_TAG_BLOCKS = 180
    private const val MIN_TEXT_BLOCK_LEN = 20
    private const val MAX_TEXT_BLOCKS = 120

    private val titleRegex = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    private val stripBoilerplateRegex = Regex(
        """<(script|style|noscript|svg|nav|footer)[^>]*>[\s\S]*?</\1>""",
        RegexOption.IGNORE_CASE,
    )
    private val contentTagRegex = Regex(
        """<(h[1-4]|p|li|blockquote|pre)[^>]*>([\s\S]*?)</\1>""",
        RegexOption.IGNORE_CASE,
    )
    private val htmlTagRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("\\s+")
    private val blankLinesRegex = Regex("\\n+")

    private const val SURROGATE_MIN = 0xD800
    private const val SURROGATE_MAX = 0xDFFF
    private const val DECIMAL_RADIX = 10
    private const val HEX_RADIX = 16
    private val entityRegex = Regex("&(?:#([0-9]+)|#[xX]([0-9a-fA-F]+)|([a-zA-Z][a-zA-Z0-9]*));")
    private val namedEntities = mapOf(
        "nbsp" to " ",
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "laquo" to "«",
        "raquo" to "»",
        "lsquo" to "‘",
        "rsquo" to "’",
        "ldquo" to "“",
        "rdquo" to "”",
        "bull" to "•",
        "middot" to "·",
        "times" to "×",
        "divide" to "÷",
        "plusmn" to "±",
        "deg" to "°",
        "euro" to "€",
        "pound" to "£",
        "yen" to "¥",
        "sect" to "§",
    )

    fun decodeHtmlEntities(raw: String): String = entityRegex.replace(raw) { match ->
        val dec = match.groupValues[1]
        val hex = match.groupValues[2]
        val name = match.groupValues[3]
        when {
            dec.isNotEmpty() -> decodeCodePoint(dec.toIntOrNull(DECIMAL_RADIX))
            hex.isNotEmpty() -> decodeCodePoint(hex.toIntOrNull(HEX_RADIX))
            else -> namedEntities[name] ?: match.value
        }
    }

    private fun decodeCodePoint(codePoint: Int?): String = when {
        codePoint == null || codePoint <= 0 || codePoint > Character.MAX_CODE_POINT -> "\uFFFD"
        codePoint in SURROGATE_MIN..SURROGATE_MAX -> "\uFFFD"
        else -> String(Character.toChars(codePoint))
    }

    fun extractArticleBlocksFromHtml(html: String): Pair<String, List<String>> {
        val title = titleRegex.find(html)?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(it).trim() }.orEmpty()
        val bodyOnly = html.replace(stripBoilerplateRegex, " ")
        val tagBlocks = contentTagRegex.findAll(bodyOnly)
            .map { decodeHtmlEntities(it.groupValues[2].replace(htmlTagRegex, " ").replace(whitespaceRegex, " ")).trim() }
            .filter { it.length >= MIN_TAG_BLOCK_LEN }
            .distinct()
            .take(MAX_TAG_BLOCKS)
            .toList()
        val finalBlocks = if (tagBlocks.isNotEmpty()) {
            tagBlocks
        } else {
            decodeHtmlEntities(bodyOnly.replace(htmlTagRegex, "\n"))
                .split(blankLinesRegex)
                .map { it.replace(whitespaceRegex, " ").trim() }
                .filter { it.length >= MIN_TEXT_BLOCK_LEN }
                .distinct()
                .take(MAX_TEXT_BLOCKS)
        }
        return title to finalBlocks
    }
}
