@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import java.util.Locale

@Composable
fun CameraPrivacyEditorContent(
    config: CameraPrivacyConfig,
    onConfigChange: (CameraPrivacyConfig) -> Unit,
    isIncognitoSession: Boolean = false,
) {
    val c = MBrowserColors
    val modeEntries = CameraLocationMode.entries
    val selectedModeIndex = modeEntries.indexOf(config.locationMode).coerceAtLeast(0)

    var placeLabelDraft by remember(config.customPlaceLabel) { mutableStateOf(config.customPlaceLabel) }
    var latDraft by remember(config.customLatitude) {
        mutableStateOf(String.format(Locale.US, "%.4f", config.customLatitude))
    }
    var lonDraft by remember(config.customLongitude) {
        mutableStateOf(String.format(Locale.US, "%.4f", config.customLongitude))
    }
    var latError by remember { mutableStateOf<String?>(null) }
    var lonError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusBox(
            title = if (config.locationMode == CameraLocationMode.NONE && config.stripDeviceMetadata) {
                "Анонимный режим камеры"
            } else {
                CameraMetadataEngine.summarizeCameraPrivacy(config)
            },
            detail = buildString {
                append(CameraMetadataEngine.describeMetadataEffect(config))
                if (isIncognitoSession) {
                    append("\nИзменение действует только для текущей приватной сессии.")
                }
            },
            tone = if (isIncognitoSession) {
                SemanticTone.PRIVATE
            } else if (config.locationMode == CameraLocationMode.NONE || CameraMetadataEngine.resolveEffectiveLocation(config) != null) {
                SemanticTone.POSITIVE
            } else {
                SemanticTone.WARNING
            },
        )

        ActionTabRow(
            tabs = modeEntries.map { it.label },
            selectedIndex = selectedModeIndex,
            onSelect = { idx ->
                val chosenMode = modeEntries[idx]
                latError = null
                lonError = null
                onConfigChange(config.copy(locationMode = chosenMode))
            },
        )

        when (config.locationMode) {
            CameraLocationMode.NONE -> Unit

            CameraLocationMode.PRESET -> {
                val presets = CameraMetadataEngine.CAMERA_LOCATION_PRESETS
                val selectedPreset = CameraMetadataEngine.findPreset(config.presetId)
                val optionTitle = { p: app.mbrowser.engine.CameraLocationPreset -> "${p.name}, ${p.country}" }
                val subtitles = presets.associate {
                    optionTitle(it) to CameraMetadataEngine.formatCoordinates(it.latitude, it.longitude)
                }
                MBrowserSelectField(
                    label = "Место в метаданных",
                    options = presets.map(optionTitle),
                    selected = optionTitle(selectedPreset),
                    optionSubtitles = subtitles,
                    onSelect = { chosenLabel ->
                        val matched = presets.firstOrNull { optionTitle(it) == chosenLabel } ?: return@MBrowserSelectField
                        onConfigChange(config.copy(presetId = matched.id))
                    },
                )
            }

            CameraLocationMode.CUSTOM -> {
                MBrowserTextField(
                    label = "Название места (необязательно)",
                    value = placeLabelDraft,
                    onValueChange = { raw ->
                        placeLabelDraft = raw
                        onConfigChange(config.copy(customPlaceLabel = raw))
                    },
                    placeholder = "Например, Офис или Амстердам",
                )
                Text(
                    text = "Только для отображения в интерфейсе",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = "Широта (-90…90)",
                            value = latDraft,
                            onValueChange = { raw ->
                                latDraft = raw
                                latError = null
                                val parsedLat = CameraMetadataEngine.parseCoordinate(raw, -90.0, 90.0)
                                val parsedLon = CameraMetadataEngine.parseCoordinate(lonDraft, -180.0, 180.0)
                                if (parsedLat != null && parsedLon != null) {
                                    onConfigChange(
                                        config.copy(
                                            locationMode = CameraLocationMode.CUSTOM,
                                            customLatitude = parsedLat,
                                            customLongitude = parsedLon,
                                            customPlaceLabel = placeLabelDraft.trim(),
                                        )
                                    )
                                }
                            },
                            placeholder = "52.3676",
                            errorText = latError,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = "Долгота (-180…180)",
                            value = lonDraft,
                            onValueChange = { raw ->
                                lonDraft = raw
                                lonError = null
                                val parsedLat = CameraMetadataEngine.parseCoordinate(latDraft, -90.0, 90.0)
                                val parsedLon = CameraMetadataEngine.parseCoordinate(raw, -180.0, 180.0)
                                if (parsedLat != null && parsedLon != null) {
                                    onConfigChange(
                                        config.copy(
                                            locationMode = CameraLocationMode.CUSTOM,
                                            customLatitude = parsedLat,
                                            customLongitude = parsedLon,
                                            customPlaceLabel = placeLabelDraft.trim(),
                                        )
                                    )
                                }
                            },
                            placeholder = "4.9041",
                            errorText = lonError,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                    }
                }

                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserPrimaryButton(
                        label = "Применить координаты",
                        icon = MBrowserIcons.Check,
                        onClick = {
                            val parsedLat = CameraMetadataEngine.parseCoordinate(latDraft, -90.0, 90.0)
                            val parsedLon = CameraMetadataEngine.parseCoordinate(lonDraft, -180.0, 180.0)
                            latError = if (parsedLat == null) "От -90 до 90" else null
                            lonError = if (parsedLon == null) "От -180 до 180" else null
                            if (parsedLat != null && parsedLon != null) {
                                onConfigChange(
                                    config.copy(
                                        locationMode = CameraLocationMode.CUSTOM,
                                        customLatitude = parsedLat,
                                        customLongitude = parsedLon,
                                        customPlaceLabel = placeLabelDraft.trim(),
                                    )
                                )
                            }
                        },
                    )
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = c.divider)

        MBrowserToggleRow(
            title = "Скрывать данные устройства",
            subtitle = "Удалять модель, производителя, ПО и служебные теги из видео и фото",
            checked = config.stripDeviceMetadata,
            showBottomDivider = false,
            onCheckedChange = { strip ->
                onConfigChange(config.copy(stripDeviceMetadata = strip))
            },
        )
    }
}

@Composable
fun CameraPrivacyPickerSheet(
    config: CameraPrivacyConfig,
    isIncognitoSession: Boolean,
    onApply: (CameraPrivacyConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(config) { mutableStateOf(config) }

    MBrowserBottomSheet(
        title = "Место в метаданных камеры",
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = "Отмена",
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                MBrowserPrimaryButton(
                    label = "Готово",
                    modifier = Modifier.weight(1f),
                    onClick = { onApply(draft) },
                )
            }
        },
    ) {
        CameraPrivacyEditorContent(
            config = draft,
            onConfigChange = { draft = it },
            isIncognitoSession = isIncognitoSession,
        )
    }
}
