package app.mbrowser.rust

import org.junit.Assert.assertEquals
import org.junit.Test

class CleanUrlTest {
    @Test
    fun fallbackPreservesFragmentsAndRawFunctionalValues() {
        val original = "https://shop.example/p?flag&sig=a%20b%2fc~!&it=1&it=2#view?utm_test=no"
        val dirty = original.replace("flag&", "flag&%75Tm_source=hello%20world&")
        assertEquals(original, RustBridge.kotlinCleanUrlFallback(dirty).cleanUrl)
        assertEquals("https://a.example/#here", RustBridge.kotlinCleanUrlFallback("https://a.example/?gclid=x#here").cleanUrl)
        val fragmentOnly = "https://a.example/#view?utm_source=x"
        assertEquals(fragmentOnly, RustBridge.kotlinCleanUrlFallback(fragmentOnly).cleanUrl)
        val malformed = "https://a.example/?bad%=1&flag#top"
        assertEquals(malformed, RustBridge.kotlinCleanUrlFallback(malformed).cleanUrl)
    }
}
