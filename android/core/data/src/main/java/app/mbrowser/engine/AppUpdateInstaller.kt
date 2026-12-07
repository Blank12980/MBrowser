package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

private const val HTTP_CONNECT_TIMEOUT_MS = 12_000
private const val HTTP_READ_TIMEOUT_MS = 20_000
private const val IO_BUFFER_BYTES = 8_192
private const val HTTP_FORBIDDEN = 403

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
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

suspend fun fetchGitHubUtf8(
    url: String,
    options: HttpFileTransfer.Options,
    maxBytes: Int,
    isApi: Boolean,
    appVersionName: String = "1.1.3",
): Result<String> = withContext(Dispatchers.IO) {
    try {
        HttpProxyAuthentication.use(options.proxy, options.proxyCredentials).use {
            val conn = openGitHubConnection(url, options, isApi, appVersionName)
            try {
                when (val code = conn.responseCode) {
                    HttpURLConnection.HTTP_OK -> Result.success(readStreamUtf8(conn, maxBytes))
                    HTTP_FORBIDDEN -> Result.failure(
                        IllegalStateException("GitHub API ограничил число запросов (HTTP 403). Попробуйте позже.")
                    )
                    else -> Result.failure(IllegalStateException("GitHub вернул HTTP $code"))
                }
            } finally {
                conn.disconnect()
            }
        }
    } catch (e: IOException) {
        val detail = e.message ?: "ошибка сети"
        Result.failure(IllegalStateException("Не удалось связаться с GitHub: $detail", e))
    }
}

private fun openGitHubConnection(
    url: String,
    options: HttpFileTransfer.Options,
    isApi: Boolean,
    appVersionName: String,
): HttpURLConnection = (URL(url).openConnection(options.proxy) as HttpURLConnection).apply {
    instanceFollowRedirects = true
    connectTimeout = HTTP_CONNECT_TIMEOUT_MS
    readTimeout = HTTP_READ_TIMEOUT_MS
    requestMethod = "GET"
    setRequestProperty("User-Agent", "MBrowser/$appVersionName")
    if (isApi) {
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
    }
    val creds = options.proxyCredentials?.takeIf { options.proxy.type() == Proxy.Type.HTTP }
    if (creds != null) {
        setRequestProperty("Proxy-Authorization", creds.basicHeader())
    }
}

private fun readStreamUtf8(conn: HttpURLConnection, maxBytes: Int): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(IO_BUFFER_BYTES)
    conn.inputStream.use { input ->
        while (out.size() < maxBytes) {
            val read = input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
            if (read < 0) break
            out.write(buf, 0, read)
        }
    }
    return out.toByteArray().toString(Charsets.UTF_8)
}
