package app.mbrowser.engine

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AppLanguage
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SiteProxyRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeckoExtensionConfigBuilderTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppLocaleManager.resetForTests()
    }

    @After
    fun tearDown() {
        AppLocaleManager.resetForTests()
    }

    @Test
    fun buildConfigPayloadAssemblesAdblockProxyUiLangZoomAndIncognitoPolicies() {
        val state = GeckoSharedRuntimeState(
            mainHandler = Handler(Looper.getMainLooper()),
            uploadStagingExecutor = Executors.newSingleThreadExecutor(),
        )
        val builder = GeckoExtensionConfigBuilder(state)
        val socks = ProxyProfile("p-socks", "Tor", ProxyProtocol.SOCKS5, "127.0.0.1", 9050)
        val http = ProxyProfile("p-http", "Corp", ProxyProtocol.HTTP, "10.0.0.2", 8080, "u", "p")
        val bundle = AdBlockActiveBundle(
            adguardRules = listOf("||tracker.example^", "@@||allowed.tracker.example^", "example.org##.ad-box"),
            ublockRules = listOf("||pixel.example^"),
            adguardFiles = emptyList(),
            ublockFiles = emptyList(),
            hasDownloadedLists = true,
            fingerprint = "fp-1",
            cacheDirPath = "/tmp",
        )
        val tabs = listOf(
            BrowserTabState(id = "t1", profileId = "default", url = "https://news.example.org"),
            BrowserTabState(
                id = "t-incog",
                profileId = "default",
                url = "https://private.example.org",
                incognito = true,
                incognitoProxyEnabled = true,
                desktopMode = true,
            ),
        )
        state.visibleTabId = "t-incog"

        val payload = builder.buildConfigPayload(
            adBlock = AdBlockConfig(
                adGuardEnabled = true,
                uBlockEnabled = true,
                customRules = listOf("||custom.ads.example^", "##.popup-ad"),
            ),
            proxyProfiles = listOf(socks, http),
            siteRules = listOf(SiteProxyRule(id = "r1", domainPattern = "example.org", proxyProfileId = http.id)),
            globalProxyId = "direct",
            incognitoDefaultProxyId = socks.id,
            proxyKillSwitch = true,
            tabs = tabs,
            fingerprint = FingerprintConfig(sendDnt = true, sendGpc = true, blockThirdPartyCookies = true),
            siteCachedImageHosts = listOf("cdn.example.org"),
            cachedImagesDefault = true,
            subscriptionBundle = bundle,
            siteZoomLevels = mapOf("EXAMPLE.ORG" to 999, "tiny.org" to 10),
        )

        val cfg = payload.getJSONObject("config")
        assertEquals("en", cfg.getString("uiLang"))
        assertTrue(cfg.getBoolean("cachedImagesDefault"))
        assertEquals(200, cfg.getJSONObject("siteZoomLevels").getInt("example.org"))
        assertEquals(50, cfg.getJSONObject("siteZoomLevels").getInt("tiny.org"))

        val adblock = cfg.getJSONObject("adblock")
        assertTrue(adblock.getBoolean("hasRustSubscriptions"))
        assertTrue(adblock.getString("cosmeticCss").contains(".popup-ad"))
        assertTrue("tracker.example" in builder.fastBlockedHosts)

        val proxy = cfg.getJSONObject("proxy")
        assertTrue(proxy.getBoolean("killSwitch"))
        assertTrue(proxy.getBoolean("hasAnyIncognitoTabs"))
        assertTrue(proxy.getBoolean("incognitoActiveProxyEnabled"))
        assertTrue(builder.hasActiveProxyConfig)
        assertEquals(1, proxy.getJSONArray("siteRules").length())

        AppLocaleManager.setLanguage(app, AppLanguage.RUSSIAN)
        val ruPayload = builder.buildConfigPayload(
            adBlock = AdBlockConfig(),
            proxyProfiles = emptyList(),
            siteRules = emptyList(),
            globalProxyId = "direct",
            incognitoDefaultProxyId = "direct",
            proxyKillSwitch = false,
            tabs = emptyList(),
            fingerprint = FingerprintConfig(),
            siteCachedImageHosts = emptyList(),
            cachedImagesDefault = false,
        )
        assertEquals("ru", ruPayload.getJSONObject("config").getString("uiLang"))
        assertFalse(builder.hasActiveProxyConfig)
    }
}
