package app.mbrowser.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.data.ThemePreference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Design system v1.3 tokens from DESIGN.md (Apple HIG + minimalist-skill).
 */
object MBrowserTokens {
    // Light theme tokens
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

    // Dark theme tokens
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

    // Radii & geometry (DESIGN.md §4)
    val CardShape = RoundedCornerShape(14.dp)
    val ControlShape = RoundedCornerShape(14.dp)
    val ComposerShape = RoundedCornerShape(16.dp)
    val SheetTopShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val BadgeShape = RoundedCornerShape(8.dp)
    val TouchTarget = 48.dp

    // Legacy semantic aliases retained cleanly for subcomponents
    val MutedBlue = Color(0xFF155B5D)
    val MutedSage = LightPositive
    val MutedOchre = LightWarning
    val MutedCrimson = LightError
    val IncognitoSlate = LightPrivate
}

@Immutable
data class MBrowserExtendedColors(
    val isDark: Boolean,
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

private val DefaultLightExtended = MBrowserExtendedColors(
    isDark = false,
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

private val DefaultDarkExtended = MBrowserExtendedColors(
    isDark = true,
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

val LocalMBrowserColors = staticCompositionLocalOf { DefaultLightExtended }
val MBrowserColors: MBrowserExtendedColors
    @Composable get() = LocalMBrowserColors.current

data class AccentValidationResult(
    val valid: Boolean,
    val accentColor: Color,
    val onAccentColor: Color,
    val errorMessage: String? = null,
)

/**
 * Pure WCAG 2.2 luminance and contrast ratio validator.
 * Rejects unreadable custom accent colors against theme surfaces.
 */
object AccentContrastValidator {
    fun parseStrictHex(hex: String): Color? {
        val clean = hex.trim()
        if (!clean.matches(Regex("^#[0-9a-fA-F]{6}$"))) return null
        return runCatching {
            Color((0xFF000000L or clean.substring(1).toLong(16)).toInt())
        }.getOrNull()
    }

    fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val d = c.toDouble()
            return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    fun contrastRatio(a: Color, b: Color): Double {
        val l1 = relativeLuminance(a)
        val l2 = relativeLuminance(b)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun validateCustomAccent(hex: String, isDark: Boolean): AccentValidationResult {
        val parsed = parseStrictHex(hex)
        val fallbackAccent = if (isDark) MBrowserTokens.DarkAccent else MBrowserTokens.LightAccent
        val fallbackOn = if (isDark) MBrowserTokens.DarkOnAccent else MBrowserTokens.LightOnAccent
        if (parsed == null) {
            return AccentValidationResult(
                valid = false,
                accentColor = fallbackAccent,
                onAccentColor = fallbackOn,
                errorMessage = "Укажите цвет в формате #RRGGBB.",
            )
        }
        val surfaces = if (isDark) {
            listOf(MBrowserTokens.DarkCanvas, MBrowserTokens.DarkSurface, MBrowserTokens.DarkSurfaceQuiet, MBrowserTokens.DarkAccentQuiet)
        } else {
            listOf(MBrowserTokens.LightCanvas, MBrowserTokens.LightSurface, MBrowserTokens.LightSurfaceQuiet, MBrowserTokens.LightAccentQuiet)
        }
        val passesSurfaces = surfaces.all { contrastRatio(parsed, it) >= 4.5 }
        if (!passesSurfaces) {
            return AccentValidationResult(
                valid = false,
                accentColor = fallbackAccent,
                onAccentColor = fallbackOn,
                errorMessage = "Цвет слишком близок к фону этой темы. Выберите более контрастный оттенок.",
            )
        }
        val whiteContrast = contrastRatio(parsed, Color.White)
        val blackContrast = contrastRatio(parsed, Color.Black)
        val onAccent = if (whiteContrast >= 4.5 || whiteContrast >= blackContrast) Color.White else Color.Black
        return AccentValidationResult(
            valid = true,
            accentColor = parsed,
            onAccentColor = onAccent,
            errorMessage = null,
        )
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

private val MBrowserTypography = Typography(
    // Start & Article title (38/42 sp, Editorial Serif)
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 38.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.6).sp,
    ),
    // Section title (30/36 sp)
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
    ),
    // Compact topbar / subhead title
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    // Group title (19/24 sp)
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    // Row / Button title (15/21 sp, weight 500)
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Medium,
    ),
    // Body / Address editor (16/24 sp)
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Standard UI body (15/21 sp)
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Secondary caption (13/18 sp)
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    // Button label (15/21 sp, weight 500)
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Medium,
    ),
    // Metadata-only monospace (12/16 sp, tabular nums)
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

@Composable
fun MBrowserTheme(
    preference: ThemePreference = ThemePreference.SYSTEM,
    accentColorHex: String = "#155B5D",
    content: @Composable () -> Unit,
) {
    val dark = when (preference) {
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }
    val validation = remember(accentColorHex, dark) {
        AccentContrastValidator.validateCustomAccent(accentColorHex, dark)
    }

    val ext = if (dark) {
        DefaultDarkExtended.copy(
            accent = validation.accentColor,
            onAccent = validation.onAccentColor,
        )
    } else {
        DefaultLightExtended.copy(
            accent = validation.accentColor,
            onAccent = validation.onAccentColor,
        )
    }

    val scheme = if (dark) {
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

    CompositionLocalProvider(LocalMBrowserColors provides ext) {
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
        SemanticTone.NEUTRAL -> c.surfaceQuiet
        SemanticTone.POSITIVE -> c.accentQuiet
        SemanticTone.WARNING -> c.warning.copy(alpha = if (c.isDark) 0.16f else 0.10f)
        SemanticTone.ERROR -> c.error.copy(alpha = if (c.isDark) 0.16f else 0.09f)
        SemanticTone.PRIVATE -> c.privateQuiet
    }
}

/**
 * Calm single-line top bar matching DESIGN.md §5 (no double titles, 48x48dp back target).
 */
@Composable
fun SectionTopBar(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.canvas)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Назад",
                    tint = c.ink,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (trailing != null) {
                Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun SubheadTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MBrowserColors.ink,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp),
    )
}

/**
 * Hairline rule-list item matching v1.3 (`rule-list`): no boxed card wrapper around each row.
 */
@Composable
fun RuleListRow(
    title: String,
    detail: String? = null,
    leadingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    active: Boolean = false,
    privateHighlight: Boolean = false,
    showBottomDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = MBrowserColors
    val bg = when {
        active && privateHighlight -> c.privateQuiet
        active -> c.accentQuiet
        else -> Color.Transparent
    }
    val iconTint = when {
        privateHighlight -> c.privateInk
        active -> c.accent
        else -> c.inkSecondary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 4.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                trailing()
            }
        }
        if (showBottomDivider) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
    }
}

