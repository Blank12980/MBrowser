package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle

@Composable
internal fun AddressSuggestionsSection(
    suggestions: List<String>,
    engineName: String,
    onSelectSuggestion: (String) -> Unit,
) {
    if (suggestions.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MBrowserTestTags.SEARCH_SUGGESTIONS_LIST),
    ) {
        SubheadTitle(stringResource(R.string.addr_suggestions_header, engineName))
        MBrowserRuleList {
            suggestions.forEachIndexed { idx, suggestion ->
                RuleListRow(
                    title = suggestion,
                    leadingIcon = MBrowserIcons.Search,
                    showBottomDivider = idx < suggestions.lastIndex,
                    onClick = { onSelectSuggestion(suggestion) },
                )
            }
        }
    }
}
