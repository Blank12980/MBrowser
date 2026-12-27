package app.mbrowser.ui.theme

import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ThemePreference

private val CHART_BLUE_DARK_HC = Color(0xFF9AC8FF)
private val CHART_BLUE_DARK = Color(0xFF8AB8F0)
private val CHART_BLUE_LIGHT_HC = Color(0xFF0A4A8F)
private val CHART_BLUE_LIGHT = Color(0xFF285D96)

@Composable
fun MBrowserTheme(
    preference: ThemePreference = ThemePreference.SYSTEM,
    accentColorHex: String = "",
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val base = resolveThemePalette(preference, systemDark)

    // Treat empty or legacy default hexes as "theme native default" so Light/Dark/High-Contrast
    // automatically use their tailored accessible accent unless the user set a custom color.
    val effectiveHex = if (
        accentColorHex.isBlank() ||
        accentColorHex.equals("#155B5D", ignoreCase = true) ||
        accentColorHex.equals("#A2DDD4", ignoreCase = true)
    ) "" else accentColorHex

    val validation = remember(effectiveHex, base.isDark, base.isHighContrast) {
        if (effectiveHex.isEmpty()) {
            AccentValidationResult(
                valid = true,
                accentColor = base.accent,
                onAccentColor = base.onAccent,
            )
        } else {
            AccentContrastValidator.adaptAccentForTheme(effectiveHex, base.isDark, base.isHighContrast)
        }
    }

    val ext = base.copy(
        accent = validation.accentColor,
        onAccent = validation.onAccentColor,
        accentQuiet = if (effectiveHex.isEmpty()) base.accentQuiet else deriveAccentQuiet(validation.accentColor, base),
    )

    val context = LocalContext.current
    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    val scheme = if (ext.isDark) {
        darkColorScheme(
            primary = ext.accent,
            onPrimary = ext.onAccent,
            primaryContainer = ext.accentQuiet,
            onPrimaryContainer = ext.accent,
            secondary = ext.positive,
            onSecondary = ext.onAccent,
            tertiary = ext.warning,
            onTertiary = ext.onAccent,
            error = ext.error,
            onError = ext.onAccent,
            background = ext.canvas,
            surface = ext.surface,
            surfaceVariant = ext.surfaceQuiet,
            onBackground = ext.ink,
            onSurface = ext.ink,
            onSurfaceVariant = ext.inkSecondary,
            outline = ext.controlOutline,
            outlineVariant = ext.divider,
        )
    } else {
        lightColorScheme(
            primary = ext.accent,
            onPrimary = ext.onAccent,
            primaryContainer = ext.accentQuiet,
            onPrimaryContainer = ext.accent,
            secondary = ext.positive,
            onSecondary = ext.onAccent,
            tertiary = ext.warning,
            onTertiary = ext.onAccent,
            error = ext.error,
            onError = ext.onAccent,
            background = ext.canvas,
            surface = ext.surface,
            surfaceVariant = ext.surfaceQuiet,
            onBackground = ext.ink,
            onSurface = ext.ink,
            onSurfaceVariant = ext.inkSecondary,
            outline = ext.controlOutline,
            outlineVariant = ext.divider,
        )
    }

    CompositionLocalProvider(
        LocalMBrowserColors provides ext,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = MBrowserTypography,
            content = content,
        )
    }
}

enum class SemanticTone {
    NEUTRAL,
    POSITIVE,
    WARNING,
    ERROR,
    PRIVATE,
}

@Composable
fun toneForeground(tone: SemanticTone): Color {
    val c = MBrowserColors
    return when (tone) {
        SemanticTone.NEUTRAL -> c.inkSecondary
        SemanticTone.POSITIVE -> c.positive
        SemanticTone.WARNING -> c.warning
        SemanticTone.ERROR -> c.error
        SemanticTone.PRIVATE -> c.privateInk
    }
}

@Composable
fun toneBackground(tone: SemanticTone): Color {
    val c = MBrowserColors
    return when (tone) {
        SemanticTone.NEUTRAL -> c.accentQuiet
        SemanticTone.POSITIVE -> c.accentQuiet
        SemanticTone.WARNING -> c.surfaceQuiet
        SemanticTone.ERROR -> c.surfaceQuiet
        SemanticTone.PRIVATE -> c.privateQuiet
    }
}

/**
 * WCAG-harmonized 7-color palette for stacked bar charts and category breakdowns.
 */
fun analyticsChartColors(c: MBrowserExtendedColors): List<Color> = when {
    c.isDark && c.isHighContrast -> listOf(
        c.accent,
        c.positive,
        CHART_BLUE_DARK_HC,
        c.warning,
        c.privateInk,
        c.error,
        c.inkSecondary,
    )
    c.isDark -> listOf(
        c.accent,
        c.positive,
        CHART_BLUE_DARK,
        c.warning,
        c.privateInk,
        c.error,
        c.inkSecondary,
    )
    c.isHighContrast -> listOf(
        c.accent,
        c.positive,
        CHART_BLUE_LIGHT_HC,
        c.warning,
        c.privateInk,
        c.error,
        c.inkSecondary,
    )
    else -> listOf(
        c.accent,
        c.positive,
        CHART_BLUE_LIGHT,
        c.warning,
        c.privateInk,
        c.error,
        c.inkSecondary,
    )
}

@Composable
fun SubScreenTopBar(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    MBrowserCompactTopBar(
        title = title,
        subtitle = subtitle,
        onBack = onBack,
        trailing = if (trailing != null) {
            { trailing() }
        } else null,
    )
}

@Composable
fun HairlineCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MBrowserColors.surface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val base = modifier
        .fillMaxWidth()
        .clip(MBrowserTokens.CardShape)
        .background(containerColor)
        .border(BorderStroke(c.controlBorderWidth, c.divider), MBrowserTokens.CardShape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(14.dp)
    Column(modifier = base, verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
fun MinimalSectionHeader(
    eyebrow: String,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MBrowserColors.ink,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) trailing()
    }
}

@Composable
fun MinimalBadge(
    text: String,
    accent: Color = MBrowserColors.inkSecondary,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(MBrowserTokens.BadgeShape)
            .background(MBrowserColors.surfaceQuiet)
            .border(1.dp, MBrowserColors.divider, MBrowserTokens.BadgeShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
