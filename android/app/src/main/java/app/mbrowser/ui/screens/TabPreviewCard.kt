package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.mbrowser.data.BrowserTabState
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTokens

@Composable
internal fun TabPreviewThumbnail(
    tab: BrowserTabState,
    previewBitmap: Bitmap?,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val imageBitmap = remember(previewBitmap, previewBitmap?.isRecycled) {
        previewBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
    }
    val tint = if (tab.incognito) c.privateInk else c.inkSecondary
    val bg = if (tab.incognito) c.privateQuiet else c.surfaceQuiet
    Surface(
        modifier = modifier.size(width = 52.dp, height = 38.dp),
        shape = MBrowserTokens.BadgeShape,
        color = bg,
        border = BorderStroke(c.controlBorderWidth, c.divider),
    ) {
        Box(modifier = Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.Center) {
            if (imageBitmap != null && !tab.sleeping) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = if (tab.incognito) MBrowserIcons.Private else MBrowserIcons.Globe,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
