package app.mbrowser.ui.screens

import android.content.Context
import android.view.View
import android.view.Window
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons

private const val READER_PREFS_NAME = "mbrowser_reader_prefs"
private const val READER_FILTER_KEY = "reader_color_filter"

enum class ReaderColorFilter(
    val id: String,
    @param:StringRes val labelRes: Int,
    private val enFallback: String,
) {
    ORIGINAL("original", R.string.reader_filter_normal, "Normal"),
    GRAYSCALE("grayscale", R.string.reader_filter_grayscale, "Grayscale"),
    HIGH_CONTRAST_BW("high_contrast_bw", R.string.reader_filter_hc_bw, "High-contrast B/W"),
    SEPIA("sepia", R.string.reader_filter_sepia, "Sepia"),
    INVERTED("inverted", R.string.reader_filter_invert, "Inverted (night)"),
    ;

    val label: String get() = appStr(labelRes, enFallback)

    companion object {
        fun fromId(id: String?): ReaderColorFilter = entries.firstOrNull { it.id == id } ?: ORIGINAL
    }
}

private const val HIGH_CONTRAST_FACTOR = 1.75f
private const val COLOR_CHANNEL_MAX = 255f
private const val HALF_OFFSET = 0.5f
private const val LUMA_RED = 0.2126f
private const val LUMA_GREEN = 0.7152f
private const val LUMA_BLUE = 0.0722f
private const val SEPIA_RR = 0.393f
private const val SEPIA_RG = 0.769f
private const val SEPIA_RB = 0.189f
private const val SEPIA_GR = 0.349f
private const val SEPIA_GG = 0.686f
private const val SEPIA_GB = 0.168f
private const val SEPIA_BR = 0.272f
private const val SEPIA_BG = 0.534f
private const val SEPIA_BB = 0.131f
private val FILTER_ROW_MIN_HEIGHT = 52.dp
private val FILTER_ROW_CORNER_RADIUS = 12.dp
private val FILTER_ROW_H_PAD = 12.dp
private val FILTER_ROW_V_PAD = 10.dp
private val FILTER_ROW_GAP = 12.dp
private val FILTER_SWATCH_SIZE = 28.dp
private val FILTER_CHECK_SIZE = 18.dp
private val FILTER_DIVIDER_THICKNESS = 0.5.dp

private val GrayscaleDarkCanvas = Color(0xFF141414)
private val GrayscaleDarkSurface = Color(0xFF1D1D1D)
private val GrayscaleDarkSurfaceQuiet = Color(0xFF282828)
private val GrayscaleDarkInk = Color(0xFFEDEDED)
private val GrayscaleDarkInkSecondary = Color(0xFFA8A8A8)
private val GrayscaleDarkDivider = Color(0xFF333333)
private val GrayscaleDarkOutline = Color(0xFF444444)
private val GrayscaleDarkAccent = Color(0xFFD6D6D6)
private val GrayscaleDarkAccentQuiet = Color(0xFF2D2D2D)

private val GrayscaleLightCanvas = Color(0xFFF3F3F3)
private val GrayscaleLightSurface = Color(0xFFFAFAFA)
private val GrayscaleLightSurfaceQuiet = Color(0xFFE9E9E9)
private val GrayscaleLightInk = Color(0xFF171717)
private val GrayscaleLightInkSecondary = Color(0xFF5A5A5A)
private val GrayscaleLightDivider = Color(0xFFD5D5D5)
private val GrayscaleLightOutline = Color(0xFFBDBDBD)
private val GrayscaleLightAccent = Color(0xFF2B2B2B)
private val GrayscaleLightWhite = Color(0xFFFFFFFF)
private val GrayscaleLightAccentQuiet = Color(0xFFE2E2E2)

private val HighContrastSurfaceQuiet = Color(0xFFF2F2F2)
private val HighContrastBlack = Color(0xFF000000)
private val HighContrastInkSecondary = Color(0xFF1F1F1F)
private val HighContrastDivider = Color(0xFF222222)
private val HighContrastAccentQuiet = Color(0xFFE6E6E6)

