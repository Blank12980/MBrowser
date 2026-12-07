@file:OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.SheetHeaderBar
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

private val STATIC_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
private val VIDEO_EXTS = setOf("mp4", "mov", "3gp", "webm", "mkv", "m4v")
private const val PICKER_COMPRESS_MAX_DIM = 1600
private const val PICKER_COMPRESS_JPEG_QUALITY = 80

private val galleryThumbCache = object : LruCache<Long, Bitmap>(16 * 1024 * 1024) {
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
        return if (file.isFile) file.inputStream() else null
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
    val cleanBase = rawName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(64)
        .ifBlank { if (isImageHint) "photo_$idx" else "file_$idx" }
    val finalName = if ('.' !in cleanBase && extFromMime != null) "$cleanBase.$extFromMime" else cleanBase
    return finalName to rawMime
}

private const val EXIF_ROTATE_90 = 90f
private const val EXIF_ROTATE_180 = 180f
private const val EXIF_ROTATE_270 = 270f
private const val GALLERY_THUMB_LIMIT_PX = 360

private suspend fun preparePickedAttachments(
    context: Context,
    uris: List<Uri>,
    uncompressedUris: Set<Uri>,
    treatAllAsImages: Boolean = false,
    cameraCapturedUris: Set<Uri> = emptySet(),
    cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
): List<PickedAttachmentItem> = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "picker_staged").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - 2 * 3600_000L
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
    val isVideo = mime.startsWith("video/", ignoreCase = true) || ext in VIDEO_EXTS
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
    if (isStaticImage && !keepOriginal) {
        val compressed = compressImageFile(rawTmp, dir, idx, filename)
        if (compressed != null && compressed.isFile && compressed.length() > 0L) {
            if (uri in cameraCapturedUris) {
                CameraMetadataEngine.applyPhotoMetadataToFile(compressed, cameraPrivacyConfig)
            }
            return PickedAttachmentItem(uri = Uri.fromFile(compressed), isImage = true, uncompressed = false)
        }
    }
    val dest = File(dir, "${System.currentTimeMillis()}_${idx}_$filename")
    rawTmp.copyTo(dest, overwrite = true)
    if (!dest.isFile || dest.length() == 0L) return null
    return PickedAttachmentItem(
        uri = Uri.fromFile(dest),
        isImage = !isVideo && (isStaticImage || isGif || mime.startsWith("image/", ignoreCase = true)),
        uncompressed = true,
        isVideo = isVideo,
    )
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

private fun requiredGalleryPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private data class GalleryPermissionStatus(val hasAccess: Boolean, val isPartial: Boolean)

private fun checkGalleryPermission(context: Context): GalleryPermissionStatus = when {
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

private fun queryGalleryPhotos(context: Context, limit: Int = 300): List<GalleryPhotoItem> {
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
                        displayName = name.ifBlank { "Фото $id" },
                        bucketName = bucket.ifBlank { "Галерея" },
                        dateModifiedSec = date,
                    )
                )
            }
        }
    }
    return items
}

