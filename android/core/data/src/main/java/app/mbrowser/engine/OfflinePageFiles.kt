package app.mbrowser.engine

import androidx.core.util.AtomicFile
import app.mbrowser.core.data.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object OfflinePageFiles {
    private const val MAX_HTML_BYTES = 128 * 1024 * 1024
    private const val MAX_ASSET_BYTES = 12 * 1024 * 1024
    private const val MAX_EMBEDDED_ASSETS_BYTES = 64 * 1024 * 1024
    private const val SNIFF_HEAD_BYTES = 128
    private const val IMG_SUFFIX_GROUP = 3
    private const val POLICY =
        """<meta charset="utf-8"><meta http-equiv="Content-Security-Policy" """ +
            """content="default-src 'none'; img-src data: blob:; style-src 'unsafe-inline'; """ +
            """font-src data:; media-src data:; base-uri 'none'; form-action 'none'">"""
    private val rawSkipTags = setOf("script", "style", "title", "textarea", "xmp", "noembed", "noframes", "noscript")
    private val mediaTag = Regex("""<(img|video|image)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val mediaAttr = Regex("""\b(src|poster|xlink:href|href)\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val legacyAsset = Regex("""assets/img_(\d+)\.(webp|png|jpe?g|gif|avif|svg)""", RegexOption.IGNORE_CASE)
    private val pendingToken = Regex("""mb-pending-asset://[^\s"'<>]+""")
    private val pendingTokenAttr = Regex(
        """\s+(?:src|poster|href|xlink:href)\s*=\s*(?:"(mb-pending-asset://[^"]+)"|'(mb-pending-asset://[^']+)')""",
        RegexOption.IGNORE_CASE,
    )
    private val legacyFormTag = Regex(
        """<!--[\s\S]*?-->|<style\b[^>]*>[\s\S]*?</style>|<(input|textarea|select)\b[^>]*>(?:[\s\S]*?</\1>)?""",
        RegexOption.IGNORE_CASE,
    )

    private val pngMagic = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val jpegMagic = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private val bmpMagic = byteArrayOf(0x42, 0x4D)
    private val icoMagic = byteArrayOf(0x00, 0x00, 0x01, 0x00)
    private val gif87Magic = "GIF87a".encodeToByteArray()
    private val gif89Magic = "GIF89a".encodeToByteArray()
    private val riffMagic = "RIFF".encodeToByteArray()
    private val webpMagic = "WEBP".encodeToByteArray()
    private val ftypMagic = "ftyp".encodeToByteArray()

    private fun ByteArray.matchesAt(offset: Int, signature: ByteArray): Boolean =
        size >= offset + signature.size && signature.indices.all { i -> this[offset + i] == signature[i] }

    private fun looksLikeHtmlDocument(bytes: ByteArray): Boolean {
        val headStr = String(bytes, 0, minOf(bytes.size, SNIFF_HEAD_BYTES), Charsets.UTF_8).trimStart().lowercase()
        return headStr.startsWith("<!doctype") || headStr.startsWith("<html")
    }

    private fun sniffMarkupImageMime(bytes: ByteArray): String? {
        val headStr = String(bytes, 0, minOf(bytes.size, SNIFF_HEAD_BYTES), Charsets.UTF_8).trimStart().lowercase()
        return if (headStr.startsWith("<svg") || (headStr.startsWith("<?xml") && headStr.contains("<svg"))) {
            "image/svg+xml"
        } else {
            null
        }
    }

    fun detectOfflineImageMime(bytes: ByteArray, declaredMime: String = ""): String? {
        if (bytes.isEmpty()) return null
        val sniffed = when {
            bytes.matchesAt(0, pngMagic) -> "image/png"
            bytes.matchesAt(0, jpegMagic) -> "image/jpeg"
            bytes.matchesAt(0, gif87Magic) || bytes.matchesAt(0, gif89Magic) -> "image/gif"
            bytes.matchesAt(0, riffMagic) && bytes.matchesAt(8, webpMagic) -> "image/webp"
            bytes.matchesAt(0, bmpMagic) -> "image/bmp"
            bytes.matchesAt(0, icoMagic) -> "image/x-icon"
            bytes.matchesAt(4, ftypMagic) && bytes.size >= 12 &&
                String(bytes, 8, 4, Charsets.US_ASCII).let { it == "avif" || it == "avis" } -> "image/avif"
            else -> sniffMarkupImageMime(bytes)
        }
        if (sniffed != null) return sniffed
        if (looksLikeHtmlDocument(bytes)) return null
        val cleanDeclared = declaredMime.substringBefore(';').trim().lowercase()
        if (cleanDeclared == "text/html" || cleanDeclared == "application/xhtml+xml") return null
        return cleanDeclared.takeIf { it.startsWith("image/") }
    }

    fun applyPendingAssetsToHtml(
        html: String,
        resolvedReplacements: Map<String, String>,
        unresolvedTokens: Set<String>,
    ): String {
        if (resolvedReplacements.isEmpty() && unresolvedTokens.isEmpty()) return html
        var out = html
        if (unresolvedTokens.isNotEmpty()) {
            out = pendingTokenAttr.replace(out) { match ->
                val token = match.groupValues[1].ifEmpty { match.groupValues[2] }
                if (token in unresolvedTokens) "" else match.value
            }
        }
        if (resolvedReplacements.isNotEmpty()) {
            out = pendingToken.replace(out) { match ->
                resolvedReplacements[match.value] ?: match.value
            }
            val customKeys = resolvedReplacements.keys
                .filter { it.isNotEmpty() && !it.startsWith("mb-pending-asset://") }
                .sortedByDescending { it.length }
            if (customKeys.isNotEmpty()) {
                val customPattern = Regex(customKeys.joinToString("|") { Regex.escape(it) })
                out = customPattern.replace(out) { match ->
                    resolvedReplacements[match.value] ?: match.value
                }
            }
        }
        return out
    }

    fun prepare(source: File, output: File, zipped: Boolean): File {
        require(source.isFile)
        if (output.isFile && output.lastModified() >= source.lastModified()) return output
        val html = if (zipped) extract(source) else source.inputStream().use { it.readLimited().decodeToString() }
        require(html.isNotBlank()) {
            dataStr(R.string.offline_err_empty, "Page file is empty")
        }
        return write(output, html)
    }

    private const val COMMENT_OPEN_LEN = 4
    private const val COMMENT_CLOSE_LEN = 3

    private fun findHeadInsertionIndex(html: String): Int? {
        var i = 0
        var result: Int? = null
        while (i < html.length && result == null) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                i = html.length
            } else if (html.startsWith("<!--", lt)) {
                val endComment = html.indexOf("-->", lt + COMMENT_OPEN_LEN)
                i = if (endComment >= 0) endComment + COMMENT_CLOSE_LEN else html.length
            } else {
                val (foundIdx, nextPos) = inspectTagAt(html, lt)
                result = foundIdx
                i = nextPos
            }
        }
        return result
    }

    private fun inspectTagAt(html: String, lt: Int): Pair<Int?, Int> {
        val isClose = lt + 1 < html.length && html[lt + 1] == '/'
        val nameStart = if (isClose) lt + 2 else lt + 1
        var nameEnd = nameStart
        while (nameEnd < html.length && (html[nameEnd].isLetterOrDigit() || html[nameEnd] == '-')) {
            nameEnd++
        }
        val tagName = html.substring(nameStart, nameEnd).lowercase()
        val gt = html.indexOf('>', nameEnd)
        return when {
            gt < 0 -> null to html.length
            !isClose && tagName == "head" -> (gt + 1) to html.length
            !isClose && tagName in rawSkipTags -> {
                val closeTag = html.indexOf("</$tagName", gt + 1, ignoreCase = true)
                val closeGt = if (closeTag >= 0) html.indexOf('>', closeTag) else -1
                null to (if (closeGt >= 0) closeGt + 1 else html.length)
            }
            else -> null to (gt + 1)
        }
    }

    fun write(file: File, html: String): File {
        val policyStart = findHeadInsertionIndex(html)
        val safeHtml = if (policyStart != null && html.startsWith(POLICY, policyStart)) html else {
            if (policyStart == null) "$POLICY$html"
            else html.substring(0, policyStart) + POLICY + html.substring(policyStart)
        }
        val target = AtomicFile(file)
        val stream = target.startWrite()
        var finished = false
        try {
            stream.write(safeHtml.encodeToByteArray())
            target.finishWrite(stream)
            finished = true
        } finally {
            if (!finished) target.failWrite(stream)
        }
        return file
    }

    private fun extract(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("index.html")
            ?: error(dataStr(R.string.offline_err_no_index, "Archive is missing index.html"))
        var html = zip.getInputStream(entry).use { it.readLimited().decodeToString() }
        val css = zip.getEntry("styles.css")?.let { zip.getInputStream(it).use { input -> input.readLimited().decodeToString() } }
        if (!css.isNullOrBlank()) {
            val insertion = findHeadInsertionIndex(html) ?: 0
            html = html.substring(0, insertion) + "<style>" +
                css.replace("</style", "<\\/style", ignoreCase = true) + "</style>" + html.substring(insertion)
        }
        val stateJsonText = zip.getEntry("state.json")?.let {
            zip.getInputStream(it).use { input -> input.readLimited().decodeToString() }
        }
        if (!stateJsonText.isNullOrBlank()) {
            html = applyLegacyStateFormValues(html, stateJsonText)
        }
        embedZipAssets(zip, html)
    }

    private fun parseLegacyFormValues(stateJsonText: String): Map<Int, Pair<String, String>> {
        val stateObj = runCatching { Json.parseToJsonElement(stateJsonText).jsonObject }.getOrNull() ?: return emptyMap()
        if (stateObj["formAttributesEmbedded"]?.jsonPrimitive?.booleanOrNull == true) return emptyMap()
        val formArr = runCatching { stateObj["formValues"]?.jsonArray }.getOrNull() ?: return emptyMap()
        val byIndex = HashMap<Int, Pair<String, String>>(formArr.size)
        for (element in formArr) {
            val item = runCatching { element.jsonObject }.getOrNull() ?: continue
            val idx = item["idx"]?.jsonPrimitive?.intOrNull ?: -1
            val name = item["name"]?.jsonPrimitive?.content.orEmpty()
            val value = item["value"]?.jsonPrimitive?.content.orEmpty()
            if (idx >= 0) byIndex[idx] = name to value
        }
        return byIndex
    }

    private fun applyLegacyStateFormValues(html: String, stateJsonText: String): String {
        val byIndex = parseLegacyFormValues(stateJsonText)
        if (byIndex.isEmpty()) return html
        var domIdx = 0
        return legacyFormTag.replace(html) { match ->
            val tag = match.groupValues[1].lowercase()
            if (tag.isEmpty()) return@replace match.value
            val idx = domIdx++
            val (expectedName, value) = byIndex[idx] ?: return@replace match.value
            rewriteLegacyFormControl(match.value, tag, expectedName, value)
        }
    }

    private fun rewriteLegacyFormControl(snippet: String, tag: String, expectedName: String, value: String): String {
        val openEnd = snippet.indexOf('>')
        if (openEnd < 0) return snippet
        val openTag = snippet.substring(0, openEnd + 1)
        if (expectedName.isNotEmpty()) {
            val idMatch = Regex("""\b(?:name|id)\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(openTag)
            if (idMatch != null && idMatch.groupValues[1] != expectedName) return snippet
        }
        val escVal = value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        return when (tag) {
            "input" -> rewriteLegacyInputTag(openTag, escVal, value)
            "textarea" -> "$openTag$escVal</textarea>"
            "select" -> if (Regex("""\bmultiple\b""", RegexOption.IGNORE_CASE).containsMatchIn(openTag)) {
                snippet
            } else {
                rewriteLegacySelectTag(snippet, value)
            }
            else -> snippet
        }
    }

    private fun rewriteLegacyInputTag(openTag: String, escVal: String, rawVal: String): String {
        val type = Regex("""\btype\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            .find(openTag)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
        return when {
            type in setOf("password", "hidden", "file", "button", "submit", "reset", "image") -> openTag
            type == "checkbox" || type == "radio" -> {
                val checkedRegex = Regex("""\s+\bchecked(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?""", RegexOption.IGNORE_CASE)
                val stripped = openTag.replace(checkedRegex, "")
                if (rawVal.equals("true", ignoreCase = true)) {
                    stripped.dropLast(1) + " checked>"
                } else {
                    stripped
                }
            }
            else -> {
                val valRegex = Regex("""\s+\bvalue\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE)
                val stripped = openTag.replace(valRegex, "")
                stripped.dropLast(1) + " value=\"$escVal\">"
            }
        }
    }

    private fun rewriteLegacySelectTag(snippet: String, selectedValue: String): String {
        val optPattern = Regex("""<option\b([^>]*)>([\s\S]*?)</option>""", RegexOption.IGNORE_CASE)
        return optPattern.replace(snippet) { optMatch ->
            val attrs = optMatch.groupValues[1]
            val label = optMatch.groupValues[2]
            val valAttr = Regex("""\bvalue\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE).find(attrs)
            val optVal = valAttr?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                ?: label.replace(Regex("<[^>]+>"), "").trim()
            val selectedRegex = Regex("""\s+\bselected(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?""", RegexOption.IGNORE_CASE)
            val cleanAttrs = attrs.replace(selectedRegex, "")
            if (optVal == selectedValue) "<option$cleanAttrs selected>$label</option>" else "<option$cleanAttrs>$label</option>"
        }
    }

    private class ZipAssetEmbedContext(
        private val zip: ZipFile,
        private val assetsByName: Map<String, ZipEntry>,
        private val legacyAssets: Map<Int, ZipEntry>,
        private val encodeAsset: (ZipFile, ZipEntry, Int) -> Pair<String, Int>?,
    ) {
        private val indices = linkedMapOf<String, Int>()
        private val encoded = mutableMapOf<String, String>()
        private var embeddedBytes = 0

        fun rewriteAttr(tagName: String, attrMatch: MatchResult): String {
            val attrName = attrMatch.groupValues[1].lowercase()
            val matchesTarget = when (tagName) {
                "img" -> attrName == "src"
                "video" -> attrName == "poster"
                else -> attrName == "href" || attrName == "xlink:href"
            }
            if (!matchesTarget) return attrMatch.value
            val quote = if (attrMatch.value.endsWith("'")) "'" else "\""
            val url = if (quote == "\"") attrMatch.groupValues[2] else attrMatch.groupValues[IMG_SUFFIX_GROUP]
            if (url.startsWith("data:", true)) return attrMatch.value
            val asset = assetsByName[url]
                ?: (if (tagName == "img") legacyAssets[indices.getOrPut(url) { indices.size }] else null)
                ?: return attrMatch.value
            val data = encoded[asset.name]
                ?: encodeAsset(zip, asset, embeddedBytes)?.also { (dataUrl, addedBytes) ->
                    embeddedBytes += addedBytes
                    encoded[asset.name] = dataUrl
                }?.first
                ?: return attrMatch.value
            return "${attrMatch.groupValues[1]}=$quote$data$quote"
        }
    }

    private fun embedZipAssets(zip: ZipFile, html: String): String {
        val assetsByName = zip.entries().asSequence().associateBy { it.name }
        val assets = zip.entries().asSequence().mapNotNull { asset ->
            val match = legacyAsset.matchEntire(asset.name) ?: return@mapNotNull null
            match.groupValues[1].toIntOrNull()?.let { it to asset }
        }.toMap()
        if (assets.isEmpty() && assetsByName.keys.none { it.startsWith("assets/") }) return html

        val ctx = ZipAssetEmbedContext(zip, assetsByName, assets, ::encodeAssetDataUrl)
        return mediaTag.replace(html) { tagMatch ->
            val tagName = tagMatch.groupValues[1].lowercase()
            mediaAttr.replace(tagMatch.value) { attrMatch ->
                ctx.rewriteAttr(tagName, attrMatch)
            }
        }
    }

    private fun encodeAssetDataUrl(
        zip: ZipFile,
        asset: ZipEntry,
        embeddedBytesSoFar: Int,
    ): Pair<String, Int>? {
        val bytes = zip.getInputStream(asset).use { it.readLimited(MAX_ASSET_BYTES) }
        if (embeddedBytesSoFar + bytes.size > MAX_EMBEDDED_ASSETS_BYTES) return null
        val lower = asset.name.lowercase()
        val fallbackMime = when {
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".avif") -> "image/avif"
            else -> "image/jpeg"
        }
        val mime = detectOfflineImageMime(bytes, fallbackMime) ?: return null
        return "data:$mime;base64,${Base64.getEncoder().encodeToString(bytes)}" to bytes.size
    }

    fun exportReadingHtmlAsZip(
        htmlFile: File,
        title: String,
        url: String,
        scrollPct: Int,
        destOut: OutputStream,
    ) {
        require(htmlFile.isFile) {
            dataStr(R.string.offline_err_missing, "Offline file not found")
        }
        require(htmlFile.length() <= MAX_HTML_BYTES) {
            dataStr(R.string.offline_err_too_large, "Page file is too large")
        }
        val stateJson = """{"url":${JsonPrimitive(url)},""" +
            """"title":${JsonPrimitive(title)},"scrollPct":$scrollPct,"formatVersion":3}"""
        ZipOutputStream(destOut).use { zip ->
            zip.putNextEntry(ZipEntry("index.html"))
            htmlFile.inputStream().use { input ->
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                var copied = 0L
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    copied += count
                    require(copied <= MAX_HTML_BYTES) {
                        dataStr(R.string.offline_err_too_large, "Page file is too large")
                    }
                    zip.write(buf, 0, count)
                }
            }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("state.json"))
            zip.write(stateJson.encodeToByteArray())
            zip.closeEntry()
        }
    }

    private fun InputStream.readLimited(limit: Int = MAX_HTML_BYTES): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = read(buffer)
            if (count < 0) return output.toByteArray()
            require(output.size() + count <= limit) {
                dataStr(R.string.offline_err_too_large, "Page file is too large")
            }
            output.write(buffer, 0, count)
        }
    }
}
