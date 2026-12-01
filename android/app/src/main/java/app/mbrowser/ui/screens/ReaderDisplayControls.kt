package app.mbrowser.ui.screens

import android.content.Context
import android.view.View
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons

private const val READER_PREFS_NAME = "mbrowser_reader_prefs"
private const val READER_FILTER_KEY = "reader_color_filter"

enum class ReaderColorFilter(val id: String, val label: String) {
    ORIGINAL("original", "Обычный"),
    GRAYSCALE("grayscale", "Чёрно-белый (оттенки серого)"),
    HIGH_CONTRAST_BW("high_contrast_bw", "Контрастный Ч/Б"),
    SEPIA("sepia", "Сепия"),
    INVERTED("inverted", "Инверсия (ночной)"),
    ;

    companion object {
        fun fromId(id: String?): ReaderColorFilter = entries.firstOrNull { it.id == id } ?: ORIGINAL
    }
}

fun ReaderColorFilter.toComposeColorFilter(): ColorFilter? = when (this) {
    ReaderColorFilter.ORIGINAL -> null
    ReaderColorFilter.GRAYSCALE -> {
        val m = ColorMatrix().apply { setToSaturation(0f) }
        ColorFilter.colorMatrix(m)
    }
    ReaderColorFilter.HIGH_CONTRAST_BW -> {
        val contrast = 1.75f
        val offset = (-0.5f * contrast + 0.5f) * 255f
        val rw = 0.2126f * contrast
        val gw = 0.7152f * contrast
        val bw = 0.0722f * contrast
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    rw, gw, bw, 0f, offset,
                    rw, gw, bw, 0f, offset,
                    rw, gw, bw, 0f, offset,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )
    }
    ReaderColorFilter.SEPIA -> ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
    ReaderColorFilter.INVERTED -> ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

fun ReaderColorFilter.applyToPalette(base: MBrowserExtendedColors): MBrowserExtendedColors = when (this) {
    ReaderColorFilter.ORIGINAL -> base
    ReaderColorFilter.GRAYSCALE -> if (base.isDark) {
        base.copy(
            canvas = Color(0xFF141414),
            surface = Color(0xFF1D1D1D),
            surfaceQuiet = Color(0xFF282828),
            ink = Color(0xFFEDEDED),
            inkSecondary = Color(0xFFA8A8A8),
            divider = Color(0xFF333333),
            controlOutline = Color(0xFF444444),
            accent = Color(0xFFD6D6D6),
            onAccent = Color(0xFF141414),
            accentQuiet = Color(0xFF2D2D2D),
        )
    } else {
        base.copy(
            canvas = Color(0xFFF3F3F3),
            surface = Color(0xFFFAFAFA),
            surfaceQuiet = Color(0xFFE9E9E9),
            ink = Color(0xFF171717),
            inkSecondary = Color(0xFF5A5A5A),
            divider = Color(0xFFD5D5D5),
            controlOutline = Color(0xFFBDBDBD),
            accent = Color(0xFF2B2B2B),
            onAccent = Color(0xFFFFFFFF),
            accentQuiet = Color(0xFFE2E2E2),
        )
    }
    ReaderColorFilter.HIGH_CONTRAST_BW -> base.copy(
        isDark = false,
        isHighContrast = true,
        canvas = Color(0xFFFFFFFF),
        surface = Color(0xFFFFFFFF),
        surfaceQuiet = Color(0xFFF2F2F2),
        ink = Color(0xFF000000),
        inkSecondary = Color(0xFF1F1F1F),
        divider = Color(0xFF222222),
        controlOutline = Color(0xFF000000),
        accent = Color(0xFF000000),
        onAccent = Color(0xFFFFFFFF),
        accentQuiet = Color(0xFFE6E6E6),
    )
    ReaderColorFilter.SEPIA -> base.copy(
        isDark = false,
        canvas = Color(0xFFF4ECD8),
        surface = Color(0xFFFBF4E4),
        surfaceQuiet = Color(0xFFEAE0C9),
        ink = Color(0xFF3B2E1E),
        inkSecondary = Color(0xFF6B573F),
        divider = Color(0xFFD7C8AE),
        controlOutline = Color(0xFFC3B091),
        accent = Color(0xFF7D4E24),
        onAccent = Color(0xFFFFFBF2),
        accentQuiet = Color(0xFFE6D5BB),
    )
    ReaderColorFilter.INVERTED -> base.copy(
        isDark = true,
        canvas = Color(0xFF101114),
        surface = Color(0xFF17191E),
        surfaceQuiet = Color(0xFF22252D),
        ink = Color(0xFFF2F3F5),
        inkSecondary = Color(0xFFB3B8C4),
        divider = Color(0xFF2E323C),
        controlOutline = Color(0xFF3E4452),
        accent = Color(0xFF8BB0FF),
        onAccent = Color(0xFF0E1729),
        accentQuiet = Color(0xFF23304A),
    )
}

fun ReaderColorFilter.pageBackground(fallback: Color): Color = when (this) {
    ReaderColorFilter.ORIGINAL -> fallback
    ReaderColorFilter.GRAYSCALE -> Color(0xFFF5F5F5)
    ReaderColorFilter.HIGH_CONTRAST_BW -> Color.White
    ReaderColorFilter.SEPIA -> Color(0xFFF6EFE0)
    ReaderColorFilter.INVERTED -> Color(0xFF121212)
}

fun loadSavedReaderColorFilter(context: Context): ReaderColorFilter {
    val prefs = context.getSharedPreferences(READER_PREFS_NAME, Context.MODE_PRIVATE)
    return ReaderColorFilter.fromId(prefs.getString(READER_FILTER_KEY, null))
}

fun saveReaderColorFilter(context: Context, filter: ReaderColorFilter) {
    context.getSharedPreferences(READER_PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(READER_FILTER_KEY, filter.id)
        .apply()
}

private fun findDialogWindow(view: View): Window? {
    var parent = view.parent
    while (parent != null) {
        if (parent is DialogWindowProvider) return parent.window
        parent = (parent as? View)?.parent
    }
    return null
}

@Composable
fun DialogImmersiveFullscreen(enabled: Boolean) {
    val view = LocalView.current
    LaunchedEffect(view, enabled) {
        val window = findDialogWindow(view) ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(view) {
        onDispose {
            val window = findDialogWindow(view) ?: return@onDispose
            WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
fun ReaderFilterSelectorSheet(
    current: ReaderColorFilter,
    onSelect: (ReaderColorFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = "Фильтр чтения",
        onDismiss = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ReaderColorFilter.entries.forEachIndexed { idx, filter ->
                val selected = filter == current
                val preview = filter.applyToPalette(c)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) c.accentQuiet else Color.Transparent)
                        .clickable {
                            onSelect(filter)
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(preview.canvas)
                            .border(1.dp, c.controlOutline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "А",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = preview.ink,
                        )
                    }
                    Text(
                        text = filter.label,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = c.ink,
                    )
                    if (selected) {
                        Icon(
                            imageVector = MBrowserIcons.Check,
                            contentDescription = null,
                            tint = c.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (idx < ReaderColorFilter.entries.lastIndex) {
                    HorizontalDivider(color = c.divider, thickness = 0.5.dp)
                }
            }
        }
    }
}
