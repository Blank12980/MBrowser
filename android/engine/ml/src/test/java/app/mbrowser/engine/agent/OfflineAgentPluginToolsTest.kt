package app.mbrowser.engine.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAgentPluginToolsTest {
    @Test
    fun `qualified plugin tool name validation blocks grammar injection`() {
        assertTrue(OfflinePluginToolSpec("plugin_app_test__status", "Status").isValid)
        assertFalse(OfflinePluginToolSpec("plugin_bad\"quote", "Inject").isValid)
        assertFalse(OfflinePluginToolSpec("plugin_bad\nnewline", "Inject").isValid)
        assertFalse(OfflinePluginToolSpec("plugin_bad;rule", "Inject").isValid)
        assertFalse(OfflinePluginToolSpec("plugin_UPPER", "Upper").isValid)
        assertFalse(OfflinePluginToolSpec("not_plugin_tool", "Prefix").isValid)
        assertFalse(OfflinePluginToolSpec("plugin_" + "a".repeat(60), "Too long").isValid)
    }

    @Test
    fun `buildOfflineGrammar returns base cached grammar when no valid plugin tools exist`() {
        assertSame(offlineGrammar, buildOfflineGrammar(emptyList()))
        assertSame(
            offlineGrammar,
            buildOfflineGrammar(listOf(OfflinePluginToolSpec("bad\"tool", "drop me"))),
        )
    }

    @Test
    fun `buildOfflineGrammar includes valid plugin tools and caps at 8`() {
        val specs = (0 until 12).map { idx ->
            OfflinePluginToolSpec("plugin_test__tool_$idx", "Tool $idx description")
        }
        val grammar = buildOfflineGrammar(specs)
        assertTrue(grammar.contains("plugin-tool-0"))
        assertTrue(grammar.contains("plugin-tool-7"))
        assertFalse(grammar.contains("plugin-tool-8"))
        assertTrue(grammar.contains("""\"plugin_test__tool_0\${'"'}"""))
        assertFalse(grammar.contains("""\"plugin_test__tool_8\${'"'}"""))

        val prompt = offlinePrompt(
            goal = "Check status",
            mode = "chat",
            history = "",
            snapshot = "Page",
            observations = emptyList(),
            compact = false,
            nonce = "abc123",
            pluginTools = specs,
        )
        assertTrue(prompt.system.contains("plugin_test__tool_0"))
        assertFalse(prompt.system.contains("plugin_test__tool_8"))
    }

    @Test
    fun `OfflineCommand validatedPluginTool accepts only allowlisted names with text arg`() {
        val allowed = setOf("plugin_gw__status")
        assertEquals(
            "plugin_gw__status",
            OfflineCommand("plugin_gw__status", text = "info").validatedPluginTool(allowed),
        )
        assertNull(OfflineCommand("plugin_gw__other", text = "info").validatedPluginTool(allowed))
        assertNull(OfflineCommand("plugin_gw__status", text = null).validatedPluginTool(allowed))
        assertNull(OfflineCommand("plugin_gw__status", text = "x", id = 1).validatedPluginTool(allowed))
        assertNull(OfflineCommand("plugin_gw__status", text = "x".repeat(3201)).validatedPluginTool(allowed))
        assertNotNull(OfflineCommand("plugin_gw__status", text = "").validatedPluginTool(allowed))
    }
}
