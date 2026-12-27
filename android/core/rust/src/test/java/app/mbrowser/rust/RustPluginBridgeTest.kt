package app.mbrowser.rust

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RustPluginBridgeTest {
    @Test
    fun hookMaskBitsAreDistinctPowersOfTwo() {
        val bits = listOf(
            PluginHookMask.BEFORE_REQUEST,
            PluginHookMask.RESPONSE_HEADERS,
            PluginHookMask.RESOLVE_PROXY,
            PluginHookMask.ADBLOCK_CHECK,
            PluginHookMask.CLEAN_URL,
            PluginHookMask.FINGERPRINT_POLICY,
            PluginHookMask.BEFORE_NAVIGATE,
            PluginHookMask.PAGE_EVENT,
            PluginHookMask.TAB_EVENT,
            PluginHookMask.DOWNLOAD_INTERCEPT,
            PluginHookMask.AI_PROMPT,
            PluginHookMask.AI_RESPONSE,
            PluginHookMask.AI_TOOL_CALL,
            PluginHookMask.TRANSLATE_BLOCKS,
            PluginHookMask.DOCUMENT_TEXT,
            PluginHookMask.UI_RENDER,
            PluginHookMask.UI_ACTION,
            PluginHookMask.SETTINGS_CHANGED,
        )
        assertEquals(bits.size, bits.distinct().size)
        var acc = 0L
        bits.forEach { bit ->
            assertEquals(1, java.lang.Long.bitCount(bit))
            assertEquals(0L, acc and bit)
            acc = acc or bit
        }
    }

    @Test
    fun bridgeGracefullyHandlesMissingNativeLibrary() {
        RustPluginBridge.initDir("/tmp/plugins", "default")
        assertEquals(0L, RustPluginBridge.activeHookMask())
        assertEquals(0L, RustPluginBridge.stateVersion())
        RustPluginBridge.setNetworkPolicy("{}")
        assertFalse(RustPluginBridge.hasHook(PluginHookMask.BEFORE_REQUEST))
        assertTrue(RustPluginBridge.listPlugins().isEmpty())
        assertFalse(RustPluginBridge.inspectPackage(byteArrayOf(1, 2)).valid)
        assertFalse(RustPluginBridge.installPackage(byteArrayOf(1), listOf("storage.kv"), false, "test").ok)
        assertFalse(RustPluginBridge.uninstall("a.b"))
        assertFalse(RustPluginBridge.setState("a.b", PluginStatePatchDto(enabled = true)).ok)
        assertFalse(RustPluginBridge.updateSettings("a.b", JsonObject(mapOf("k" to JsonPrimitive("v")))).ok)
        assertFalse(RustPluginBridge.resetFaults("a.b"))
        assertFalse(RustPluginBridge.clearStorage("a.b"))
        assertEquals("{}", RustPluginBridge.dispatchHook("clean_url", "{}"))
        assertTrue(RustPluginBridge.logs("a.b").isEmpty())
    }
}
