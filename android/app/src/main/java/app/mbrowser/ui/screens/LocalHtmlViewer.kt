@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.mbrowser.R
import app.mbrowser.engine.HtmlRenderOptions
import app.mbrowser.engine.HtmlViewMode
import app.mbrowser.engine.HtmlViewerTheme
import app.mbrowser.engine.HtmlViewportMode
import app.mbrowser.engine.analyzeHtmlDocument
import app.mbrowser.engine.appStr
import app.mbrowser.engine.clampHtmlZoomPercent
import app.mbrowser.engine.formatHtmlSource
import app.mbrowser.engine.prepareHtmlForViewer
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import java.io.ByteArrayInputStream
import java.util.Locale

private const val HTML_PREFS_NAME = "mbrowser_html_viewer_prefs"
private const val PREF_THEME = "html_theme"
private const val PREF_VIEWPORT = "html_viewport"
private const val ZOOM_STEP = 15
private const val DEFAULT_ZOOM = 100
private const val MIN_SOURCE_FONT_SP = 11
private const val SOURCE_FONT_OFFSET = 2
private const val SOURCE_LINE_HEIGHT_OFFSET = 5
private const val HTTP_FORBIDDEN = 403
private const val SANDBOX_BASE_URL = "about:blank"

@Composable
internal fun LocalHtmlViewer(
    rawHtml: String,
    extension: String,
    searchQuery: String,
    readerFontSizeSp: Int,
    filteredColors: MBrowserExtendedColors,
    fullscreen: Boolean,
    onOpenUrl: (String) -> Unit,
    onUpdateHtmlSource: (String) -> Unit,
    onNotify: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(HTML_PREFS_NAME, Context.MODE_PRIVATE) }
    val c = MBrowserColors

    var viewMode by remember { mutableStateOf(HtmlViewMode.PREVIEW) }
    var theme by remember {
        mutableStateOf(
            runCatching { HtmlViewerTheme.valueOf(prefs.getString(PREF_THEME, HtmlViewerTheme.ORIGINAL.name).orEmpty()) }
                .getOrDefault(HtmlViewerTheme.ORIGINAL),
        )
    }
    var viewportMode by remember {
        mutableStateOf(
            runCatching { HtmlViewportMode.valueOf(prefs.getString(PREF_VIEWPORT, HtmlViewportMode.MOBILE.name).orEmpty()) }
                .getOrDefault(HtmlViewportMode.MOBILE),
        )
    }
    var allowJavaScript by remember { mutableStateOf(false) }
    var zoomPercent by remember { mutableIntStateOf(DEFAULT_ZOOM) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var findActiveIndex by remember { mutableIntStateOf(0) }
    var findTotalMatches by remember { mutableIntStateOf(0) }
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    var pendingAnchorId by remember { mutableStateOf<String?>(null) }
    var showInspectorSheet by remember { mutableStateOf(false) }
    var showDisplaySheet by remember { mutableStateOf(false) }
    var sourceWordWrap by remember { mutableStateOf(true) }
    var sourceLineNumbers by remember { mutableStateOf(true) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val analysis = remember(rawHtml) { analyzeHtmlDocument(rawHtml) }
    val renderOptions = remember(viewMode, theme, viewportMode, allowJavaScript, readerFontSizeSp, zoomPercent) {
        HtmlRenderOptions(
            viewMode = viewMode,
            theme = theme,
            viewportMode = viewportMode,
            allowJavaScript = allowJavaScript,
            fontSizeSp = readerFontSizeSp,
            zoomPercent = zoomPercent,
        )
    }
    val preparedHtml = remember(rawHtml, renderOptions) {
        if (viewMode == HtmlViewMode.SOURCE) "" else prepareHtmlForViewer(rawHtml, renderOptions)
    }

    LaunchedEffect(webViewRef, searchQuery, viewMode) {
        val web = webViewRef ?: return@LaunchedEffect
        if (viewMode == HtmlViewMode.SOURCE || searchQuery.isBlank()) {
            web.clearMatches()
            findActiveIndex = 0
            findTotalMatches = 0
        } else {
            web.findAllAsync(searchQuery)
        }
    }

    LaunchedEffect(webViewRef, pendingAnchorId, viewMode) {
        val anchor = pendingAnchorId ?: return@LaunchedEffect
        val web = webViewRef ?: return@LaunchedEffect
        if (viewMode != HtmlViewMode.SOURCE) {
            val encoded = Uri.encode(anchor)
            if (allowJavaScript) {
                val safeJs = anchor.replace("\\", "\\\\").replace("'", "\\'")
                web.evaluateJavascript(
                    "document.getElementById('$safeJs')?.scrollIntoView({behavior:'smooth',block:'start'});",
                    null,
                )
            } else {
                web.loadUrl("javascript:void(0)")
                web.loadDataWithBaseURL(
                    "$SANDBOX_BASE_URL#$encoded",
                    preparedHtml,
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
            pendingAnchorId = null
        }
    }

    Column(modifier = modifier.fillMaxSize().background(filteredColors.canvas)) {
        if (!fullscreen) {
            HtmlViewerToolbar(
                viewMode = viewMode,
                theme = theme,
                viewportMode = viewportMode,
                allowJavaScript = allowJavaScript,
                zoomPercent = zoomPercent,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                headingCount = analysis.headings.size,
                onSelectMode = { next ->
                    viewMode = next
                    pendingExternalUrl = null
                },
                onBack = { webViewRef?.goBack() },
                onForward = { webViewRef?.goForward() },
                onReload = { reloadNonce++ },
                onZoomOut = { zoomPercent = clampHtmlZoomPercent(zoomPercent - ZOOM_STEP) },
                onZoomReset = { zoomPercent = DEFAULT_ZOOM },
                onZoomIn = { zoomPercent = clampHtmlZoomPercent(zoomPercent + ZOOM_STEP) },
                onToggleViewport = {
                    val next = if (viewportMode == HtmlViewportMode.MOBILE) {
                        HtmlViewportMode.DESKTOP
                    } else {
                        HtmlViewportMode.MOBILE
                    }
                    viewportMode = next
                    prefs.edit().putString(PREF_VIEWPORT, next.name).apply()
                },
                onOpenDisplaySheet = { showDisplaySheet = true },
                onOpenInspector = { showInspectorSheet = true },
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        if (viewMode != HtmlViewMode.SOURCE && searchQuery.isNotBlank()) {
            HtmlFindMatchStrip(
                activeIndex = findActiveIndex,
                totalMatches = findTotalMatches,
                onPrev = { webViewRef?.findNext(false) },
                onNext = { webViewRef?.findNext(true) },
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (viewMode == HtmlViewMode.SOURCE) {
                HtmlSourceCodePane(
                    rawHtml = rawHtml,
                    extension = extension,
                    searchQuery = searchQuery,
                    fontSizeSp = readerFontSizeSp,
                    wordWrap = sourceWordWrap,
                    showLineNumbers = sourceLineNumbers,
                    colors = filteredColors,
                    onToggleWrap = { sourceWordWrap = !sourceWordWrap },
                    onToggleLineNumbers = { sourceLineNumbers = !sourceLineNumbers },
                    onFormat = {
                        val formatted = formatHtmlSource(rawHtml)
                        if (formatted != rawHtml) {
                            onUpdateHtmlSource(formatted)
                            onNotify(appStr(R.string.html_source_formatted, "HTML formatted"))
                        }
                    },
                    onCopy = {
                        copyTextToClipboard(context, "HTML", rawHtml)
                        onNotify(appStr(R.string.html_source_copied, "HTML source copied"))
                    },
                )
            } else {
                SandboxedHtmlWebView(
                    preparedHtml = preparedHtml,
                    allowJavaScript = allowJavaScript,
                    viewportMode = viewportMode,
                    zoomPercent = zoomPercent,
                    theme = theme,
                    reloadNonce = reloadNonce,
                    onWebViewReady = { web -> webViewRef = web },
                    onNavStateChanged = { back, fwd ->
                        canGoBack = back
                        canGoForward = fwd
                    },
                    onFindMatchesChanged = { active, total ->
                        findActiveIndex = active
                        findTotalMatches = total
                    },
                    onExternalLinkTapped = { url -> pendingExternalUrl = url },
                    onBlockedLinkTapped = {
                        onNotify(appStr(R.string.html_blocked_unsafe_link, "Blocked unsafe link in local HTML"))
                    },
                )
            }

            pendingExternalUrl?.let { url ->
                ExternalLinkConfirmBanner(
                    url = url,
                    onOpen = {
                        pendingExternalUrl = null
                        onOpenUrl(url)
                    },
                    onCopy = {
                        copyTextToClipboard(context, "URL", url)
                        pendingExternalUrl = null
                        onNotify(appStr(R.string.html_link_copied, "Link copied"))
                    },
                    onDismiss = { pendingExternalUrl = null },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                )
            }
        }
    }

    if (showInspectorSheet) {
        HtmlInspectorSheet(
            analysis = analysis,
            allowJavaScript = allowJavaScript,
            onJumpToHeading = { heading ->
                showInspectorSheet = false
                if (viewMode == HtmlViewMode.SOURCE) viewMode = HtmlViewMode.PREVIEW
                pendingAnchorId = heading.anchorId
            },
            onOpenExternalUrl = { url ->
                showInspectorSheet = false
                onOpenUrl(url)
            },
            onCopyUrl = { url ->
                copyTextToClipboard(context, "URL", url)
                onNotify(appStr(R.string.html_link_copied, "Link copied"))
            },
            onDismiss = { showInspectorSheet = false },
        )
    }

    if (showDisplaySheet) {
        HtmlDisplaySettingsSheet(
            theme = theme,
            viewportMode = viewportMode,
            allowJavaScript = allowJavaScript,
            zoomPercent = zoomPercent,
            onSelectTheme = { next ->
                theme = next
                prefs.edit().putString(PREF_THEME, next.name).apply()
            },
            onSelectViewport = { next ->
                viewportMode = next
                prefs.edit().putString(PREF_VIEWPORT, next.name).apply()
            },
            onToggleJavaScript = { next -> allowJavaScript = next },
            onChangeZoom = { next -> zoomPercent = clampHtmlZoomPercent(next) },
            onDismiss = { showDisplaySheet = false },
        )
    }
}

@Composable
private fun HtmlViewerToolbar(
    viewMode: HtmlViewMode,
    theme: HtmlViewerTheme,
    viewportMode: HtmlViewportMode,
    allowJavaScript: Boolean,
    zoomPercent: Int,
    canGoBack: Boolean,
    canGoForward: Boolean,
    headingCount: Int,
    onSelectMode: (HtmlViewMode) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomReset: () -> Unit,
    onZoomIn: () -> Unit,
    onToggleViewport: () -> Unit,
    onOpenDisplaySheet: () -> Unit,
    onOpenInspector: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surfaceQuiet)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HtmlModePill(
            label = stringResource(R.string.html_mode_preview),
            icon = MBrowserIcons.Globe,
            active = viewMode == HtmlViewMode.PREVIEW,
            onClick = { onSelectMode(HtmlViewMode.PREVIEW) },
        )
        HtmlModePill(
            label = stringResource(R.string.html_mode_reader),
            icon = MBrowserIcons.Text,
            active = viewMode == HtmlViewMode.READER,
            onClick = { onSelectMode(HtmlViewMode.READER) },
        )
        HtmlModePill(
            label = stringResource(R.string.html_mode_source),
            icon = MBrowserIcons.Code,
            active = viewMode == HtmlViewMode.SOURCE,
            onClick = { onSelectMode(HtmlViewMode.SOURCE) },
        )

        if (viewMode != HtmlViewMode.SOURCE) {
            if (canGoBack || canGoForward) {
                MBrowserIconButton(MBrowserIcons.Back, stringResource(R.string.html_nav_back), onClick = onBack, enabled = canGoBack)
                MBrowserIconButton(
                    MBrowserIcons.Forward,
                    stringResource(R.string.html_nav_forward),
                    onClick = onForward,
                    enabled = canGoForward,
                )
            }
            HtmlModePill(
                label = if (viewportMode == HtmlViewportMode.DESKTOP) {
                    stringResource(R.string.html_viewport_desktop)
                } else {
                    stringResource(R.string.html_viewport_mobile)
                },
                icon = MBrowserIcons.Device,
                active = viewportMode == HtmlViewportMode.DESKTOP,
                onClick = onToggleViewport,
            )
            HtmlModePill(
                label = htmlThemeShortLabel(theme),
                icon = MBrowserIcons.Palette,
                active = theme != HtmlViewerTheme.ORIGINAL || allowJavaScript,
                onClick = onOpenDisplaySheet,
            )
            HtmlModePill(
                label = "${zoomPercent}%",
                icon = null,
                active = zoomPercent != DEFAULT_ZOOM,
                onClick = onZoomReset,
            )
            MBrowserIconButton(MBrowserIcons.ZoomOut, stringResource(R.string.html_zoom_out), onClick = onZoomOut)
            MBrowserIconButton(MBrowserIcons.ZoomIn, stringResource(R.string.html_zoom_in), onClick = onZoomIn)
            MBrowserIconButton(MBrowserIcons.Refresh, stringResource(R.string.html_nav_reload), onClick = onReload)
        }

        val inspectorLabel = if (headingCount > 0) {
            stringResource(R.string.html_inspector_count, headingCount)
        } else {
            stringResource(R.string.html_inspector)
        }
        HtmlModePill(
            label = inspectorLabel,
            icon = MBrowserIcons.Book,
            active = false,
            onClick = onOpenInspector,
        )
    }
}

@Composable
private fun HtmlModePill(
    label: String,
    icon: ImageVector?,
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val bg = if (active) c.accentQuiet else c.surface
    val border = if (active) c.accent else c.divider
    val fg = if (active) c.accent else c.ink
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun HtmlFindMatchStrip(
    activeIndex: Int,
    totalMatches: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val c = MBrowserColors
    val countText = if (totalMatches > 0) "${activeIndex + 1} / $totalMatches" else "0 / 0"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.html_find_matches, countText),
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MBrowserIconButton(
                MBrowserIcons.ChevronLeft,
                stringResource(R.string.html_prev_match),
                onClick = onPrev,
                enabled = totalMatches > 0,
            )
            MBrowserIconButton(
                MBrowserIcons.Next,
                stringResource(R.string.html_next_match),
                onClick = onNext,
                enabled = totalMatches > 0,
            )
        }
    }
}

@Composable
private fun HtmlSourceCodePane(
    rawHtml: String,
    extension: String,
    searchQuery: String,
    fontSizeSp: Int,
    wordWrap: Boolean,
    showLineNumbers: Boolean,
    colors: MBrowserExtendedColors,
    onToggleWrap: () -> Unit,
    onToggleLineNumbers: () -> Unit,
    onFormat: () -> Unit,
    onCopy: () -> Unit,
) {
    val c = MBrowserColors
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val linesCount = remember(rawHtml) { if (rawHtml.isEmpty()) 1 else rawHtml.count { it == '\n' } + 1 }
    val codeStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = (fontSizeSp - SOURCE_FONT_OFFSET).coerceAtLeast(MIN_SOURCE_FONT_SP).sp,
        lineHeight = (fontSizeSp + SOURCE_LINE_HEIGHT_OFFSET).sp,
    )
    val displayText = remember(rawHtml, extension, searchQuery, colors) {
        if (searchQuery.isNotBlank()) {
            highlighted(rawHtml, searchQuery, colors.accent, colors.accentQuiet)
        } else {
            highlightSyntax(rawHtml, extension, colors.ink, colors.accent, colors.inkSecondary, colors.positive)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HtmlModePill(
                label = stringResource(if (showLineNumbers) R.string.ed_line_numbers_on else R.string.ed_line_numbers),
                icon = null,
                active = showLineNumbers,
                onClick = onToggleLineNumbers,
            )
            HtmlModePill(
                label = stringResource(if (wordWrap) R.string.ed_wrap_on else R.string.ed_wrap_off),
                icon = null,
                active = wordWrap,
                onClick = onToggleWrap,
            )
            HtmlModePill(
                label = stringResource(R.string.ed_format_btn),
                icon = MBrowserIcons.Code,
                active = false,
                onClick = onFormat,
            )
            HtmlModePill(
                label = stringResource(R.string.common_copy),
                icon = MBrowserIcons.Copy,
                active = false,
                onClick = onCopy,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll)
                    .background(colors.canvas)
                    .padding(vertical = 8.dp),
            ) {
                if (showLineNumbers) {
                    val gutterText = remember(linesCount) { (1..linesCount).joinToString("\n") }
                    Text(
                        text = gutterText,
                        style = codeStyle.copy(color = colors.inkSecondary),
                        modifier = Modifier
                            .background(colors.surfaceQuiet.copy(alpha = 0.65f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = displayText,
                    style = codeStyle,
                    modifier = Modifier
                        .weight(1f)
                        .let { m -> if (wordWrap) m else m.horizontalScroll(hScroll) }
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ExternalLinkConfirmBanner(
    url: String,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = c.surface,
        shadowElevation = 6.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, c.divider),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(MBrowserIcons.Globe, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.html_open_external_prompt),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                MBrowserIconButton(MBrowserIcons.Close, stringResource(R.string.common_close), onClick = onDismiss)
            }
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                MBrowserTextButton(stringResource(R.string.common_copy), onClick = onCopy)
                Spacer(Modifier.width(8.dp))
                MBrowserTextButton(stringResource(R.string.html_open_in_browser), onClick = onOpen)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedHtmlWebView(
    preparedHtml: String,
    allowJavaScript: Boolean,
    viewportMode: HtmlViewportMode,
    zoomPercent: Int,
    theme: HtmlViewerTheme,
    reloadNonce: Int,
    onWebViewReady: (WebView) -> Unit,
    onNavStateChanged: (Boolean, Boolean) -> Unit,
    onFindMatchesChanged: (Int, Int) -> Unit,
    onExternalLinkTapped: (String) -> Unit,
    onBlockedLinkTapped: () -> Unit,
) {
    val lastLoadedKey = remember { mutableStateOf("") }
    var activeWebView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeWebView?.let { web ->
                web.stopLoading()
                web.loadUrl(SANDBOX_BASE_URL)
                web.destroy()
            }
            activeWebView = null
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize().background(htmlCanvasBackground(theme)),
        factory = { ctx ->
            WebView(ctx).apply {
                configureSandboxedHtmlWebView(this, allowJavaScript, viewportMode, zoomPercent)
                setFindListener { active, count, _ -> onFindMatchesChanged(active, count) }
                webViewClient = SandboxedHtmlWebViewClient(
                    onNavStateChanged = { view -> onNavStateChanged(view.canGoBack(), view.canGoForward()) },
                    onExternalLink = onExternalLinkTapped,
                    onBlockedLink = onBlockedLinkTapped,
                )
                activeWebView = this
                onWebViewReady(this)
            }
        },
        update = { web ->
            configureSandboxedHtmlWebView(web, allowJavaScript, viewportMode, zoomPercent)
            val loadKey = "$reloadNonce|$allowJavaScript|${viewportMode.name}|${preparedHtml.hashCode()}|${preparedHtml.length}"
            if (lastLoadedKey.value != loadKey) {
                lastLoadedKey.value = loadKey
                web.loadDataWithBaseURL(SANDBOX_BASE_URL, preparedHtml, "text/html", "UTF-8", null)
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
internal fun configureSandboxedHtmlWebView(
    webView: WebView,
    allowJavaScript: Boolean,
    viewportMode: HtmlViewportMode,
    zoomPercent: Int,
) {
    webView.settings.apply {
        javaScriptEnabled = allowJavaScript
        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false
        databaseEnabled = false
        domStorageEnabled = allowJavaScript
        setGeolocationEnabled(false)
        @Suppress("DEPRECATION")
        saveFormData = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        builtInZoomControls = true
        displayZoomControls = false
        setSupportZoom(true)
        useWideViewPort = viewportMode == HtmlViewportMode.DESKTOP
        loadWithOverviewMode = viewportMode == HtmlViewportMode.DESKTOP
        textZoom = clampHtmlZoomPercent(zoomPercent)
    }
}

internal class SandboxedHtmlWebViewClient(
    private val onNavStateChanged: (WebView) -> Unit = {},
    private val onExternalLink: (String) -> Unit = {},
    private val onBlockedLink: () -> Unit = {},
) : WebViewClient() {

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        onNavStateChanged(view)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val scheme = request.url?.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme == "about" || scheme == "data" || scheme == "blob") {
            return null
        }
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            HTTP_FORBIDDEN,
            "Blocked by MBrowser offline sandbox",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0)),
        )
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return true
        val raw = uri.toString()
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        return when {
            raw.startsWith("$SANDBOX_BASE_URL#") || scheme == "about" -> false
            scheme == "http" || scheme == "https" -> {
                onExternalLink(raw)
                true
            }
            else -> {
                onBlockedLink()
                true
            }
        }
    }
}

private fun htmlCanvasBackground(theme: HtmlViewerTheme): Color = when (theme) {
    HtmlViewerTheme.ORIGINAL, HtmlViewerTheme.LIGHT -> Color.White
    HtmlViewerTheme.SEPIA -> Color(0xFFF5ECD7)
    HtmlViewerTheme.DARK -> Color(0xFF14171C)
    HtmlViewerTheme.AMOLED -> Color.Black
}

@Composable
internal fun htmlThemeShortLabel(theme: HtmlViewerTheme): String = when (theme) {
    HtmlViewerTheme.ORIGINAL -> stringResource(R.string.html_theme_original)
    HtmlViewerTheme.LIGHT -> stringResource(R.string.html_theme_light)
    HtmlViewerTheme.SEPIA -> stringResource(R.string.html_theme_sepia)
    HtmlViewerTheme.DARK -> stringResource(R.string.html_theme_dark)
    HtmlViewerTheme.AMOLED -> stringResource(R.string.html_theme_amoled)
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
