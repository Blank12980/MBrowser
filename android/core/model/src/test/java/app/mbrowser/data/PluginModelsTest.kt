package app.mbrowser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginModelsTest {
    @Test
    fun capabilitiesDescribeKnownAndUnknownRisks() {
        assertEquals(PluginCapabilityRisk.HIGH, PluginCapabilities.describe("dom.js").risk)
        assertEquals(PluginCapabilityRisk.ELEVATED, PluginCapabilities.describe("ai.tools").risk)
        assertEquals(PluginCapabilityRisk.STANDARD, PluginCapabilities.describe("storage.kv").risk)
        assertEquals(PluginCapabilityRisk.HIGH, PluginCapabilities.describe("unknown.custom").risk)
    }

    @Test
    fun localizedHelpersFallBackToEnglishWhenRussianMissing() {
        val menu = PluginUiMenuItem(
            pluginId = "p1",
            actionId = "a1",
            label = "Action",
            labelRu = "",
            subtitle = "Sub",
            subtitleRu = "",
            icon = "shield",
            badge = "1",
        )
        assertTrue(menu.localizedLabel().isNotBlank())
        assertTrue(menu.localizedSubtitle().isNotBlank())
    }
}
