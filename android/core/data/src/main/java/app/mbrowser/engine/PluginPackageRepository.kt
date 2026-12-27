package app.mbrowser.engine

import android.content.Context
import android.net.Uri
import app.mbrowser.data.BundledPluginCatalogEntry
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

private const val MAX_PLUGIN_PACKAGE_BYTES = 16 * 1024 * 1024
private const val BYTES_PER_MIB = 1024 * 1024
private const val READ_BUFFER_SIZE = 16 * 1024
private const val HTTP_OK = 200
private const val SHA256_HEX_LEN = 64
private const val SHA_PREVIEW_LEN = 12
private const val BYTE_MASK = 0xFF
private const val HIGH_NIBBLE_SHIFT = 4
private const val NIBBLE_MASK = 0x0F
private val VALID_PROFILE_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

/**
 * Loads `.mbplugin` bundles from app assets, Android SAF URIs, or verified HTTPS endpoints.
 */
object PluginPackageRepository {
    private val json = Json { ignoreUnknownKeys = true }

    fun validateProfileId(profileId: String): Boolean {
        if (!VALID_PROFILE_ID_REGEX.matches(profileId)) return false
        if (profileId == "." || profileId == ".." || ".." in profileId) return false
        return !profileId.endsWith('.') && !profileId.endsWith('-')
    }

    fun resolvePluginsDirectory(filesDir: File, profileId: String): File {
        require(validateProfileId(profileId)) { "Invalid profileId" }
        val profilesRoot = File(filesDir, "profiles").canonicalFile
        val dir = File(profilesRoot, "$profileId/plugins").canonicalFile
        require(dir.toPath().startsWith(profilesRoot.toPath()) && dir != profilesRoot) {
            "Unsafe plugins directory path"
        }
        return dir
    }

    fun pluginsDirectoryPath(context: Context, profileId: String): String {
        val dir = resolvePluginsDirectory(context.filesDir, profileId)
        if (!dir.exists()) dir.mkdirs()
        return dir.absolutePath
    }

    fun readBundledCatalog(context: Context): List<BundledPluginCatalogEntry> = runCatching {
        context.assets.open("plugins/catalog.json").bufferedReader(Charsets.UTF_8).use { reader ->
            json.decodeFromString<List<BundledPluginCatalogEntry>>(reader.readText())
        }
    }.getOrDefault(emptyList())

    fun readBundledPackage(context: Context, entry: BundledPluginCatalogEntry): Result<ByteArray> = runCatching {
        require(entry.assetFile.startsWith("plugins/") && ".." !in entry.assetFile && '\\' !in entry.assetFile) {
            "Invalid bundled plugin asset path"
        }
        require(entry.packageSha256.isNotBlank()) {
            "Bundled plugin catalog entry is missing SHA-256 digest"
        }
        val bytes = context.assets.open(entry.assetFile).use { readBounded(it, MAX_PLUGIN_PACKAGE_BYTES) }
        verifyRequiredSha256(bytes, entry.packageSha256)
        bytes
    }.onFailure { if (it is CancellationException) throw it }

    fun readPackageFromUri(
        context: Context,
        uri: Uri,
        maxBytes: Int = MAX_PLUGIN_PACKAGE_BYTES,
    ): Result<ByteArray> = runCatching {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open plugin file")
        stream.use { readBounded(it, maxBytes) }
    }.onFailure { if (it is CancellationException) throw it }

    fun validateRemotePluginUrl(rawUrl: String): URI {
        val cleanUrl = rawUrl.trim()
        val parsed = URI(cleanUrl)
        require(parsed.scheme?.equals("https", ignoreCase = true) == true) {
            "Plugin URL must use HTTPS"
        }
        require(parsed.userInfo.isNullOrEmpty()) {
            "Plugin URL must not contain credentials"
        }
        val host = parsed.host?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Plugin URL is missing a valid host")
        require(NetworkAddressPolicy.isLexicallyPublicHost(host)) {
            "Private or local hosts are blocked for plugin downloads"
        }
        return parsed
    }

    fun downloadPackageFromUrl(
        url: String,
        expectedSha256: String?,
        fetchGet: (String) -> ProxyHttpResponse,
    ): Result<ByteArray> = runCatching {
        val parsed = validateRemotePluginUrl(url)
        val resp = fetchGet(parsed.toString())
        check(resp.statusCode == HTTP_OK) { "HTTP ${resp.statusCode}" }
        val bytes = resp.bodyBytes
        require(bytes.isNotEmpty() && bytes.size <= MAX_PLUGIN_PACKAGE_BYTES) {
            "Plugin package exceeds 16 MiB limit or is empty"
        }
        verifyOptionalSha256(bytes, expectedSha256)
        bytes
    }.onFailure { if (it is CancellationException) throw it }

    fun verifyRequiredSha256(bytes: ByteArray, expectedHex: String) {
        val expected = expectedHex.trim().lowercase(Locale.ROOT)
        require(expected.length == SHA256_HEX_LEN && expected.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid SHA-256 checksum format"
        }
        val actual = sha256Hex(bytes)
        check(actual == expected) {
            "SHA-256 mismatch: expected ${expected.take(SHA_PREVIEW_LEN)}…, got ${actual.take(SHA_PREVIEW_LEN)}…"
        }
    }

    fun verifyOptionalSha256(bytes: ByteArray, expectedHex: String?) {
        val expected = expectedHex?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (expected.isEmpty()) return
        verifyRequiredSha256(bytes, expected)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and BYTE_MASK
                append(HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT])
                append(HEX_CHARS[v and NIBBLE_MASK])
            }
        }
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(READ_BUFFER_SIZE)
        var total = 0
        var n = input.read(buf)
        while (n >= 0) {
            total += n
            require(total <= maxBytes) { "Plugin package exceeds ${maxBytes / BYTES_PER_MIB} MiB limit" }
            out.write(buf, 0, n)
            n = input.read(buf)
        }
        require(total > 0) { "Plugin package is empty" }
        return out.toByteArray()
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
