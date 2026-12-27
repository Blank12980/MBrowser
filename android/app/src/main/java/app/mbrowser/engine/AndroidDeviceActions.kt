package app.mbrowser.engine

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.mbrowser.R
import org.mozilla.geckoview.GeckoSession
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService

private const val EXTRA_SHORTCUT_PROFILE_ID = "app.mbrowser.EXTRA_SHORTCUT_PROFILE_ID"
private const val EXTRA_SHORTCUT_INCOGNITO = "app.mbrowser.EXTRA_SHORTCUT_INCOGNITO"
private const val EXTRA_SHORTCUT_TOKEN = "app.mbrowser.EXTRA_SHORTCUT_TOKEN"
private const val STALE_UPLOAD_WINDOW_MS = 2 * 3_600_000L
private const val MAX_STAGED_NAME_LEN = 64
private const val MAX_SHORTCUT_LABEL_LEN = 24
private const val MAX_UPLOAD_FILE_BYTES = 100L * 1024L * 1024L
private const val MAX_UPLOAD_TOTAL_BYTES = 200L * 1024L * 1024L
private const val UPLOAD_COPY_BUFFER_BYTES = 16_384
private const val SHORTCUT_ID_HEX_CHARS = 16
private const val EXTRA_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"
private val SAFE_UPLOAD_NAME_REGEX = Regex("[^a-zA-Z0-9а-яА-Я._-]")
private val ALLOWED_OWN_PROVIDER_SEGMENTS = setOf("edited_media", "camera_captures", "picker_staged", "web_uploads")

/**
 * Android-platform sharing, clipboard, shortcut, and upload-staging actions.
 */
