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
    private const val MAX_JSON_PREFIX_BYTES = 512
    private const val MAX_OPDS_ENTRIES = 1_000
    private const val MAX_OPDS_LINKS = 256
    private val opds2ContentHints = listOf("opds+json", "webpub+json")

    fun parse(bytes: ByteArray, contentType: String, baseUrl: String): OpdsFeed {
        val isJson = opds2ContentHints.any { contentType.contains(it, ignoreCase = true) } ||
            looksLikeJsonObjectPrefix(bytes)
        return if (isJson) {
            parseOpds2Json(decodeText(bytes).trim(), baseUrl)
        } else {
            parseOpds1Atom(bytes, baseUrl)
        }
    }

    private fun looksLikeJsonObjectPrefix(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val prefixLen = minOf(bytes.size, MAX_JSON_PREFIX_BYTES)
        val prefix = decodeText(bytes.copyOfRange(0, prefixLen)).trimStart()
        return prefix.startsWith("{")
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
        val navLimit = minOf(navArray.length(), MAX_OPDS_ENTRIES)
        for (i in 0 until navLimit) {
            if (entries.size >= MAX_OPDS_ENTRIES) break
            buildOpds2NavEntry(navArray.optJSONObject(i), i, baseUrl)?.let(entries::add)
        }
        val pubs = root.optJSONArray("publications") ?: JSONArray()
        val pubLimit = minOf(pubs.length(), MAX_OPDS_ENTRIES - entries.size)
        for (i in 0 until pubLimit) {
            if (entries.size >= MAX_OPDS_ENTRIES) break
            pubs.optJSONObject(i)?.let { parseOpds2Publication(it, i, baseUrl) }?.let(entries::add)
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
        val limit = minOf(arr.length(), MAX_OPDS_LINKS)
        return (0 until limit).mapNotNull { i ->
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
    private companion object {
        const val MAX_ATOM_TEXT_CHARS = 64 * 1024
        const val MAX_ATOM_ENTRIES = 1_000
    }

    var feedTitle: String = ""
    var feedSubtitle: String = ""
    var selfUrl: String? = null
    var nextUrl: String? = null
    var searchTemplate: String? = null
    var openSearchUrl: String? = null
    val entries = mutableListOf<OpdsEntry>()

    private val elementStack = ArrayDeque<String>()
    private var ignoredDepth = 0
    private var entryDepth = 0
    private var activeTextTag: String? = null
    private var activeTextDepth = -1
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
            XmlPullParser.TEXT -> appendBoundedText(tag.text)
            XmlPullParser.END_TAG -> handleEnd(tag.name)
        }
    }

    private fun appendBoundedText(chunk: String?) {
        if (activeTextTag == null || ignoredDepth > 0 || chunk.isNullOrEmpty()) return
        val remaining = MAX_ATOM_TEXT_CHARS - textBuf.length
        if (remaining > 0) textBuf.append(chunk, 0, minOf(chunk.length, remaining))
    }

    private fun handleStart(tag: XmlPullParser) {
        val name = tag.name
        val parent = elementStack.lastOrNull()
        elementStack.addLast(name)
        if (name == "source" || name == "contributor") {
            ignoredDepth++
            return
        }
        if (ignoredDepth > 0) return
        when (name) {
            "entry" -> {
                if (entryDepth == 0) resetEntry()
                entryDepth++
            }
            "link" -> handleLink(tag, parent)
            "title", "subtitle", "id", "updated", "summary", "content", "name" ->
                maybeBeginTextCapture(name, parent)
        }
    }

    private fun maybeBeginTextCapture(name: String, parent: String?) {
        val isFeedField = entryDepth == 0 && parent == "feed" && (name == "title" || name == "subtitle")
        val isEntryField = entryDepth == 1 && parent == "entry" && name != "subtitle" && name != "name"
        val isAuthorName = entryDepth == 1 && parent == "author" && name == "name"
        if (isFeedField || isEntryField || isAuthorName) {
            activeTextTag = name
            activeTextDepth = elementStack.size
            textBuf.clear()
        }
    }

    private fun handleLink(tag: XmlPullParser, parent: String?) {
        val rawHref = tag.attr("href")?.takeIf { it.isNotBlank() } ?: return
        val resolved = resolveHref(baseUrl, rawHref) ?: return
        val link = OpdsLink(
            href = resolved,
            rel = tag.attr("rel").orEmpty(),
            type = tag.attr("type").orEmpty(),
            title = tag.attr("title").orEmpty(),
        )
        if (entryDepth == 1 && parent == "entry") {
            entryLinks += link
        } else if (entryDepth == 0 && parent == "feed") {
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
        val closingDepth = elementStack.size
        if (elementStack.isNotEmpty()) elementStack.removeLast()
        if (ignoredDepth > 0) {
            if (name == "source" || name == "contributor") ignoredDepth--
            return
        }
        val parent = elementStack.lastOrNull()
        val captured = if (activeTextTag == name && activeTextDepth == closingDepth) {
            activeTextTag = null
            activeTextDepth = -1
            textBuf.toString().trim()
        } else {
            null
        }
        if (entryDepth > 0) {
            handleEntryEnd(name, parent, captured)
        } else if (captured != null && parent == "feed") {
            handleFeedEnd(name, captured)
        }
    }

    private fun handleFeedEnd(name: String, text: String) {
        when (name) {
            "title" -> if (feedTitle.isBlank()) feedTitle = readableHtmlText(text)
            "subtitle" -> if (feedSubtitle.isBlank()) feedSubtitle = readableHtmlText(text)
        }
    }

    private fun handleEntryEnd(name: String, parent: String?, captured: String?) {
        if (name == "entry") {
            entryDepth--
            if (entryDepth == 0) commitEntry()
            return
        }
        if (captured == null) return
        if (parent == "author" && name == "name") {
            if (captured.isNotBlank()) entryAuthors += captured
        } else if (parent == "entry") {
            applyEntryField(name, captured)
        }
    }

    private fun applyEntryField(name: String, captured: String) {
        when (name) {
            "id" -> if (entryId.isBlank()) entryId = captured
            "title" -> if (entryTitle.isBlank()) entryTitle = readableHtmlText(captured)
            "updated" -> if (entryUpdated.isBlank()) entryUpdated = captured
            "summary" -> if (captured.isNotBlank()) entrySummary = readableHtmlText(captured)
            "content" -> if (entrySummary.isBlank() && captured.isNotBlank()) {
                entrySummary = readableHtmlText(captured)
            }
        }
    }

    private fun commitEntry() {
        if (entryTitle.isNotBlank() && entries.size < MAX_ATOM_ENTRIES) {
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
    }

    private fun resetEntry() {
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

private const val MIN_PRINTABLE_ASCII = 0x20
private const val ASCII_DEL = 0x7F

private fun resolveHref(baseUrl: String, rawHref: String): String? {
    val trimmed = rawHref.trim()
    val hasControl = trimmed.isEmpty() || trimmed.any { it.code < MIN_PRINTABLE_ASCII || it.code == ASCII_DEL }
    if (hasControl) return null
    return runCatching {
        val baseUri = URI(baseUrl)
        val baseScheme = baseUri.scheme?.lowercase(Locale.ROOT)
        if (baseScheme != "http" && baseScheme != "https") {
            null
        } else {
            val resolved = when {
                trimmed.startsWith("?") -> "${baseUrl.substringBefore('#').substringBefore('?')}$trimmed"
                trimmed.startsWith("#") -> "${baseUrl.substringBefore('#')}$trimmed"
                '{' in trimmed || '}' in trimmed -> URL(URL(baseUrl), trimmed).toString()
                else -> baseUri.resolve(trimmed).toString()
            }
            resolved.takeIf { isAllowedResolvedScheme(baseScheme, resolveCandidateScheme(it)) }
        }
    }.getOrNull()
}

private fun isAllowedResolvedScheme(baseScheme: String, targetScheme: String?): Boolean {
    val httpOrHttps = targetScheme == "http" || targetScheme == "https"
    val isDowngrade = baseScheme == "https" && targetScheme == "http"
    return httpOrHttps && !isDowngrade
}

private fun resolveCandidateScheme(url: String): String? =
    if ('{' in url || '}' in url) {
        runCatching { URL(url).protocol.lowercase(Locale.ROOT) }.getOrNull()
    } else {
        runCatching { URI(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
    }