private val SepiaCanvas = Color(0xFFF4ECD8)
private val SepiaSurface = Color(0xFFFBF4E4)
private val SepiaSurfaceQuiet = Color(0xFFEAE0C9)
private val SepiaInk = Color(0xFF3B2E1E)
private val SepiaInkSecondary = Color(0xFF6B573F)
private val SepiaDivider = Color(0xFFD7C8AE)
private val SepiaOutline = Color(0xFFC3B091)
private val SepiaAccent = Color(0xFF7D4E24)
private val SepiaOnAccent = Color(0xFFFFFBF2)
private val SepiaAccentQuiet = Color(0xFFE6D5BB)

private val InvertedCanvas = Color(0xFF101114)
private val InvertedSurface = Color(0xFF17191E)
private val InvertedSurfaceQuiet = Color(0xFF22252D)
private val InvertedInk = Color(0xFFF2F3F5)
private val InvertedInkSecondary = Color(0xFFB3B8C4)
private val InvertedDivider = Color(0xFF2E323C)
private val InvertedOutline = Color(0xFF3E4452)
private val InvertedAccent = Color(0xFF8BB0FF)
private val InvertedOnAccent = Color(0xFF0E1729)
private val InvertedAccentQuiet = Color(0xFF23304A)

private val GrayscalePageBg = Color(0xFFF5F5F5)
private val SepiaPageBg = Color(0xFFF6EFE0)
private val InvertedPageBg = Color(0xFF121212)

