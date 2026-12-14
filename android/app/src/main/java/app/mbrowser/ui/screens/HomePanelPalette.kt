package app.mbrowser.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.HomeTextPanelStyles
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.viewmodel.MBrowserUiState

internal class HomePanelPalette(
    val customBackground: Boolean,
    val panelHidden: Boolean,
    val hasShownPanel: Boolean,
    val baseBgColor: Color,
    val panelBg: Color,
    val panelInk: Color,
    val panelMuted: Color,
)

@Composable
internal fun rememberHomePanelPalette(state: MBrowserUiState): HomePanelPalette {
    val c = MBrowserColors
    val cust = state.customization
    val panelStyle = HomeTextPanelStyles.normalize(cust.homeTextPanelStyle)
    val customBackground = cust.homeBackgroundType != HomeBackgroundType.THEME_SURFACE
    val baseBgColor = if (cust.homeBackgroundType == HomeBackgroundType.CUSTOM_COLOR) {
        parseHexColor(cust.homeBackgroundColorHex, c.canvas)
    } else c.canvas
    val panelHidden = panelStyle == HomeTextPanelStyles.HIDDEN
    val panelAlpha = cust.homeTextPanelOpacity.coerceIn(0, 100) / 100f
    val lightPanelBase = if (c.isHighContrast) MBrowserTokens.LightHcCanvas else MBrowserTokens.LightCanvas
    val darkPanelBase = if (c.isHighContrast) MBrowserTokens.DarkHcCanvas else MBrowserTokens.DarkCanvas
    val panelBg = when {
        panelHidden -> Color.Transparent
        !customBackground && panelStyle == HomeTextPanelStyles.FROM_THEME -> Color.Transparent
        panelStyle == HomeTextPanelStyles.LIGHT -> lightPanelBase.copy(alpha = panelAlpha)
        panelStyle == HomeTextPanelStyles.DARK -> darkPanelBase.copy(alpha = panelAlpha)
        else -> c.canvas.copy(alpha = panelAlpha)
    }
    val panelInk = when {
        !panelHidden && panelStyle == HomeTextPanelStyles.LIGHT ->
            if (c.isHighContrast) MBrowserTokens.LightHcInk else MBrowserTokens.LightInk
        !panelHidden && panelStyle == HomeTextPanelStyles.DARK ->
            if (c.isHighContrast) MBrowserTokens.DarkHcInk else MBrowserTokens.DarkInk
        else -> c.ink
    }
    val panelMuted = when {
        !panelHidden && panelStyle == HomeTextPanelStyles.LIGHT ->
            if (c.isHighContrast) MBrowserTokens.LightHcInkSecondary else MBrowserTokens.LightInkSecondary
        !panelHidden && panelStyle == HomeTextPanelStyles.DARK ->
            if (c.isHighContrast) MBrowserTokens.DarkHcInkSecondary else MBrowserTokens.DarkInkSecondary
        else -> c.inkSecondary
    }
    val hasShownPanel = !panelHidden && (customBackground || panelStyle != HomeTextPanelStyles.FROM_THEME)
    return HomePanelPalette(customBackground, panelHidden, hasShownPanel, baseBgColor, panelBg, panelInk, panelMuted)
}
