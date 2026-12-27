package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class SystemBackupUpdateDevUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupSyncMemoryUpdateAppearanceProfilesDeveloperAndBiometricRender() = withReadyTestViewModel { _, vm ->
        val baseState = vm.uiState.value
        var step by mutableIntStateOf(0)
        var unlocked = false

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> DataBackupScreen(vm, onBack = { Unit })
                        1 -> Column(Modifier.verticalScroll(rememberScrollState())) {
                            CloudSyncSection(baseState, vm)
                        }
                        2 -> DataMemoryScreen(baseState, vm, onBack = { Unit })
                        3 -> UpdateCenterScreen(baseState, vm, onBack = { Unit })
                        4 -> AppearanceSubScreen(baseState, vm, onBack = { Unit })
                        5 -> ProfilesSubScreen(baseState, vm, onBack = { Unit })
                        6 -> ProfilesCustomizationScreen(baseState, vm, onBack = { Unit })
                        7 -> DeveloperHubScreen(baseState, vm, onBack = { Unit })
                        8 -> DeveloperLogsScreen(baseState, vm, onBack = { Unit })
                        9 -> DeveloperStressScreen(baseState, vm, onBack = { Unit })
                        10 -> DeveloperDiagnosticsScreen(baseState, vm, onBack = { Unit })
                        11 -> BiometricLockGate(
                            title = "Vault Locked",
                            subtitle = "Authenticate to view secrets",
                            onUnlock = { unlocked = true },
                        )
                    }
                }
            }
        }
        (0..11).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(composeRule.onAllNodesWithText("Vault Locked").fetchSemanticsNodes().isNotEmpty())
        assertTrue(!unlocked)
    }
}
