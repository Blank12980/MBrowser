package app.mbrowser.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.mbrowser.R
import app.mbrowser.engine.HtmlViewerTheme
import app.mbrowser.engine.HtmlViewportMode
import app.mbrowser.engine.clampHtmlZoomPercent
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

internal const val SANDBOX_BASE_URL = "about:blank"
private const val HTTP_FORBIDDEN = 403
private const val COLOR_SEPIA_BG = 0xFFF5ECD7L
private const val COLOR_DARK_BG = 0xFF14171CL

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SandboxedHtmlWebView(
    preparedHtml: String,
    allowJavaScript: Boolean,
    viewportMode: HtmlViewportMode,
    zoomPercent: Int,
    theme: HtmlViewerTheme,
    reloadNonce: Int,
    pendingAnchorId: String?,
    onAnchorConsumed: () -> Unit,
    onWebViewReady: (WebView?) -> Unit,
    onNavStateChanged: (Boolean, Boolean) -> Unit,
    onFindMatchesChanged: (Int, Int) -> Unit,
    onExternalLinkTapped: (String) -> Unit,
    onBlockedLinkTapped: () -> Unit,
) {
    val currentOnAnchorConsumed by rememberUpdatedState(onAnchorConsumed)
    val currentOnWebViewReady by rememberUpdatedState(onWebViewReady)
    val currentOnNavStateChanged by rememberUpdatedState(onNavStateChanged)
    val currentOnFindMatchesChanged by rememberUpdatedState(onFindMatchesChanged)
    val currentOnExternalLinkTapped by rememberUpdatedState(onExternalLinkTapped)
    val currentOnBlockedLinkTapped by rememberUpdatedState(onBlockedLinkTapped)
    val currentAllowJs by rememberUpdatedState(allowJavaScript)
    val currentPendingAnchor by rememberUpdatedState(pendingAnchorId)

    var lastLoadedHtml by remember { mutableStateOf<String?>(null) }
    var lastLoadedMeta by remember { mutableStateOf("") }
    var activeWebView by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose { currentOnWebViewReady(null) }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize().background(htmlCanvasBackground(theme)),
        factory = { ctx ->
            WebView(ctx).apply {
                configureSandboxedHtmlWebView(this, allowJavaScript, viewportMode, zoomPercent)
                setFindListener { active, count, _ -> currentOnFindMatchesChanged(active, count) }
                webViewClient = SandboxedHtmlWebViewClient(
                    onNavStateChanged = { view ->
                        currentOnNavStateChanged(view.canGoBack(), view.canGoForward())
                        val anchor = currentPendingAnchor
                        if (!anchor.isNullOrEmpty()) {
                            navigateToHtmlAnchor(view, anchor, currentAllowJs)
                            currentOnAnchorConsumed()
                        }
                    },
                    onExternalLink = { url -> currentOnExternalLinkTapped(url) },
                    onBlockedLink = { currentOnBlockedLinkTapped() },
                    onAnchorLink = { anchor -> navigateToHtmlAnchor(this, anchor, currentAllowJs) },
                )
                activeWebView = this
                currentOnWebViewReady(this)
            }
        },
        update = { web ->
            configureSandboxedHtmlWebView(web, allowJavaScript, viewportMode, zoomPercent)
            val metaKey = "$reloadNonce|$allowJavaScript|${viewportMode.name}"
            if (lastLoadedMeta != metaKey || lastLoadedHtml != preparedHtml) {
                lastLoadedMeta = metaKey
                lastLoadedHtml = preparedHtml
                web.loadDataWithBaseURL(SANDBOX_BASE_URL, preparedHtml, "text/html", "UTF-8", null)
            } else if (!pendingAnchorId.isNullOrEmpty()) {
                navigateToHtmlAnchor(web, pendingAnchorId, allowJavaScript)
                currentOnAnchorConsumed()
            }
        },
        onRelease = { web ->
            if (activeWebView === web) activeWebView = null
            currentOnWebViewReady(null)
            web.stopLoading()
            web.loadUrl(SANDBOX_BASE_URL)
            web.destroy()
        },
    )
}

internal fun navigateToHtmlAnchor(webView: WebView, anchorId: String, allowJavaScript: Boolean) {
    if (allowJavaScript) {
        val quoted = JSONObject.quote(anchorId)
        webView.evaluateJavascript(
            "document.getElementById($quoted)?.scrollIntoView({behavior:'smooth',block:'start'});",
            null,
        )
    }
    // Without JS, loading about:blank#<anchor> replaces the loadDataWithBaseURL document with a blank page.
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
        blockNetworkLoads = true
        blockNetworkImage = true
        databaseEnabled = false
        domStorageEnabled = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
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
    private val onAnchorLink: (String) -> Unit = {},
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
        if (!request.isForMainFrame) return true
        val uri = request.url ?: return true
        val raw = uri.toString()
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        return when {
            raw.startsWith("$SANDBOX_BASE_URL#") -> {
                val anchor = raw.substringAfter('#')
                if (anchor.isNotEmpty()) onAnchorLink(anchor)
                true
            }
            raw == SANDBOX_BASE_URL -> false
            scheme == "http" || scheme == "https" -> {
                if (request.hasGesture()) onExternalLink(raw)
                true
            }
            else -> {
                onBlockedLink()
                true
            }
        }
    }
}

internal fun htmlCanvasBackground(theme: HtmlViewerTheme): Color = when (theme) {
    HtmlViewerTheme.ORIGINAL, HtmlViewerTheme.LIGHT -> Color.White
    HtmlViewerTheme.SEPIA -> Color(COLOR_SEPIA_BG)
    HtmlViewerTheme.DARK -> Color(COLOR_DARK_BG)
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

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

@Composable
internal fun HtmlFindMatchStrip(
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
internal fun ExternalLinkConfirmBanner(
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
        border = BorderStroke(1.dp, c.divider),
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
