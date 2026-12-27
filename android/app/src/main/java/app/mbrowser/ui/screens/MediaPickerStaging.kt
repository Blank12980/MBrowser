package app.mbrowser.ui.screens

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import app.mbrowser.R
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.engine.appStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt

enum class AttachmentPickerTab { GALLERY, FILES, CAMERA }

data class PickedAttachmentItem(
    val uri: Uri,
    val isImage: Boolean,
    val uncompressed: Boolean,
    val memoryBytes: ByteArray? = null,
    val isVideo: Boolean = false,
)

data class GalleryPhotoItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val bucketName: String,
    val dateModifiedSec: Long,
    val isVideo: Boolean = false,
)

internal data class GalleryPermissionStatus(val hasAccess: Boolean, val isPartial: Boolean)

internal val PICKER_VIDEO_EXTS = setOf("mp4", "mov", "3gp", "webm", "mkv", "m4v")
private val STATIC_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
private const val PICKER_COMPRESS_MAX_DIM = 1600
private const val PICKER_COMPRESS_JPEG_QUALITY = 80
private const val THUMB_CACHE_MAX_BYTES = 16 * 1024 * 1024
private const val STAGED_CACHE_TTL_MS = 2 * 3600_000L
private const val MAX_PICKER_FILENAME_LEN = 64
private const val DEFAULT_GALLERY_QUERY_LIMIT = 300
private const val EXIF_ROTATE_90 = 90f
private const val EXIF_ROTATE_180 = 180f
private const val EXIF_ROTATE_270 = 270f
internal const val GALLERY_THUMB_LIMIT_PX = 360

private val galleryThumbCache = object : LruCache<Long, Bitmap>(THUMB_CACHE_MAX_BYTES) {
    override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
}

fun computeScaledDimensions(width: Int, height: Int, maxDimPx: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxDimPx <= 0) return maxOf(width, 1) to maxOf(height, 1)
    val longest = maxOf(width, height)
    if (longest <= maxDimPx) return width to height
    val scale = maxDimPx.toFloat() / longest.toFloat()
    val newW = (width * scale).roundToInt().coerceAtLeast(1)
    val newH = (height * scale).roundToInt().coerceAtLeast(1)
    return newW to newH
}

fun <T> toggleSetItem(current: Set<T>, target: T): Set<T> =
    if (target in current) current - target else current + target

fun toggleUncompressedUri(current: Set<Uri>, target: Uri): Set<Uri> =
    toggleSetItem(current, target)

private fun openPickerUriStream(context: Context, uri: Uri): InputStream? {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        val file = uri.path?.let(::File) ?: return null
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
        val allowedRoots = listOf(
            File(context.cacheDir, "camera_captures"),
            File(context.cacheDir, "picker_staged"),
            File(context.cacheDir, "web_uploads"),
            File(context.filesDir, "edited_media"),
        ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
        if (allowedRoots.none { root -> canonical.path.startsWith(root.path + File.separator) }) {
            return null
        }
        return if (canonical.isFile) canonical.inputStream() else null
    }
    if (uri.scheme.equals("content", ignoreCase = true) &&
        uri.authority.equals("${context.packageName}.fileprovider", ignoreCase = true)
    ) {
        val seg = uri.pathSegments.firstOrNull().orEmpty()
        if (seg !in setOf("edited_media", "camera_captures", "picker_staged", "web_uploads")) return null
    }
    return context.contentResolver.openInputStream(uri)
}

