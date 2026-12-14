package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.data.ReaderTheme
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.viewmodel.MBrowserUiState

@Composable
internal fun ReaderModeSurface(
    state: MBrowserUiState,
    onExitReader: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val prefs = state.readerPreferences
    val bg = when (prefs.theme) {
        ReaderTheme.PAPER -> Color(0xFFFDFCF8)
        ReaderTheme.SEPIA -> Color(0xFFF4EBDB)
        ReaderTheme.SLATE -> Color(0xFF283135)
        ReaderTheme.INK -> Color(0xFF1C1F1B)
    }
    val fg = when (prefs.theme) {
        ReaderTheme.PAPER, ReaderTheme.SEPIA -> Color(0xFF20251F)
        ReaderTheme.SLATE, ReaderTheme.INK -> Color(0xFFF3F2E9)
    }
    val muted = fg.copy(alpha = 0.78f)
    val font = when (prefs.fontFamily) {
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val fontSize = if (prefs.compactText) 16 else prefs.fontSizeSp
    val maxWidth = if (prefs.narrowColumn) 360.dp else 680.dp
    val article = state.readerArticle
    val title = article?.title?.takeIf { it.isNotBlank() } ?: state.activeTab.title
    val source = article?.url?.takeIf { it.isNotBlank() } ?: state.activeTab.url
    val blocks = article?.blocks ?: emptyList()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.READER_MODE_SURFACE)
            .background(bg),
    ) {
        MBrowserCompactTopBar(
            title = stringResource(R.string.reader_mode_title),
            onBack = onExitReader,
            backgroundColor = bg,
            contentColor = fg,
            trailing = {
                MBrowserTextButton(label = stringResource(R.string.reader_font_and_bg), onClick = onOpenSettings, tint = fg)
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = runCatching { Uri.parse(source).host.orEmpty() }.getOrDefault("").ifBlank { source },
                    style = MaterialTheme.typography.labelMedium,
                    color = muted,
                )
                Text(
                    text = title,
                    fontFamily = when (prefs.fontFamily) {
                        "mono" -> FontFamily.Monospace
                        "sans" -> FontFamily.SansSerif
                        else -> FontFamily.Serif
                    },
                    fontSize = 36.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = (-0.8).sp,
                    color = fg,
                )
                HorizontalDivider(thickness = 1.dp, color = fg.copy(alpha = 0.16f))

                if (blocks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.reader_no_article),
                        fontFamily = font,
                        fontSize = fontSize.sp,
                        lineHeight = (fontSize * 1.55f).sp,
                        color = muted,
                    )
                } else {
                    blocks.forEach { para ->
                        Text(
                            text = para,
                            fontFamily = font,
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.55f).sp,
                            color = fg,
                        )
                    }
                }
            }
        }
    }
}
