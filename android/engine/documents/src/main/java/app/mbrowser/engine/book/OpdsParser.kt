package app.mbrowser.engine.book

import app.mbrowser.engine.attr
import app.mbrowser.engine.decodeText
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.elements
import app.mbrowser.engine.readableHtmlText
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class OpdsLink(
    val href: String,
    val rel: String = "",
    val type: String = "",
    val title: String = "",
)

data class OpdsEntry(
    val id: String,
    val title: String,
    val authors: List<String> = emptyList(),
    val summary: String = "",
    val updated: String = "",
    val coverUrl: String? = null,
    val thumbnailUrl: String? = null,
    val navigationHref: String? = null,
    val acquisitionLinks: List<OpdsLink> = emptyList(),
)

data class OpdsFeed(
    val title: String,
    val subtitle: String = "",
    val selfUrl: String? = null,
    val nextPageUrl: String? = null,
    val searchUrlTemplate: String? = null,
    val openSearchDescriptionUrl: String? = null,
    val entries: List<OpdsEntry> = emptyList(),
    val isOpds2: Boolean = false,
)

/**
 * Pure OPDS 1.2 (Atom XML + OpenSearch) and OPDS 2.0 (Readium JSON) parser
 * with safe relative URI resolution and acquisition format classification.
 */
object OpdsParser {
    private val opds2ContentHints = listOf("opds+json", "webpub+json")

    fun parse(bytes: ByteArray, contentType: String, baseUrl: String): OpdsFeed {
        val text = decodeText(bytes).trim()
        val isJson = opds2ContentHints.any { contentType.contains(it, ignoreCase = true) } || text.startsWith("{")
        return if (isJson) {
            parseOpds2Json(text, baseUrl)
        } else {
            parseOpds1Atom(bytes, baseUrl)
        }
    }

    fun parseOpenSearchTemplate(bytes: ByteArray, baseUrl: String): String? {
        var found: String? = null
        elements(bytes) { tag, event ->
            if (event == XmlPullParser.START_TAG && tag.name.equals("Url", ignoreCase = true) && found == null) {
                val type = tag.attr("type").orEmpty()
                val tpl = tag.attr("template")?.takeIf { it.isNotBlank() } ?: return@elements
                if (type.isBlank() || type.contains("atom+xml", true) || type.contains("opds", true)) {
                    found = resolveHref(baseUrl, tpl)
                }
            }
        }
        return found
    }

    fun expandSearchTemplate(template: String, query: String): String {
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val replaced = template
            .replace("{searchTerms}", encoded)
            .replace("{searchTerms?}", encoded)
        return replaced.replace(Regex("""\{[^}]*\}"""), "")
    }

