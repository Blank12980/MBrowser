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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox

@Composable
internal fun CameraPermissionGate(
    onRequestPermission: () -> Unit,
    onBackToGallery: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusBox(
                title = "Нужен доступ к камере",
                detail = "Разрешите приложению использовать камеру, " +
                    "чтобы снимать фото и видео без перехода на другой экран.",
                tone = SemanticTone.NEUTRAL,
            )
            MBrowserPrimaryButton(label = "Разрешить камеру", icon = MBrowserIcons.Camera, onClick = onRequestPermission)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraCircleButton(icon = MBrowserIcons.ChevronLeft, contentDescription = "Назад к галерее", onClick = onBackToGallery)
        }
    }
}

@Composable
internal fun BoxScope.CameraViewfinderTopBar(
    isRecording: Boolean,
    recordingSeconds: Int,
    hasAudioPermission: Boolean,
    activePrivacy: CameraPrivacyConfig,
    latestMedia: CameraCapturedMedia?,
    latestThumb: Bitmap?,
    capturedMediaCount: Int,
    allowMultiple: Boolean,
    uncompressedUris: Set<Uri>,
    showPreviewMenu: Boolean,
    hasEditLatestPhoto: Boolean,
    onOpenLocationSheet: () -> Unit,
    onConfirmCapture: () -> Unit,
    onBackToGallery: () -> Unit,
    onSetShowPreviewMenu: (Boolean) -> Unit,
    onToggleUncompressed: (Uri) -> Unit,
    onEditLatestPhoto: () -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isRecording) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFFB3261E).copy(alpha = 0.90f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                    Text(
                        text = formatRecordingDuration(recordingSeconds) + if (!hasAudioPermission) " · без звука" else "",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    )
                }
            } else {
                val locLabel = CameraMetadataEngine.summarizeCameraPrivacy(activePrivacy)
                val hasLocation = activePrivacy.locationMode != CameraLocationMode.NONE &&
                    CameraMetadataEngine.resolveEffectiveLocation(activePrivacy) != null
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 38.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .border(1.dp, if (hasLocation) c.accent.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.24f), CircleShape)
                        .clickable(onClick = onOpenLocationSheet)
                        .semantics { contentDescription = "Место в метаданных: $locLabel" }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (hasLocation) MBrowserIcons.Location else MBrowserIcons.Shield,
                        contentDescription = null,
                        tint = if (hasLocation) c.accent else Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = locLabel,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!isRecording && latestMedia != null) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(CircleShape)
                        .background(c.accent)
                        .clickable(onClick = onConfirmCapture)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (capturedMediaCount > 1 && allowMultiple) "Прикрепить ($capturedMediaCount)" else "Прикрепить",
                        color = c.onAccent,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }

        if (!isRecording && latestMedia != null) {
            CameraLatestMediaPill(
                latestMedia = latestMedia,
                latestThumb = latestThumb,
                capturedMediaCount = capturedMediaCount,
                allowMultiple = allowMultiple,
                isUncompressed = latestMedia.uri in uncompressedUris,
                showPreviewMenu = showPreviewMenu,
                hasEditLatestPhoto = hasEditLatestPhoto,
                onBackToGallery = onBackToGallery,
                onSetShowPreviewMenu = onSetShowPreviewMenu,
                onToggleUncompressed = { onToggleUncompressed(latestMedia.uri) },
                onEditLatestPhoto = onEditLatestPhoto,
            )
        }
    }
}

