package app.mbrowser.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.ThemePreference

/**
 * Design system v1.3 tokens from DESIGN.md & prototype.css,
 * expanded with high-contrast variants for Light and Dark themes.
 */
object MBrowserTokens {
    // Light theme tokens (DESIGN.md §2)
    val LightCanvas = Color(0xFFF7F6F1)
    val LightSurface = Color(0xFFFDFCF8)
    val LightSurfaceQuiet = Color(0xFFEEEDE6)
    val LightInk = Color(0xFF20251F)
    val LightInkSecondary = Color(0xFF545D52)
    val LightDivider = Color(0xFFDCDDD3)
    val LightControlOutline = Color(0xFF778075)
    val LightAccent = Color(0xFF155B5D)
    val LightOnAccent = Color(0xFFFFFFFF)
    val LightAccentQuiet = Color(0xFFDCEBE5)
    val LightPrivate = Color(0xFF54436E)
    val LightPrivateQuiet = Color(0xFFEBE2F4)
    val LightPositive = Color(0xFF365F3D)
    val LightWarning = Color(0xFF825313)
    val LightError = Color(0xFF922E2C)
    val LightScrim = Color(0x701C221C)

    // Light High Contrast tokens (neutral crisp paper + WCAG AAA >= 7:1 text, stronger outlines & dividers)
    val LightHcCanvas = Color(0xFFF7F7F7)
    val LightHcSurface = Color(0xFFFFFFFF)
    val LightHcSurfaceQuiet = Color(0xFFEAEAEA)
    val LightHcInk = Color(0xFF0A0A0A)
    val LightHcInkSecondary = Color(0xFF2B2B2B)
    val LightHcDivider = Color(0xFF737373)
    val LightHcControlOutline = Color(0xFF333333)
    val LightHcAccent = Color(0xFF0A4042)
    val LightHcOnAccent = Color(0xFFFFFFFF)
    val LightHcAccentQuiet = Color(0xFFCBE2DA)
    val LightHcPrivate = Color(0xFF372357)
    val LightHcPrivateQuiet = Color(0xFFE1D4F2)
    val LightHcPositive = Color(0xFF1A4622)
    val LightHcWarning = Color(0xFF5E3704)
    val LightHcError = Color(0xFF731514)
    val LightHcScrim = Color(0x94000000)

    // Dark theme tokens (DESIGN.md §2)
    val DarkCanvas = Color(0xFF171917)
    val DarkSurface = Color(0xFF20231F)
    val DarkSurfaceQuiet = Color(0xFF292D28)
    val DarkInk = Color(0xFFF3F2E9)
    val DarkInkSecondary = Color(0xFFB9C2B5)
    val DarkDivider = Color(0xFF3C433B)
    val DarkControlOutline = Color(0xFF899387)
    val DarkAccent = Color(0xFFA2DDD4)
    val DarkOnAccent = Color(0xFF102B29)
    val DarkAccentQuiet = Color(0xFF263F37)
    val DarkPrivate = Color(0xFFD4C0F9)
    val DarkPrivateQuiet = Color(0xFF382E48)
    val DarkPositive = Color(0xFFA8D8AE)
    val DarkWarning = Color(0xFFF2C678)
    val DarkError = Color(0xFFFFB4AA)
    val DarkScrim = Color(0x99101310)

    // Dark High Contrast tokens (pure OLED black + neutral surfaces + WCAG AAA >= 7:1 text & sharp outlines)
    val DarkHcCanvas = Color(0xFF000000)
    val DarkHcSurface = Color(0xFF0C0C0C)
    val DarkHcSurfaceQuiet = Color(0xFF171717)
    val DarkHcInk = Color(0xFFFFFFFF)
    val DarkHcInkSecondary = Color(0xFFD8D8D8)
    val DarkHcDivider = Color(0xFF424242)
    val DarkHcControlOutline = Color(0xFFA8A8A8)
    val DarkHcAccent = Color(0xFFC4F4EC)
    val DarkHcOnAccent = Color(0xFF041413)
    val DarkHcAccentQuiet = Color(0xFF122826)
    val DarkHcPrivate = Color(0xFFE8DCFF)
    val DarkHcPrivateQuiet = Color(0xFF221833)
    val DarkHcPositive = Color(0xFFC4F0CA)
    val DarkHcWarning = Color(0xFFFFE09E)
    val DarkHcError = Color(0xFFFFD0C9)
    val DarkHcScrim = Color(0xCC000000)

    // Radii & geometry (DESIGN.md §4 & prototype.css)
    val CardShape = RoundedCornerShape(14.dp)
    val ControlShape = RoundedCornerShape(14.dp)
    val ComposerShape = RoundedCornerShape(16.dp)
    val SheetTopShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val BadgeShape = RoundedCornerShape(8.dp)
    val TouchTarget = 48.dp

    // Legacy semantic aliases retained cleanly for subcomponents
    val MutedBlue = LightAccent
    val MutedSage = LightPositive
    val MutedOchre = LightWarning
    val MutedCrimson = LightError
    val IncognitoSlate = LightPrivate
}

@Immutable
data class MBrowserExtendedColors(
    val isDark: Boolean,
    val isHighContrast: Boolean,
    val controlBorderWidth: Dp,
    val canvas: Color,
    val surface: Color,
    val surfaceQuiet: Color,
    val ink: Color,
    val inkSecondary: Color,
    val divider: Color,
    val controlOutline: Color,
    val accent: Color,
    val onAccent: Color,
    val accentQuiet: Color,
    val privateInk: Color,
    val privateQuiet: Color,
    val positive: Color,
    val warning: Color,
    val error: Color,
    val scrim: Color,
)