    fun formatLabelForLink(link: OpdsLink): String {
        val typeLower = link.type.lowercase(Locale.ROOT)
        val hrefLower = link.href.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            "epub" in typeLower || hrefLower.endsWith(".epub") -> "EPUB"
            hrefLower.endsWith(".fb2.zip") || ("fb2" in typeLower && "zip" in typeLower) -> "FB2.ZIP"
            "fb2" in typeLower || hrefLower.endsWith(".fb2") -> "FB2"
            "pdf" in typeLower || hrefLower.endsWith(".pdf") -> "PDF"
            "mobipocket" in typeLower || hrefLower.endsWith(".mobi") -> "MOBI"
            "azw3" in typeLower || hrefLower.endsWith(".azw3") -> "AZW3"
            "cbz" in typeLower || hrefLower.endsWith(".cbz") -> "CBZ"
            "cbr" in typeLower || hrefLower.endsWith(".cbr") -> "CBR"
            "djvu" in typeLower || hrefLower.endsWith(".djvu") || hrefLower.endsWith(".djv") -> "DJVU"
            else -> link.title.ifBlank {
                typeLower.substringAfter('/').uppercase(Locale.ROOT)
                    .ifBlank { docStr(R.string.doc_opds_file_upper, "FILE") }
            }
        }
    }

    private fun parseOpds1Atom(bytes: ByteArray, baseUrl: String): OpdsFeed {
        val state = AtomParseState(baseUrl)
        elements(bytes) { tag, event -> state.onEvent(tag, event) }
        return state.toFeed()
    }

    private fun parseOpds2Json(rawJson: String, baseUrl: String): OpdsFeed {
        val root = JSONObject(rawJson)
        val meta = root.optJSONObject("metadata")
        val title = meta?.optString("title").orEmpty().trim()
        val subtitle = meta?.optString("subtitle").orEmpty().trim()
        val feedLinks = parseOpds2Links(root.optJSONArray("links"), baseUrl)
        val selfUrl = feedLinks.firstOrNull { it.rel == "self" }?.href
        val nextUrl = feedLinks.firstOrNull { it.rel == "next" }?.href
        val searchLink = feedLinks.firstOrNull { it.rel == "search" }
        val entries = mutableListOf<OpdsEntry>()
        val navArray = root.optJSONArray("navigation") ?: JSONArray()
        entries += (0 until navArray.length()).mapNotNull { i ->
            buildOpds2NavEntry(navArray.optJSONObject(i), i, baseUrl)
        }
        val pubs = root.optJSONArray("publications") ?: JSONArray()
        entries += (0 until pubs.length()).mapNotNull { i ->
            pubs.optJSONObject(i)?.let { parseOpds2Publication(it, i, baseUrl) }
        }
        return OpdsFeed(
            title = title,
            subtitle = subtitle,
            selfUrl = selfUrl,
            nextPageUrl = nextUrl,
            searchUrlTemplate = searchLink?.href?.takeIf { "{searchTerms" in it },
            openSearchDescriptionUrl = searchLink?.href?.takeUnless { "{searchTerms" in it },
            entries = entries,
            isOpds2 = true,
        )
    }

    private fun parseOpds2Publication(pub: JSONObject, index: Int, baseUrl: String): OpdsEntry? {
        val meta = pub.optJSONObject("metadata") ?: return null
        val title = meta.optString("title").trim()
        if (title.isBlank()) return null
        val authors = extractOpds2Authors(meta.opt("author"))
        val summary = meta.optString("description").let(::readableHtmlText)
        val links = parseOpds2Links(pub.optJSONArray("links"), baseUrl)
        val images = parseOpds2Links(pub.optJSONArray("images"), baseUrl)
        val acquisitions = links.filter { isAcquisitionRel(it.rel) }
        val nav = links.firstOrNull { !isAcquisitionRel(it.rel) && it.rel != "self" }?.href
        val cover = images.firstOrNull { it.rel.contains("cover", true) || it.rel.isBlank() }?.href
        val thumb = images.firstOrNull { it.rel.contains("thumb", true) }?.href ?: cover
        return OpdsEntry(
            id = meta.optString("identifier").ifBlank { "pub:$index:$title" },
            title = title,
            authors = authors,
            summary = summary,
            updated = meta.optString("modified"),
            coverUrl = cover,
            thumbnailUrl = thumb,
            navigationHref = nav.takeIf { acquisitions.isEmpty() },
            acquisitionLinks = acquisitions,
        )
    }

    private fun extractOpds2Authors(raw: Any?): List<String> = when (raw) {
        is String -> listOfNotNull(raw.trim().takeIf { it.isNotEmpty() })
        is JSONObject -> listOfNotNull(raw.optString("name").trim().takeIf { it.isNotEmpty() })
        is JSONArray -> (0 until raw.length()).mapNotNull { idx ->
            when (val item = raw.opt(idx)) {
                is String -> item.trim().takeIf { it.isNotEmpty() }
                is JSONObject -> item.optString("name").trim().takeIf { it.isNotEmpty() }
                else -> null
            }
        }
        else -> emptyList()
    }

    private fun buildOpds2NavEntry(navObj: JSONObject?, index: Int, baseUrl: String): OpdsEntry? {
        val href = navObj?.optString("href")?.let { resolveHref(baseUrl, it) } ?: return null
        return OpdsEntry(
            id = "nav:$index:$href",
            title = navObj.optString("title").ifBlank { href },
            navigationHref = href,
        )
    }

    private fun parseOpds2Links(arr: JSONArray?, baseUrl: String): List<OpdsLink> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val href = resolveHref(baseUrl, obj.optString("href")) ?: return@mapNotNull null
            OpdsLink(
                href = href,
                rel = obj.optString("rel"),
                type = obj.optString("type"),
                title = obj.optString("title"),
            )
        }
    }
}

private class AtomParseState(private val baseUrl: String) {
    var feedTitle: String = ""
    var feedSubtitle: String = ""
    var selfUrl: String? = null
    var nextUrl: String? = null
    var searchTemplate: String? = null
    var openSearchUrl: String? = null
    val entries = mutableListOf<OpdsEntry>()

    private var inEntry = false
    private var inAuthor = false
    private var activeTextTag: String? = null
    private val textBuf = StringBuilder()

    private var entryId = ""
    private var entryTitle = ""
    private var entrySummary = ""
    private var entryUpdated = ""
    private val entryAuthors = mutableListOf<String>()
    private val entryLinks = mutableListOf<OpdsLink>()

    fun onEvent(tag: XmlPullParser, event: Int) {
        when (event) {
            XmlPullParser.START_TAG -> handleStart(tag)
            XmlPullParser.TEXT -> if (activeTextTag != null) textBuf.append(tag.text)
            XmlPullParser.END_TAG -> handleEnd(tag.name)
        }
    }

    private fun handleStart(tag: XmlPullParser) {
        when (tag.name) {
            "entry" -> resetEntry()
            "author" -> inAuthor = true
            "link" -> handleLink(tag)
            "title", "subtitle", "id", "updated", "summary", "content", "name" -> {
                activeTextTag = tag.name
                textBuf.clear()
            }
        }
    }

