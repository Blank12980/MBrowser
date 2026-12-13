package app.mbrowser

import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.WindowManager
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.ui.MBrowserRootScreen
import app.mbrowser.ui.screens.BrowserStartup
import app.mbrowser.ui.theme.LocalKeyboardOverlaysContent
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.ui.theme.resolveThemePalette
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.StartupPhase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.mozilla.geckoview.GeckoSession

class MainActivity : ComponentActivity() {
    private val viewModel: MBrowserViewModel by viewModels()
    private var pendingAndroidPermCallback: GeckoSession.PermissionDelegate.Callback? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        val cb = pendingAndroidPermCallback
        pendingAndroidPermCallback = null
        if (granted) cb?.grant() else cb?.reject()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.mbrowser.engine.DataBackupEngine.applyPendingRestoreIfPresent(applicationContext)
        enableEdgeToEdge()
        configureAndroidPermissionCallback()
        handleIncomingIntent(intent)

        val initial = viewModel.uiState.value.customization
        setContent {
            val appearance = remember(viewModel) {
                viewModel.uiState.map {
                    Triple(it.customization.theme, it.customization.accentColorHex, it.customization.keyboardOverlaysContent)
                }.distinctUntilChanged()
            }
            val (theme, accent, overlayKeyboard) = appearance.collectAsState(
                Triple(initial.theme, initial.accentColorHex, initial.keyboardOverlaysContent),
            ).value
            val ready = viewModel.ready.collectAsState().value
            val startupPhase = viewModel.startupPhase.collectAsState().value
            val isSensitiveScreen = remember(viewModel) {
                viewModel.uiState.map {
                    it.activeTab.incognito ||
                        (it.activeScreen == MBrowserScreen.LIBRARY && it.activeLibraryTab == LibrarySubTab.PASSWORDS)
                }.distinctUntilChanged()
            }.collectAsState(initial = false).value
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
                pendingAndroidPermCallback?.reject()
                pendingAndroidPermCallback = callback
                permissionLauncher.launch(permissions)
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
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppForegrounded()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Never discard sessions on UI_HIDDEN (20) or normal BACKGROUND (40) transitions (e.g. switching to Telegram).
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) return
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
        if (intent?.action == DownloadNotifications.OPEN_OFFLINE_AGENT_MODELS) {
            viewModel.downloads.openOfflineAgentModels()
            return
        }
        if (intent?.action == DownloadNotifications.OPEN_MODEL_CATALOG) {
            viewModel.downloads.openModelCatalogFromNotification()
            return
        }
        if (intent?.action == DownloadNotifications.OPEN_DOWNLOADS) {
            viewModel.downloads.openDownloadsFromNotification()
            return
        }
        val data = intent?.data ?: return
        if (data.scheme == "content" && intent.action == Intent.ACTION_VIEW) {
            viewModel.docs.openDocumentFromUri(data)
            return
        }
        val incomingUrl = intent.dataString?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        val profileId = intent.getStringExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_PROFILE_ID)
        val incognito = if (intent.hasExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO)) {
            intent.getBooleanExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO, false)
        } else null
        viewModel.tabs.openExternalUrl(incomingUrl, profileId = profileId, incognito = incognito)
    }
}
