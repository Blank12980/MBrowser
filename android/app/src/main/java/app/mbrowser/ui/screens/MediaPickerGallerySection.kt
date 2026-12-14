@file:OptIn(ExperimentalFoundationApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle

internal const val ALL_ALBUMS_SENTINEL = "__all__"

@Composable
internal fun ColumnScope.MediaPickerGalleryTabContent(
    allowCamera: Boolean,
    allowFiles: Boolean,
    permStatus: GalleryPermissionStatus,
    albums: List<String>,
    selectedAlbum: String,
    visiblePhotos: List<GalleryPhotoItem>,
    selectedUris: List<Uri>,
    uncompressedUris: Set<Uri>,
    privatePhotos: Map<Uri, ByteArray>,
    contextMenuPhotoUri: Uri?,
    allowMultiple: Boolean,
    hasCapturedPhotos: Boolean,
    onOpenCamera: () -> Unit,
    onLaunchSystemGallery: () -> Unit,
    onLaunchSystemFiles: () -> Unit,
    onRequestPermissions: () -> Unit,
    onSelectAlbum: (String) -> Unit,
    onToggleUri: (Uri) -> Unit,
    onSetContextMenuUri: (Uri?) -> Unit,
    onToggleUncompressed: (Uri) -> Unit,
    onEditPhotoClick: ((Uri) -> Unit)?,
) {
    val c = MBrowserColors
    val context = LocalContext.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (allowCamera) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.media_camera_short),
                icon = MBrowserIcons.Camera,
                modifier = Modifier.weight(1f),
                onClick = onOpenCamera,
            )
        }
        MBrowserSecondaryButton(
            label = stringResource(R.string.media_system_short),
            icon = MBrowserIcons.Image,
            modifier = Modifier.weight(1f),
            onClick = onLaunchSystemGallery,
        )
        if (allowFiles) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.media_file_short),
                icon = MBrowserIcons.File,
                modifier = Modifier.weight(1f),
                onClick = onLaunchSystemFiles,
            )
        }
    }

    if (!permStatus.hasAccess && !hasCapturedPhotos) {
        StatusBox(
            title = stringResource(R.string.media_no_permission_title),
            detail = stringResource(R.string.media_no_permission_sub),
            tone = SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserPrimaryButton(
                label = stringResource(R.string.media_allow_gallery),
                icon = MBrowserIcons.Image,
                onClick = onRequestPermissions,
            )
        }
        Spacer(Modifier.weight(1f))
        return
    }

    if (permStatus.isPartial) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.media_showing_picked),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserTextButton(label = stringResource(R.string.media_pick_more), onClick = onRequestPermissions)
        }
    }

    if (albums.size > 1) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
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
                        .clickable { onSelectAlbum(album) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (album == ALL_ALBUMS_SENTINEL) stringResource(R.string.media_all_photos) else album,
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
        text = stringResource(R.string.media_compression_tip),
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
        color = c.inkSecondary,
    )

    if (visiblePhotos.isEmpty() && !allowCamera) {
        EmptyStateView(
            icon = MBrowserIcons.Image,
            title = stringResource(R.string.media_no_photos_found),
            detail = stringResource(R.string.media_no_photos_sub),
            actionLabel = stringResource(R.string.media_system_gallery),
            onAction = onLaunchSystemGallery,
        )
        return
    }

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
                        .clickable(onClick = onOpenCamera)
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = MBrowserIcons.Camera,
                        contentDescription = stringResource(R.string.media_open_camera),
                        tint = c.accent,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.media_camera_short),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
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
                value = if (bytes != null) loadSampledBitmap(GALLERY_THUMB_LIMIT_PX, bytes = bytes)
                else loadGalleryThumbnail(context, photo)
            }
            GalleryPhotoGridCell(
                photo = photo,
                thumb = thumb,
                isSelected = isSelected,
                selectionNumber = selIdx + 1,
                allowMultiple = allowMultiple,
                isUncompressed = isUncompressed,
                contextMenuOpen = contextMenuPhotoUri == photo.uri,
                onClick = { onToggleUri(photo.uri) },
                onLongClick = {
                    if (!photo.isVideo) {
                        if (!isSelected) onToggleUri(photo.uri)
                        onSetContextMenuUri(photo.uri)
                    }
                },
                onDismissMenu = { onSetContextMenuUri(null) },
                onToggleCompression = {
                    onToggleUncompressed(photo.uri)
                    onSetContextMenuUri(null)
                },
                onEditClick = onEditPhotoClick?.let { editCb ->
                    {
                        onSetContextMenuUri(null)
                        editCb(photo.uri)
                    }
                },
            )
        }
    }
}

