package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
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
class PrivacyProxyAndDialogsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privacyProxyScreenTabsSheetsAndSiteDialogsRender() = withReadyTestViewModel { _, vm ->
        val sampleProxy = ProxyProfile(
            id = "p-test-1",
            name = "Test SOCKS5",
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = 1080,
            testStatus = "Verified",
            reachable = true,
            latencyMs = 42,
        )
        val rawState = vm.uiState.value
        val updatedTabs = rawState.tabs.map { tab ->
            if (tab.id == rawState.activeTabId) tab.copy(url = "https://example.com/article") else tab
        }
        val baseState = rawState.copy(
            proxyProfiles = rawState.proxyProfiles + sampleProxy,
            tabs = updatedTabs,
        )
        var step by mutableIntStateOf(0)
        var ruleDraft by mutableStateOf("||ads.example^")
        var hostDraft by mutableStateOf("news.example.com")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> PrivacyProxyScreen(baseState.copy(activePrivacyTab = 0), vm, onBack = { Unit }, onOpenSiteInfo = { Unit })
                        1 -> PrivacyProxyScreen(baseState.copy(activePrivacyTab = 1), vm, onBack = { Unit }, onOpenSiteInfo = { Unit })
                        2 -> PrivacyProxyScreen(baseState.copy(activePrivacyTab = 2), vm, onBack = { Unit }, onOpenSiteInfo = { Unit })
                        3 -> PrivacyProxyScreen(baseState.copy(activePrivacyTab = 3), vm, onBack = { Unit }, onOpenSiteInfo = { Unit })
                        4 -> PrivacyProxyScreen(baseState.copy(activePrivacyTab = 4), vm, onBack = { Unit }, onOpenSiteInfo = { Unit })
                        5 -> Column(Modifier.verticalScroll(rememberScrollState())) {
                            PrivacyFingerprintTabContent(baseState, vm)
                            PrivacySitePermissionHostCard("example.com", "news.example.com", hostDraft, { hostDraft = it }, { Unit }, { hostDraft = "" })
                            PrivacySitePermissionTogglesCard(baseState, "example.com", vm)
                            PrivacyAdBlockSettingsCard(baseState, ruleDraft, { ruleDraft = it }, { ruleDraft = "" }, vm)
                            TorTransportCard(baseState, vm)
                        }
                        6 -> ProxyProfileDetailSheet(baseState, sampleProxy, vm, onDismiss = { Unit })
                        7 -> AddProxyProfileSheet(vm, onDismiss = { Unit })
                        8 -> AddSiteProxyRuleSheet(baseState, vm, onDismiss = { Unit })
                        9 -> ProxyCurrentSiteDialog(baseState, vm, onDismiss = { Unit })
                        10 -> SiteInfoDialog(baseState, vm, onDismiss = { Unit }, onOpenProxyCurrentSite = { Unit })
                        11 -> ReaderSettingsDialog(baseState, vm, onDismiss = { Unit })
                    }
                }
            }
        }
        (0..11).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(composeRule.onAllNodesWithText("Done", substring = true).fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Готово", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
