package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.engine.appStr
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import java.util.Locale

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1_048_576L
private const val KB_DIVISOR = 1024.0
private const val MB_DIVISOR = 1_048_576.0

internal fun formatAttachmentBytes(bytes: Long): String = when {
    bytes < BYTES_PER_KB -> appStr(R.string.ag_size_bytes, "%1\$d B", bytes.toInt())
    bytes < BYTES_PER_MB -> String.format(
        Locale.getDefault(),
        appStr(R.string.ag_size_kb, "%.1f KB"),
        bytes / KB_DIVISOR,
    )
    else -> String.format(
        Locale.getDefault(),
        appStr(R.string.ag_size_mb, "%.1f MB"),
        bytes / MB_DIVISOR,
    )
}

@Composable
internal fun AgentRunDetails(
    reasoning: String,
    tokens: Long?,
    tools: List<AgentToolEventDto>,
    isLive: Boolean = false,
    hasAnswerText: Boolean = true,
) {
    val c = MBrowserColors
    var expanded by remember { mutableStateOf(false) }
    var userToggled by remember { mutableStateOf(false) }
    LaunchedEffect(isLive, hasAnswerText, reasoning.isNotBlank()) {
        if (isLive && !userToggled) {
            expanded = reasoning.isNotBlank() && !hasAnswerText
        }
    }
    if (reasoning.isNotBlank() || tokens != null) {
        MBrowserControlledDisclosure(
            title = if (tokens == null) {
                stringResource(R.string.ag_thinking)
            } else {
                stringResource(R.string.ag_thinking_tokens, tokens.toInt())
            },
            expanded = expanded,
            onToggle = {
                userToggled = true
                expanded = !expanded
            },
        ) {
            Text(
                text = reasoning.ifBlank { stringResource(R.string.ag_provider_reported_tokens) },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
    }
    if (tools.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tools.forEach { tool ->
                val name = offlineAndCloudToolLabel(tool.name)
                val statusLabel = stringResource(
                    when (tool.state) {
                        "running" -> R.string.ag_tool_running
                        "declined" -> R.string.ag_tool_cancelled
                        "error" -> R.string.common_error
                        else -> R.string.common_done
                    },
                )
                val lineText = listOf(name, statusLabel, tool.text).filter(String::isNotBlank).joinToString(" · ")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surfaceQuiet)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tool.state) {
                        "running" -> CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = c.accent,
                        )
                        "error" -> Icon(
                            imageVector = MBrowserIcons.Warning,
                            contentDescription = null,
                            tint = c.error,
                            modifier = Modifier.size(15.dp),
                        )
                        "declined" -> Icon(
                            imageVector = MBrowserIcons.Warning,
                            contentDescription = null,
                            tint = c.warning,
                            modifier = Modifier.size(15.dp),
                        )
                        else -> Icon(
                            imageVector = MBrowserIcons.Check,
                            contentDescription = null,
                            tint = c.positive,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = lineText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (tool.state == "error") c.error else c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun offlineAndCloudToolLabel(wire: String): String = when (wire) {
    "generate_image" -> appStr(R.string.ag_tool_gen_image, "Generate image")
    "search_web" -> appStr(R.string.ag_tool_web_search, "Web search")
    "read_current_page" -> appStr(R.string.ag_tool_read_current, "Read current page")
    "read_public_page" -> appStr(R.string.ag_tool_read_external, "Read external page")
    "get_browser_settings" -> appStr(R.string.ag_tool_read_settings, "Read settings")
    "set_browser_setting" -> appStr(R.string.ag_tool_write_setting, "Change setting")
    "tabs" -> appStr(R.string.ag_tool_list_tabs, "List tabs")
    "new_tab" -> appStr(R.string.ag_tool_new_tab, "New tab")
    "select_tab" -> appStr(R.string.ag_tool_switch_tab, "Switch tab")
    "close_tab" -> appStr(R.string.ag_tool_close_tab, "Close tab")
    "back" -> appStr(R.string.ag_tool_go_back, "Back")
    "forward" -> appStr(R.string.ag_tool_go_forward, "Forward")
    "history" -> appStr(R.string.ag_tool_search_history, "Search history")
    "show_history" -> appStr(R.string.ag_tool_open_history, "Open history")
    "saved" -> appStr(R.string.ag_tool_search_saved, "Search saved items")
    "open_saved" -> appStr(R.string.ag_tool_open_saved, "Open saved copy")
    "find" -> appStr(R.string.ag_tool_find_in_page, "Find on page")
    "scroll_up" -> appStr(R.string.ag_tool_scroll_up, "Scroll up")
    "scroll_down" -> appStr(R.string.ag_tool_scroll_down, "Scroll down")
    "click_link" -> appStr(R.string.ag_tool_click_link, "Open link")
    "download_link" -> appStr(R.string.ag_tool_download_file, "Download file")
    "navigate" -> appStr(R.string.ag_tool_open_url, "Navigate to URL")
    "search" -> appStr(R.string.ag_tool_search_web, "Search web")
    "theme" -> appStr(R.string.ag_tool_set_theme, "Change theme")
    "summarize_document" -> appStr(R.string.ag_tool_read_doc, "Read document")
    "search_book" -> appStr(R.string.ag_tool_search_book, "Search in book")
    "bookmarks" -> appStr(R.string.ag_tool_bookmarks, "Bookmarks")
    "translate_page" -> appStr(R.string.ag_tool_translate_page, "Translate page")
    "reader_mode" -> appStr(R.string.ag_tool_reader_mode, "Reader mode")
    "toggle_proxy" -> appStr(R.string.ag_tool_toggle_proxy, "Switch proxy")
    else -> wire
}

@Composable
internal fun ChatAttachmentsBlock(
    attachments: List<AgentAttachment>,
    onOpenAttachment: (AgentAttachment) -> Unit,
) {
    val c = MBrowserColors
    val images = attachments.filter { it.isImage }
    val files = attachments.filterNot { it.isImage }
    if (images.size == 1) {
        val img = images.first()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AttachmentImage(
                img,
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 210.dp)
                    .clip(MBrowserTokens.ControlShape)
                    .clickable { onOpenAttachment(img) },
                768,
            )
            Text(
                text = "${img.filename} · ${formatAttachmentBytes(img.sizeBytes)}",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else if (images.size > 1) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            images.chunked(2).forEachIndexed { rowIdx, rowImgs ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowImgs.forEachIndexed { colIdx, img ->
                        val refIndex = rowIdx * 2 + colIdx + 1
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(112.dp)
                                .clip(MBrowserTokens.ControlShape)
                                .clickable { onOpenAttachment(img) },
                        ) {
                            AttachmentImage(img, Modifier.fillMaxSize(), 512)
                            Text(
                                text = "#$refIndex",
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .clip(MBrowserTokens.BadgeShape)
                                    .background(c.surface.copy(alpha = 0.88f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (rowImgs.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    files.forEach { file ->
        val extTag = file.filename.substringAfterLast('.', "").uppercase(Locale.ROOT).take(5)
        RuleListRow(
            title = file.filename,
            detail = listOfNotNull(
                extTag.takeIf { it.isNotBlank() },
                formatAttachmentBytes(file.sizeBytes),
            ).joinToString(" · "),
            leadingIcon = MBrowserIcons.File,
            showBottomDivider = false,
            onClick = { onOpenAttachment(file) },
        )
    }
}

@Composable
internal fun AttachmentImage(attachment: AgentAttachment, modifier: Modifier, size: Int) {
    val c = MBrowserColors
    val bitmap by produceState<Bitmap?>(null, attachment, size) {
        value = loadSampledBitmap(size, path = attachment.localPath, bytes = attachment.memoryBytes)
    }
    val image = bitmap
    if (image == null) {
        Box(modifier.background(c.surfaceQuiet), contentAlignment = Alignment.Center) {
            Icon(MBrowserIcons.Image, attachment.filename, tint = c.inkSecondary)
        }
    } else {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = attachment.filename,
            modifier = modifier.background(c.surfaceQuiet),
            contentScale = ContentScale.Fit,
        )
    }
}
