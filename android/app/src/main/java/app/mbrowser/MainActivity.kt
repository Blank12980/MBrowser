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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import app.mbrowser.viewmodel.MBrowserViewModel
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
            ReportDrawnWhen { ready }
            val systemDark = isSystemInDarkTheme()
            val palette = resolveThemePalette(theme, systemDark)

            LaunchedEffect(overlayKeyboard) {
                @Suppress("DEPRECATION")
                window.setSoftInputMode(
                    if (overlayKeyboard) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                    else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                )
            }
            DisposableEffect(palette.isDark, palette.canvas, theme) {
                val barStyle = if (palette.isDark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                window.decorView.setBackgroundColor(palette.canvas.toArgb())
                viewModel.geckoEngine.setPreferredColorScheme(
                    if (theme == ThemePreference.SYSTEM) null else palette.isDark
                )
                onDispose {}
            }

            MBrowserTheme(
                preference = theme,
                accentColorHex = accent,
            ) {
                val reducedMotion = LocalReducedMotion.current
                // Заставку держим только при холодном старте. Если ViewModel уже готов (активность
                // пересоздана при живом процессе), искусственная пауза только задерживает контент.
                val readyAtLaunch = remember { viewModel.ready.value }
                var minSplashElapsed by remember { mutableStateOf(readyAtLaunch) }
                LaunchedEffect(Unit) {
                    if (!readyAtLaunch) {
                        kotlinx.coroutines.delay(760L)
                        minSplashElapsed = true
                    }
                }
                val showStartupSplash = !ready || (!reducedMotion && !minSplashElapsed)
                Box(Modifier.fillMaxSize()) {
                    if (ready) {
                        CompositionLocalProvider(LocalKeyboardOverlaysContent provides overlayKeyboard) {
                            MBrowserRootScreen(viewModel = viewModel)
                        }
                    }
                    AnimatedVisibility(
                        visible = showStartupSplash,
                        exit = fadeOut(
                            tween(
                                durationMillis = if (reducedMotion) 0 else 220,
                                easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f),
                            ),
                        ) + scaleOut(
                            targetScale = 1.04f,
                            animationSpec = tween(
                                durationMillis = if (reducedMotion) 0 else 220,
                                easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f),
                            ),
                        ),
                    ) {
                        BrowserStartup(startupPhase)
                    }
                }
            }
        }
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
            viewModel.handleMemoryPressure(aggressive = aggressive)
        }
    }

    @Suppress("DEPRECATION")
    private fun isRunningTrimLevel(level: Int): Boolean =
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL

    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.handleMemoryPressure(aggressive = true)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == DownloadNotifications.OPEN_OFFLINE_AGENT_MODELS) {
            viewModel.openOfflineAgentModels()
            return
        }
        if (intent?.action == DownloadNotifications.OPEN_MODEL_CATALOG) {
            viewModel.openModelCatalogFromNotification()
            return
        }
        if (intent?.action == DownloadNotifications.OPEN_DOWNLOADS) {
            viewModel.openDownloadsFromNotification()
            return
        }
        val data = intent?.data ?: return
        if (data.scheme == "content" && intent.action == Intent.ACTION_VIEW) {
            viewModel.openDocumentFromUri(data)
            return
        }
        val incomingUrl = intent.dataString?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        val profileId = intent.getStringExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_PROFILE_ID)
        val incognito = if (intent.hasExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO)) {
            intent.getBooleanExtra(app.mbrowser.engine.MBrowserGeckoEngine.EXTRA_SHORTCUT_INCOGNITO, false)
        } else null
        viewModel.openExternalUrl(incomingUrl, profileId = profileId, incognito = incognito)
    }
}
