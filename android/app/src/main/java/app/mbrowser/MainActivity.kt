package app.mbrowser

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import app.mbrowser.ui.MBrowserRootScreen
import app.mbrowser.ui.theme.MBrowserTheme
import app.mbrowser.viewmodel.MBrowserViewModel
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
                pendingAndroidPermCallback = callback
                permissionLauncher.launch(permissions)
            }
        }

        handleIncomingIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()
            MBrowserTheme(
                preference = state.customization.theme,
                accentColorHex = state.customization.accentColorHex,
            ) {
                MBrowserRootScreen(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val incomingUrl = intent?.dataString?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return
        viewModel.navigateToInput(incomingUrl)
    }
}