private fun resolvePickerFileNameAndMime(context: Context, uri: Uri, idx: Int, isImageHint: Boolean): Pair<String, String> {
    val isFileUri = uri.scheme.equals("file", ignoreCase = true)
    val mimeMap = MimeTypeMap.getSingleton()
    var queriedName: String? = if (isFileUri) uri.path?.let { File(it).name } else null
    if (queriedName.isNullOrBlank() && !isFileUri) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (col >= 0) queriedName = c.getString(col)
                }
            }
        }
    }
    val rawMime = if (isFileUri) {
        val ext = queriedName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        mimeMap.getMimeTypeFromExtension(ext).orEmpty()
    } else {
        context.contentResolver.getType(uri).orEmpty()
    }
    val extFromMime = mimeMap.getExtensionFromMimeType(rawMime)?.takeIf { it.isNotBlank() }
    val rawName = queriedName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: if (isImageHint) "photo_${System.currentTimeMillis()}_$idx" else "file_${System.currentTimeMillis()}_$idx"
    val cleanBase = rawName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(MAX_PICKER_FILENAME_LEN)
        .ifBlank { if (isImageHint) "photo_$idx" else "file_$idx" }
    val finalName = if ('.' !in cleanBase && extFromMime != null) "$cleanBase.$extFromMime" else cleanBase
    return finalName to rawMime
}

internal suspend fun preparePickedAttachments(
    context: Context,
    uris: List<Uri>,
    uncompressedUris: Set<Uri>,
    treatAllAsImages: Boolean = false,
    cameraCapturedUris: Set<Uri> = emptySet(),
    cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
): List<PickedAttachmentItem> = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "picker_staged").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - STAGED_CACHE_TTL_MS
    dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }

    uris.mapIndexedNotNull { idx, uri ->
        runCatching {
            stageSinglePickedAttachment(
                context, dir, idx, uri, uncompressedUris, treatAllAsImages, cameraCapturedUris, cameraPrivacyConfig,
            )
        }.getOrNull()
    }
}

private fun stageSinglePickedAttachment(
    context: Context,
    dir: File,
    idx: Int,
    uri: Uri,
    uncompressedUris: Set<Uri>,
    treatAllAsImages: Boolean,
    cameraCapturedUris: Set<Uri>,
    cameraPrivacyConfig: CameraPrivacyConfig,
): PickedAttachmentItem? {
    val (filename, mime) = resolvePickerFileNameAndMime(context, uri, idx, treatAllAsImages)
    val ext = filename.substringAfterLast('.', "").lowercase()
    val isGif = mime.equals("image/gif", ignoreCase = true) || ext == "gif"
    val isVideo = mime.startsWith("video/", ignoreCase = true) || ext in PICKER_VIDEO_EXTS
    val isStaticImage = !isGif && !isVideo &&
        (treatAllAsImages || mime.startsWith("image/", ignoreCase = true) || ext in STATIC_IMAGE_EXTS)
    val rawTmp = File(dir, "raw_${System.currentTimeMillis()}_$idx.tmp")
    return try {
        val copied = openPickerUriStream(context, uri)?.use { input ->
            rawTmp.outputStream().use { output -> input.copyTo(output) }
            rawTmp.isFile && rawTmp.length() > 0L
        } == true
        if (!copied) null
        else finalizeStagedPickedAttachment(
            rawTmp, dir, idx, uri, filename, mime, isGif, isVideo, isStaticImage,
            uri in uncompressedUris, cameraCapturedUris, cameraPrivacyConfig,
        )
    } finally {
        rawTmp.delete()
    }
}

private fun sanitizeCameraRawFile(
    rawTmp: File,
    isVideo: Boolean,
    isGif: Boolean,
    isStaticImage: Boolean,
    config: CameraPrivacyConfig,
): Boolean = when {
    isVideo -> CameraMetadataEngine.applyVideoMetadata(rawTmp, config)
    isGif -> false
    isStaticImage -> CameraMetadataEngine.applyPhotoMetadataToFile(rawTmp, config)
    else -> false
}

