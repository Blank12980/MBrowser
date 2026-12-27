package app.mbrowser.engine

import app.mbrowser.core.data.R
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

const val GITHUB_RELEASES_OWNER = "Blank12980"
const val GITHUB_RELEASES_REPO = "MBrowser"
const val GITHUB_RELEASES_API_URL =
    "https://api.github.com/repos/$GITHUB_RELEASES_OWNER/$GITHUB_RELEASES_REPO/releases?per_page=20"
const val GITHUB_RELEASES_PAGE_URL =
    "https://github.com/$GITHUB_RELEASES_OWNER/$GITHUB_RELEASES_REPO/releases"
const val APP_UPDATES_CACHE_DIR = "app_updates"
const val DEFAULT_APP_VERSION_NAME = "1.5.0"

private const val MAX_RELEASES_JSON_BYTES = 1_048_576
private const val MAX_CHECKSUM_TEXT_BYTES = 65_536
private const val IO_BUFFER_BYTES = 8_192
private const val SEMVER_MINOR_GROUP = 2
private const val SEMVER_PATCH_GROUP = 3
private const val SEMVER_PRE_GROUP = 4
private const val BYTE_MASK = 0xff

private const val MAX_ASSET_NAME_LEN = 128
private val SAFE_ASSET_NAME_REGEX = Regex("[^a-zA-Z0-9._-]")
private val SEMVER_REGEX = Regex(
    """^(\d+)\.(\d+)(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
)
private val CHECKSUM_LINE_REGEX = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")
private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
private val TRUSTED_GITHUB_HOSTS = setOf(
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)

object AppUpdateEngine {
    fun isTrustedGitHubUrl(rawUrl: String): Boolean {
        val parsed = runCatching { URL(rawUrl.trim()) }.getOrNull() ?: return false
        val host = parsed.host.orEmpty().lowercase(Locale.ROOT)
        return parsed.protocol.equals("https", ignoreCase = true) &&
            parsed.userInfo == null &&
            host in TRUSTED_GITHUB_HOSTS
    }

    fun parseSemVer(raw: String): AppSemVer? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val match = SEMVER_REGEX.matchEntire(cleaned) ?: return null
        val major = match.groupValues[1].toIntOrNull()
        val minor = match.groupValues[SEMVER_MINOR_GROUP].toIntOrNull()
        val patch = match.groupValues[SEMVER_PATCH_GROUP].ifBlank { "0" }.toIntOrNull()
        val pre = match.groupValues[SEMVER_PRE_GROUP].ifBlank { null }
        return if (major != null && minor != null && patch != null) {
            AppSemVer(major = major, minor = minor, patch = patch, preRelease = pre)
        } else {
            null
        }
    }

    fun isNewerVersion(candidateTag: String, currentVersion: String): Boolean {
        val candidate = parseSemVer(candidateTag)
        val current = parseSemVer(currentVersion)
        return candidate != null && current != null && candidate > current
    }

    fun selectBestApkAsset(
        assets: List<AppReleaseAsset>,
        supportedAbis: List<String>,
    ): AppReleaseAsset? {
        val byPreferredAbi = supportedAbis.firstNotNullOfOrNull { abi ->
            assets.firstOrNull { it.abi.equals(abi, ignoreCase = true) }
        }
        return byPreferredAbi ?: assets.firstOrNull { it.abi == null }
    }

    fun sanitizeAssetFileName(raw: String): String {
        val leaf = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val clean = leaf.replace(SAFE_ASSET_NAME_REGEX, "_").takeLast(MAX_ASSET_NAME_LEN).trim('.')
        require(clean.isNotBlank() && clean != "." && clean != ".." && clean.endsWith(".apk", ignoreCase = true)) {
            dataStr(R.string.update_err_filename, "Invalid update filename: %1\$s", raw)
        }
        return clean
    }

    fun parseGitHubReleases(
        jsonText: String,
        supportedAbis: List<String>,
        includePrereleases: Boolean,
    ): List<AppReleaseInfo> {
        val rootArray = Json.parseToJsonElement(jsonText).jsonArray
        return rootArray.mapNotNull { element ->
            parseSingleRelease(element.jsonObject, supportedAbis, includePrereleases)
        }.sortedByDescending { parseSemVer(it.tagName) }
    }

    private fun parseSingleRelease(
        obj: JsonObject,
        supportedAbis: List<String>,
        includePrereleases: Boolean,
    ): AppReleaseInfo? {
        val isDraft = obj["draft"]?.jsonPrimitive?.booleanOrNull == true
        val isPrerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true
        val tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val parsedVer = parseSemVer(tagName)
        val effectivePrerelease = isPrerelease || parsedVer?.preRelease != null
        val rejected = isDraft || (!includePrereleases && effectivePrerelease) || parsedVer == null
        if (rejected) return null

        val rawAssets = obj["assets"]?.jsonArray.orEmpty().map { it.jsonObject }
        val apkAssets = rawAssets.mapNotNull { asset ->
            val name = asset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L
            if (name.endsWith(".apk", ignoreCase = true) && isTrustedGitHubUrl(url)) {
                val abi = KNOWN_ABIS.firstOrNull { name.contains(it, ignoreCase = true) }
                AppReleaseAsset(name = name, downloadUrl = url, sizeBytes = size, abi = abi)
            } else {
                null
            }
        }
        val bestApk = selectBestApkAsset(apkAssets, supportedAbis)
        val shaAssetUrl = rawAssets.firstNotNullOfOrNull { asset ->
            val name = asset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val isChecksum = name.equals("SHA256SUMS.txt", ignoreCase = true) ||
                name.endsWith(".sha256", ignoreCase = true) ||
                (name.contains("sha256", ignoreCase = true) && name.endsWith(".txt", ignoreCase = true))
            url.takeIf { isChecksum && isTrustedGitHubUrl(it) }
        }
        val rawTitle = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawBody = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trimStart('\uFEFF').trim()
        val candidateHtmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val htmlUrl = candidateHtmlUrl.takeIf(::isTrustedGitHubUrl)
            ?: "$GITHUB_RELEASES_PAGE_URL/tag/$tagName"
        val publishedAt = obj["published_at"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return bestApk?.let { apk ->
            AppReleaseInfo(
                tagName = tagName,
                versionName = tagName.removePrefix("v").removePrefix("V"),
                title = rawTitle.ifBlank { "MBrowser $tagName" },
                notes = rawBody,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt,
                isPrerelease = effectivePrerelease,
                apkAsset = apk,
                sha256AssetUrl = shaAssetUrl,
            )
        }
    }

    fun parseExpectedSha256(checksumsText: String, assetFileName: String): String? {
        val matches = checksumsText.lineSequence().mapNotNull { line ->
            val match = CHECKSUM_LINE_REGEX.matchEntire(line)
            val hash = match?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
            val rawName = match?.groupValues?.getOrNull(SEMVER_MINOR_GROUP)
                ?.trim()
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
            if (hash != null && rawName.equals(assetFileName, ignoreCase = true)) hash else null
        }.distinct().toList()
        if (matches.size > 1) {
            throw IllegalStateException(
                dataStr(R.string.update_err_sha_conflict, "Conflicting SHA-256 entries found for %1\$s.", assetFileName),
            )
        }
        return matches.singleOrNull()
    }

    fun findCachedReleaseApk(
        cacheDir: File,
        assetFileName: String,
        expectedSizeBytes: Long,
        expectedSha256: String,
    ): File? {
        if (expectedSha256.isBlank()) return null
        val safeName = runCatching { sanitizeAssetFileName(assetFileName) }.getOrNull() ?: return null
        val candidate = File(File(cacheDir, APP_UPDATES_CACHE_DIR), safeName)
        if (!candidate.isFile) return null
        if (expectedSizeBytes > 0L && candidate.length() != expectedSizeBytes) return null
        val actual = runCatching { computeFileSha256(candidate) }.getOrNull() ?: return null
        return candidate.takeIf { actual.equals(expectedSha256, ignoreCase = true) }
    }

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(IO_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            "%02x".format(Locale.ROOT, byte.toInt() and BYTE_MASK)
        }
    }

    suspend fun fetchReleases(
        options: HttpFileTransfer.Options,
        supportedAbis: List<String>,
        includePrereleases: Boolean,
        appVersionName: String = DEFAULT_APP_VERSION_NAME,
    ): Result<List<AppReleaseInfo>> =
        fetchGitHubUtf8(GITHUB_RELEASES_API_URL, options, MAX_RELEASES_JSON_BYTES, isApi = true, appVersionName = appVersionName)
            .mapCatching { text -> parseGitHubReleases(text, supportedAbis, includePrereleases) }
            .recoverCatching { err ->
                when (err) {
                    is SerializationException, is IllegalArgumentException -> throw IllegalStateException(
                        dataStr(R.string.update_err_github_json, "Invalid GitHub Releases response format"),
                        err,
                    )
                    else -> throw err
                }
            }

    suspend fun fetchTextBounded(
        url: String,
        options: HttpFileTransfer.Options,
        appVersionName: String = DEFAULT_APP_VERSION_NAME,
    ): Result<String> =
        fetchGitHubUtf8(url, options, MAX_CHECKSUM_TEXT_BYTES, isApi = false, appVersionName = appVersionName)
}