    private fun handleLink(tag: XmlPullParser) {
        val rawHref = tag.attr("href")?.takeIf { it.isNotBlank() } ?: return
        val resolved = resolveHref(baseUrl, rawHref) ?: return
        val link = OpdsLink(
            href = resolved,
            rel = tag.attr("rel").orEmpty(),
            type = tag.attr("type").orEmpty(),
            title = tag.attr("title").orEmpty(),
        )
        if (inEntry) {
            entryLinks += link
        } else {
            classifyFeedLink(link)
        }
    }

    private fun classifyFeedLink(link: OpdsLink) {
        val rel = link.rel.lowercase(Locale.ROOT)
        when {
            rel == "self" && selfUrl == null -> selfUrl = link.href
            rel == "next" && nextUrl == null -> nextUrl = link.href
            rel == "search" -> {
                if ("opensearchdescription" in link.type.lowercase(Locale.ROOT)) {
                    openSearchUrl = openSearchUrl ?: link.href
                } else {
                    searchTemplate = searchTemplate ?: link.href
                }
            }
        }
    }

    private fun handleEnd(name: String) {
        val text = textBuf.toString().trim()
        if (inEntry) handleEntryEnd(name, text) else handleFeedEnd(name, text)
        if (name == "author") inAuthor = false
        if (name == activeTextTag) activeTextTag = null
    }

    private fun handleFeedEnd(name: String, text: String) {
        when (name) {
            "title" -> if (feedTitle.isBlank()) feedTitle = readableHtmlText(text)
            "subtitle" -> if (feedSubtitle.isBlank()) feedSubtitle = readableHtmlText(text)
        }
    }

    private fun handleEntryEnd(name: String, text: String) {
        when (name) {
            "id" -> if (entryId.isBlank()) entryId = text
            "title" -> if (entryTitle.isBlank()) entryTitle = readableHtmlText(text)
            "updated" -> if (entryUpdated.isBlank()) entryUpdated = text
            "name" -> if (inAuthor && text.isNotBlank()) entryAuthors += text
            "summary" -> if (text.isNotBlank()) entrySummary = readableHtmlText(text)
            "content" -> if (entrySummary.isBlank() && text.isNotBlank()) entrySummary = readableHtmlText(text)
            "entry" -> commitEntry()
        }
    }

    private fun commitEntry() {
        if (entryTitle.isNotBlank()) {
            val cover = entryLinks.firstOrNull {
                val r = it.rel.lowercase(Locale.ROOT)
                "image" in r && "thumbnail" !in r
            }?.href
            val thumb = entryLinks.firstOrNull { "thumbnail" in it.rel.lowercase(Locale.ROOT) }?.href ?: cover
            val acquisitions = entryLinks.filter { isAcquisitionRel(it.rel) }
            val nav = entryLinks.firstOrNull {
                val r = it.rel.lowercase(Locale.ROOT)
                val t = it.type.lowercase(Locale.ROOT)
                "subsection" in r || "catalog" in t || ("atom+xml" in t && !isAcquisitionRel(r))
            }?.href
            entries += OpdsEntry(
                id = entryId.ifBlank { "entry:${entries.size}:$entryTitle" },
                title = entryTitle,
                authors = entryAuthors.toList(),
                summary = entrySummary,
                updated = entryUpdated,
                coverUrl = cover,
                thumbnailUrl = thumb,
                navigationHref = nav.takeIf { acquisitions.isEmpty() },
                acquisitionLinks = acquisitions,
            )
        }
        inEntry = false
    }

    private fun resetEntry() {
        inEntry = true
        inAuthor = false
        entryId = ""
        entryTitle = ""
        entrySummary = ""
        entryUpdated = ""
        entryAuthors.clear()
        entryLinks.clear()
    }

    fun toFeed(): OpdsFeed = OpdsFeed(
        title = feedTitle,
        subtitle = feedSubtitle,
        selfUrl = selfUrl,
        nextPageUrl = nextUrl,
        searchUrlTemplate = searchTemplate,
        openSearchDescriptionUrl = openSearchUrl,
        entries = entries,
        isOpds2 = false,
    )
}

private fun isAcquisitionRel(rel: String): Boolean {
    val lower = rel.lowercase(Locale.ROOT)
    return "acquisition" in lower
}

private fun resolveHref(baseUrl: String, rawHref: String): String? {
    val trimmed = rawHref.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        URI(baseUrl)
        when {
            trimmed.startsWith("?") -> "${baseUrl.substringBefore('#').substringBefore('?')}$trimmed"
            trimmed.startsWith("#") -> "${baseUrl.substringBefore('#')}$trimmed"
            '{' in trimmed || '}' in trimmed -> URL(URL(baseUrl), trimmed).toString()
            else -> URI(baseUrl).resolve(trimmed).toString()
        }
    }.getOrNull()
}