private suspend fun loadGalleryThumbnail(context: Context, item: GalleryPhotoItem): Bitmap? {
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

@Composable
fun MBrowserAttachmentPickerSheet(
    title: String,
    allowMultiple: Boolean,
    initialTab: AttachmentPickerTab = AttachmentPickerTab.GALLERY,
    allowGallery: Boolean = true,
    allowFiles: Boolean = true,
    allowCamera: Boolean = allowGallery,
    allowCameraPhoto: Boolean = true,
    allowCameraVideo: Boolean = false,
    initialCameraMode: CameraCaptureMode = CameraCaptureMode.PHOTO,
    startInCamera: Boolean = false,
    initialFrontCamera: Boolean = false,
    mimeTypes: List<String> = listOf("*/*"),
    recentDownloads: List<DownloadTaskEntry> = emptyList(),
    cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
    onCameraPrivacyChange: (CameraPrivacyConfig) -> Unit = {},
    isIncognitoSession: Boolean = false,
    onConfirmUris: (List<Uri>) -> Unit = {},
    onConfirmItems: ((List<PickedAttachmentItem>) -> Unit)? = null,
    privateAttachments: Boolean = false,
    onEditPhoto: ((sourceUri: Uri, memoryBytes: ByteArray?, onResult: (Uri) -> Unit) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val privatePhotos = remember { mutableMapOf<Uri, ByteArray>() }
    var activeCameraPrivacy by remember(cameraPrivacyConfig) { mutableStateOf(cameraPrivacyConfig) }
    var cameraCapturedUris by remember { mutableStateOf<Set<Uri>>(emptySet()) }

    var activeTab by remember(initialTab, allowGallery, allowFiles) {
        mutableStateOf(
            when {
                initialTab == AttachmentPickerTab.GALLERY && allowGallery -> AttachmentPickerTab.GALLERY
                initialTab == AttachmentPickerTab.FILES && allowFiles -> AttachmentPickerTab.FILES
                allowGallery -> AttachmentPickerTab.GALLERY
                else -> AttachmentPickerTab.FILES
            }
        )
    }
    var showCamera by remember(startInCamera, allowCamera) { mutableStateOf(startInCamera && allowCamera) }
    var permStatus by remember { mutableStateOf(checkGalleryPermission(context)) }
    var permReloadTick by remember { mutableIntStateOf(0) }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var capturedPhotos by remember { mutableStateOf<List<GalleryPhotoItem>>(emptyList()) }
    var uncompressedUris by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    var contextMenuPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var selectedAlbum by remember { mutableStateOf("Все фото") }
    var pickerWarning by remember { mutableStateOf<String?>(null) }
    var isPreparing by remember { mutableStateOf(false) }

    val galleryPhotos by produceState<List<GalleryPhotoItem>>(emptyList(), permStatus.hasAccess, permReloadTick) {
        value = if (allowGallery && permStatus.hasAccess) {
            withContext(Dispatchers.IO) { queryGalleryPhotos(context) }
        } else emptyList()
    }
    val allPhotos = remember(capturedPhotos, galleryPhotos) {
        capturedPhotos + galleryPhotos
    }
    val albums = remember(allPhotos) {
        listOf("Все фото") + allPhotos.map { it.bucketName }.distinct()
    }
    val visiblePhotos = remember(allPhotos, selectedAlbum) {
        if (selectedAlbum == "Все фото") allPhotos else allPhotos.filter { it.bucketName == selectedAlbum }
    }

    fun submitSelection(uris: List<Uri>, treatAllAsImages: Boolean = false) {
        if (uris.isEmpty() || isPreparing) return
        isPreparing = true
        scope.launch {
            val prepared = if (privateAttachments) {
                uris.map { uri ->
                    val mime = if (uri in privatePhotos) "image/jpeg" else runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
                    val isVideo = mime?.startsWith("video/", ignoreCase = true) == true || ext in VIDEO_EXTS
                    PickedAttachmentItem(
                        uri = uri,
                        isImage = !isVideo && (treatAllAsImages || mime?.startsWith("image/") == true),
                        uncompressed = uri in uncompressedUris,
                        memoryBytes = privatePhotos[uri],
                        isVideo = isVideo,
                    )
                }
            } else preparePickedAttachments(
                context = context,
                uris = uris,
                uncompressedUris = uncompressedUris,
                treatAllAsImages = treatAllAsImages,
                cameraCapturedUris = cameraCapturedUris,
                cameraPrivacyConfig = activeCameraPrivacy,
            )
            isPreparing = false
            if (prepared.isEmpty()) {
                pickerWarning = "Не удалось подготовить выбранные файлы."
                return@launch
            }
            if (onConfirmItems != null) {
                onConfirmItems(prepared)
            } else {
                onConfirmUris(prepared.map { it.uri })
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permStatus = checkGalleryPermission(context)
        permReloadTick++
    }

    val systemPhotoSingleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) submitSelection(listOf(uri), treatAllAsImages = true)
    }
    val systemPhotoMultiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) submitSelection(uris, treatAllAsImages = true)
    }

    val getContentSingleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) submitSelection(listOf(uri))
    }
    val getContentMultiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) submitSelection(uris)
    }

    val docSingleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) submitSelection(listOf(uri))
    }
    val docMultiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) submitSelection(uris)
    }

    fun launchSystemGallery() {
        pickerWarning = null
        val mediaType = when {
            !allowCameraPhoto && allowCameraVideo -> ActivityResultContracts.PickVisualMedia.VideoOnly
            allowCameraPhoto && allowCameraVideo -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
            else -> ActivityResultContracts.PickVisualMedia.ImageOnly
        }
        val fallbackMime = if (!allowCameraPhoto && allowCameraVideo) "video/*" else "image/*"
        try {
            val req = PickVisualMediaRequest(mediaType)
            if (allowMultiple) systemPhotoMultiLauncher.launch(req) else systemPhotoSingleLauncher.launch(req)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                if (allowMultiple) getContentMultiLauncher.launch(fallbackMime) else getContentSingleLauncher.launch(fallbackMime)
            }.onFailure {
                pickerWarning = "На устройстве не найден системный выбор медиафайлов."
            }
        }
    }

    fun launchSystemFiles() {
        pickerWarning = null
        val mimes = mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray()
        try {
            if (allowMultiple) docMultiLauncher.launch(mimes) else docSingleLauncher.launch(mimes)
        } catch (_: ActivityNotFoundException) {
            val fallbackMime = mimeTypes.firstOrNull() ?: "*/*"
            runCatching {
                if (allowMultiple) getContentMultiLauncher.launch(fallbackMime) else getContentSingleLauncher.launch(fallbackMime)
            }.onFailure {
                pickerWarning = "На устройстве не найден файловый менеджер."
            }
        }
    }

    val toggleUri: (Uri) -> Unit = { uri ->
        val removing = selectedUris.contains(uri)
        selectedUris = if (!allowMultiple) {
            if (removing) emptyList() else listOf(uri)
        } else {
            if (removing) selectedUris.filterNot { it == uri } else selectedUris + uri
        }
        if (removing) {
            uncompressedUris = uncompressedUris - uri
        }
    }

    val localFiles = remember(recentDownloads) {
        recentDownloads.mapNotNull { entry ->
            val file = File(entry.localPath)
            if (!entry.completed || !file.isFile) return@mapNotNull null
            val uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrNull() ?: return@mapNotNull null
            entry to uri
        }
    }

    if (showCamera && allowCamera) {
        HalfScreenCameraSheet(
            allowMultiple = allowMultiple,
            allowPhoto = allowCameraPhoto,
            allowVideo = allowCameraVideo,
            initialCaptureMode = initialCameraMode,
            initialFrontCamera = initialFrontCamera,
            capturedMedia = capturedPhotos.map { CameraCapturedMedia(it.uri, it.isVideo) },
            uncompressedUris = uncompressedUris,
            cameraPrivacyConfig = activeCameraPrivacy,
            isIncognitoSession = isIncognitoSession,
            onCameraPrivacyChange = { updated ->
                activeCameraPrivacy = updated
                onCameraPrivacyChange(updated)
            },
            onPhotoCaptured = { uri ->
                val newItem = GalleryPhotoItem(
                    id = -(System.currentTimeMillis() + capturedPhotos.size),
                    uri = uri,
                    displayName = uri.lastPathSegment ?: "Снимок",
                    bucketName = "Камера",
                    dateModifiedSec = System.currentTimeMillis() / 1000L,
                    isVideo = false,
                )
                cameraCapturedUris = cameraCapturedUris + uri
                capturedPhotos = listOf(newItem) + capturedPhotos
                selectedUris = if (allowMultiple) {
                    (selectedUris + uri).distinct()
                } else {
                    listOf(uri)
                }
            },
            onVideoCaptured = { uri ->
                val newItem = GalleryPhotoItem(
                    id = -(System.currentTimeMillis() + capturedPhotos.size),
                    uri = uri,
                    displayName = uri.lastPathSegment ?: "Видео",
                    bucketName = "Камера",
                    dateModifiedSec = System.currentTimeMillis() / 1000L,
                    isVideo = true,
                )
                cameraCapturedUris = cameraCapturedUris + uri
                capturedPhotos = listOf(newItem) + capturedPhotos
                selectedUris = if (allowMultiple) {
                    (selectedUris + uri).distinct()
                } else {
                    listOf(uri)
                }
            },
            onToggleUncompressed = { uri ->
                uncompressedUris = toggleUncompressedUri(uncompressedUris, uri)
            },
            onConfirmCapture = {
                val targetUris = selectedUris.ifEmpty { capturedPhotos.map { it.uri }.take(1) }
                submitSelection(targetUris, treatAllAsImages = false)
            },
            onBackToGallery = {
                showCamera = false
                if (allowGallery) activeTab = AttachmentPickerTab.GALLERY
            },
            storePhotoInMemory = if (privateAttachments) { bytes ->
                val uri = Uri.parse("memory:/cam_${java.util.UUID.randomUUID()}.jpg")
                privatePhotos[uri] = bytes
                uri
            } else null,
            readMemoryPhoto = { privatePhotos[it] },
            onEditLatestPhoto = if (onEditPhoto != null) { srcUri, apply ->
                onEditPhoto(srcUri, privatePhotos[srcUri], apply)
            } else null,
        )
        return
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .statusBarsPadding()
            .padding(top = 12.dp),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        scrimColor = c.scrim,
        shape = MBrowserTokens.SheetTopShape,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .fillMaxHeight(0.86f)
                .navigationBarsPadding(),
        ) {
            SheetHeaderBar(title = title, onClose = onDismiss)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (allowGallery && allowFiles) {
                    ActionTabRow(
                        tabs = listOf("Галерея", "Файлы"),
                        selectedIndex = if (activeTab == AttachmentPickerTab.GALLERY) 0 else 1,
                        onSelect = { idx ->
                            activeTab = if (idx == 0) AttachmentPickerTab.GALLERY else AttachmentPickerTab.FILES
                        },
                    )
                }

                pickerWarning?.let { msg ->
                    StatusBox(title = "Не удалось открыть выбор", detail = msg, tone = SemanticTone.WARNING)
                }

                if (activeTab == AttachmentPickerTab.GALLERY && allowGallery) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (allowCamera) {
                            MBrowserSecondaryButton(
                                label = "Камера",
                                icon = MBrowserIcons.Camera,
                                modifier = Modifier.weight(1f),
                                onClick = { showCamera = true },
                            )
                        }
                        MBrowserSecondaryButton(
                            label = "Системная",
                            icon = MBrowserIcons.Image,
                            modifier = Modifier.weight(1f),
                            onClick = ::launchSystemGallery,
                        )
                        if (allowFiles) {
                            MBrowserSecondaryButton(
                                label = "Файл",
                                icon = MBrowserIcons.File,
                                modifier = Modifier.weight(1f),
                                onClick = ::launchSystemFiles,
                            )
                        }
                    }

                    if (!permStatus.hasAccess && capturedPhotos.isEmpty()) {
                        StatusBox(
                            title = "Нет доступа к фотогалерее",
                            detail = "Разрешите доступ к изображениям для встроенной сетки " +
                                "или воспользуйтесь камерой и системной галереей выше.",
                            tone = SemanticTone.NEUTRAL,
                        )
                        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                            MBrowserPrimaryButton(
                                label = "Разрешить доступ к галерее",
                                icon = MBrowserIcons.Image,
                                onClick = { permLauncher.launch(requiredGalleryPermissions()) },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    } else {
                        if (permStatus.isPartial) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Показаны выбранные фото",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                                MBrowserTextButton(
                                    label = "Выбрать ещё фото",
                                    onClick = { permLauncher.launch(requiredGalleryPermissions()) },
                                )
                            }
                        }

                        if (albums.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                albums.forEach { album ->
                                    val selected = selectedAlbum == album
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 34.dp)
                                            .clip(CircleShape)
                                            .background(if (selected) c.accentQuiet else c.surfaceQuiet)
                                            .border(
                                                width = if (selected) 1.5.dp else 0.dp,
                                                color = if (selected) c.accent else c.surfaceQuiet,
                                                shape = CircleShape,
                                            )
                                            .clickable { selectedAlbum = album }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = album,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                            color = if (selected) c.accent else c.ink,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = "Фото сжимаются по умолчанию · зажмите выбранное фото, чтобы отменить сжатие",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = c.inkSecondary,
                        )

                        if (visiblePhotos.isEmpty() && !allowCamera) {
                            EmptyStateView(
                                icon = MBrowserIcons.Image,
                                title = "Фотографии не найдены",
                                detail = "Откройте системную галерею или выберите файл вручную.",
                                actionLabel = "Системная галерея",
                                onAction = ::launchSystemGallery,
                            )
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (allowCamera) {
                                    item(key = "__camera_tile__") {
                                        Column(
                                            modifier = Modifier
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(c.surfaceQuiet)
                                                .border(1.dp, c.divider, RoundedCornerShape(10.dp))
                                                .clickable { showCamera = true }
                                                .padding(8.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center,
                                        ) {
                                            Icon(
                                                imageVector = MBrowserIcons.Camera,
                                                contentDescription = "Открыть камеру",
                                                tint = c.accent,
                                                modifier = Modifier.size(28.dp),
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = "Камера",
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = c.ink,
                                            )
                                        }
                                    }
                                }
                                items(visiblePhotos, key = { it.id }) { photo ->
                                    val selIdx = selectedUris.indexOf(photo.uri)
                                    val isSelected = selIdx >= 0
                                    val isUncompressed = photo.uri in uncompressedUris
                                    val thumb by produceState<Bitmap?>(null, photo.id) {
                                        val bytes = privatePhotos[photo.uri]
                                        value = if (bytes != null) loadSampledBitmap(360, bytes = bytes)
                                            else loadGalleryThumbnail(context, photo)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(c.surfaceQuiet)
                                            .border(
                                                width = if (isSelected) 2.5.dp else 0.dp,
                                                color = if (isSelected) c.accent else c.surfaceQuiet,
                                                shape = RoundedCornerShape(10.dp),
                                            )
                                            .combinedClickable(
                                                onClick = { toggleUri(photo.uri) },
                                                onLongClick = {
                                                    if (!photo.isVideo) {
                                                        if (!isSelected) {
                                                            toggleUri(photo.uri)
                                                        }
                                                        contextMenuPhotoUri = photo.uri
                                                    }
                                                },
                                            ),
                                    ) {
                                        thumb?.let { bmp ->
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = photo.displayName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                        if (photo.isVideo) {
                                            Row(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(5.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(c.scrim)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = MBrowserIcons.Video,
                                                    contentDescription = "Видео",
                                                    tint = c.onAccent,
                                                    modifier = Modifier.size(11.dp),
                                                )
                                                Text(
                                                    text = "Видео",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    color = c.onAccent,
                                                )
                                            }
                                        }
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(6.dp)
                                                    .size(24.dp)
                                                    .clip(CircleShape)
                                                    .background(c.accent),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (allowMultiple) {
                                                    Text(
                                                        text = "${selIdx + 1}",
                                                        style = MaterialTheme.typography.labelMedium.copy(
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                        ),
                                                        color = c.onAccent,
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = MBrowserIcons.Check,
                                                        contentDescription = "Выбрано",
                                                        tint = c.onAccent,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                }
                                            }
                                            if (isUncompressed) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .padding(5.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(c.surface.copy(alpha = 0.94f))
                                                        .border(1.dp, c.accent, RoundedCornerShape(6.dp))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                                ) {
                                                    Text(
                                                        text = "Оригинал",
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                        ),
                                                        color = c.accent,
                                                    )
                                                }
                                            }
                                        }

                                        DropdownMenu(
                                            expanded = contextMenuPhotoUri == photo.uri,
                                            onDismissRequest = { contextMenuPhotoUri = null },
                                            containerColor = c.surface,
                                        ) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isUncompressed) {
                                                            "Применить сжатие"
                                                        } else {
                                                            "Отменить сжатие"
                                                        },
                                                        color = c.ink,
                                                    )
                                                },
                                                onClick = {
                                                    uncompressedUris = toggleUncompressedUri(uncompressedUris, photo.uri)
                                                    contextMenuPhotoUri = null
                                                },
                                            )
                                            if (onEditPhoto != null) {
                                                DropdownMenuItem(
                                                    text = { Text("Редактировать / OCR", color = c.ink) },
                                                    onClick = {
                                                        contextMenuPhotoUri = null
                                                        onEditPhoto(photo.uri, privatePhotos[photo.uri]) { newUri ->
                                                            val editedItem = GalleryPhotoItem(
                                                                id = -(System.currentTimeMillis() + capturedPhotos.size),
                                                                uri = newUri,
                                                                displayName = "Фото (ред.)",
                                                                bucketName = "Редактор",
                                                                dateModifiedSec = System.currentTimeMillis() / 1000L,
                                                            )
                                                            capturedPhotos = listOf(editedItem) + capturedPhotos
                                                            selectedUris = if (allowMultiple) {
                                                                selectedUris.filterNot { it == photo.uri } + newUri
                                                            } else {
                                                                listOf(newUri)
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MBrowserPrimaryButton(
                            label = "Файлы на устройстве",
                            icon = MBrowserIcons.File,
                            modifier = Modifier.weight(1f),
                            onClick = ::launchSystemFiles,
                        )
                        if (allowCamera && !allowGallery) {
                            MBrowserSecondaryButton(
                                label = "Камера",
                                icon = MBrowserIcons.Camera,
                                modifier = Modifier.weight(1f),
                                onClick = { showCamera = true },
                            )
                        }
                        if (allowGallery) {
                            MBrowserSecondaryButton(
                                label = "Системная галерея",
                                icon = MBrowserIcons.Image,
                                modifier = Modifier.weight(1f),
                                onClick = ::launchSystemGallery,
                            )
                        }
                    }

                    if (localFiles.isEmpty()) {
                        EmptyStateView(
                            icon = MBrowserIcons.Download,
                            title = "Нет недавних загрузок",
                            detail = "Нажмите «Файлы на устройстве», чтобы выбрать любой документ или изображение.",
                        )
                    } else {
                        SubheadTitle("Загрузки браузера")
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        ) {
                            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                            items(localFiles, key = { it.first.id }) { (entry, uri) ->
                                val isSelected = selectedUris.contains(uri)
                                RuleListRow(
                                    title = entry.filename,
                                    detail = entry.summary ?: "${entry.totalBytes / 1024} КБ",
                                    leadingIcon = if (entry.kind == "image") MBrowserIcons.Image else MBrowserIcons.File,
                                    active = isSelected,
                                    showChevron = false,
                                    onClick = { toggleUri(uri) },
                                    trailing = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = MBrowserIcons.Check,
                                                contentDescription = "Выбрано",
                                                tint = c.accent,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserPrimaryButton(
                    label = when {
                        isPreparing -> "Подготовка…"
                        selectedUris.isNotEmpty() && allowMultiple -> "Прикрепить (${selectedUris.size})"
                        else -> "Прикрепить"
                    },
                    enabled = selectedUris.isNotEmpty() && !isPreparing,
                    modifier = Modifier.weight(1f),
                    onClick = { submitSelection(selectedUris) },
                )
                MBrowserTextButton(
                    label = "Отмена",
                    onClick = onDismiss,
                )
            }
        }
    }
}
