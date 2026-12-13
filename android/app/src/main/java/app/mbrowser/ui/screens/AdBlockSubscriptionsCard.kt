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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    SubheadTitle("Движки фильтрации")
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(
        title = "AdGuard",
        subtitle = "Реклама, трекинг, раздражители и RUAdList",
        checked = cfg.adGuardEnabled,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(adGuardEnabled = v) } },
    )
    MBrowserToggleRow(
        title = "uBlock Origin",
        subtitle = "Фильтры, скрипты (+js) и приватность",
        checked = cfg.uBlockEnabled,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(uBlockEnabled = v) } },
    )
    MBrowserToggleRow(
        title = "Удалять метки из ссылок",
        checked = cfg.stripTrackingParams,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(stripTrackingParams = v) } },
    )

    SubheadTitle("Подписки фильтров")
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    AdBlockSubscriptionCatalog.all.forEach { spec ->
        val count = cfg.subscriptionRuleCounts[spec.id.key] ?: spec.bundledRules.size
        val updatedAt = cfg.subscriptionUpdatedAtMs[spec.id.key] ?: 0L
        val dateText = if (updatedAt > 0L) {
            " · обн. ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(updatedAt))}"
        } else " · встроенный"
        MBrowserToggleRow(
            title = spec.title,
            subtitle = "${spec.description} · $count правил$dateText",
            checked = spec.id.isEnabled(cfg),
            onCheckedChange = { enabled ->
                viewModel.privacy.updateAdBlock { withListToggle(spec.id, enabled) }
            },
        )
    }
    MBrowserToggleRow(
        title = "Автообновление подписок",
        subtitle = "Фоновое обновление раз в сутки через прокси",
        checked = cfg.autoUpdateSubscriptions,
        onCheckedChange = { v -> viewModel.privacy.updateAdBlock { copy(autoUpdateSubscriptions = v) } },
    )
    MBrowserActionsRow {
        MBrowserSecondaryButton(
            label = if (updating) "Обновление списков..." else "Обновить списки сейчас",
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
            text = "Последнее обновление: $tsLabel",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        Spacer(Modifier.height(6.dp))
    }

    SubheadTitle("Биометрическая защита")
    HorizontalDivider(thickness = 1.dp, color = c.divider)
    MBrowserToggleRow(
        title = "Блокировка паролей",
        subtitle = "Запрашивать биометрию или PIN перед открытием паролей",
        checked = state.customization.biometricLockPasswords,
        onCheckedChange = viewModel.integrations::setBiometricLockPasswords,
    )
    MBrowserToggleRow(
        title = "Блокировка вкладок Инкогнито",
        subtitle = "Запрашивать проверку при входе в приватные вкладки после фона",
        checked = state.customization.biometricLockIncognito,
        onCheckedChange = viewModel.integrations::setBiometricLockIncognito,
    )

    SubheadTitle("Пользовательское правило")
    MBrowserTextField(
        label = "Правило фильтра",
        value = newCustomRule,
        onValueChange = onNewRuleChange,
        placeholder = "||tracker.example^\$script или @@||good.example^",
    )
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = "Добавить",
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
