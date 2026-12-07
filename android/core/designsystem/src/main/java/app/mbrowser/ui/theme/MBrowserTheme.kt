package app.mbrowser.ui.theme

import android.graphics.Color as AndroidColor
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.ThemePreference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Design system v1.3 tokens from DESIGN.md & dev/design/prototype.css,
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

fun resolveThemePalette(preference: ThemePreference, systemDark: Boolean): MBrowserExtendedColors =
    when (preference) {
        ThemePreference.LIGHT -> DefaultLightExtended
        ThemePreference.LIGHT_HIGH_CONTRAST -> DefaultLightHighContrastExtended
        ThemePreference.DARK -> DefaultDarkExtended
        ThemePreference.DARK_HIGH_CONTRAST -> DefaultDarkHighContrastExtended
        ThemePreference.SYSTEM -> if (systemDark) DefaultDarkExtended else DefaultLightExtended
    }

private const val RGB_COLOR_MASK = 0xFFFFFF
private const val ACCENT_QUIET_HC_ALPHA = 0.14f
private const val ACCENT_QUIET_ALPHA = 0.16f
private const val HEX_ALPHA_OPAQUE_MASK = 0xFF000000L
private const val HEX_RADIX = 16
private const val SRGB_LINEAR_THRESHOLD = 0.04045
private const val SRGB_LINEAR_DIVISOR = 12.92
private const val SRGB_GAMMA_OFFSET = 0.055
private const val SRGB_GAMMA_DIVISOR = 1.055
private const val SRGB_GAMMA_EXPONENT = 2.4
private const val LUMINANCE_RED_WEIGHT = 0.2126
private const val LUMINANCE_GREEN_WEIGHT = 0.7152
private const val LUMINANCE_BLUE_WEIGHT = 0.0722
private const val CONTRAST_LUMINANCE_OFFSET = 0.05
private const val WCAG_AA_RATIO = 4.5
private const val WCAG_AAA_RATIO = 7.0
private const val ACCENT_SEARCH_STEPS = 40
private const val HSV_SIZE = 3
private const val ACCENT_FALLBACK_SAT = 0.45f
private const val ACCENT_FALLBACK_DARK_VAL = 0.94f
private const val ACCENT_FALLBACK_LIGHT_VAL = 0.24f
private val CHART_BLUE_DARK_HC = Color(0xFF9AC8FF)
private val CHART_BLUE_DARK = Color(0xFF8AB8F0)
private val CHART_BLUE_LIGHT_HC = Color(0xFF0A4A8F)
private val CHART_BLUE_LIGHT = Color(0xFF285D96)

fun Color.toHexString(): String =
    String.format("#%06X", RGB_COLOR_MASK and this.toArgb())

data class AccentValidationResult(
    val valid: Boolean,
    val accentColor: Color,
    val onAccentColor: Color,
    val errorMessage: String? = null,
    val adjusted: Boolean = false,
)

fun deriveAccentQuiet(accent: Color, base: MBrowserExtendedColors): Color =
    lerp(base.canvas, accent, if (base.isHighContrast) ACCENT_QUIET_HC_ALPHA else ACCENT_QUIET_ALPHA)

/**
 * Pure WCAG 2.2 luminance and contrast ratio validator.
 * Rejects unreadable custom accent colors against theme surfaces in strict mode,
 * or adapts arbitrary colors to guarantee readable contrast in `adaptAccentForTheme`.
 */
object AccentContrastValidator {
    fun parseStrictHex(hex: String): Color? {
        val raw = hex.trim()
        val normalized = if (raw.startsWith("#")) raw else "#$raw"
        if (!normalized.matches(Regex("^#[0-9a-fA-F]{6}$"))) return null
        return runCatching {
            Color((HEX_ALPHA_OPAQUE_MASK or normalized.substring(1).toLong(HEX_RADIX)).toInt())
        }.getOrNull()
    }

    fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val d = c.toDouble()
            return if (d <= SRGB_LINEAR_THRESHOLD) {
                d / SRGB_LINEAR_DIVISOR
            } else {
                ((d + SRGB_GAMMA_OFFSET) / SRGB_GAMMA_DIVISOR).pow(SRGB_GAMMA_EXPONENT)
            }
        }
        return LUMINANCE_RED_WEIGHT * channel(color.red) +
            LUMINANCE_GREEN_WEIGHT * channel(color.green) +
            LUMINANCE_BLUE_WEIGHT * channel(color.blue)
    }

    fun contrastRatio(a: Color, b: Color): Double {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + CONTRAST_LUMINANCE_OFFSET) / (darker + CONTRAST_LUMINANCE_OFFSET)
    }

    private fun bestOnAccent(accent: Color, isHighContrast: Boolean): Color {
        val whiteContrast = contrastRatio(accent, Color.White)
        val blackContrast = contrastRatio(accent, Color.Black)
        return if (whiteContrast >= WCAG_AA_RATIO && (whiteContrast >= blackContrast || !isHighContrast)) {
            Color.White
        } else if (blackContrast > whiteContrast) {
            Color.Black
        } else {
            Color.White
        }
    }

    private fun passesAccentContrast(candidate: Color, base: MBrowserExtendedColors): Boolean {
        val mainRatio = if (base.isHighContrast) WCAG_AAA_RATIO else WCAG_AA_RATIO
        val mainPasses = listOf(base.canvas, base.surface).all { contrastRatio(candidate, it) >= mainRatio }
        val quiet = deriveAccentQuiet(candidate, base)
        val quietPasses = listOf(base.surfaceQuiet, quiet).all { contrastRatio(candidate, it) >= WCAG_AA_RATIO }
        return mainPasses && quietPasses
    }

    fun validateCustomAccent(
        hex: String,
        isDark: Boolean,
        isHighContrast: Boolean = false,
    ): AccentValidationResult {
        val base = when {
            isDark && isHighContrast -> DefaultDarkHighContrastExtended
            isDark -> DefaultDarkExtended
            isHighContrast -> DefaultLightHighContrastExtended
            else -> DefaultLightExtended
        }
        val clean = hex.trim()
        if (clean.isEmpty()) {
            return AccentValidationResult(
                valid = true,
                accentColor = base.accent,
                onAccentColor = base.onAccent,
                errorMessage = null,
            )
        }
        val parsed = parseStrictHex(clean)
        if (parsed == null) {
            return AccentValidationResult(
                valid = false,
                accentColor = base.accent,
                onAccentColor = base.onAccent,
                errorMessage = "Укажите цвет в формате #RRGGBB.",
            )
        }
        if (!passesAccentContrast(parsed, base)) {
            return AccentValidationResult(
                valid = false,
                accentColor = base.accent,
                onAccentColor = base.onAccent,
                errorMessage = if (isHighContrast) {
                    "Для темы повышенного контраста нужен оттенок с контрастом не менее 7:1 на основном фоне."
                } else {
                    "Цвет слишком близок к фону этой темы. Выберите более контрастный оттенок."
                },
            )
        }
        return AccentValidationResult(
            valid = true,
            accentColor = parsed,
            onAccentColor = bestOnAccent(parsed, isHighContrast),
            errorMessage = null,
        )
    }

    /**
     * Allows any valid #RRGGBB hex color. If the exact shade lacks contrast on the active theme,
     * preserves its hue and adapts value/saturation until WCAG contrast passes cleanly.
     */
    fun adaptAccentForTheme(
        hex: String,
        isDark: Boolean,
        isHighContrast: Boolean = false,
    ): AccentValidationResult {
        val base = resolveBaseExtendedColors(isDark, isHighContrast)
        val clean = hex.trim()
        if (clean.isEmpty()) return validAccentResult(base.accent, base.onAccent, adjusted = false)
        val parsed = parseStrictHex(clean) ?: return AccentValidationResult(
            valid = false,
            accentColor = base.accent,
            onAccentColor = base.onAccent,
            errorMessage = "Укажите цвет в формате #RRGGBB.",
            adjusted = false,
        )
        if (passesAccentContrast(parsed, base)) {
            return validAccentResult(parsed, bestOnAccent(parsed, isHighContrast), adjusted = false)
        }
        val adapted = findContrastingShade(parsed, base, isDark) ?: fallbackContrastingShade(parsed, base, isDark)
        return validAccentResult(adapted, bestOnAccent(adapted, isHighContrast), adjusted = true)
    }

    private fun validAccentResult(accent: Color, onAccent: Color, adjusted: Boolean): AccentValidationResult =
        AccentValidationResult(
            valid = true,
            accentColor = accent,
            onAccentColor = onAccent,
            errorMessage = null,
            adjusted = adjusted,
        )

    private fun resolveBaseExtendedColors(isDark: Boolean, isHighContrast: Boolean): MBrowserExtendedColors = when {
        isDark && isHighContrast -> DefaultDarkHighContrastExtended
        isDark -> DefaultDarkExtended
        isHighContrast -> DefaultLightHighContrastExtended
        else -> DefaultLightExtended
    }

    private fun findContrastingShade(
        parsed: Color,
        base: MBrowserExtendedColors,
        isDark: Boolean,
    ): Color? {
        val target = if (isDark) Color.White else Color.Black
        for (step in 1..ACCENT_SEARCH_STEPS) {
            val candidate = lerp(parsed, target, step.toFloat() / ACCENT_SEARCH_STEPS)
            if (passesAccentContrast(candidate, base)) return candidate
        }
        return null
    }

    private fun fallbackContrastingShade(
        parsed: Color,
        base: MBrowserExtendedColors,
        isDark: Boolean,
    ): Color {
        val hsv = FloatArray(HSV_SIZE)
        AndroidColor.colorToHSV(parsed.toArgb(), hsv)
        hsv[1] = if (isDark) hsv[1].coerceAtMost(ACCENT_FALLBACK_SAT) else hsv[1].coerceAtLeast(ACCENT_FALLBACK_SAT)
        hsv[2] = if (isDark) ACCENT_FALLBACK_DARK_VAL else ACCENT_FALLBACK_LIGHT_VAL
        val fallbackColor = Color(AndroidColor.HSVToColor(hsv))
        return if (passesAccentContrast(fallbackColor, base)) fallbackColor else base.accent
    }
}

fun parseHexColor(hex: String, fallback: Color = MBrowserTokens.LightAccent): Color {
    val clean = hex.trim().removePrefix("#")
    return runCatching {
        val parsed = when (clean.length) {
            6 -> (0xFF000000L or clean.toLong(16)).toInt()
            8 -> clean.toLong(16).toInt()
            else -> return fallback
        }
        Color(parsed)
    }.getOrDefault(fallback)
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

private val MBrowserTypography = Typography(
    // Start & Article title (38/40 sp, Editorial Serif)
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 38.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.8).sp,
    ),
    // Section title (30/36 sp)
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
    ),
    // Compact topbar / subhead title
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    // Sheet title / Group title (19/24 sp)
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    // Row / Button title (15/21 sp, weight 600 matching prototype)
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    // Subhead (16/22 sp, weight 600)
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    // Body / Address editor (16/24 sp)
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Standard UI body (15/22 sp)
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Secondary caption (13/19 sp)
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Button label (15/19 sp, weight 600)
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    // Metadata-only monospace (12/16 sp, tabular nums)
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
    ),
)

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
            tertiary = ext.warning,
            error = ext.error,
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
            tertiary = ext.warning,
            error = ext.error,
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
