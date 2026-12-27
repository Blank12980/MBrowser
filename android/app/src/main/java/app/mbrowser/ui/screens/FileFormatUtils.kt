package app.mbrowser.ui.screens

import android.webkit.MimeTypeMap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.appStr
import app.mbrowser.engine.downloadProgress
import app.mbrowser.engine.downloadEta
import app.mbrowser.engine.formatTransferTime
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTokens
import java.util.Locale
import kotlin.math.roundToLong

private val PHOTO_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "svg", "ico")
private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts", "flv")
private val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "opus", "flac", "m4a", "aac", "wma")
private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "cbz", "cbr")
private val BOOK_EXTS = setOf("epub", "fb2", "fbz", "mobi", "prc", "azw", "azw3", "djvu")
private val TABLE_EXTS = setOf("xls", "xlsx", "xlsm", "csv", "tsv", "ods")
private val CODE_EXTS = setOf(
    "json", "xml", "html", "htm", "xhtml", "mhtml", "mht", "css", "js", "ts", "kt", "kts", "java", "py", "rs", "yaml", "yml", "toml", "sh",
)
private val DOC_EXTS = setOf("pdf", "doc", "docx", "docm", "odt", "rtf", "txt", "md", "markdown", "ppt", "pptx", "pptm", "odp", "log")

private const val BYTES_PER_UNIT_LONG = 1024L
private const val BYTES_PER_UNIT_DOUBLE = 1024.0
private const val DECIMAL_ROUNDING_THRESHOLD = 100L

/**
 * Formats byte counts in the most readable Russian unit:
 * e.g. `98 Байта`, `120 КБ`, `9,8 МБ`, `1,3 ГБ`.
 */
internal fun formatFileSizeRu(bytes: Long): String {
    if (bytes <= 0L) return appStr(R.string.unit_byte_zero, "0 B")
    if (bytes < BYTES_PER_UNIT_LONG) {
        val mod100 = bytes % 100L
        val mod10 = bytes % 10L
        val unit = when {
            mod100 in 11L..14L -> appStr(R.string.unit_byte, "B")
            mod10 == 1L -> appStr(R.string.unit_byte, "B")
            mod10 in 2L..4L -> appStr(R.string.unit_byte_paucal, "B")
            else -> appStr(R.string.unit_byte, "B")
        }
        return "$bytes $unit"
    }
    val kb = bytes / BYTES_PER_UNIT_DOUBLE
    if (kb < BYTES_PER_UNIT_DOUBLE) {
        return "${formatCompactRuDecimal(kb)} ${appStr(R.string.unit_kb, "KB")}"
    }
    val mb = kb / BYTES_PER_UNIT_DOUBLE
    if (mb < BYTES_PER_UNIT_DOUBLE) {
        return "${formatCompactRuDecimal(mb)} ${appStr(R.string.unit_mb, "MB")}"
    }
    val gb = mb / BYTES_PER_UNIT_DOUBLE
    return "${formatCompactRuDecimal(gb)} ${appStr(R.string.unit_gb, "GB")}"
}

private fun formatCompactRuDecimal(value: Double): String {
    val tenths = (value * 10.0).roundToLong()
    val whole = tenths / 10L
    val frac = tenths % 10L
    val sep = if (Locale.getDefault().language == "ru") ',' else '.'
    return if (whole >= DECIMAL_ROUNDING_THRESHOLD || frac == 0L) {
        whole.toString()
    } else {
        "$whole$sep$frac"
    }
}

internal fun fileExtensionLabel(filename: String, fallbackKind: String = ""): String {
    val ext = filename.substringAfterLast('.', "").trim()
    val clean = if (ext.isNotEmpty() && ext.length < filename.length) {
        ext.uppercase(Locale.ROOT).take(5)
    } else {
        when (fallbackKind.lowercase(Locale.ROOT)) {
            "archive" -> "ZIP"
            "image" -> "IMG"
            "offline" -> "HTML"
            else -> "FILE"
        }
    }
    return clean
}

internal fun fileTypeIcon(filename: String, fallbackKind: String = ""): ImageVector {
    val ext = filename.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
    return when {
        ext in PHOTO_EXTS || fallbackKind.equals("image", ignoreCase = true) -> MBrowserIcons.Image
        ext in VIDEO_EXTS -> MBrowserIcons.Video
        ext in AUDIO_EXTS -> MBrowserIcons.Audio
        ext in BOOK_EXTS -> MBrowserIcons.Book
        ext in TABLE_EXTS -> MBrowserIcons.Table
        ext in CODE_EXTS -> MBrowserIcons.Code
        ext in DOC_EXTS -> MBrowserIcons.File
        ext in ARCHIVE_EXTS || fallbackKind.equals("archive", ignoreCase = true) -> MBrowserIcons.Archive
        else -> MBrowserIcons.File
    }
}

