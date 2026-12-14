@file:OptIn(ExperimentalMaterial3Api::class)

package app.mbrowser.ui.screens

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.mbrowser.R
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.SheetHeaderBar
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_SYSTEM_GALLERY_MULTI_PICK = 20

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
    var selectedAlbum by remember { mutableStateOf(ALL_ALBUMS_SENTINEL) }
    var pickerWarning by remember { mutableStateOf<String?>(null) }
    var isPreparing by remember { mutableStateOf(false) }

    val galleryPhotos by produceState<List<GalleryPhotoItem>>(emptyList(), permStatus.hasAccess, permReloadTick) {
        value = if (allowGallery && permStatus.hasAccess) {
            withContext(Dispatchers.IO) { queryGalleryPhotos(context) }
        } else emptyList()
    }
    val allPhotos = remember(capturedPhotos, galleryPhotos) { capturedPhotos + galleryPhotos }
    val albums = remember(allPhotos) { listOf(ALL_ALBUMS_SENTINEL) + allPhotos.map { it.bucketName }.distinct() }
    val visiblePhotos = remember(allPhotos, selectedAlbum) {
        if (selectedAlbum == ALL_ALBUMS_SENTINEL) allPhotos else allPhotos.filter { it.bucketName == selectedAlbum }
    }

    fun submitSelection(uris: List<Uri>, treatAllAsImages: Boolean = false) {
        if (uris.isEmpty() || isPreparing) return
        isPreparing = true
        scope.launch {
            val prepared = if (privateAttachments) {
                uris.map { uri ->
                    val mime = if (uri in privatePhotos) "image/jpeg" else runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
                    val isVideo = mime?.startsWith("video/", ignoreCase = true) == true || ext in PICKER_VIDEO_EXTS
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
                pickerWarning = appStr(R.string.media_prepare_failed, "Could not prepare selected files.")
                return@launch
            }
            if (onConfirmItems != null) onConfirmItems(prepared) else onConfirmUris(prepared.map { it.uri })
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permStatus = checkGalleryPermission(context)
        permReloadTick++
    }
    val systemPhotoSingle = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) submitSelection(listOf(uri), treatAllAsImages = true)
    }
    val systemPhotoMulti = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_SYSTEM_GALLERY_MULTI_PICK),
    ) { uris ->
        if (uris.isNotEmpty()) submitSelection(uris, treatAllAsImages = true)
    }
    val getContentSingle = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) submitSelection(listOf(uri))
    }
    val getContentMulti = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) submitSelection(uris)
    }
    val docSingle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) submitSelection(listOf(uri))
    }
    val docMulti = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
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
            if (allowMultiple) systemPhotoMulti.launch(req) else systemPhotoSingle.launch(req)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                if (allowMultiple) getContentMulti.launch(fallbackMime) else getContentSingle.launch(fallbackMime)
            }.onFailure {
                pickerWarning = appStr(
                    R.string.media_no_system_picker,
                    "No system media picker found on this device.",
                )
            }
        }
    }

    fun launchSystemFiles() {
        pickerWarning = null
        val mimes = mimeTypes.ifEmpty { listOf("*/*") }.toTypedArray()
        try {
            if (allowMultiple) docMulti.launch(mimes) else docSingle.launch(mimes)
        } catch (_: ActivityNotFoundException) {
            val fallbackMime = mimeTypes.firstOrNull() ?: "*/*"
            runCatching {
                if (allowMultiple) getContentMulti.launch(fallbackMime) else getContentSingle.launch(fallbackMime)
            }.onFailure {
                pickerWarning = appStr(R.string.media_no_file_manager, "No file manager found on this device.")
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
        if (removing) uncompressedUris = uncompressedUris - uri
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
                    displayName = uri.lastPathSegment ?: appStr(R.string.media_photo_capture_name, "Photo"),
                    bucketName = appStr(R.string.media_camera_short, "Camera"),
                    dateModifiedSec = System.currentTimeMillis() / 1000L,
                    isVideo = false,
                )
                cameraCapturedUris = cameraCapturedUris + uri
                capturedPhotos = listOf(newItem) + capturedPhotos
                selectedUris = if (allowMultiple) (selectedUris + uri).distinct() else listOf(uri)
            },
            onVideoCaptured = { uri ->
                val newItem = GalleryPhotoItem(
                    id = -(System.currentTimeMillis() + capturedPhotos.size),
                    uri = uri,
                    displayName = uri.lastPathSegment ?: appStr(R.string.media_video_label, "Video"),
                    bucketName = appStr(R.string.media_camera_short, "Camera"),
                    dateModifiedSec = System.currentTimeMillis() / 1000L,
                    isVideo = true,
                )
                cameraCapturedUris = cameraCapturedUris + uri
                capturedPhotos = listOf(newItem) + capturedPhotos
                selectedUris = if (allowMultiple) (selectedUris + uri).distinct() else listOf(uri)
            },
            onToggleUncompressed = { uri -> uncompressedUris = toggleUncompressedUri(uncompressedUris, uri) },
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
        modifier = Modifier.statusBarsPadding().padding(top = 12.dp),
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
                        tabs = listOf(stringResource(R.string.media_tab_gallery), stringResource(R.string.media_tab_files)),
                        selectedIndex = if (activeTab == AttachmentPickerTab.GALLERY) 0 else 1,
                        onSelect = { idx ->
                            activeTab = if (idx == 0) AttachmentPickerTab.GALLERY else AttachmentPickerTab.FILES
                        },
                    )
                }
                pickerWarning?.let { msg ->
                    StatusBox(title = stringResource(R.string.media_open_picker_failed), detail = msg, tone = SemanticTone.WARNING)
                }
                if (activeTab == AttachmentPickerTab.GALLERY && allowGallery) {
                    MediaPickerGalleryTabContent(
                        allowCamera = allowCamera,
                        allowFiles = allowFiles,
                        permStatus = permStatus,
                        albums = albums,
                        selectedAlbum = selectedAlbum,
                        visiblePhotos = visiblePhotos,
                        selectedUris = selectedUris,
                        uncompressedUris = uncompressedUris,
                        privatePhotos = privatePhotos,
                        contextMenuPhotoUri = contextMenuPhotoUri,
                        allowMultiple = allowMultiple,
                        hasCapturedPhotos = capturedPhotos.isNotEmpty(),
                        onOpenCamera = { showCamera = true },
                        onLaunchSystemGallery = ::launchSystemGallery,
                        onLaunchSystemFiles = ::launchSystemFiles,
                        onRequestPermissions = { permLauncher.launch(requiredGalleryPermissions()) },
                        onSelectAlbum = { selectedAlbum = it },
                        onToggleUri = toggleUri,
                        onSetContextMenuUri = { contextMenuPhotoUri = it },
                        onToggleUncompressed = { uncompressedUris = toggleUncompressedUri(uncompressedUris, it) },
                        onEditPhotoClick = onEditPhoto?.let { editor ->
                            { photoUri ->
                                editor(photoUri, privatePhotos[photoUri]) { newUri ->
                                    val editedItem = GalleryPhotoItem(
                                        id = -(System.currentTimeMillis() + capturedPhotos.size),
                                        uri = newUri,
                                        displayName = appStr(R.string.media_edited_photo_name, "Photo (edited)"),
                                        bucketName = appStr(R.string.media_editor_source, "Editor"),
                                        dateModifiedSec = System.currentTimeMillis() / 1000L,
                                    )
                                    capturedPhotos = listOf(editedItem) + capturedPhotos
                                    selectedUris = if (allowMultiple) {
                                        selectedUris.filterNot { it == photoUri } + newUri
                                    } else listOf(newUri)
                                }
                            }
                        },
                    )
                } else {
                    MediaPickerFilesTabContent(
                        allowCamera = allowCamera,
                        allowGallery = allowGallery,
                        localFiles = localFiles,
                        selectedUris = selectedUris,
                        onLaunchSystemFiles = ::launchSystemFiles,
                        onOpenCamera = { showCamera = true },
                        onLaunchSystemGallery = ::launchSystemGallery,
                        onToggleUri = toggleUri,
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserPrimaryButton(
                    label = when {
                        isPreparing -> stringResource(R.string.media_preparing)
                        selectedUris.isNotEmpty() && allowMultiple ->
                            stringResource(R.string.media_attach_count, selectedUris.size)
                        else -> stringResource(R.string.common_attach_file)
                    },
                    enabled = selectedUris.isNotEmpty() && !isPreparing,
                    modifier = Modifier.weight(1f),
                    onClick = { submitSelection(selectedUris) },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
            }
        }
    }
}
