package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.mbrowser.core.data.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest

private const val HTTP_CONNECT_TIMEOUT_MS = 12_000
private const val HTTP_READ_TIMEOUT_MS = 20_000
private const val IO_BUFFER_BYTES = 8_192
private const val HTTP_FORBIDDEN = 403
private const val MAX_GITHUB_REDIRECTS = 5
private const val BYTE_MASK = 0xFF
private val REDIRECT_STATUS_CODES = setOf(
    HttpURLConnection.HTTP_MOVED_PERM,
    HttpURLConnection.HTTP_MOVED_TEMP,
    HttpURLConnection.HTTP_SEE_OTHER,
    307,
    308,
)

data class AppSemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<AppSemVer> {
    override fun compareTo(other: AppSemVer): Int {
        val coreCmp = compareValuesBy(this, other, AppSemVer::major, AppSemVer::minor, AppSemVer::patch)
        return if (coreCmp != 0) coreCmp else comparePreReleases(preRelease, other.preRelease)
    }
}

private fun comparePreReleases(a: String?, b: String?): Int = when {
    a == null && b == null -> 0
    a == null -> 1
    b == null -> -1
    else -> {
        val aParts = a.split('.')
        val bParts = b.split('.')
        val maxLen = maxOf(aParts.size, bParts.size)
        var diff = 0
        for (i in 0 until maxLen) {
            diff = comparePreReleasePart(aParts.getOrNull(i), bParts.getOrNull(i))
            if (diff != 0) break
        }
        diff
    }
}

private fun comparePreReleasePart(pa: String?, pb: String?): Int = when {
    pa == null -> -1
    pb == null -> 1
    else -> {
        val na = pa.toIntOrNull()
        val nb = pb.toIntOrNull()
        when {
            na != null && nb != null -> na.compareTo(nb)
            na != null -> -1
            nb != null -> 1
            else -> pa.compareTo(pb)
        }
    }
}

data class AppReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val abi: String?,
)

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val isPrerelease: Boolean,
    val apkAsset: AppReleaseAsset,
    val sha256AssetUrl: String?,
)

object AppUpdateInstaller {
    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { context.startActivity(fallback) }
    }

    fun launchApkInstall(context: Context, apkFile: File): Result<Unit> = runCatching {
        val archiveInfo = readArchivePackageInfo(context, apkFile, 0L)
        require(archiveInfo?.packageName == context.packageName) {
            "APK packageName (${archiveInfo?.packageName}) does not match ${context.packageName}"
        }
        val installedCode = installedLongVersionCode(context)
        val archiveCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(archiveInfo)
        require(archiveCode >= installedCode) {
            "APK versionCode ($archiveCode) is older than installed ($installedCode)"
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun verifyApkSignatureMatchesInstalled(context: Context, apkFile: File): Boolean {
        if (!apkFile.isFile) return false
        val installed = installedSigningCertInfo(context)
        val archive = archiveSigningCertInfo(context, apkFile)
        if (installed.signers.isEmpty() || archive.signers.isEmpty()) return false
        if (installed.signers == archive.signers) return true
        // API 28+ v3 key rotation: accept a single-signer archive whose signingCertificateHistory contains the installed signer.
        return installed.signers.size == 1 &&
            archive.signers.size == 1 &&
            installed.signers.single() in archive.history
    }

    private data class CertSet(val signers: Set<String>, val history: Set<String>)

    private fun installedLongVersionCode(context: Context): Long {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        return androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)
    }

    private fun installedSigningCertInfo(context: Context): CertSet = runCatching {
        val pm = context.packageManager
        val info = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
            else -> {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            }
        }
        extractCertInfo(info)
    }.getOrDefault(CertSet(emptySet(), emptySet()))

    private fun archiveSigningCertInfo(context: Context, apkFile: File): CertSet = runCatching {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES.toLong()
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES.toLong()
        }
        val info = readArchivePackageInfo(context, apkFile, flags)
            ?.takeIf { it.packageName == context.packageName }
        info?.let(::extractCertInfo) ?: CertSet(emptySet(), emptySet())
    }.getOrDefault(CertSet(emptySet(), emptySet()))

    private fun readArchivePackageInfo(context: Context, apkFile: File, flagMask: Long): PackageInfo? {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flagMask))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flagMask.toInt())
        }
    }

    private fun extractCertInfo(info: PackageInfo): CertSet {
        val digest = MessageDigest.getInstance("SHA-256")
        fun toHexSet(list: List<Signature>): Set<String> = list.mapTo(mutableSetOf()) { sig ->
            digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            val current = signingInfo?.apkContentsSigners?.toList().orEmpty()
            val history = signingInfo?.signingCertificateHistory?.toList().orEmpty()
            CertSet(signers = toHexSet(current), history = toHexSet(history))
        } else {
            @Suppress("DEPRECATION")
            val sigs = info.signatures?.toList().orEmpty()
            CertSet(signers = toHexSet(sigs), history = emptySet())
        }
    }
}

