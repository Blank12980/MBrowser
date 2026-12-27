@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.engine.AdBlockListId
import app.mbrowser.engine.AdBlockSubscriptionCatalog
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.findActivity
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.DateFormat
import java.util.Date

@Composable
internal fun PrivacyAdBlockSettingsCard(
    state: MBrowserUiState,
    newCustomRule: String,
    onNewRuleChange: (String) -> Unit,
    onClearRuleDraft: () -> Unit,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val updating by viewModel.integrations.adBlockUpdating.collectAsStateWithLifecycle()
    val cfg = state.adBlockConfig
    SubheadTitle(stringResource(R.string.adblock_engines_title))
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(
        title = "AdGuard",
        subtitle = stringResource(R.string.adblock_engines_adguard_sub),
        checked = cfg.adGuardEnabled,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(adGuardEnabled = v) } },
    )
    MBrowserToggleRow(
        title = "uBlock Origin",
        subtitle = stringResource(R.string.adblock_engines_ublock_sub),
        checked = cfg.uBlockEnabled,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(uBlockEnabled = v) } },
    )
    MBrowserToggleRow(
        title = stringResource(R.string.adblock_strip_tracking),
        checked = cfg.stripTrackingParams,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(stripTrackingParams = v) } },
    )

    SubheadTitle(stringResource(R.string.adblock_subscriptions_title))
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    AdBlockSubscriptionCatalog.all.forEach { spec ->
        val count = cfg.subscriptionRuleCounts[spec.id.key] ?: spec.bundledRules.size
        val updatedAt = cfg.subscriptionUpdatedAtMs[spec.id.key] ?: 0L
        val dateText = if (updatedAt > 0L) {
            stringResource(
                R.string.adblock_sub_updated_suffix,
                DateFormat.getDateInstance(DateFormat.SHORT).format(Date(updatedAt)),
            )
        } else stringResource(R.string.adblock_sub_builtin_suffix)
        val ruleCountText = pluralStringResource(R.plurals.adblock_sub_rule_count, count, count)
        MBrowserToggleRow(
            title = spec.title,
            subtitle = stringResource(R.string.adblock_sub_detail, spec.description, ruleCountText, dateText),
            checked = spec.id.isEnabled(cfg),
            onCheckedChange = { enabled ->
                viewModel.privacy.updateAdBlock { withListToggle(spec.id, enabled) }
            },
        )
    }
    MBrowserToggleRow(
        title = stringResource(R.string.adblock_auto_update_title),
        subtitle = stringResource(R.string.adblock_auto_update_sub),
        checked = cfg.autoUpdateSubscriptions,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(autoUpdateSubscriptions = v) } },
    )
    MBrowserActionsRow {
        MBrowserSecondaryButton(
            label = if (updating) {
                stringResource(R.string.adblock_updating_lists)
            } else {
                stringResource(R.string.adblock_update_now)
            },
            icon = MBrowserIcons.Refresh,
            enabled = !updating,
            onClick = { viewModel.integrations.refreshAdBlockSubscriptions(force = true) },
            modifier = Modifier.testTag(MBrowserTestTags.ADBLOCK_UPDATE_LISTS_BUTTON),
        )
    }
    if (cfg.lastSubscriptionsUpdateMs > 0L) {
        val tsLabel = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(cfg.lastSubscriptionsUpdateMs))
        Text(
            text = stringResource(R.string.adblock_last_updated, tsLabel),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        Spacer(Modifier.height(6.dp))
    }

    val activity = LocalContext.current.findActivity()
    SubheadTitle(stringResource(R.string.privacy_biometric_title))
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(
        title = stringResource(R.string.privacy_lock_passwords),
        subtitle = stringResource(R.string.privacy_lock_passwords_sub),
        checked = state.customization.biometricLockPasswords,
        onCheckedChange = { enabled -> viewModel.integrations.setBiometricLockPasswords(enabled, activity) },
    )
    MBrowserToggleRow(
        title = stringResource(R.string.privacy_lock_incognito),
        subtitle = stringResource(R.string.privacy_lock_incognito_sub),
        checked = state.customization.biometricLockIncognito,
        onCheckedChange = { enabled -> viewModel.integrations.setBiometricLockIncognito(enabled, activity) },
    )

    SubheadTitle(stringResource(R.string.adblock_custom_rule_title))
    MBrowserTextField(
        label = stringResource(R.string.adblock_custom_rule_label),
        value = newCustomRule,
        onValueChange = onNewRuleChange,
        placeholder = stringResource(R.string.adblock_custom_rule_hint),
    )
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = stringResource(R.string.common_add),
            enabled = newCustomRule.isNotBlank(),
            onClick = {
                viewModel.privacy.addCustomAdBlockRule(newCustomRule)
                onClearRuleDraft()
            },
        )
    }
}

private fun AdBlockConfig.withListToggle(id: AdBlockListId, enabled: Boolean): AdBlockConfig = when (id) {
    AdBlockListId.ADGUARD_BASE -> copy(adGuardBase = enabled)
    AdBlockListId.ADGUARD_TRACKING -> copy(adGuardTracking = enabled)
    AdBlockListId.ADGUARD_ANNOYANCES -> copy(adGuardAnnoyances = enabled)
    AdBlockListId.UBLOCK_FILTERS -> copy(uBlockFilters = enabled)
    AdBlockListId.UBLOCK_PRIVACY -> copy(uBlockPrivacy = enabled)
    AdBlockListId.EASYLIST_RU -> copy(easyListRu = enabled)
}
