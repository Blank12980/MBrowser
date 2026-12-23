package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.HtmlDocumentAnalysis
import app.mbrowser.engine.HtmlHeadingItem
import app.mbrowser.engine.HtmlLinkItem
import app.mbrowser.engine.HtmlLinkKind
import app.mbrowser.engine.HtmlViewerTheme
import app.mbrowser.engine.HtmlViewportMode
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox

private const val TAB_OUTLINE = 0
private const val TAB_INFO = 1
private const val TAB_LINKS = 2
private const val ZOOM_STEP = 15
private const val DEFAULT_ZOOM = 100
private const val BYTES_PER_KB = 1024.0

@Composable
internal fun HtmlInspectorSheet(
    analysis: HtmlDocumentAnalysis,
    allowJavaScript: Boolean,
    onJumpToHeading: (HtmlHeadingItem) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(if (analysis.headings.isNotEmpty()) TAB_OUTLINE else TAB_INFO) }

    MBrowserBottomSheet(
        title = stringResource(R.string.html_inspector),
        onDismiss = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InspectorTabChip(
                label = stringResource(R.string.html_tab_outline, analysis.headings.size),
                active = selectedTab == TAB_OUTLINE,
                onClick = { selectedTab = TAB_OUTLINE },
                modifier = Modifier.weight(1f),
            )
            InspectorTabChip(
                label = stringResource(R.string.html_tab_info),
                active = selectedTab == TAB_INFO,
                onClick = { selectedTab = TAB_INFO },
                modifier = Modifier.weight(1f),
            )
            InspectorTabChip(
                label = stringResource(R.string.html_tab_links, analysis.links.size),
                active = selectedTab == TAB_LINKS,
                onClick = { selectedTab = TAB_LINKS },
                modifier = Modifier.weight(1f),
            )
        }

        when (selectedTab) {
            TAB_OUTLINE -> HtmlOutlineTab(analysis.headings, onJumpToHeading)
            TAB_INFO -> HtmlInfoTab(analysis, allowJavaScript)
            TAB_LINKS -> HtmlLinksTab(analysis.links, onOpenExternalUrl, onCopyUrl)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun InspectorTabChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val bg = if (active) c.accentQuiet else c.surfaceQuiet
    val border = if (active) c.accent else c.divider
    val fg = if (active) c.accent else c.inkSecondary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HtmlOutlineTab(
    headings: List<HtmlHeadingItem>,
    onJumpToHeading: (HtmlHeadingItem) -> Unit,
) {
    val c = MBrowserColors
    if (headings.isEmpty()) {
        StatusBox(
            title = stringResource(R.string.html_no_headings),
            detail = stringResource(R.string.html_no_headings_hint),
            tone = SemanticTone.NEUTRAL,
        )
        return
    }
    MBrowserRuleList {
        headings.forEachIndexed { idx, heading ->
            val indentDp = ((heading.level - 1).coerceIn(0, 4) * 12).dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onJumpToHeading(heading) }
                    .padding(start = 12.dp + indentDp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "H${heading.level}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.accent,
                    modifier = Modifier.width(26.dp),
                )
                Text(
                    text = heading.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (idx < headings.lastIndex) {
                androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = c.divider)
            }
        }
    }
}

@Composable
private fun HtmlInfoTab(
    analysis: HtmlDocumentAnalysis,
    allowJavaScript: Boolean,
) {
    val sizeKb = String.format(LocalLocale.current.platformLocale, "%.1f KB", analysis.byteSize / BYTES_PER_KB)
    val sandboxTitle = if (allowJavaScript) {
        stringResource(R.string.html_sandbox_js_on)
    } else {
        stringResource(R.string.html_sandbox_strict)
    }
    val sandboxDetail = if (allowJavaScript) {
        stringResource(R.string.html_sandbox_js_on_detail)
    } else {
        stringResource(R.string.html_sandbox_strict_detail)
    }

    StatusBox(
        title = sandboxTitle,
        detail = sandboxDetail,
        tone = if (allowJavaScript) SemanticTone.WARNING else SemanticTone.POSITIVE,
    )
    Spacer(Modifier.height(10.dp))
    MBrowserRuleList {
        if (analysis.title.isNotBlank()) {
            RuleListRow(
                title = stringResource(R.string.html_meta_title),
                detail = analysis.title,
                showChevron = false,
            )
        }
        if (analysis.description.isNotBlank()) {
            RuleListRow(
                title = stringResource(R.string.html_meta_description),
                detail = analysis.description,
                showChevron = false,
            )
        }
        RuleListRow(
            title = stringResource(R.string.html_meta_reading),
            detail = stringResource(R.string.html_meta_reading_val, analysis.wordCount, analysis.readingMinutes, sizeKb),
            showChevron = false,
        )
        RuleListRow(
            title = stringResource(R.string.html_meta_encoding),
            detail = listOfNotNull(
                analysis.charset.takeIf { it.isNotBlank() },
                analysis.language.takeIf { it.isNotBlank() }?.let { "lang=$it" },
            ).joinToString(" · "),
            showChevron = false,
        )
        RuleListRow(
            title = stringResource(R.string.html_meta_elements),
            detail = stringResource(
                R.string.html_meta_elements_val,
                analysis.scriptCount,
                analysis.styleCount,
                analysis.imageCount,
                analysis.tableCount,
                analysis.links.size,
            ),
            showChevron = false,
            showBottomDivider = false,
        )
    }
}