private fun tryCompressStaticAttachment(
    rawTmp: File,
    dir: File,
    idx: Int,
    uri: Uri,
    filename: String,
    cameraCapturedUris: Set<Uri>,
    cameraPrivacyConfig: CameraPrivacyConfig,
): Pair<Boolean, PickedAttachmentItem?> {
    val compressed = compressImageFile(rawTmp, dir, idx, filename)
        ?.takeIf { it.isFile && it.length() > 0L }
        ?: return false to null
    val metaOk = uri !in cameraCapturedUris ||
        CameraMetadataEngine.applyPhotoMetadataToFile(compressed, cameraPrivacyConfig)
    if (!metaOk) {
        compressed.delete()
        return true to null
    }
    return true to PickedAttachmentItem(uri = Uri.fromFile(compressed), isImage = true, uncompressed = false)
}

private fun finalizeStagedPickedAttachment(
    rawTmp: File,
    dir: File,
    idx: Int,
    uri: Uri,
    filename: String,
    mime: String,
    isGif: Boolean,
    isVideo: Boolean,
    isStaticImage: Boolean,
    keepOriginal: Boolean,
    cameraCapturedUris: Set<Uri>,
    cameraPrivacyConfig: CameraPrivacyConfig,
): PickedAttachmentItem? {
    val compressed = if (isStaticImage && !keepOriginal) {
        tryCompressStaticAttachment(rawTmp, dir, idx, uri, filename, cameraCapturedUris, cameraPrivacyConfig)
    } else false to null
    return if (compressed.first) {
        compressed.second
    } else if (uri in cameraCapturedUris &&
        !sanitizeCameraRawFile(rawTmp, isVideo, isGif, isStaticImage, cameraPrivacyConfig)
    ) {
        null
    } else {
        moveStagedFileToDest(rawTmp, dir, idx, filename, mime, isGif, isVideo, isStaticImage)
    }
}

private fun moveStagedFileToDest(
    rawTmp: File,
    dir: File,
    idx: Int,
    filename: String,
    mime: String,
    isGif: Boolean,
    isVideo: Boolean,
    isStaticImage: Boolean,
): PickedAttachmentItem? {
    val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$filename")
    if (!rawTmp.renameTo(dest)) rawTmp.copyTo(dest, overwrite = true)
    return if (dest.isFile && dest.length() > 0L) {
        PickedAttachmentItem(
            uri = Uri.fromFile(dest),
            isImage = !isVideo && (isStaticImage || isGif || mime.startsWith("image/", ignoreCase = true)),
            uncompressed = true,
            isVideo = isVideo,
        )
    } else {
        dest.delete()
        null
    }
}

private fun buildExifTransformMatrix(orientation: Int): Matrix = Matrix().apply {
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(EXIF_ROTATE_90)
        ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(EXIF_ROTATE_180)
        ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(EXIF_ROTATE_270)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            postRotate(EXIF_ROTATE_90)
            postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            postRotate(EXIF_ROTATE_270)
            postScale(-1f, 1f)
        }
    }
}