/**
 * Underlined section sub-tabs matching prototype `.tabs` + `.action-tab`.
 */
@Composable
fun ActionTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                Column(
                    modifier = Modifier
                        .heightIn(min = MBrowserTokens.TouchTarget)
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) c.accent else c.inkSecondary,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .widthIn(min = 32.dp)
                            .height(2.dp)
                            .background(if (selected) c.accent else Color.Transparent)
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun StatusPill(
    text: String,
    tone: SemanticTone = SemanticTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val fg = toneForeground(tone)
    val bg = toneBackground(tone)
    Box(
        modifier = modifier
            .clip(MBrowserTokens.BadgeShape)
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.35f), MBrowserTokens.BadgeShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun StatusBox(
    title: String,
    detail: String? = null,
    tone: SemanticTone = SemanticTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val fg = toneForeground(tone)
    val bg = toneBackground(tone)
    val icon = when (tone) {
        SemanticTone.POSITIVE -> Icons.Outlined.CheckCircle
        SemanticTone.WARNING -> Icons.Outlined.WarningAmber
        SemanticTone.ERROR -> Icons.Outlined.ErrorOutline
        SemanticTone.PRIVATE -> Icons.Outlined.VisibilityOff
        SemanticTone.NEUTRAL -> Icons.Outlined.Info
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.45f), MBrowserTokens.ControlShape)
            .padding(14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink)
            if (!detail.isNullOrBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary)
            }
        }
    }
}

@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(c.surfaceQuiet),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(22.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = c.ink,
            textAlign = TextAlign.Center,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onAction,
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun SheetHeaderBar(
    title: String,
    onClose: () -> Unit,
    extraActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (extraActions != null) extraActions()
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = "Закрыть", tint = c.ink)
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun UndoSnackbarBanner(
    message: String,
    undoLabel: String? = null,
    onUndo: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .clip(MBrowserTokens.ControlShape)
            .background(c.ink)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = c.canvas,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!undoLabel.isNullOrBlank() && onUndo != null) {
            TextButton(
                onClick = onUndo,
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Text(undoLabel, color = if (c.isDark) MBrowserTokens.DarkAccentQuiet else MBrowserTokens.DarkAccent)
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(Icons.Outlined.Close, contentDescription = "Скрыть", tint = c.canvas, modifier = Modifier.size(18.dp))
        }
    }
}

// Backwards-compatible wrappers restyled to v1.3 design tokens

@Composable
fun SubScreenTopBar(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    SectionTopBar(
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
    containerColor: Color = MaterialTheme.colorScheme.surface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val base = modifier
        .fillMaxWidth()
        .clip(MBrowserTokens.CardShape)
        .background(containerColor)
        .border(BorderStroke(1.dp, c.divider), MBrowserTokens.CardShape)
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

@Composable
fun MinimalToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun MinimalSegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    ActionTabRow(tabs = options, selectedIndex = selectedIndex, onSelect = onSelect, modifier = modifier)
}

@Composable
fun NumericParamFieldWithWarning(
    label: String,
    value: Int,
    recommendedLabel: String,
    isOutOfRecommended: (Int) -> Boolean,
    riskWarning: String,
    onValueCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = text.toIntOrNull()
    val showWarning = parsed == null || isOutOfRecommended(parsed)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink, modifier = Modifier.weight(1f))
            Text("Рек: $recommendedLabel", style = MaterialTheme.typography.labelMedium, color = MBrowserColors.inkSecondary)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { raw ->
                val filtered = raw.filter { it.isDigit() }
                text = filtered
                filtered.toIntOrNull()?.let { num ->
                    if (num > 0) onValueCommit(num)
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = MBrowserTokens.ControlShape,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showWarning) {
            StatusBox(
                title = if (parsed == null) "Введите положительное число" else "Значение вне рекомендуемого диапазона",
                detail = if (parsed == null) "Значение будет сохранено после ввода числа." else riskWarning,
                tone = SemanticTone.WARNING,
            )
        }
    }
}
