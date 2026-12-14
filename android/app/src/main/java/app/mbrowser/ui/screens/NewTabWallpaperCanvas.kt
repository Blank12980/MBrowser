package app.mbrowser.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.mbrowser.data.HomeWallpaperPresets

@Composable
internal fun CoastThumbnail(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.background(Color(0xFF294B48))) {
        val land = Path().apply {
            moveTo(size.width * 0.62f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height)
            lineTo(size.width * 0.38f, size.height)
            lineTo(size.width * 0.44f, size.height * 0.72f)
            lineTo(size.width * 0.54f, size.height * 0.56f)
            lineTo(size.width * 0.62f, size.height * 0.36f)
            close()
        }
        drawPath(land, Color(0xFFA9BBB1).copy(alpha = 0.78f))
        for (i in 1..3) {
            drawCircle(
                color = Color(0xFFC6D9C7).copy(alpha = 0.25f),
                radius = size.minDimension * (0.28f * i),
                center = Offset(size.width * 0.19f, size.height * 1.02f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}

@Composable
fun BuiltInWallpaperCanvas(preset: String, isDark: Boolean) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        if (HomeWallpaperPresets.normalize(preset) == HomeWallpaperPresets.CONTOURS) {
            val stripes = listOf(Color(0xFF344F43), Color(0xFF4B6B57), Color(0xFF567661), Color(0xFF6A8573))
            val band = 26.dp.toPx()
            var offset = -size.height
            var idx = 0
            while (offset < size.width + size.height) {
                val p = Path().apply {
                    moveTo(offset, 0f)
                    lineTo(offset + band, 0f)
                    lineTo(offset + band - size.height * 0.72f, size.height)
                    lineTo(offset - size.height * 0.72f, size.height)
                    close()
                }
                drawPath(p, stripes[idx % stripes.size])
                offset += band * 0.92f
                idx++
            }
        } else {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF355950), Color(0xFF86A196), Color(0xFFBBC6AC)),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height),
                ),
            )
            val origin = Offset(size.width * 0.14f, size.height * 0.86f)
            val maxR = size.maxDimension * 1.15f
            var r = 24.dp.toPx()
            while (r < maxR) {
                drawCircle(
                    color = Color(0xFFDEEDE0).copy(alpha = 0.38f),
                    radius = r,
                    center = origin,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                r += 22.dp.toPx()
            }
        }
    }
}
