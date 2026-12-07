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

    fun decodeHtmlEntities(raw: String): String =
        raw.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")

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