class AndroidDeviceActions internal constructor(
    private val context: Context,
    private val state: GeckoSharedRuntimeState,
    private val mainHandler: Handler,
    private val uploadStagingExecutor: ExecutorService,
) {
    fun shareLocalFile(file: File, mimeType: String, title: String = file.name) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(sendIntent, appStr(R.string.device_send_file, "Send file"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    fun copyToClipboard(label: String, text: String, sensitive: Boolean = false) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            val extrasKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ClipDescription.EXTRA_IS_SENSITIVE
            } else {
                EXTRA_IS_SENSITIVE_KEY
            }
            clip.description.extras = PersistableBundle().apply { putBoolean(extrasKey, true) }
        }
        cm.setPrimaryClip(clip)
    }

    fun hasClipboardText(): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        if (!cm.hasPrimaryClip()) return false
        val desc = cm.primaryClipDescription ?: return false
        return desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
            desc.hasMimeType("text/*")
    }

    fun readClipboardText(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    }

    fun shareLink(title: String, url: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, url)
        }
        context.startActivity(
            Intent.createChooser(sendIntent, appStr(R.string.device_share_link, "Share link"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun shareLocalImage(file: File, mimeType: String) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "image/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(
                Intent.createChooser(sendIntent, appStr(R.string.device_share_image, "Share image"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
    }

    fun addHomeScreenShortcut(
        title: String,
        url: String,
        profileId: String? = null,
        incognito: Boolean = false,
    ) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
            setClassName(context.packageName, "app.mbrowser.MainActivity")
            setPackage(context.packageName)
            putExtra(EXTRA_SHORTCUT_TOKEN, AppShortcutsManager.internalShortcutToken(context))
            if (!profileId.isNullOrBlank()) putExtra(EXTRA_SHORTCUT_PROFILE_ID, profileId)
            putExtra(EXTRA_SHORTCUT_INCOGNITO, incognito)
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${profileId.orEmpty()}|$incognito|$trimmed".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
            .take(SHORTCUT_ID_HEX_CHARS)
        val shortcut = ShortcutInfoCompat.Builder(context, "mb-$digest")
            .setShortLabel(title.take(MAX_SHORTCUT_LABEL_LEN).ifBlank { "MBrowser" })
            .setLongLabel(title.ifBlank { trimmed })
            .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_compass))
            .setIntent(intent)
            .build()
        runCatching { ShortcutManagerCompat.requestPinShortcut(context, shortcut, null) }
    }

    fun openInExternalBrowser(url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(
                Intent.createChooser(
                    intent,
                    appStr(R.string.device_open_in_external_browser, "Open in another browser"),
                )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun openLocalFile(path: String, mimeType: String = "*/*") {
        val file = File(path)
        if (!file.isFile) return
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun saveActivePdfToFile(
        tabId: String,
        outFile: File,
        onComplete: (Result<File>) -> Unit,
    ) {
        val session = state.sessions[tabId]
        if (session == null) {
            onComplete(
                Result.failure(
                    IllegalStateException(
                        appStr(R.string.device_active_tab_not_found, "Active tab not found"),
                    ),
                ),
            )
            return
        }
        runCatching {
            session.pdfFileSaver.save().accept(
                { response -> handlePdfSaveResponse(response?.body, outFile, onComplete) },
                { err ->
                    mainHandler.post {
                        onComplete(
                            Result.failure(
                                err ?: IllegalStateException(
                                    appStr(R.string.device_export_pdf_failed, "Failed to export PDF from tab"),
                                ),
                            ),
                        )
                    }
                },
            )
        }.onFailure { err ->
            onComplete(Result.failure(err))
        }
    }

    fun sweepWebUploads(maxAgeMs: Long = 0L) {
        val dir = File(context.cacheDir, "web_uploads")
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - maxAgeMs.coerceAtLeast(0L)
        dir.listFiles()?.forEach { file ->
            if (file.isFile && (maxAgeMs <= 0L || file.lastModified() < cutoff)) {
                file.delete()
            }
        }
    }

    internal fun stageUrisForWebUpload(uris: List<Uri>): List<Uri> {
        val dir = File(context.cacheDir, "web_uploads").apply { mkdirs() }
        sweepWebUploads(STALE_UPLOAD_WINDOW_MS)
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull()
        val mimeMap = MimeTypeMap.getSingleton()
        var totalBytes = 0L
        return uris.mapIndexedNotNull { idx, uri ->
            val remaining = MAX_UPLOAD_TOTAL_BYTES - totalBytes
            if (remaining <= 0L) return@mapIndexedNotNull null
            val maxForFile = minOf(MAX_UPLOAD_FILE_BYTES, remaining)
            runCatching {
                val staged = if (uri.scheme.equals("file", ignoreCase = true)) {
                    stageFileUploadUri(uri, idx, dir, dirCanonical, maxForFile)
                } else {
                    stageContentUploadUri(uri, idx, dir, mimeMap, maxForFile)
                }
                if (staged != null) totalBytes += staged.second
                staged?.first
            }.getOrNull()
        }
    }

    private fun stageFileUploadUri(
        uri: Uri,
        idx: Int,
        dir: File,
        dirCanonical: String?,
        maxBytes: Long,
    ): Pair<Uri, Long>? {
        val srcPath = uri.path ?: return null
        val src = File(srcPath)
        if (!src.isFile || src.length() <= 0L || src.length() > maxBytes) return null
        val srcCanonical = runCatching { src.canonicalFile }.getOrNull() ?: return null
        val allowedRoots = listOf(
            File(context.cacheDir, "web_uploads"),
            File(context.cacheDir, "picker_staged"),
            File(context.cacheDir, "camera_captures"),
            File(context.filesDir, "edited_media"),
        ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        if (allowedRoots.none { root -> srcCanonical.path.startsWith(root.path + File.separator) }) {
            return null
        }
        if (dirCanonical != null && srcCanonical.parentFile?.path == dirCanonical) {
            return Uri.fromFile(srcCanonical) to srcCanonical.length()
        }
        val clean = srcCanonical.name.replace(SAFE_UPLOAD_NAME_REGEX, "_").take(MAX_STAGED_NAME_LEN).ifBlank { "upload" }
        val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$clean")
        val written = copyBoundedOrDelete(srcCanonical::inputStream, dest, maxBytes) ?: return null
        return Uri.fromFile(dest) to written
    }

    private fun stageContentUploadUri(
        uri: Uri,
        idx: Int,
        dir: File,
        mimeMap: MimeTypeMap,
        maxBytes: Long,
    ): Pair<Uri, Long>? {
        if (uri.authority.equals("${context.packageName}.fileprovider", ignoreCase = true)) {
            val firstSegment = uri.pathSegments.firstOrNull().orEmpty()
            if (firstSegment !in ALLOWED_OWN_PROVIDER_SEGMENTS) return null
        }
        val mime = context.contentResolver.getType(uri).orEmpty()
        val queriedName = queryDisplayName(uri)
        val ext = mimeMap.getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
        val rawName = queriedName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "upload_${System.currentTimeMillis()}"
        val clean = rawName.replace(SAFE_UPLOAD_NAME_REGEX, "_").take(MAX_STAGED_NAME_LEN).ifBlank { "upload" }
        val filename = if ('.' !in clean && ext != null) "$clean.$ext" else clean
        val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$filename")
        val written = copyBoundedOrDelete({ context.contentResolver.openInputStream(uri) }, dest, maxBytes) ?: return null
        return Uri.fromFile(dest) to written
    }

    private fun copyBoundedOrDelete(streamProvider: () -> InputStream?, dest: File, maxBytes: Long): Long? {
        val stream = streamProvider() ?: return null
        val copied = runCatching {
            stream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(UPLOAD_COPY_BUFFER_BYTES)
                    var total = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        check(total <= maxBytes) { "Upload exceeds maximum size" }
                        output.write(buf, 0, read)
                    }
                    output.flush()
                    total
                }
            }
        }
        val bytes = copied.getOrNull()
        if (bytes == null || bytes <= 0L) {
            dest.delete()
            return null
        }
        return bytes
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (col >= 0) c.getString(col) else null
        }
    }.getOrNull()

    private fun handlePdfSaveResponse(
        body: java.io.InputStream?,
        outFile: File,
        onComplete: (Result<File>) -> Unit,
    ) {
        uploadStagingExecutor.execute {
            val res = runCatching {
                val stream = body ?: error(appStr(R.string.device_pdf_stream_empty, "PDF stream is empty"))
                outFile.parentFile?.mkdirs()
                stream.use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
                check(outFile.isFile && outFile.length() > 0L) {
                    appStr(R.string.device_pdf_not_saved, "PDF was not saved")
                }
                outFile
            }
            mainHandler.post { onComplete(res) }
        }
    }
}
