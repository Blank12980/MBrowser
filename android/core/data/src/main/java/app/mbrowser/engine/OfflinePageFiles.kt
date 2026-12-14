package app.mbrowser.engine

import androidx.core.util.AtomicFile
import app.mbrowser.core.data.R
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
    private val head = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private val image = Regex("""(<img\s[^>]*?\bsrc\s*=\s*["'])([^"']+)(["'])""", RegexOption.IGNORE_CASE)
    private val legacyAsset = Regex("""assets/img_(\d+)\.(webp|png|jpe?g|gif|avif|svg)""", RegexOption.IGNORE_CASE)
    private val pendingTokenAttr = Regex(
        """\s+(?:src|href|xlink:href)\s*=\s*(?:"(mb-pending-asset://[^"]+)"|'(mb-pending-asset://[^']+)')""",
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
        for ((token, replacement) in resolvedReplacements) {
            if (token.isNotEmpty() && out.contains(token)) {
                out = out.replace(token, replacement)
            }
        }
        if (unresolvedTokens.isNotEmpty()) {
            out = pendingTokenAttr.replace(out) { match ->
                val token = match.groupValues[1].ifEmpty { match.groupValues[2] }
                if (token in unresolvedTokens) "" else match.value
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

    fun write(file: File, html: String): File {
        val policyStart = head.find(html)?.range?.last?.plus(1)
        val safeHtml = if (policyStart != null && html.startsWith(POLICY, policyStart)) html else {
            if (policyStart == null) "$POLICY$html"
            else html.substring(0, policyStart) + POLICY + html.substring(policyStart)
        }
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try {
            stream.write(safeHtml.encodeToByteArray())
            target.finishWrite(stream)
        } catch (e: java.io.IOException) {
            target.failWrite(stream)
            throw e
        }
        return file
    }

    private fun extract(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("index.html")
            ?: error(dataStr(R.string.offline_err_no_index, "Archive is missing index.html"))
        var html = zip.getInputStream(entry).use { it.readLimited().decodeToString() }
        val css = zip.getEntry("styles.css")?.let { zip.getInputStream(it).use { input -> input.readLimited().decodeToString() } }
        if (!css.isNullOrBlank()) {
            val insertion = head.find(html)?.range?.last?.plus(1) ?: 0
            html = html.substring(0, insertion) + "<style>" +
                css.replace("</style", "<\\/style", ignoreCase = true) + "</style>" + html.substring(insertion)
        }
        embedZipAssets(zip, html)
    }

    private fun embedZipAssets(zip: ZipFile, html: String): String {
        val assetsByName = zip.entries().asSequence().associateBy { it.name }
        val assets = zip.entries().asSequence().mapNotNull { asset ->
            val match = legacyAsset.matchEntire(asset.name) ?: return@mapNotNull null
            match.groupValues[1].toIntOrNull()?.let { it to asset }
        }.toMap()
        if (assets.isEmpty() && assetsByName.keys.none { it.startsWith("assets/") }) return html

        val indices = linkedMapOf<String, Int>()
        var embeddedBytes = 0
        val encoded = mutableMapOf<String, String>()
        return image.replace(html) { match ->
            val url = match.groupValues[2]
            if (url.startsWith("data:", true)) return@replace match.value
            val asset = assetsByName[url] ?: assets[indices.getOrPut(url) { indices.size }] ?: return@replace match.value
            val data = encoded[asset.name] ?: encodeAssetDataUrl(zip, asset, embeddedBytes)?.also { (dataUrl, addedBytes) ->
                embeddedBytes += addedBytes
                encoded[asset.name] = dataUrl
            }?.first ?: return@replace match.value
            match.groupValues[1] + data + match.groupValues[IMG_SUFFIX_GROUP]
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
        val mime = detectOfflineImageMime(bytes, fallbackMime) ?: fallbackMime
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
        val htmlBytes = htmlFile.readBytes()
        val stateJson = """{"url":${org.json.JSONObject.quote(url)},""" +
            """"title":${org.json.JSONObject.quote(title)},"scrollPct":$scrollPct,"formatVersion":3}"""
        ZipOutputStream(destOut).use { zip ->
            zip.putNextEntry(ZipEntry("index.html"))
            zip.write(htmlBytes)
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
