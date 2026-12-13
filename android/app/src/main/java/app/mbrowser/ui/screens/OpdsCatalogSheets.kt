package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsLink
import app.mbrowser.engine.book.OpdsParser
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox

@Composable
internal fun AddOpdsCatalogSheet(
    onAdd: (title: String, url: String, username: String, password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    MBrowserBottomSheet(title = "Добавить OPDS-каталог", onDismiss = onDismiss) {
        Text(
            "Все запросы к каталогу и скачивание книг идут через настроенные правила прокси MBrowser.",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserTextField(
            value = title,
            onValueChange = { title = it },
            label = "Название",
            placeholder = "Например, Project Gutenberg / Личный Calibre",
            singleLine = true,
        )
        MBrowserTextField(
            value = url,
            onValueChange = { url = it },
            label = "URL OPDS-ленты",
            placeholder = "https://example.org/opds",
            singleLine = true,
        )
        MBrowserTextField(
            value = username,
            onValueChange = { username = it },
            label = "Логин (опционально, хранится в SecureVault)",
            placeholder = "user",
            singleLine = true,
        )
        MBrowserTextField(
            value = password,
            onValueChange = { password = it },
            label = "Пароль (опционально)",
            placeholder = "password",
            singleLine = true,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton("Отмена", onClick = onDismiss)
            MBrowserPrimaryButton(
                "Добавить",
                enabled = url.isNotBlank(),
                onClick = {
                    onAdd(title, url, username, password)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
internal fun OpdsCredentialsSheet(
    catalogTitle: String,
    onSave: (username: String, password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    MBrowserBottomSheet(title = "Авторизация OPDS · $catalogTitle", onDismiss = onDismiss) {
        Text(
            "Каталог запросил Basic Auth (HTTP 401). Учётные данные сохраняются локально в шифрованном хранилище.",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserTextField(
            value = username,
            onValueChange = { username = it },
            label = "Логин",
            placeholder = "Логин",
            singleLine = true,
        )
        MBrowserTextField(
            value = password,
            onValueChange = { password = it },
            label = "Пароль",
            placeholder = "Пароль",
            singleLine = true,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton("Отмена", onClick = onDismiss)
            MBrowserPrimaryButton(
                "Войти",
                enabled = username.isNotBlank() || password.isNotBlank(),
                onClick = { onSave(username, password) },
            )
        }
    }
}

@Composable
internal fun OpdsEntryDetailSheet(
    entry: OpdsEntry,
    downloadingHref: String?,
    onDownload: (OpdsEntry, OpdsLink, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = entry.title, onDismiss = onDismiss) {
        if (entry.authors.isNotEmpty()) {
            Text(
                entry.authors.joinToString(", "),
                style = MaterialTheme.typography.titleSmall,
                color = c.accent,
            )
        }
        if (entry.summary.isNotBlank()) {
            Text(
                entry.summary,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (entry.acquisitionLinks.isEmpty()) {
            StatusBox("Нет прямых ссылок для скачивания", tone = SemanticTone.WARNING)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                entry.acquisitionLinks.forEach { link ->
                    val formatLabel = OpdsParser.formatLabelForLink(link)
                    val isBusy = downloadingHref == link.href
                    HairlineCard(containerColor = c.surfaceQuiet) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    formatLabel,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.ink,
                                )
                                Text(
                                    link.type.ifBlank { "OPDS acquisition" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isBusy) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
                            }
                            MBrowserActionsRow {
                                MBrowserSecondaryButton(
                                    "В библиотеку",
                                    enabled = downloadingHref == null,
                                    onClick = { onDownload(entry, link, false) },
                                )
                                MBrowserPrimaryButton(
                                    "Скачать и читать",
                                    enabled = downloadingHref == null,
                                    onClick = { onDownload(entry, link, true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
