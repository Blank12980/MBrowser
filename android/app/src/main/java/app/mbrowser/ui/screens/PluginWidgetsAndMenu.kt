package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.PluginUiMenuItem
import app.mbrowser.data.PluginUiWidgetCard
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle

internal fun localizedPluginText(en: String, ru: String): String =
    if (AppLocaleManager.effectiveLanguageCode().equals("ru", ignoreCase = true) && ru.isNotBlank()) ru else en

@Composable
fun PluginMenuContributionsSection(
    items: List<PluginUiMenuItem>,
    onAction: (pluginId: String, actionId: String) -> Unit,
) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SubheadTitle(stringResource(R.string.screen_plugins))
        MBrowserRuleList {
            items.forEachIndexed { idx, item ->
                RuleListRow(
                    title = item.localizedLabel(),
                    detail = item.localizedSubtitle().ifBlank { null },
                    leadingIcon = MBrowserIcons.Settings,
                    trailing = if (item.badge.isNotBlank()) {
                        { StatusTag(text = item.badge, tone = SemanticTone.NEUTRAL) }
                    } else null,
                    showBottomDivider = idx < items.lastIndex,
                    onClick = { onAction(item.pluginId, item.actionId) },
                )
            }
        }
    }
}

@Composable
fun PluginStartPageWidgetsSection(
    widgets: List<PluginUiWidgetCard>,
    onAction: (pluginId: String, actionId: String) -> Unit,
) {
    if (widgets.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        widgets.forEach { widget ->
            HairlineCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = widget.localizedTitle(),
                            style = MaterialTheme.typography.titleSmall,
                            color = MBrowserColors.ink,
                            modifier = Modifier.weight(1f),
                        )
                        if (widget.badge.isNotBlank()) {
                            StatusTag(text = widget.badge, tone = SemanticTone.NEUTRAL)
                        }
                    }
                    if (widget.localizedBody().isNotBlank()) {
                        Text(
                            text = widget.localizedBody(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MBrowserColors.inkSecondary,
                        )
                    }
                    if (widget.actionId.isNotBlank() && widget.localizedActionLabel().isNotBlank()) {
                        MBrowserSecondaryButton(
                            label = widget.localizedActionLabel(),
                            onClick = { onAction(widget.pluginId, widget.actionId) },
                        )
                    }
                }
            }
        }
    }
}
