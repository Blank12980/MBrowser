package app.mbrowser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalKeysTest {
    @Test
    fun newTabTitleAndHomeDetectionCoverBilingualAndIncognitoCases() {
        assertTrue(NewTabTitleUtil.isDefaultNewTabTitle(""))
        assertTrue(NewTabTitleUtil.isDefaultNewTabTitle("  New tab "))
        assertTrue(NewTabTitleUtil.isDefaultNewTabTitle("новая вкладка"))
        assertTrue(NewTabTitleUtil.isDefaultNewTabTitle("Incognito", incognito = true))
        assertTrue(NewTabTitleUtil.isDefaultNewTabTitle("инкогнито", incognito = true))
        assertFalse(NewTabTitleUtil.isDefaultNewTabTitle("Incognito", incognito = false))
        assertFalse(NewTabTitleUtil.isDefaultNewTabTitle("Docs"))

        val explicitHome = BrowserTabState(id = "1", profileId = "default", title = "Anything", url = "https://a.test", isNewTabHome = true)
        assertTrue(NewTabTitleUtil.isNewTabHome(explicitHome, "about:blank"))
        val implicitHome = BrowserTabState(id = "2", profileId = "default", title = "New tab", url = "about:blank", isNewTabHome = false)
        assertTrue(NewTabTitleUtil.isNewTabHome(implicitHome, "about:blank"))
        val normalTab = BrowserTabState(id = "3", profileId = "default", title = "New tab", url = "https://a.test", isNewTabHome = false)
        assertFalse(NewTabTitleUtil.isNewTabHome(normalTab, "about:blank"))
    }

    @Test
    fun wallpaperShelvesAndStatusNormalizersHandleLegacyRuAndEnInputs() {
        assertEquals(HomeWallpaperPresets.COAST, HomeWallpaperPresets.normalize("Берег"))
        assertEquals(HomeWallpaperPresets.CONTOURS, HomeWallpaperPresets.normalize("contours"))
        assertEquals(HomeWallpaperPresets.CUSTOM_IMAGE, HomeWallpaperPresets.normalize("Custom Image"))
        assertEquals(HomeWallpaperPresets.CUSTOM_IMAGE, HomeWallpaperPresets.normalize("своё изображение"))
        assertEquals(HomeWallpaperPresets.COAST, HomeWallpaperPresets.normalize("unknown"))

        assertEquals(HomeWallpaperPositions.TOP, HomeWallpaperPositions.normalize("Сверху"))
        assertEquals(HomeWallpaperPositions.CENTER, HomeWallpaperPositions.normalize("по центру"))
        assertEquals(HomeWallpaperPositions.BOTTOM, HomeWallpaperPositions.normalize("bottom"))
        assertEquals(HomeWallpaperPositions.CENTER, HomeWallpaperPositions.normalize("?"))

        assertEquals(HomeTextPanelStyles.FROM_THEME, HomeTextPanelStyles.normalize("из темы"))
        assertEquals(HomeTextPanelStyles.LIGHT, HomeTextPanelStyles.normalize("light"))
        assertEquals(HomeTextPanelStyles.DARK, HomeTextPanelStyles.normalize("тёмная"))
        assertEquals(HomeTextPanelStyles.DARK, HomeTextPanelStyles.normalize("темная"))
        assertEquals(HomeTextPanelStyles.HIDDEN, HomeTextPanelStyles.normalize("скрыта"))
        assertEquals(HomeTextPanelStyles.FROM_THEME, HomeTextPanelStyles.normalize("fallback"))

        assertTrue(BookShelves.matches(BookShelves.READING, "Reading"))
        assertTrue(BookShelves.matches(BookShelves.WANT_TO_READ, "Want to Read"))
        assertTrue(BookShelves.matches(BookShelves.READ, "Finished"))
        assertEquals("custom", BookShelves.canonicalKey("  Custom "))

        assertEquals(24L, AiStatsPeriod.LAST_24H.hours)
        assertEquals(168L, AiStatsPeriod.LAST_7D.hours)
        assertEquals(720L, AiStatsPeriod.LAST_30D.hours)
        assertEquals(null, AiStatsPeriod.ALL_TIME.hours)
        assertEquals(3, AiLogStatusFilter.entries.size)
        assertTrue(AiLogStatusHelper.isError("Ошибка"))
        assertTrue(AiLogStatusHelper.isError("ERROR"))
        assertFalse(AiLogStatusHelper.isError("ok"))
        assertTrue(AiLogStatusHelper.isCached("Из кэша"))
        assertTrue(AiLogStatusHelper.isCached("cached"))
        assertFalse(AiLogStatusHelper.isCached("live"))
    }

    @Test
    fun historyStressProxyAndImageFormatEnumsParseWireAndLegacyStrings() {
        assertEquals(HistoryClearPeriod.LAST_HOUR, HistoryClearPeriod.fromRaw("последний час"))
        assertEquals(HistoryClearPeriod.LAST_HOUR, HistoryClearPeriod.fromRaw("last_hour"))
        assertEquals(HistoryClearPeriod.TODAY, HistoryClearPeriod.fromRaw("today"))
        assertEquals(HistoryClearPeriod.ALL, HistoryClearPeriod.fromRaw("forever"))

        assertEquals(StressScenario.MIXED, StressScenario.fromWireOrLegacy("смешанный"))
        assertEquals(StressScenario.ADBLOCK, StressScenario.fromWireOrLegacy("adblock"))
        assertEquals(StressScenario.CLEAN_URL, StressScenario.fromWireOrLegacy("clean_url"))
        assertEquals(StressScenario.BENCHMARK, StressScenario.fromWireOrLegacy("benchmark"))
        assertEquals(StressScenario.CACHE_INDEX, StressScenario.fromWireOrLegacy("other"))

        assertEquals(StressLoadLevel.HIGH, StressLoadLevel.fromWireOrLegacy("высокая"))
        assertEquals(StressLoadLevel.NORMAL, StressLoadLevel.fromWireOrLegacy("low"))

        assertEquals(ProxyStatusKind.VERIFIED, ProxyStatusKind.fromStatus("проверен"))
        assertEquals(ProxyStatusKind.VERIFIED, ProxyStatusKind.fromStatus("ok"))
        assertEquals(ProxyStatusKind.DIRECT, ProxyStatusKind.fromStatus("direct"))
        assertEquals(ProxyStatusKind.ERROR, ProxyStatusKind.fromStatus("ошибка"))
        assertEquals(ProxyStatusKind.CHECKING, ProxyStatusKind.fromStatus("checking"))
        assertEquals(ProxyStatusKind.UNKNOWN, ProxyStatusKind.fromStatus("weird"))

        assertEquals("webp", ImageExportFormat.fromWireOrLegacy("WEBP").extension)
        assertEquals("jpg", ImageExportFormat.fromWireOrLegacy("jpeg").extension)
        assertEquals("png", ImageExportFormat.fromWireOrLegacy("png").extension)
        assertEquals(null, ImageExportFormat.fromWireOrLegacy("raw").extension)
    }
}