fun ReaderColorFilter.toComposeColorFilter(): ColorFilter? = when (this) {
    ReaderColorFilter.ORIGINAL -> null
    ReaderColorFilter.GRAYSCALE -> {
        val m = ColorMatrix().apply { setToSaturation(0f) }
        ColorFilter.colorMatrix(m)
    }
    ReaderColorFilter.HIGH_CONTRAST_BW -> {
        val offset = (-HALF_OFFSET * HIGH_CONTRAST_FACTOR + HALF_OFFSET) * COLOR_CHANNEL_MAX
        val rw = LUMA_RED * HIGH_CONTRAST_FACTOR
        val gw = LUMA_GREEN * HIGH_CONTRAST_FACTOR
        val bw = LUMA_BLUE * HIGH_CONTRAST_FACTOR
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
                SEPIA_RR, SEPIA_RG, SEPIA_RB, 0f, 0f,
                SEPIA_GR, SEPIA_GG, SEPIA_GB, 0f, 0f,
                SEPIA_BR, SEPIA_BG, SEPIA_BB, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
    ReaderColorFilter.INVERTED -> ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, COLOR_CHANNEL_MAX,
                0f, -1f, 0f, 0f, COLOR_CHANNEL_MAX,
                0f, 0f, -1f, 0f, COLOR_CHANNEL_MAX,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}

fun ReaderColorFilter.applyToPalette(base: MBrowserExtendedColors): MBrowserExtendedColors = when (this) {
    ReaderColorFilter.ORIGINAL -> base
    ReaderColorFilter.GRAYSCALE -> applyGrayscalePalette(base)
    ReaderColorFilter.HIGH_CONTRAST_BW -> base.copy(
        isDark = false,
        isHighContrast = true,
        canvas = GrayscaleLightWhite,
        surface = GrayscaleLightWhite,
        surfaceQuiet = HighContrastSurfaceQuiet,
        ink = HighContrastBlack,
        inkSecondary = HighContrastInkSecondary,
        divider = HighContrastDivider,
        controlOutline = HighContrastBlack,
        accent = HighContrastBlack,
        onAccent = GrayscaleLightWhite,
        accentQuiet = HighContrastAccentQuiet,
    )
    ReaderColorFilter.SEPIA -> base.copy(
        isDark = false,
        canvas = SepiaCanvas,
        surface = SepiaSurface,
        surfaceQuiet = SepiaSurfaceQuiet,
        ink = SepiaInk,
        inkSecondary = SepiaInkSecondary,
        divider = SepiaDivider,
        controlOutline = SepiaOutline,
        accent = SepiaAccent,
        onAccent = SepiaOnAccent,
        accentQuiet = SepiaAccentQuiet,
    )
    ReaderColorFilter.INVERTED -> base.copy(
        isDark = true,
        canvas = InvertedCanvas,
        surface = InvertedSurface,
        surfaceQuiet = InvertedSurfaceQuiet,
        ink = InvertedInk,
        inkSecondary = InvertedInkSecondary,
        divider = InvertedDivider,
        controlOutline = InvertedOutline,
        accent = InvertedAccent,
        onAccent = InvertedOnAccent,
        accentQuiet = InvertedAccentQuiet,
    )
}

private fun applyGrayscalePalette(base: MBrowserExtendedColors): MBrowserExtendedColors = if (base.isDark) {
    base.copy(
        canvas = GrayscaleDarkCanvas,
        surface = GrayscaleDarkSurface,
        surfaceQuiet = GrayscaleDarkSurfaceQuiet,
        ink = GrayscaleDarkInk,
        inkSecondary = GrayscaleDarkInkSecondary,
        divider = GrayscaleDarkDivider,
        controlOutline = GrayscaleDarkOutline,
        accent = GrayscaleDarkAccent,
        onAccent = GrayscaleDarkCanvas,
        accentQuiet = GrayscaleDarkAccentQuiet,
    )
} else {
    base.copy(
        canvas = GrayscaleLightCanvas,
        surface = GrayscaleLightSurface,
        surfaceQuiet = GrayscaleLightSurfaceQuiet,
        ink = GrayscaleLightInk,
        inkSecondary = GrayscaleLightInkSecondary,
        divider = GrayscaleLightDivider,
        controlOutline = GrayscaleLightOutline,
        accent = GrayscaleLightAccent,
        onAccent = GrayscaleLightWhite,
        accentQuiet = GrayscaleLightAccentQuiet,
    )
}

fun ReaderColorFilter.pageBackground(fallback: Color): Color = when (this) {
    ReaderColorFilter.ORIGINAL -> fallback
    ReaderColorFilter.GRAYSCALE -> GrayscalePageBg
    ReaderColorFilter.HIGH_CONTRAST_BW -> Color.White
    ReaderColorFilter.SEPIA -> SepiaPageBg
    ReaderColorFilter.INVERTED -> InvertedPageBg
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
        title = stringResource(R.string.doc_reading_filter),
        onDismiss = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ReaderColorFilter.entries.forEachIndexed { idx, filter ->
                ReaderFilterOptionRow(
                    filter = filter,
                    selected = filter == current,
                    onClick = {
                        onSelect(filter)
                        onDismiss()
                    },
                )
                if (idx < ReaderColorFilter.entries.lastIndex) {
                    HorizontalDivider(color = c.divider, thickness = FILTER_DIVIDER_THICKNESS)
                }
            }
        }
    }
}

@Composable
private fun ReaderFilterOptionRow(
    filter: ReaderColorFilter,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val preview = filter.applyToPalette(c)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FILTER_ROW_MIN_HEIGHT)
            .clip(RoundedCornerShape(FILTER_ROW_CORNER_RADIUS))
            .background(if (selected) c.accentQuiet else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = FILTER_ROW_H_PAD, vertical = FILTER_ROW_V_PAD),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FILTER_ROW_GAP),
    ) {
        Box(
            modifier = Modifier
                .size(FILTER_SWATCH_SIZE)
                .clip(CircleShape)
                .background(preview.canvas)
                .border(1.dp, c.controlOutline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.reader_sample_letter),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = preview.ink,
            )
        }
        Text(
            text = stringResource(filter.labelRes),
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
                modifier = Modifier.size(FILTER_CHECK_SIZE),
            )
        }
    }
}
