package app.mbrowser

import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.MBrowserRootScreen
import app.mbrowser.ui.theme.MBrowserColors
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

        setContent {
            val appearance = remember(viewModel) {
                viewModel.uiState.map { it.customization.theme to it.customization.accentColorHex }.distinctUntilChanged()
            }
            val initial = viewModel.uiState.value.customization
            val (theme, accent) = appearance.collectAsState(initial.theme to initial.accentColorHex).value
            val ready = viewModel.ready.collectAsState().value
            ReportDrawnWhen { ready }
            val systemDark = isSystemInDarkTheme()
            val palette = resolveThemePalette(theme, systemDark)

            SideEffect {
                val barStyle = if (palette.isDark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                viewModel.geckoEngine.setPreferredColorScheme(
                    if (theme == ThemePreference.SYSTEM) null else palette.isDark
                )
            }

            MBrowserTheme(
                preference = theme,
                accentColorHex = accent,
            ) {
                if (ready) {
                    MBrowserRootScreen(viewModel = viewModel)
                } else {
                    Box(Modifier.fillMaxSize().background(MBrowserColors.canvas), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MBrowserColors.accent)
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
        // TRIM_MEMORY_UI_HIDDEN (20) fires on every normal app minimize — do NOT discard active sessions for it.
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            viewModel.handleMemoryPressure(aggressive = aggressive)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.handleMemoryPressure(aggressive = true)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val incomingUrl = intent?.dataString?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        viewModel.openExternalUrl(incomingUrl)
    }
}
