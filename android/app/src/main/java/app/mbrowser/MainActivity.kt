package app.mbrowser

import android.app.PictureInPictureParams
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.ContextCompat
import app.mbrowser.data.AppLanguage
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.AppShortcutsManager
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.ui.MBrowserRootScreen
import app.mbrowser.ui.screens.BrowserStartup
import app.mbrowser.ui.theme.LocalKeyboardOverlaysContent
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.ui.theme.resolveThemePalette
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.StartupPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoSession

class MainActivity : ComponentActivity() {
    private val viewModel: MBrowserViewModel by viewModels()
    private data class PendingAndroidPermission(
        val permissions: Array<String>,
        val callback: GeckoSession.PermissionDelegate.Callback,
    )
    private val pendingAndroidPermQueue = ArrayDeque<PendingAndroidPermission>()
    private var activeAndroidPermCallback: GeckoSession.PermissionDelegate.Callback? = null
    private var systemLocaleRevision by mutableIntStateOf(0)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.localizedContext(newBase))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (AppLocaleManager.language.value == AppLanguage.SYSTEM) {
            AppLocaleManager.refreshDefaultLocale(this)
            systemLocaleRevision += 1
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.isNotEmpty() && results.values.all { it }
        val cb = activeAndroidPermCallback
        activeAndroidPermCallback = null
        if (granted) cb?.grant() else cb?.reject()
        dispatchNextQueuedAndroidPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.geckoEngine.pageActions.attachActivity(this)
        configureAndroidPermissionCallback()
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            handleIncomingIntent(intent)
        }

        setContent {
            MainActivityContent()
        }
    }

    @androidx.compose.runtime.Composable
    private fun MainActivityContent() {
        val uiState by viewModel.uiState.collectAsState()
        val pluginsState by viewModel.plugins.pluginsState.collectAsState()
        val (theme, accent, overlayKeyboard) = remember {
            derivedStateOf {
                val cust = uiState.customization
                val pluginAccent = pluginsState.uiSnapshot.themeOverride?.accentColorHex.orEmpty()
                val effectiveAccent = cust.accentColorHex.ifBlank { pluginAccent }
                Triple(cust.theme, effectiveAccent, cust.keyboardOverlaysContent)
            }
        }.value
            val ready = viewModel.ready.collectAsState().value
            val startupPhase = viewModel.startupPhase.collectAsState().value
            val appLanguage by AppLocaleManager.language.collectAsState()
            val localeRev = systemLocaleRevision
            val localizedContext = remember(appLanguage, localeRev) {
                AppLocaleManager.localizedContext(this@MainActivity, appLanguage)
            }
            LaunchedEffect(appLanguage, localeRev) {
                withFrameNanos { }
                withContext(Dispatchers.IO) {
                    AppShortcutsManager.syncDynamicShortcuts(localizedContext)
                }
            }
            val fullscreenState = viewModel.mediaFind.fullscreenState.collectAsState().value
            val isFullscreenWindow = fullscreenState.isFullscreen || fullscreenState.inPip
            LaunchedEffect(isFullscreenWindow) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (isFullscreenWindow) {
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }
            val initialSensitive = remember(viewModel) {
                isSensitiveScreenState(viewModel.uiState.value)
            }
            val isSensitiveScreen = remember(viewModel) {
                viewModel.uiState.map(::isSensitiveScreenState).distinctUntilChanged()
            }.collectAsState(initial = initialSensitive).value
            LaunchedEffect(isSensitiveScreen) {
                if (isSensitiveScreen) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE,
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            ReportDrawnWhen { ready }
            val palette = resolveThemePalette(theme, isSystemInDarkTheme())
            ConfigureWindowAppearance(theme, palette.isDark, palette.canvas, overlayKeyboard)

            MBrowserTheme(preference = theme, accentColorHex = accent) {
                CompositionLocalProvider(
                    LocalContext provides localizedContext,
                    LocalConfiguration provides localizedContext.resources.configuration,
                    LocalResources provides localizedContext.resources,
                ) {
                    SplashScreenHost(ready = ready, overlayKeyboard = overlayKeyboard, startupPhase = startupPhase)
                }
            }
    }

    private fun configureAndroidPermissionCallback() {
        viewModel.geckoEngine.onRequestAndroidPermissions = { permissions, callback ->
            val allGranted = permissions.all {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
            if (allGranted) {
                callback.grant()
            } else {
                pendingAndroidPermQueue.addLast(PendingAndroidPermission(permissions.clone(), callback))
                if (activeAndroidPermCallback == null) {
                    dispatchNextQueuedAndroidPermission()
                }
            }
        }
    }

    private fun dispatchNextQueuedAndroidPermission() {
        while (activeAndroidPermCallback == null && pendingAndroidPermQueue.isNotEmpty()) {
            val next = pendingAndroidPermQueue.removeFirst()
            val allGranted = next.permissions.all {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
            if (allGranted) {
                next.callback.grant()
            } else {
                activeAndroidPermCallback = next.callback
                permissionLauncher.launch(next.permissions)
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun ConfigureWindowAppearance(
        theme: ThemePreference,
        isDark: Boolean,
        canvasColor: Color,
        overlayKeyboard: Boolean,
    ) {
        LaunchedEffect(overlayKeyboard) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(
                if (overlayKeyboard) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            )
        }
        DisposableEffect(isDark, canvasColor, theme) {
            val barStyle = if (isDark) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            }
            enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            window.decorView.setBackgroundColor(canvasColor.toArgb())
            viewModel.geckoEngine.setPreferredColorScheme(if (theme == ThemePreference.SYSTEM) null else isDark)
            onDispose {}
        }
    }

    @androidx.compose.runtime.Composable
    private fun SplashScreenHost(ready: Boolean, overlayKeyboard: Boolean, startupPhase: StartupPhase) {
        val reducedMotion = LocalReducedMotion.current
        val splashEasing = CubicBezierEasing(SPLASH_EASE_X1, 1f, SPLASH_EASE_X2, 1f)
        val exitDuration = if (reducedMotion) 0 else SPLASH_EXIT_MS
        Box(Modifier.fillMaxSize()) {
            if (ready) {
                // A restored page can request the lazy runtime immediately. Home gets its first frame first.
                LaunchedEffect(viewModel) {
                    withFrameNanos { }
                    viewModel.geckoEngine.warmupRuntime()
                }
                CompositionLocalProvider(LocalKeyboardOverlaysContent provides overlayKeyboard) {
                    MBrowserRootScreen(viewModel = viewModel)
                }
            }
            AnimatedVisibility(
                visible = !ready,
                exit = fadeOut(tween(durationMillis = exitDuration, easing = splashEasing)) +
                    scaleOut(targetScale = 1.04f, animationSpec = tween(durationMillis = exitDuration, easing = splashEasing)),
            ) {
                BrowserStartup(startupPhase)
            }
        }
    }

    private companion object {
        const val SPLASH_EXIT_MS = 160
        const val SPLASH_EASE_X1 = 0.23f
        const val SPLASH_EASE_X2 = 0.32f
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        AppLocaleManager.syncFromSystemIfNeeded(this)
        viewModel.onAppForegrounded()
    }

    override fun onStop() {
        super.onStop()
        viewModel.integrations.lockAllOnBackground()
        viewModel.onAppBackgrounded()
    }

    override fun onDestroy() {
        activeAndroidPermCallback?.reject()
        activeAndroidPermCallback = null
        while (pendingAndroidPermQueue.isNotEmpty()) {
            pendingAndroidPermQueue.removeFirst().callback.reject()
        }
        viewModel.geckoEngine.onRequestAndroidPermissions = null
        viewModel.geckoEngine.pageActions.attachActivity(null)
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (viewModel.mediaFind.canEnterPipNow()) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(viewModel.mediaFind.pipAspectRatio())
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        viewModel.mediaFind.setPictureInPictureMode(isInPictureInPictureMode)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Never discard sessions on UI_HIDDEN (20) or normal BACKGROUND (40) transitions (e.g. switching to Telegram).
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            viewModel.maintenance.handleBackgroundCacheTrim()
            return
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE || isRunningTrimLevel(level)) {
            val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            viewModel.maintenance.handleMemoryPressure(aggressive = aggressive)
        }
    }

    @Suppress("DEPRECATION")
    private fun isRunningTrimLevel(level: Int): Boolean =
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL

    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.maintenance.handleMemoryPressure(aggressive = true)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            DownloadNotifications.OPEN_OFFLINE_AGENT_MODELS -> viewModel.downloads.openOfflineAgentModels()
            DownloadNotifications.OPEN_MODEL_CATALOG -> viewModel.downloads.openModelCatalogFromNotification()
            DownloadNotifications.OPEN_DOWNLOADS -> viewModel.downloads.openDownloadsFromNotification()
            AppShortcutsManager.ACTION_NEW_PRIVATE_TAB,
            AppShortcutsManager.ACTION_OPEN_ASSISTANT,
            AppShortcutsManager.ACTION_OPEN_LIBRARY -> viewModel.integrations.handleShortcutAction(action)
            Intent.ACTION_SEND -> handleShareIntent(intent)
            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
                viewModel.integrations.handleProcessText(selected)
            }
            Intent.ACTION_VIEW -> handleViewIntent(intent)
        }
    }

    private fun handleShareIntent(intent: Intent) {
        val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (streamUri != null) {
            if (!isUntrustedIncomingUri(streamUri, packageName)) {
                viewModel.docs.openDocumentFromUri(streamUri)
            }
            return
        }
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        viewModel.integrations.handleSharedText(sharedText)
    }

    private fun handleViewIntent(intent: Intent) {
        val data = intent.data ?: return
        if (data.scheme.equals("content", ignoreCase = true)) {
            if (!isUntrustedIncomingUri(data, packageName)) {
                viewModel.docs.openDocumentFromUri(data)
            }
            return
        }
        val incomingUrl = intent.dataString?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        val hasValidToken = AppShortcutsManager.isValidInternalShortcutToken(
            this,
            intent.getStringExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_TOKEN),
        )
        val profileId = if (hasValidToken) {
            intent.getStringExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_PROFILE_ID)
        } else {
            null
        }
        val incognito = if (hasValidToken && intent.hasExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO)) {
            intent.getBooleanExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO, false)
        } else null
        viewModel.tabs.openExternalUrl(incomingUrl, profileId = profileId, incognito = incognito)
    }
}