val DefaultLightExtended = MBrowserExtendedColors(
    isDark = false,
    isHighContrast = false,
    controlBorderWidth = 1.dp,
    canvas = MBrowserTokens.LightCanvas,
    surface = MBrowserTokens.LightSurface,
    surfaceQuiet = MBrowserTokens.LightSurfaceQuiet,
    ink = MBrowserTokens.LightInk,
    inkSecondary = MBrowserTokens.LightInkSecondary,
    divider = MBrowserTokens.LightDivider,
    controlOutline = MBrowserTokens.LightControlOutline,
    accent = MBrowserTokens.LightAccent,
    onAccent = MBrowserTokens.LightOnAccent,
    accentQuiet = MBrowserTokens.LightAccentQuiet,
    privateInk = MBrowserTokens.LightPrivate,
    privateQuiet = MBrowserTokens.LightPrivateQuiet,
    positive = MBrowserTokens.LightPositive,
    warning = MBrowserTokens.LightWarning,
    error = MBrowserTokens.LightError,
    scrim = MBrowserTokens.LightScrim,
)

val DefaultLightHighContrastExtended = MBrowserExtendedColors(
    isDark = false,
    isHighContrast = true,
    controlBorderWidth = 1.5.dp,
    canvas = MBrowserTokens.LightHcCanvas,
    surface = MBrowserTokens.LightHcSurface,
    surfaceQuiet = MBrowserTokens.LightHcSurfaceQuiet,
    ink = MBrowserTokens.LightHcInk,
    inkSecondary = MBrowserTokens.LightHcInkSecondary,
    divider = MBrowserTokens.LightHcDivider,
    controlOutline = MBrowserTokens.LightHcControlOutline,
    accent = MBrowserTokens.LightHcAccent,
    onAccent = MBrowserTokens.LightHcOnAccent,
    accentQuiet = MBrowserTokens.LightHcAccentQuiet,
    privateInk = MBrowserTokens.LightHcPrivate,
    privateQuiet = MBrowserTokens.LightHcPrivateQuiet,
    positive = MBrowserTokens.LightHcPositive,
    warning = MBrowserTokens.LightHcWarning,
    error = MBrowserTokens.LightHcError,
    scrim = MBrowserTokens.LightHcScrim,
)

val DefaultDarkExtended = MBrowserExtendedColors(
    isDark = true,
    isHighContrast = false,
    controlBorderWidth = 1.dp,
    canvas = MBrowserTokens.DarkCanvas,
    surface = MBrowserTokens.DarkSurface,
    surfaceQuiet = MBrowserTokens.DarkSurfaceQuiet,
    ink = MBrowserTokens.DarkInk,
    inkSecondary = MBrowserTokens.DarkInkSecondary,
    divider = MBrowserTokens.DarkDivider,
    controlOutline = MBrowserTokens.DarkControlOutline,
    accent = MBrowserTokens.DarkAccent,
    onAccent = MBrowserTokens.DarkOnAccent,
    accentQuiet = MBrowserTokens.DarkAccentQuiet,
    privateInk = MBrowserTokens.DarkPrivate,
    privateQuiet = MBrowserTokens.DarkPrivateQuiet,
    positive = MBrowserTokens.DarkPositive,
    warning = MBrowserTokens.DarkWarning,
    error = MBrowserTokens.DarkError,
    scrim = MBrowserTokens.DarkScrim,
)

val DefaultDarkHighContrastExtended = MBrowserExtendedColors(
    isDark = true,
    isHighContrast = true,
    controlBorderWidth = 1.5.dp,
    canvas = MBrowserTokens.DarkHcCanvas,
    surface = MBrowserTokens.DarkHcSurface,
    surfaceQuiet = MBrowserTokens.DarkHcSurfaceQuiet,
    ink = MBrowserTokens.DarkHcInk,
    inkSecondary = MBrowserTokens.DarkHcInkSecondary,
    divider = MBrowserTokens.DarkHcDivider,
    controlOutline = MBrowserTokens.DarkHcControlOutline,
    accent = MBrowserTokens.DarkHcAccent,
    onAccent = MBrowserTokens.DarkHcOnAccent,
    accentQuiet = MBrowserTokens.DarkHcAccentQuiet,
    privateInk = MBrowserTokens.DarkHcPrivate,
    privateQuiet = MBrowserTokens.DarkHcPrivateQuiet,
    positive = MBrowserTokens.DarkHcPositive,
    warning = MBrowserTokens.DarkHcWarning,
    error = MBrowserTokens.DarkHcError,
    scrim = MBrowserTokens.DarkHcScrim,
)

val LocalMBrowserColors = staticCompositionLocalOf { DefaultLightExtended }
val MBrowserColors: MBrowserExtendedColors
    @Composable get() = LocalMBrowserColors.current

val LocalReducedMotion = staticCompositionLocalOf { false }

internal val MBrowserPressEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

fun resolveThemePalette(preference: ThemePreference, systemDark: Boolean): MBrowserExtendedColors =
    when (preference) {
        ThemePreference.LIGHT -> DefaultLightExtended
        ThemePreference.LIGHT_HIGH_CONTRAST -> DefaultLightHighContrastExtended
        ThemePreference.DARK -> DefaultDarkExtended
        ThemePreference.DARK_HIGH_CONTRAST -> DefaultDarkHighContrastExtended
        ThemePreference.SYSTEM -> if (systemDark) DefaultDarkExtended else DefaultLightExtended
    }

object MBrowserTypographyExtra {
    val metricValue = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = (-0.4).sp,
        fontFeatureSettings = "tnum",
    )
    val articleBody = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 19.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Normal,
    )
}

internal val MBrowserTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 38.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.8).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
)