@Composable
private fun CameraLatestMediaPill(
    latestMedia: CameraCapturedMedia,
    latestThumb: Bitmap?,
    capturedMediaCount: Int,
    allowMultiple: Boolean,
    isUncompressed: Boolean,
    showPreviewMenu: Boolean,
    hasEditLatestPhoto: Boolean,
    onBackToGallery: () -> Unit,
    onSetShowPreviewMenu: (Boolean) -> Unit,
    onToggleUncompressed: () -> Unit,
    onEditLatestPhoto: () -> Unit,
) {
    val c = MBrowserColors
    Box {
        val previewBorderColor = if (!latestMedia.isVideo && isUncompressed) c.accent else Color.White.copy(alpha = 0.28f)
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.62f))
                .border(width = 1.5.dp, color = previewBorderColor, shape = RoundedCornerShape(16.dp))
                .combinedClickable(
                    onClick = onBackToGallery,
                    onLongClick = { if (!latestMedia.isVideo) onSetShowPreviewMenu(true) },
                )
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1F2421))) {
                latestThumb?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = if (latestMedia.isVideo) "Видео" else "Снимок",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (latestMedia.isVideo) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(3.dp),
                    ) {
                        Icon(MBrowserIcons.Video, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                    }
                }
                if (capturedMediaCount > 1) {
                    Box(
                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).clip(CircleShape).background(c.accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("$capturedMediaCount", color = c.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Column(modifier = Modifier.padding(end = 6.dp)) {
                Text(
                    text = when {
                        latestMedia.isVideo -> "Видео (MP4)"
                        isUncompressed -> "Без сжатия"
                        else -> "Сжато (удерж.)"
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                )
                Text(
                    text = if (allowMultiple) "Галерея · $capturedMediaCount" else "Открыть в галерее",
                    color = Color.White.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                )
            }
        }

        if (!latestMedia.isVideo) {
            DropdownMenu(expanded = showPreviewMenu, onDismissRequest = { onSetShowPreviewMenu(false) }, containerColor = c.surface) {
                DropdownMenuItem(
                    text = { Text(if (isUncompressed) "Применить сжатие" else "Отменить сжатие", color = c.ink) },
                    onClick = {
                        onToggleUncompressed()
                        onSetShowPreviewMenu(false)
                    },
                )
                if (hasEditLatestPhoto) {
                    DropdownMenuItem(
                        text = { Text("Редактировать фото", color = c.ink) },
                        onClick = {
                            onSetShowPreviewMenu(false)
                            onEditLatestPhoto()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.CameraViewfinderBottomControls(
    allowPhoto: Boolean,
    allowVideo: Boolean,
    captureMode: CameraCaptureMode,
    isRecording: Boolean,
    cameraReady: Boolean,
    isCapturing: Boolean,
    showCameraControls: Boolean,
    flashMode: CameraFlashMode,
    hasFlash: Boolean,
    canSwitchCamera: Boolean,
    onSelectCaptureMode: (CameraCaptureMode) -> Unit,
    onBackToGallery: () -> Unit,
    onShutterClick: () -> Unit,
    onCycleFlash: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleCameraControls: () -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (allowPhoto && allowVideo && !isRecording) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.56f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(CameraCaptureMode.PHOTO to "Фото", CameraCaptureMode.VIDEO to "Видео").forEach { (mode, label) ->
                    val selected = captureMode == mode
                    Box(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(CircleShape)
                            .background(if (selected) Color.White else Color.Transparent)
                            .clickable { onSelectCaptureMode(mode) }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.Black else Color.White,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            CameraCircleButton(
                icon = MBrowserIcons.ChevronLeft,
                contentDescription = "Назад к галерее",
                enabled = !isRecording,
                modifier = Modifier.align(Alignment.BottomStart),
                onClick = onBackToGallery,
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(74.dp)
                    .clip(CircleShape)
                    .border(3.dp, Color.White, CircleShape)
                    .clickable(enabled = cameraReady && !isCapturing, onClick = onShutterClick)
                    .semantics {
                        contentDescription = when {
                            captureMode == CameraCaptureMode.PHOTO -> "Сделать фото"
                            isRecording -> "Остановить запись видео"
                            else -> "Начать запись видео"
                        }
                    }
                    .padding(if (isRecording) 20.dp else 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape)
                        .background(
                            when {
                                captureMode == CameraCaptureMode.VIDEO -> Color(0xFFD9383A)
                                isCapturing -> Color.White.copy(alpha = 0.55f)
                                else -> Color.White
                            }
                        ),
                )
            }

            Column(
                modifier = Modifier.align(Alignment.BottomEnd),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showCameraControls) {
                    CameraCircleButton(
                        icon = when (flashMode) {
                            CameraFlashMode.OFF -> MBrowserIcons.FlashOff
                            CameraFlashMode.ON -> MBrowserIcons.FlashOn
                            CameraFlashMode.AUTO -> MBrowserIcons.FlashAuto
                        },
                        contentDescription = when (flashMode) {
                            CameraFlashMode.OFF -> "Вспышка выключена"
                            CameraFlashMode.ON -> "Вспышка включена"
                            CameraFlashMode.AUTO -> "Автовспышка"
                        },
                        enabled = hasFlash,
                        highlighted = hasFlash && flashMode != CameraFlashMode.OFF,
                        accentColor = c.accent,
                        onClick = onCycleFlash,
                    )
                    if (canSwitchCamera && !isRecording) {
                        CameraCircleButton(
                            icon = MBrowserIcons.SwitchCamera,
                            contentDescription = "Переключить камеру",
                            onClick = onSwitchCamera,
                        )
                    }
                }
                CameraCircleButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = if (showCameraControls) "Скрыть настройки камеры" else "Показать настройки камеры",
                    onClick = onToggleCameraControls,
                )
            }
        }
    }
}

@Composable
internal fun CameraCircleButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    accentColor: Color = Color(0xFFA2DDD4),
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(
                when {
                    !enabled -> Color.Black.copy(alpha = 0.28f)
                    highlighted -> accentColor
                    else -> Color.Black.copy(alpha = 0.56f)
                }
            )
            .border(1.dp, Color.White.copy(alpha = if (enabled) 0.16f else 0.06f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f),
            modifier = Modifier.size(21.dp),
        )
    }
}
