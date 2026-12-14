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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.engine.appStr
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
                stringResource(R.string.cam_anon_mode)
            } else {
                CameraMetadataEngine.summarizeCameraPrivacy(config)
            },
            detail = buildString {
                append(CameraMetadataEngine.describeMetadataEffect(config))
                if (isIncognitoSession) {
                    append(stringResource(R.string.cam_session_note))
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
                MBrowserSelectField(
                    label = stringResource(R.string.cam_metadata_location),
                    options = presets,
                    selected = selectedPreset,
                    optionLabel = { "${it.name}, ${it.country}" },
                    optionSubtitle = { CameraMetadataEngine.formatCoordinates(it.latitude, it.longitude) },
                    onSelect = { matched ->
                        onConfigChange(config.copy(presetId = matched.id))
                    },
                )
            }

            CameraLocationMode.CUSTOM -> {
                MBrowserTextField(
                    label = stringResource(R.string.cam_place_name_opt),
                    value = placeLabelDraft,
                    onValueChange = { raw ->
                        placeLabelDraft = raw
                        onConfigChange(config.copy(customPlaceLabel = raw))
                    },
                    placeholder = stringResource(R.string.cam_place_hint),
                )
                Text(
                    text = stringResource(R.string.cam_ui_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = stringResource(R.string.cam_lat_label),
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
                            label = stringResource(R.string.cam_lon_label),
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
                        label = stringResource(R.string.cam_apply_coords),
                        icon = MBrowserIcons.Check,
                        onClick = {
                            val parsedLat = CameraMetadataEngine.parseCoordinate(latDraft, -90.0, 90.0)
                            val parsedLon = CameraMetadataEngine.parseCoordinate(lonDraft, -180.0, 180.0)
                            latError = if (parsedLat == null) appStr(R.string.cam_lat_err, "From -90 to 90") else null
                            lonError = if (parsedLon == null) appStr(R.string.cam_lon_err, "From -180 to 180") else null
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
            title = stringResource(R.string.cam_strip_meta_title),
            subtitle = stringResource(R.string.cam_strip_meta_sub),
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
        title = stringResource(R.string.cam_meta_sheet_title),
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_done),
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
