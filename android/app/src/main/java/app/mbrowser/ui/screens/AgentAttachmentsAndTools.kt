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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AgentAttachment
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
    bytes < BYTES_PER_KB -> "$bytes Б"
    bytes < BYTES_PER_MB -> String.format(Locale.forLanguageTag("ru"), "%.1f КБ", bytes / KB_DIVISOR)
    else -> String.format(Locale.forLanguageTag("ru"), "%.1f МБ", bytes / MB_DIVISOR)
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
            title = if (tokens == null) "Рассуждение модели" else "Рассуждение модели · $tokens токенов",
            expanded = expanded,
            onToggle = {
                userToggled = true
                expanded = !expanded
            },
        ) {
            Text(
                text = reasoning.ifBlank { "Провайдер передал количество токенов." },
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
                val statusLabel = when (tool.state) {
                    "running" -> "Выполняется"
                    "declined" -> "Отменено"
                    "error" -> "Ошибка"
                    else -> "Готово"
                }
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
    "generate_image" -> "Генерация изображения"
    "search_web" -> "Поиск в интернете"
    "read_current_page" -> "Чтение текущей страницы"
    "read_public_page" -> "Чтение внешней страницы"
    "get_browser_settings" -> "Чтение настроек"
    "set_browser_setting" -> "Изменение настройки"
    "tabs" -> "Список вкладок"
    "new_tab" -> "Новая вкладка"
    "select_tab" -> "Переключение вкладки"
    "close_tab" -> "Закрытие вкладки"
    "back" -> "Назад"
    "forward" -> "Вперёд"
    "history" -> "Поиск в истории"
    "show_history" -> "Открытие истории"
    "saved" -> "Поиск в сохранённых"
    "open_saved" -> "Открытие копии"
    "find" -> "Поиск на странице"
    "scroll_up" -> "Прокрутка вверх"
    "scroll_down" -> "Прокрутка вниз"
    "click_link" -> "Переход по ссылке"
    "download_link" -> "Загрузка файла"
    "navigate" -> "Переход по адресу"
    "search" -> "Поиск в сети"
    "theme" -> "Смена темы"
    "summarize_document" -> "Чтение документа"
    "search_book" -> "Поиск по книге"
    "bookmarks" -> "Закладки"
    "translate_page" -> "Перевод страницы"
    "reader_mode" -> "Режим чтения"
    "toggle_proxy" -> "Переключение прокси"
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