suspend fun fetchGitHubUtf8(
    url: String,
    options: HttpFileTransfer.Options,
    maxBytes: Int,
    isApi: Boolean,
    appVersionName: String = DEFAULT_APP_VERSION_NAME,
): Result<String> = withContext(Dispatchers.IO) {
    try {
        HttpProxyAuthentication.use(options.proxy, options.proxyCredentials).use {
            executeGitHubGetWithRedirects(url, options, maxBytes, isApi, appVersionName)
        }
    } catch (e: IOException) {
        val detail = e.message ?: dataStr(R.string.update_err_network, "network error")
        Result.failure(
            IllegalStateException(
                dataStr(R.string.update_err_github_connect, "Failed to connect to GitHub: %1\$s", detail),
                e,
            ),
        )
    }
}

private fun executeGitHubGetWithRedirects(
    initialUrl: String,
    options: HttpFileTransfer.Options,
    maxBytes: Int,
    isApi: Boolean,
    appVersionName: String,
): Result<String> {
    var currentUrl = initialUrl
    var result: Result<String>? = null
    var hop = 0
    while (result == null && hop <= MAX_GITHUB_REDIRECTS) {
        if (!AppUpdateEngine.isTrustedGitHubUrl(currentUrl)) {
            result = Result.failure(
                IllegalStateException(dataStr(R.string.update_err_unsafe_url, "Unsafe URL while contacting GitHub")),
            )
            break
        }
        options.checkDestination?.invoke(currentUrl)
        val conn = openGitHubConnection(currentUrl, options, isApi, appVersionName)
        try {
            val code = conn.responseCode
            if (code in REDIRECT_STATUS_CODES) {
                val loc = conn.getHeaderField("Location")?.takeIf(String::isNotBlank)
                if (loc == null) {
                    result = Result.failure(
                        IllegalStateException(
                            dataStr(R.string.update_err_empty_redirect, "Empty redirect URL from GitHub"),
                        ),
                    )
                } else {
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    hop++
                }
            } else {
                result = readGitHubResponse(conn, code, maxBytes)
            }
        } finally {
            conn.disconnect()
        }
    }
    return result ?: Result.failure(
        IllegalStateException(dataStr(R.string.update_err_redirects, "Too many redirects while contacting GitHub")),
    )
}

private fun readGitHubResponse(conn: HttpURLConnection, code: Int, maxBytes: Int): Result<String> = when (code) {
    HttpURLConnection.HTTP_OK -> Result.success(readStreamUtf8(conn, maxBytes))
    HTTP_FORBIDDEN -> Result.failure(
        IllegalStateException(
            dataStr(R.string.update_err_rate_limit, "GitHub API rate limit reached (HTTP 403). Try again later."),
        ),
    )
    else -> Result.failure(IllegalStateException(dataStr(R.string.update_err_http, "GitHub returned HTTP %1\$d", code)))
}

private fun openGitHubConnection(
    url: String,
    options: HttpFileTransfer.Options,
    isApi: Boolean,
    appVersionName: String,
): HttpURLConnection {
    val parsed = URL(url)
    return (parsed.openConnection(options.proxy) as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = HTTP_CONNECT_TIMEOUT_MS
        readTimeout = HTTP_READ_TIMEOUT_MS
        requestMethod = "GET"
        setRequestProperty("User-Agent", "MBrowser/$appVersionName")
        if (isApi) {
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        val creds = options.proxyCredentials?.takeIf {
            parsed.protocol.equals("http", ignoreCase = true) && options.proxy.type() == Proxy.Type.HTTP
        }
        if (creds != null) {
            setRequestProperty("Proxy-Authorization", creds.basicHeader())
        }
    }
}

private fun readStreamUtf8(conn: HttpURLConnection, maxBytes: Int): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(IO_BUFFER_BYTES)
    conn.inputStream.use { input ->
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            if (out.size() + read > maxBytes) {
                throw IOException(
                    dataStr(R.string.update_err_truncated, "Response from GitHub exceeds maximum allowed size."),
                )
            }
            out.write(buf, 0, read)
        }
    }
    return out.toByteArray().toString(Charsets.UTF_8)
}
