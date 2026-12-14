@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import app.mbrowser.R
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun ProfilesSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    var showNewProfile by remember { mutableStateOf(false) }
    var showAvatarSheet by remember { mutableStateOf(false) }
    var deletingProfile by remember { mutableStateOf<BrowserProfile?>(null) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { it?.let(viewModel.profiles::setProfileAvatarFromUri) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.PROFILES_SUBSCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = stringResource(R.string.screen_profiles),
                    lead = stringResource(R.string.profiles_lead),
                )
            }
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.profiles, key = { it.id }) { prof ->
                val isActive = prof.id == state.activeProfileId
                val bitmap by produceState<Bitmap?>(null, prof.avatarPath) {
                    value = loadSampledBitmap(144, path = prof.avatarPath)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                    val image = bitmap
                    if (image == null) {
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(c.accentQuiet),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(prof.initials, style = MaterialTheme.typography.labelLarge, color = c.ink)
                        }
                    } else {
                        Image(
                            bitmap = image.asImageBitmap(),
                            contentDescription = stringResource(R.string.profile_avatar_desc, prof.name),
                            modifier = Modifier.size(40.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        RuleListRow(
                            title = prof.name,
                            detail = if (isActive) stringResource(R.string.profiles_active_label) else prof.homepageUrl,
                            active = isActive,
                            showChevron = !isActive,
                            onClick = if (isActive) null else ({ viewModel.profiles.switchProfile(prof.id) }),
                        )
                    }
                    if (state.profiles.size > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Trash,
                            contentDescription = stringResource(R.string.profiles_delete_named_desc, prof.name),
                            onClick = { deletingProfile = prof },
                        )
                    }
                }
            }
            item {
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.profiles_new_action),
                        icon = MBrowserIcons.Plus,
                        onClick = { showNewProfile = true },
                    )
                    MBrowserSecondaryButton(stringResource(R.string.profiles_edit_avatar), onClick = { showAvatarSheet = true })
                }
            }
        }
    }

    if (showAvatarSheet) {
        val presets = listOf(
            Color(0xFF155B5D) to Color(0xFFFFFFFF),
            Color(0xFF365F3D) to Color(0xFFF7F6F1),
            Color(0xFF54436E) to Color(0xFFF3F2E9),
            Color(0xFF825313) to Color(0xFFFDFCF8),
            Color(0xFF20251F) to Color(0xFFA2DDD4),
            Color(0xFF922E2C) to Color(0xFFFDFCF8),
        )
        MBrowserBottomSheet(title = stringResource(R.string.profiles_avatar_title), onDismiss = { showAvatarSheet = false }) {
            Text(stringResource(R.string.profiles_monograms), style = MaterialTheme.typography.labelLarge, color = c.ink)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                presets.forEachIndexed { idx, (bg, fg) ->
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(bg)
                            .border(1.dp, c.controlOutline, CircleShape)
                            .clickable {
                                showAvatarSheet = false
                                viewModel.profiles.setProfilePresetAvatar(idx)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(state.activeProfile.initials, style = MaterialTheme.typography.titleMedium, color = fg)
                    }
                }
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.profiles_pick_from_device),
                    onClick = {
                        showAvatarSheet = false
                        avatarPicker.launch(arrayOf("image/*"))
                    },
                )
                if (!state.activeTab.incognito) {
                    MBrowserTextButton(
                        label = stringResource(R.string.profiles_create_with_ai),
                        onClick = {
                            showAvatarSheet = false
                            viewModel.agent.openAvatarAgent()
                        },
                    )
                }
                if (!state.activeProfile.avatarPath.isNullOrBlank()) {
                    MBrowserTextButton(
                        label = stringResource(R.string.common_reset),
                        onClick = {
                            showAvatarSheet = false
                            viewModel.profiles.clearProfileAvatar()
                        },
                    )
                }
            }
        }
    }

    if (showNewProfile) {
        var name by remember { mutableStateOf("") }
        MBrowserBottomSheet(title = stringResource(R.string.profiles_new_action), onDismiss = { showNewProfile = false }) {
            MBrowserTextField(
                label = stringResource(R.string.profiles_name_label),
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(R.string.profiles_name_hint),
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.profiles_create_btn),
                    enabled = name.isNotBlank(),
                    onClick = {
                        viewModel.profiles.createProfile(name, "https://www.google.com", ThemePreference.SYSTEM)
                        showNewProfile = false
                    },
                )
            }
        }
    }

    deletingProfile?.let { targetProf ->
        MBrowserBottomSheet(title = stringResource(R.string.profiles_delete_title), onDismiss = { deletingProfile = null }) {
            StatusBox(
                title = targetProf.name,
                detail = stringResource(R.string.profiles_delete_detail),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.profiles_delete_confirm),
                    onClick = {
                        viewModel.profiles.deleteProfile(targetProf.id)
                        deletingProfile = null
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { deletingProfile = null })
            }
        }
    }
}

@Composable
fun TranslationSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) = TranslationSettingsScreen(state = state, viewModel = viewModel, onBack = onBack)

@Composable
fun ProfilesCustomizationScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit = { viewModel.chrome.navigateBack() },
) = SettingsHubScreen(state = state, viewModel = viewModel, onBack = onBack)