private fun compressImageFile(rawFile: File, outDir: File, idx: Int, originalName: String): File? {
    val orientation = runCatching {
        ExifInterface(rawFile.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(rawFile.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1
    val longestOrig = maxOf(bounds.outWidth, bounds.outHeight)
    while (longestOrig / (sample * 2) >= PICKER_COMPRESS_MAX_DIM) sample *= 2
    val decoded = BitmapFactory.decodeFile(
        rawFile.absolutePath,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        },
    ) ?: return null

    val exifMatrix = buildExifTransformMatrix(orientation)
    val rotated = if (!exifMatrix.isIdentity) {
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, exifMatrix, true).also {
            if (it !== decoded) decoded.recycle()
        }
    } else decoded
    val (targetW, targetH) = computeScaledDimensions(rotated.width, rotated.height, PICKER_COMPRESS_MAX_DIM)
    val finalBmp = if (targetW != rotated.width || targetH != rotated.height) {
        Bitmap.createScaledBitmap(rotated, targetW, targetH, true).also {
            if (it !== rotated) rotated.recycle()
        }
    } else rotated

    val base = originalName.substringBeforeLast('.').ifBlank { "photo_$idx" }
    val dest = File(outDir, "${System.currentTimeMillis()}_${idx}_$base.jpg")
    return writeCompressedJpeg(finalBmp, dest, rawFile, orientation, longestOrig)
}

private fun writeCompressedJpeg(
    finalBmp: Bitmap,
    dest: File,
    rawFile: File,
    orientation: Int,
    longestOrig: Int,
): File? = try {
    dest.outputStream().use { out ->
        finalBmp.compress(Bitmap.CompressFormat.JPEG, PICKER_COMPRESS_JPEG_QUALITY, out)
    }
    val enlargedUnrotated = orientation == ExifInterface.ORIENTATION_NORMAL &&
        longestOrig <= PICKER_COMPRESS_MAX_DIM &&
        dest.length() > rawFile.length()
    if (enlargedUnrotated) {
        dest.delete()
        null
    } else {
        dest
    }
} finally {
    finalBmp.recycle()
}

internal fun requiredGalleryPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

internal fun checkGalleryPermission(context: Context): GalleryPermissionStatus = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
        val full = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_MEDIA_IMAGES,
        ) == PackageManager.PERMISSION_GRANTED
        val partial = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        ) == PackageManager.PERMISSION_GRANTED
        GalleryPermissionStatus(hasAccess = full || partial, isPartial = !full && partial)
    }
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
        val full = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_MEDIA_IMAGES,
        ) == PackageManager.PERMISSION_GRANTED
        GalleryPermissionStatus(hasAccess = full, isPartial = false)
    }
    else -> {
        val full = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        GalleryPermissionStatus(hasAccess = full, isPartial = false)
    }
}

internal fun queryGalleryPhotos(context: Context, limit: Int = DEFAULT_GALLERY_QUERY_LIMIT): List<GalleryPhotoItem> {
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
        MediaStore.Images.Media.DATE_MODIFIED,
    )
    val items = mutableListOf<GalleryPhotoItem>()
    runCatching {
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
            while (cursor.moveToNext() && items.size < limit) {
                val id = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                val bucket = if (bucketCol >= 0) cursor.getString(bucketCol).orEmpty() else ""
                val date = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                items.add(
                    GalleryPhotoItem(
                        id = id,
                        uri = uri,
                        displayName = name.ifBlank { appStr(R.string.media_photo_numbered, "Photo %1\$s", id) },
                        bucketName = bucket.ifBlank { appStr(R.string.media_tab_gallery, "Gallery") },
                        dateModifiedSec = date,
                    )
                )
            }
        }
    }
    return items
}

internal suspend fun loadGalleryThumbnail(context: Context, item: GalleryPhotoItem): Bitmap? {
    galleryThumbCache.get(item.id)?.let { return it }
    return withContext(Dispatchers.IO) {
        val bmp = when {
            item.isVideo -> decodeGalleryVideoThumb(context, item.uri)
            item.uri.scheme.equals("file", ignoreCase = true) -> decodeGalleryFileThumb(item.uri)
            else -> decodeGalleryContentThumb(context, item.uri)
        }
        if (bmp != null) galleryThumbCache.put(item.id, bmp)
        bmp
    }
}

private fun decodeGalleryVideoThumb(context: Context, uri: Uri): Bitmap? = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return@runCatching null
            retriever.setDataSource(path)
        } else {
            retriever.setDataSource(context, uri)
        }
        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } finally {
        runCatching { retriever.release() }
    }
}.getOrNull()

private fun decodeGalleryFileThumb(uri: Uri): Bitmap? = runCatching {
    val path = uri.path ?: return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > GALLERY_THUMB_LIMIT_PX) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private fun decodeGalleryContentThumb(context: Context, uri: Uri): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(uri, Size(GALLERY_THUMB_LIMIT_PX, GALLERY_THUMB_LIMIT_PX), null)
    } else null
}.getOrNull() ?: runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > GALLERY_THUMB_LIMIT_PX) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}.getOrNull()
