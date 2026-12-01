package app.mbrowser.engine

import android.util.Base64
import androidx.core.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object OfflinePageFiles {
    private const val MAX_HTML_BYTES = 40 * 1024 * 1024
    private const val POLICY = "<meta charset=\"utf-8\"><meta http-equiv=\"Content-Security-Policy\" " +
        "content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:; media-src data:; " +
        "base-uri 'none'; form-action 'none'\">"
    private val head = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private val image = Regex("""(<img\s[^>]*?\bsrc\s*=\s*["'])([^"']+)(["'])""", RegexOption.IGNORE_CASE)
    private val legacyAsset = Regex("""assets/img_(\d+)\.(webp|png|jpe?g|gif)""", RegexOption.IGNORE_CASE)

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
        if (assets.isNotEmpty()) {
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
                    val bytes = zip.getInputStream(asset).use { it.readLimited(4 * 1024 * 1024) }
                    embeddedBytes += bytes.size
                    if (embeddedBytes > 24 * 1024 * 1024) return@replace match.value
                    val lower = asset.name.lowercase()
                    val mime = when {
                        lower.endsWith(".webp") -> "image/webp"
                        lower.endsWith(".png") -> "image/png"
                        lower.endsWith(".gif") -> "image/gif"
                        else -> "image/jpeg"
                    }
                    "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}".also { encoded[asset.name] = it }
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
