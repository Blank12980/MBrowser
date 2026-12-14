package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AppLanguage
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.RuleListRow

@Composable
internal fun appLanguageLabel(lang: AppLanguage): String = when (lang) {
    AppLanguage.SYSTEM -> stringResource(R.string.app_language_system)
    AppLanguage.ENGLISH -> stringResource(R.string.app_language_english)
    AppLanguage.RUSSIAN -> stringResource(R.string.app_language_russian)
}

@Composable
internal fun appLanguageSubtitle(lang: AppLanguage): String? = when (lang) {
    AppLanguage.SYSTEM -> stringResource(R.string.app_language_system_detail)
    AppLanguage.ENGLISH, AppLanguage.RUSSIAN -> null
}

@Composable
internal fun SettingsLanguageRow() {
    val context = LocalContext.current
    val current by AppLocaleManager.language.collectAsState()
    var showPicker by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth().testTag(MBrowserTestTags.SETTINGS_LANGUAGE_ROW)) {
        RuleListRow(
            title = stringResource(R.string.app_language_title),
            detail = appLanguageLabel(current),
            leadingIcon = MBrowserIcons.Lang,
            onClick = { showPicker = true },
        )
    }

    if (showPicker) {
        LanguagePickerSheet(
            selected = current,
            onSelect = { AppLocaleManager.setLanguage(context, it) },
            onDismiss = { showPicker = false },
        )
    }
}

@Composable
internal fun AppearanceLanguageSelector() {
    val context = LocalContext.current
    val current by AppLocaleManager.language.collectAsState()
    val systemLabel = stringResource(R.string.app_language_system)
    val systemDetail = stringResource(R.string.app_language_system_detail)
    val enLabel = stringResource(R.string.app_language_english)
    val ruLabel = stringResource(R.string.app_language_russian)

    MBrowserSelectField(
        label = stringResource(R.string.app_language_title),
        options = AppLanguage.entries,
        selected = current,
        optionLabel = { lang ->
            when (lang) {
                AppLanguage.SYSTEM -> systemLabel
                AppLanguage.ENGLISH -> enLabel
                AppLanguage.RUSSIAN -> ruLabel
            }
        },
        optionSubtitle = { lang ->
            if (lang == AppLanguage.SYSTEM) systemDetail else null
        },
        onSelect = { lang -> AppLocaleManager.setLanguage(context, lang) },
    )
}

@Composable
internal fun LanguagePickerSheet(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val options = AppLanguage.entries
    MBrowserBottomSheet(
        title = stringResource(R.string.app_language_title),
        onDismiss = onDismiss,
    ) {
        MBrowserRuleList(modifier = Modifier.testTag(MBrowserTestTags.LANGUAGE_PICKER_SHEET)) {
            options.forEachIndexed { idx, opt ->
                val active = opt == selected
                RuleListRow(
                    title = appLanguageLabel(opt),
                    detail = appLanguageSubtitle(opt),
                    active = active,
                    showBottomDivider = idx < options.lastIndex,
                    showChevron = false,
                    onClick = {
                        onSelect(opt)
                        onDismiss()
                    },
                    trailing = if (active) {
                        {
                            Icon(
                                imageVector = MBrowserIcons.Check,
                                contentDescription = null,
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
