package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineResilienceTest {
    @Test
    fun adblockRuleParserPreservesPathPrefixAndThirdParty() {
        val tiktokPixel = parseAdBlockRuleForExtension("||tiktok.com/i18n/pixel/^")
        assertNotNull(tiktokPixel)
        assertEquals("tiktok.com", tiktokPixel!!.domain)
        assertEquals("/i18n/pixel/", tiktokPixel.pathPrefix)
        assertFalse(tiktokPixel.thirdParty)

        val doubleclick = parseAdBlockRuleForExtension("||doubleclick.net^\$third-party")
        assertNotNull(doubleclick)
        assertEquals("doubleclick.net", doubleclick!!.domain)
        assertEquals("", doubleclick.pathPrefix)
        assertTrue(doubleclick.thirdParty)

        assertNull(parseAdBlockRuleForExtension("##.ad-banner"))
        assertNull(parseAdBlockRuleForExtension("! comment"))
    }

    @Test
    fun domainMatchesPatternHandlesApexAndWwwEquivalence() {
        assertTrue(domainMatchesPatternApex("example.com", "www.example.com"))
        assertTrue(domainMatchesPatternApex("www.example.com", "example.com"))
        assertTrue(domainMatchesPatternApex("sub.example.com", "*.example.com"))
        assertTrue(domainMatchesPatternApex("m.sub.example.com", "www.example.com"))
        assertFalse(domainMatchesPatternApex("notexample.com", "example.com"))
    }
}
