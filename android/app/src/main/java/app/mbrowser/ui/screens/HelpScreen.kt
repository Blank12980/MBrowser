package app.mbrowser.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SectionIntroHeader

private enum class HelpCategory(@StringRes val labelRes: Int) {
    TABS(R.string.screen_tabs),
    OFFLINE(R.string.lib_tab_offline),
    PRIVACY(R.string.screen_privacy),
    AI(R.string.help_cat_ai),
    DATA(R.string.help_cat_data),
    UPDATES(R.string.updates_category),
    TRANSFER(R.string.screen_backup),
}

private data class FaqEntry(
    val category: HelpCategory,
    @StringRes val questionRes: Int,
    @StringRes val answerRes: Int,
)

private val faqEntries = listOf(
    FaqEntry(HelpCategory.TABS, R.string.help_q_private_tab, R.string.help_a_private_tab),
    FaqEntry(HelpCategory.TABS, R.string.help_q_reopen_tab, R.string.help_a_reopen_tab),
    FaqEntry(HelpCategory.TABS, R.string.help_q_group_tab, R.string.help_a_group_tab),
    FaqEntry(HelpCategory.TABS, R.string.help_q_search_engine, R.string.help_a_search_engine),
    FaqEntry(HelpCategory.OFFLINE, R.string.help_q_save_offline, R.string.help_a_save_offline),
    FaqEntry(HelpCategory.OFFLINE, R.string.help_q_find_offline, R.string.help_a_find_offline),
    FaqEntry(HelpCategory.OFFLINE, R.string.help_q_offline_missing, R.string.help_a_offline_missing),
    FaqEntry(HelpCategory.PRIVACY, R.string.help_q_site_proxy, R.string.help_a_site_proxy),
    FaqEntry(HelpCategory.PRIVACY, R.string.help_q_test_proxy, R.string.help_a_test_proxy),
    FaqEntry(HelpCategory.PRIVACY, R.string.help_q_reset_perm, R.string.help_a_reset_perm),
    FaqEntry(HelpCategory.AI, R.string.help_q_tr_data, R.string.help_a_tr_data),
    FaqEntry(HelpCategory.AI, R.string.help_q_remove_quote, R.string.help_a_remove_quote),
    FaqEntry(HelpCategory.AI, R.string.help_q_show_orig, R.string.help_a_show_orig),
    FaqEntry(HelpCategory.DATA, R.string.help_q_storage_mem, R.string.help_a_storage_mem),
    FaqEntry(HelpCategory.DATA, R.string.help_q_free_ram, R.string.help_a_free_ram),
    FaqEntry(HelpCategory.DATA, R.string.help_q_clear_cache, R.string.help_a_clear_cache),
    FaqEntry(HelpCategory.AI, R.string.help_q_tokens, R.string.help_a_tokens),
    FaqEntry(HelpCategory.UPDATES, R.string.help_q_updates, R.string.help_a_updates),
    FaqEntry(HelpCategory.TRANSFER, R.string.help_q_backup, R.string.help_a_backup),
)

@Composable
fun HelpScreen(onBack: () -> Unit) {
    val c = MBrowserColors
    var query by remember { mutableStateOf("") }
    var selectedCategoryIdx by remember { mutableIntStateOf(0) }
    var expandedIdx by remember { mutableStateOf<Int?>(0) }

    val categories: List<HelpCategory?> = listOf(null) + faqEntries.map { it.category }.distinct()
    val categoryLabels = categories.map { cat ->
        if (cat == null) stringResource(R.string.common_all) else stringResource(cat.labelRes)
    }
    val selectedCategory = categories.getOrNull(selectedCategoryIdx)
    val resolvedEntries = faqEntries.map { Triple(it, stringResource(it.questionRes), stringResource(it.answerRes)) }
    val q = query.trim().lowercase()
    val filtered = resolvedEntries.filter { (entry, question, answer) ->
        val catOk = selectedCategory == null || entry.category == selectedCategory
        val qOk = q.isEmpty() || question.lowercase().contains(q) || answer.lowercase().contains(q)
        catOk && qOk
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_help_faq)) }
            item {
                MBrowserTextField(
                    label = stringResource(R.string.help_search_label),
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.help_search_hint),
                )
            }
            item {
                ActionTabRow(
                    tabs = categoryLabels,
                    selectedIndex = selectedCategoryIdx,
                    onSelect = { selectedCategoryIdx = it; expandedIdx = null },
                )
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = MBrowserIcons.Help,
                        title = stringResource(R.string.bm_no_matches),
                        detail = stringResource(R.string.help_no_matches_sub),
                        actionLabel = stringResource(R.string.help_reset_filter),
                        onAction = { query = ""; selectedCategoryIdx = 0 },
                    )
                }
            } else {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                itemsIndexed(filtered) { idx, (_, question, answer) ->
                    MBrowserControlledDisclosure(
                        title = question,
                        expanded = expandedIdx == idx,
                        onToggle = { expandedIdx = if (expandedIdx == idx) null else idx },
                    ) {
                        Text(
                            text = answer,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}