internal fun isSensitiveScreenState(state: MBrowserUiState): Boolean =
    state.activeTab.incognito ||
        (state.activeScreen == MBrowserScreen.TABS && state.activeTabsCollection == 1) ||
        (state.activeScreen == MBrowserScreen.LIBRARY && state.activeLibraryTab == LibrarySubTab.PASSWORDS) ||
        state.activeScreen in SENSITIVE_MBROWSER_SCREENS

private val SENSITIVE_MBROWSER_SCREENS = setOf(
    MBrowserScreen.MODELS,
    MBrowserScreen.PRIVACY,
    MBrowserScreen.BACKUP,
    MBrowserScreen.AI_HUB,
    MBrowserScreen.AI_STATS,
    MBrowserScreen.AI_REQUEST_DETAIL,
    MBrowserScreen.DEVELOPER_LOGS,
)

internal fun isAndroidPermissionResultGranted(results: Map<String, Boolean>): Boolean =
    results.isNotEmpty() && results.values.all { it }

internal fun isUntrustedIncomingUri(uri: Uri, ownPackageName: String): Boolean {
    val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT) ?: return true
    if (scheme != "content") return true
    if (!uri.authority.equals("$ownPackageName.fileprovider", ignoreCase = true)) return false
    val rawSegments = uri.encodedPath?.removePrefix("/")?.split('/').orEmpty()
    val decodedSegments = uri.pathSegments.orEmpty()
    val hasValidShape = rawSegments.size >= 2 &&
        decodedSegments.size >= 2 &&
        rawSegments.size == decodedSegments.size &&
        rawSegments.first() == "shared" &&
        decodedSegments.first() == "shared"
    if (!hasValidShape) return true
    return rawSegments.zip(decodedSegments).any { (raw, decoded) ->
        !isSafeSharedPathSegment(raw, decoded)
    }
}

private fun isSafeSharedPathSegment(raw: String, decoded: String): Boolean {
    val rawLower = raw.lowercase(java.util.Locale.ROOT)
    val badRaw = raw.isEmpty() || raw == "." || raw == ".." || raw.contains("..") ||
        rawLower.contains("%2f") || rawLower.contains("%5c") || rawLower.contains("%2e%2e")
    val badDecoded = decoded.isEmpty() || decoded == "." || decoded == ".." ||
        decoded.contains("..") || decoded.contains('/') || decoded.contains('\\')
    return !badRaw && !badDecoded
}