internal fun mimeTypeForFilename(filename: String): String {
    val ext = filename.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
    if (ext.isEmpty()) return "*/*"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
        "zip", "cbz" -> "application/zip"
        "rar", "cbr" -> "application/vnd.rar"
        "djvu", "djv" -> "image/vnd.djvu"
        "pdf" -> "application/pdf"
        "epub" -> "application/epub+zip"
        "fb2" -> "application/x-fictionbook+xml"
        "md", "markdown" -> "text/markdown"
        "json" -> "application/json"
        "html", "htm" -> "text/html"
        "xhtml" -> "application/xhtml+xml"
        "mhtml", "mht" -> "multipart/related"
        "webp" -> "image/webp"
        else -> "*/*"
    }
}

internal fun formatDownloadDetailLine(item: DownloadTaskEntry): String {
    val ext = fileExtensionLabel(item.filename, item.kind)
    val sizeText = when {
        item.completed && item.totalBytes > 0L -> formatFileSizeRu(item.totalBytes)
        item.completed && item.downloadedBytes > 0L -> formatFileSizeRu(item.downloadedBytes)
        !item.completed && item.totalBytes > 0L && item.downloadedBytes > 0L ->
            "${formatFileSizeRu(item.downloadedBytes)} / ${formatFileSizeRu(item.totalBytes)}"
        !item.completed && item.downloadedBytes > 0L -> formatFileSizeRu(item.downloadedBytes)
        item.totalBytes > 0L -> formatFileSizeRu(item.totalBytes)
        else -> ""
    }
    val sizeWithExt = listOfNotNull(
        sizeText.takeIf { it.isNotBlank() },
        ext.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    return listOfNotNull(
        item.failedMessage?.takeIf { it.isNotBlank() },
        if (item.paused && !item.completed && item.failedMessage == null) appStr(R.string.common_pause, "Pause") else null,
        sizeWithExt.takeIf { it.isNotBlank() },
        downloadEta(item)?.let { "~${formatTransferTime(it)}" },
    ).joinToString(" · ")
}

@Composable
internal fun DownloadStatusIndicator(
    item: DownloadTaskEntry,
    onCancelOrResume: (() -> Unit)? = null,
) {
    val c = MBrowserColors
    when {
        item.failedMessage != null -> {
            Box(
                modifier = Modifier
                    .size(MBrowserTokens.TouchTarget)
                    .clip(CircleShape)
                    .let { base -> if (onCancelOrResume != null) base.clickable(onClick = onCancelOrResume) else base },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MBrowserIcons.ExclamationCircle,
                    contentDescription = stringResource(R.string.download_notif_failed),
                    tint = c.error,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        item.completed -> {
            Box(
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MBrowserIcons.Check,
                    contentDescription = stringResource(R.string.dl_downloaded),
                    tint = c.positive,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        item.paused -> {
            val pct = downloadProgress(item)
            Box(
                modifier = Modifier
                    .size(MBrowserTokens.TouchTarget)
                    .clip(CircleShape)
                    .let { if (onCancelOrResume != null) it.clickable(onClick = onCancelOrResume) else it },
                contentAlignment = Alignment.Center,
            ) {
                if (pct != null) {
                    CircularProgressIndicator(
                        progress = { pct },
                        modifier = Modifier.size(32.dp),
                        color = c.inkSecondary,
                        trackColor = c.divider,
                        strokeWidth = 2.5.dp,
                        strokeCap = StrokeCap.Round,
                    )
                }
                Icon(
                    imageVector = MBrowserIcons.Refresh,
                    contentDescription = stringResource(R.string.dl_resume_desc),
                    tint = c.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        else -> {
            val pct = downloadProgress(item)
            Box(
                modifier = Modifier
                    .size(MBrowserTokens.TouchTarget)
                    .clip(CircleShape)
                    .let { if (onCancelOrResume != null) it.clickable(onClick = onCancelOrResume) else it },
                contentAlignment = Alignment.Center,
            ) {
                if (pct != null) {
                    CircularProgressIndicator(
                        progress = { pct },
                        modifier = Modifier.size(32.dp),
                        color = c.accent,
                        trackColor = c.divider,
                        strokeWidth = 2.5.dp,
                        strokeCap = StrokeCap.Round,
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = c.accent,
                        trackColor = c.divider,
                        strokeWidth = 2.5.dp,
                        strokeCap = StrokeCap.Round,
                    )
                }
                Icon(
                    imageVector = MBrowserIcons.Close,
                    contentDescription = stringResource(R.string.dl_stop_desc),
                    tint = c.ink,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}