@Composable
private fun GalleryPhotoGridCell(
    photo: GalleryPhotoItem,
    thumb: Bitmap?,
    isSelected: Boolean,
    selectionNumber: Int,
    allowMultiple: Boolean,
    isUncompressed: Boolean,
    contextMenuOpen: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDismissMenu: () -> Unit,
    onToggleCompression: () -> Unit,
    onEditClick: (() -> Unit)?,
) {
    val c = MBrowserColors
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
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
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
                val videoText = stringResource(R.string.media_video_label)
                Icon(MBrowserIcons.Video, contentDescription = videoText, tint = c.onAccent, modifier = Modifier.size(11.dp))
                Text(
                    text = videoText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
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
                        text = "$selectionNumber",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                        color = c.onAccent,
                    )
                } else {
                    Icon(
                        MBrowserIcons.Check,
                        contentDescription = stringResource(R.string.prompt_selected),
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
                        text = stringResource(R.string.dock_original),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = c.accent,
                    )
                }
            }
        }
        DropdownMenu(
            expanded = contextMenuOpen,
            onDismissRequest = onDismissMenu,
            containerColor = c.surface,
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(if (isUncompressed) R.string.media_apply_compress else R.string.media_cancel_compress),
                        color = c.ink,
                    )
                },
                onClick = onToggleCompression,
            )
            if (onEditClick != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.media_edit_ocr), color = c.ink) },
                    onClick = onEditClick,
                )
            }
        }
    }
}

@Composable
internal fun ColumnScope.MediaPickerFilesTabContent(
    allowCamera: Boolean,
    allowGallery: Boolean,
    localFiles: List<Pair<DownloadTaskEntry, Uri>>,
    selectedUris: List<Uri>,
    onLaunchSystemFiles: () -> Unit,
    onOpenCamera: () -> Unit,
    onLaunchSystemGallery: () -> Unit,
    onToggleUri: (Uri) -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MBrowserPrimaryButton(
            label = stringResource(R.string.media_device_files),
            icon = MBrowserIcons.File,
            modifier = Modifier.weight(1f),
            onClick = onLaunchSystemFiles,
        )
        if (allowCamera && !allowGallery) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.media_camera_short),
                icon = MBrowserIcons.Camera,
                modifier = Modifier.weight(1f),
                onClick = onOpenCamera,
            )
        }
        if (allowGallery) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.media_system_gallery),
                icon = MBrowserIcons.Image,
                modifier = Modifier.weight(1f),
                onClick = onLaunchSystemGallery,
            )
        }
    }

    if (localFiles.isEmpty()) {
        EmptyStateView(
            icon = MBrowserIcons.Download,
            title = stringResource(R.string.media_no_recent_downloads),
            detail = stringResource(R.string.media_recent_downloads_hint),
        )
    } else {
        SubheadTitle(stringResource(R.string.media_browser_downloads))
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(localFiles, key = { it.first.id }) { (entry, uri) ->
                val isSelected = selectedUris.contains(uri)
                RuleListRow(
                    title = entry.filename,
                    detail = entry.summary ?: stringResource(R.string.size_kb_value, entry.totalBytes / 1024),
                    leadingIcon = if (entry.kind == "image") MBrowserIcons.Image else MBrowserIcons.File,
                    active = isSelected,
                    showChevron = false,
                    onClick = { onToggleUri(uri) },
                    trailing = if (isSelected) {
                        {
                            Icon(
                                imageVector = MBrowserIcons.Check,
                                contentDescription = stringResource(R.string.prompt_selected),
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
