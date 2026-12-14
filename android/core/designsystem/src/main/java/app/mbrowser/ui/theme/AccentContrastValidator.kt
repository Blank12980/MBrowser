package app.mbrowser.ui.theme

import android.graphics.Color as AndroidColor
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import app.mbrowser.core.designsystem.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private const val RGB_COLOR_MASK = 0xFFFFFF
private const val ACCENT_QUIET_HC_ALPHA = 0.14f
private const val ACCENT_QUIET_ALPHA = 0.16f
private const val HEX_ALPHA_OPAQUE_MASK = 0xFF000000L
private const val HEX_RADIX = 16
private const val RGB_HEX_LENGTH = 6
private const val ARGB_HEX_LENGTH = 8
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

fun Color.toHexString(): String =
    String.format("#%06X", RGB_COLOR_MASK and this.toArgb())

data class AccentValidationResult(
    val valid: Boolean,
    val accentColor: Color,
    val onAccentColor: Color,
    val errorMessage: String? = null,
    val adjusted: Boolean = false,
    @param:StringRes val errorMessageRes: Int? = null,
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
        val base = resolveBaseExtendedColors(isDark, isHighContrast)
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
                errorMessage = "Enter a color in #RRGGBB format.",
                errorMessageRes = R.string.accent_error_hex,
            )
        }
        if (!passesAccentContrast(parsed, base)) {
            return AccentValidationResult(
                valid = false,
                accentColor = base.accent,
                onAccentColor = base.onAccent,
                errorMessage = if (isHighContrast) {
                    "High-contrast themes require a color with at least a 7:1 contrast ratio on the main canvas."
                } else {
                    "Color is too close to the theme background. Pick a higher-contrast shade."
                },
                errorMessageRes = if (isHighContrast) {
                    R.string.accent_error_high_contrast
                } else {
                    R.string.accent_error_low_contrast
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
            errorMessage = "Enter a color in #RRGGBB format.",
            adjusted = false,
            errorMessageRes = R.string.accent_error_hex,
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
            RGB_HEX_LENGTH -> (HEX_ALPHA_OPAQUE_MASK or clean.toLong(HEX_RADIX)).toInt()
            ARGB_HEX_LENGTH -> clean.toLong(HEX_RADIX).toInt()
            else -> return fallback
        }
        Color(parsed)
    }.getOrDefault(fallback)
}
