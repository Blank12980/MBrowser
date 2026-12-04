package app.mbrowser.engine

import androidx.core.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object OfflinePageFiles {
    private const val MAX_HTML_BYTES = 128 * 1024 * 1024
    private const val POLICY = "<meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" " +
        "content=\"default-src 'none'; img-src data: blob:; style-src 'unsafe-inline'; font-src data:; media-src data:; " +
        "base-uri 'none'; form-action 'none'\">"
    private val head = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private val image = Regex("""(<img\s[^>]*?\bsrc\s*=\s*["'])([^"']+)(["'])""", RegexOption.IGNORE_CASE)
    private val legacyAsset = Regex("""assets/img_(\d+)\.(webp|png|jpe?g|gif|avif|svg)""", RegexOption.IGNORE_CASE)
    private val pendingTokenAttr = Regex(
        """\s+(?:src|href|xlink:href)\s*=\s*(?:"(mb-pending-asset://[^"]+)"|'(mb-pending-asset://[^']+)')""",
        RegexOption.IGNORE_CASE,
    )

    internal fun detectOfflineImageMime(bytes: ByteArray, declaredMime: String = ""): String? {
        if (bytes.isEmpty()) return null
        val sniffed = when {
            bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() && bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() && bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte() -> "image/png"
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte() -> "image/jpeg"
            bytes.size >= 6 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() && bytes[3] == 0x38.toByte() &&
                (bytes[4] == 0x37.toByte() || bytes[4] == 0x39.toByte()) && bytes[5] == 0x61.toByte() -> "image/gif"
            bytes.size >= 12 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() && bytes[8] == 0x57.toByte() &&
                bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte() -> "image/webp"
            bytes.size >= 2 && bytes[0] == 0x42.toByte() && bytes[1] == 0x4D.toByte() -> "image/bmp"
            bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
                bytes[2] == 0x01.toByte() && bytes[3] == 0x00.toByte() -> "image/x-icon"
            bytes.size >= 12 && bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() &&
                bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte() &&
                String(bytes, 8, 4, Charsets.US_ASCII).let { it == "avif" || it == "avis" } -> "image/avif"
            else -> {
                val headStr = String(bytes, 0, minOf(bytes.size, 128), Charsets.UTF_8).trimStart().lowercase()
                when {
                    headStr.startsWith("<!doctype") || headStr.startsWith("<html") -> return null
                    headStr.startsWith("<svg") || (headStr.startsWith("<?xml") && headStr.contains("<svg")) -> "image/svg+xml"
                    else -> null
                }
            }
        }
        if (sniffed != null) return sniffed
        val cleanDeclared = declaredMime.substringBefore(';').trim().lowercase()
        if (cleanDeclared == "text/html" || cleanDeclared == "application/xhtml+xml") return null
        return cleanDeclared.takeIf { it.startsWith("image/") }
    }

    internal fun applyPendingAssetsToHtml(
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
        require(html.isNotBlank()) { "Файл страницы пуст" }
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
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        return file
    }

    private fun extract(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("index.html") ?: error("В архиве отсутствует index.html")
        var html = zip.getInputStream(entry).use { it.readLimited().decodeToString() }
        val css = zip.getEntry("styles.css")?.let { zip.getInputStream(it).use { input -> input.readLimited().decodeToString() } }
        if (!css.isNullOrBlank()) {
            val insertion = head.find(html)?.range?.last?.plus(1) ?: 0
            html = html.substring(0, insertion) + "<style>" +
                css.replace("</style", "<\\/style", ignoreCase = true) + "</style>" + html.substring(insertion)
        }
        val assetsByName = zip.entries().asSequence().associateBy { it.name }
        val assets = zip.entries().asSequence().mapNotNull { asset ->
            val match = legacyAsset.matchEntire(asset.name) ?: return@mapNotNull null
            match.groupValues[1].toIntOrNull()?.let { it to asset }
        }.toMap()
        if (assets.isNotEmpty() || assetsByName.keys.any { it.startsWith("assets/") }) {
            val indices = linkedMapOf<String, Int>()
            var embeddedBytes = 0
            val encoded = mutableMapOf<String, String>()
            html = image.replace(html) { match ->
                val url = match.groupValues[2]
                if (url.startsWith("data:", true)) return@replace match.value
                val directEntry = assetsByName[url]
                val asset = directEntry ?: run {
                    val index = indices.getOrPut(url) { indices.size }
                    assets[index]
                } ?: return@replace match.value
                val data = encoded[asset.name] ?: run {
                    val bytes = zip.getInputStream(asset).use { it.readLimited(12 * 1024 * 1024) }
                    embeddedBytes += bytes.size
                    if (embeddedBytes > 64 * 1024 * 1024) return@replace match.value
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
                    "data:$mime;base64,${Base64.getEncoder().encodeToString(bytes)}".also { encoded[asset.name] = it }
                }
                match.groupValues[1] + data + match.groupValues[3]
            }
        }
        html
    }

    fun exportReadingHtmlAsZip(
        htmlFile: File,
        title: String,
        url: String,
        scrollPct: Int,
        destOut: OutputStream,
    ) {
        require(htmlFile.isFile) { "Офлайн-файл не найден" }
        val htmlBytes = htmlFile.readBytes()
        val stateJson = """{"url":${org.json.JSONObject.quote(url)},"title":${org.json.JSONObject.quote(title)},"scrollPct":$scrollPct,"formatVersion":3}"""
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
            require(output.size() + count <= limit) { "Файл страницы слишком большой" }
            output.write(buffer, 0, count)
        }
    }
}
