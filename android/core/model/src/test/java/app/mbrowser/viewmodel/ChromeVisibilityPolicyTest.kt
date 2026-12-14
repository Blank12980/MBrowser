package app.mbrowser.viewmodel

import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.CustomizationConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromeVisibilityPolicyTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun scrollAndDoubleTapRevealModesWorkAsExpected() {
        val scrollOrDouble = CustomizationConfig(
            chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            chromeToggleCooldownMs = 750,
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = scrollOrDouble,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = scrollOrDouble,
                currentlyHidden = true,
                tapCount = 2,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )

        val doubleOnly = scrollOrDouble.copy(chromeRevealMode = ChromeRevealMode.DOUBLE_TAP_ONLY)
        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = doubleOnly,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = doubleOnly,
                currentlyHidden = true,
                tapCount = 2,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
    }

    @Test
    fun tripleTapAndManualRevealModesBlockScrollUp() {
        val tripleOnly = CustomizationConfig(
            chromeRevealMode = ChromeRevealMode.TRIPLE_TAP_ONLY,
            chromeToggleCooldownMs = 750,
        )
        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = tripleOnly,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = tripleOnly,
                currentlyHidden = true,
                tapCount = 2,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = tripleOnly,
                currentlyHidden = true,
                tapCount = 3,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )

        val manualOnly = tripleOnly.copy(chromeRevealMode = ChromeRevealMode.MANUAL_ONLY)
        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = manualOnly,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = manualOnly,
                currentlyHidden = true,
                tapCount = 3,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
            )
        )
    }

    @Test
    fun cooldownBlocksRapidHideAndShowTransitionsAtBoundary() {
        val cfg = CustomizationConfig(
            chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            chromeToggleCooldownMs = 750,
        )
        assertTrue(ChromeVisibilityPolicy.isCooldownActive(nowMs = 1749L, lastTransitionMs = 1000L, cooldownMs = 750))
        assertFalse(ChromeVisibilityPolicy.isCooldownActive(nowMs = 1750L, lastTransitionMs = 1000L, cooldownMs = 750))
        assertFalse(ChromeVisibilityPolicy.isCooldownActive(nowMs = 1000L, lastTransitionMs = 1000L, cooldownMs = 0))

        assertFalse(
            ChromeVisibilityPolicy.shouldHideOnScrollDown(
                customization = cfg,
                currentlyHidden = false,
                nowMs = 1500L,
                lastTransitionMs = 1000L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldHideOnScrollDown(
                customization = cfg,
                currentlyHidden = false,
                nowMs = 1750L,
                lastTransitionMs = 1000L,
            )
        )

        assertFalse(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = cfg,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 1749L,
                lastTransitionMs = 1000L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldShowOnScrollUp(
                customization = cfg,
                currentlyHidden = true,
                manuallyHidden = false,
                nowMs = 1750L,
                lastTransitionMs = 1000L,
            )
        )
    }

    @Test
    fun singleTapHideRespectsSettingAndMultiTapSuppression() {
        val enabledCfg = CustomizationConfig(chromeHideOnSingleTap = true, chromeToggleCooldownMs = 500)
        assertFalse(
            ChromeVisibilityPolicy.shouldHideOnSingleTap(
                customization = enabledCfg,
                currentlyHidden = false,
                nowMs = 2000L,
                lastTransitionMs = 1000L,
                lastMultiTapMs = 1700L,
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldHideOnSingleTap(
                customization = enabledCfg,
                currentlyHidden = false,
                nowMs = 2200L,
                lastTransitionMs = 1000L,
                lastMultiTapMs = 1700L,
            )
        )

        val disabledCfg = enabledCfg.copy(chromeHideOnSingleTap = false)
        assertFalse(
            ChromeVisibilityPolicy.shouldHideOnSingleTap(
                customization = disabledCfg,
                currentlyHidden = false,
                nowMs = 3000L,
                lastTransitionMs = 1000L,
                lastMultiTapMs = 1000L,
            )
        )
    }

    @Test
    fun keepChromeHiddenOnSameHostAndStrictRevealModes() {
        val defaultCfg = CustomizationConfig(
            chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
            keepChromeHiddenOnSameHostNavigation = true,
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                customization = defaultCfg,
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://mangalib.me/ru/read/v1/c1?p=1",
                nextUrl = "https://www.mangalib.me/ru/read/v1/c2?p=1",
            )
        )
        assertFalse(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                customization = defaultCfg,
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://mangalib.me/ru/read/v1/c1",
                nextUrl = "https://example.org/other",
            )
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                customization = defaultCfg.copy(chromeRevealMode = ChromeRevealMode.TRIPLE_TAP_ONLY),
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://mangalib.me/ru/read/v1/c1",
                nextUrl = "https://example.org/other",
            )
        )
        assertFalse(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                customization = defaultCfg.copy(keepChromeHiddenOnSameHostNavigation = false),
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://mangalib.me/c1",
                nextUrl = "https://mangalib.me/c2",
            )
        )
    }

    @Test
    fun legacyCustomizationJsonDeserializesWithSafeDefaults() {
        val legacyJson = """{"homepageUrl":"https://example.org","autoHideChrome":true,"chromePinned":false}"""
        val decoded = json.decodeFromString<CustomizationConfig>(legacyJson)
        assertEquals(ChromeRevealMode.SCROLL_OR_DOUBLE_TAP, decoded.chromeRevealMode)
        assertEquals(750, decoded.chromeToggleCooldownMs)
        assertEquals(ChromeScrollSensitivity.MEDIUM, decoded.chromeScrollSensitivity)
        assertTrue(decoded.chromeHideOnSingleTap)
        assertTrue(decoded.keepChromeHiddenOnSameHostNavigation)
        assertFalse(decoded.pullToRefreshEnabled)
    }
}