@Composable
private fun HtmlLinksTab(
    links: List<HtmlLinkItem>,
    onOpenExternalUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    if (links.isEmpty()) {
        StatusBox(
            title = stringResource(R.string.html_no_links),
            tone = SemanticTone.NEUTRAL,
        )
        return
    }
    MBrowserRuleList {
        links.forEachIndexed { idx, link ->
            val isExternal = link.kind == HtmlLinkKind.EXTERNAL
            val isUnsafe = link.kind == HtmlLinkKind.UNSAFE
            RuleListRow(
                title = link.label,
                detail = if (isUnsafe) "${link.href} (${stringResource(R.string.html_link_unsafe_tag)})" else link.href,
                leadingIcon = when (link.kind) {
                    HtmlLinkKind.EXTERNAL -> MBrowserIcons.Globe
                    HtmlLinkKind.UNSAFE -> MBrowserIcons.Warning
                    else -> MBrowserIcons.Site
                },
                onClick = {
                    if (isExternal) onOpenExternalUrl(link.href) else onCopyUrl(link.href)
                },
                onLongClick = { onCopyUrl(link.href) },
                showChevron = isExternal,
                showBottomDivider = idx < links.lastIndex,
            )
        }
    }
}

@Composable
internal fun HtmlDisplaySettingsSheet(
    theme: HtmlViewerTheme,
    viewportMode: HtmlViewportMode,
    allowJavaScript: Boolean,
    zoomPercent: Int,
    onSelectTheme: (HtmlViewerTheme) -> Unit,
    onSelectViewport: (HtmlViewportMode) -> Unit,
    onToggleJavaScript: (Boolean) -> Unit,
    onChangeZoom: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = stringResource(R.string.html_display_settings),
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.html_theme_label),
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HtmlViewerTheme.entries.forEach { option ->
                val active = option == theme
                InspectorTabChip(
                    label = htmlThemeShortLabel(option),
                    active = active,
                    onClick = { onSelectTheme(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        MBrowserRuleList {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.html_zoom_label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.ink,
                    )
                    Text(
                        text = "$zoomPercent%",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.ZoomOut,
                        contentDescription = stringResource(R.string.html_zoom_out),
                        onClick = { onChangeZoom(zoomPercent - ZOOM_STEP) },
                    )
                    InspectorTabChip(
                        label = "$DEFAULT_ZOOM%",
                        active = zoomPercent == DEFAULT_ZOOM,
                        onClick = { onChangeZoom(DEFAULT_ZOOM) },
                    )
                    MBrowserIconButton(
                        icon = MBrowserIcons.ZoomIn,
                        contentDescription = stringResource(R.string.html_zoom_in),
                        onClick = { onChangeZoom(zoomPercent + ZOOM_STEP) },
                    )
                }
            }
            androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = c.divider)

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.html_desktop_layout_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.ink,
                    )
                    Text(
                        text = stringResource(R.string.html_desktop_layout_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
                Switch(
                    checked = viewportMode == HtmlViewportMode.DESKTOP,
                    onCheckedChange = { desktop ->
                        onSelectViewport(if (desktop) HtmlViewportMode.DESKTOP else HtmlViewportMode.MOBILE)
                    },
                )
            }
            androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = c.divider)

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        MBrowserIcons.Shield,
                        contentDescription = null,
                        tint = if (allowJavaScript) c.warning else c.positive,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.html_enable_js_title),
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.ink,
                        )
                        Text(
                            text = stringResource(R.string.html_enable_js_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    }
                }
                Switch(
                    checked = allowJavaScript,
                    onCheckedChange = onToggleJavaScript,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
