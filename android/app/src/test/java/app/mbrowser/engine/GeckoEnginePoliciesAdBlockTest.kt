package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoEnginePoliciesAdBlockTest {
    @Test
    fun parsesExceptionImportantFirstPartyTypesAndDomains() {
        val exc = parseAdBlockRuleForExtension("@@||good.example.org/banner\$script,domain=news.org|~vip.news.org")
        assertNotNull(exc)
        assertTrue(exc!!.isException)
        assertEquals("good.example.org", exc.domain)
        assertEquals("/banner", exc.pathPrefix)
        assertEquals(listOf("script"), exc.types)
        assertEquals(listOf("news.org"), exc.domains)
        assertEquals(listOf("vip.news.org"), exc.excludedDomains)

        val important = parseAdBlockRuleForExtension("||ads.example.net^\$1p,important,image")
        assertNotNull(important)
        assertFalse(important!!.isException)
        assertTrue(important.firstPartyOnly)
        assertFalse(important.thirdParty)
        assertTrue(important.important)
        assertEquals(listOf("image"), important.types)

        val xhrExcluded = parseAdBlockRuleForExtension("||track.example.com^\$3p,~xhr")
        assertNotNull(xhrExcluded)
        assertTrue(xhrExcluded!!.thirdParty)
        assertFalse(xhrExcluded.firstPartyOnly)
        assertEquals(listOf("xmlhttprequest"), xhrExcluded.excludedTypes)
    }

    @Test
    fun rejectsUnsupportedModifiersAndCosmeticScriptletsForRustHandling() {
        assertNull(parseAdBlockRuleForExtension("||cdn.example.com/lib.js\$redirect=noopjs"))
        assertNull(parseAdBlockRuleForExtension("example.org##+js(noopjs)"))
        assertNull(parseAdBlockRuleForExtension("example.org#@#.ad-slot"))
        assertNull(parseAdBlockRuleForExtension("||*wildcard*.example.com^"))
    }

    @Test
    fun cosmeticCssValidatorFiltersExtendedSelectorsAndChunksOutput() {
        assertTrue(isValidStandardCssSelector(".ad-banner"))
        assertTrue(isValidStandardCssSelector("ins[data-ad-client]"))
        assertFalse(isValidStandardCssSelector(""))
        assertFalse(isValidStandardCssSelector("div:has-text(Sponsored)"))
        assertFalse(isValidStandardCssSelector("div:upward(2)"))
        assertFalse(isValidStandardCssSelector("div:-abp-has(> .ad)"))
        assertFalse(isValidStandardCssSelector("div:style(display:none)"))
        assertFalse(isValidStandardCssSelector("div[broken"))
        assertFalse(isValidStandardCssSelector(".bad { color: red }"))

        val selectors = (1..130).map { ".ad-$it" }
        val css = formatChunkedCosmeticCss(selectors)
        val lines = css.lines()
        assertEquals(3, lines.size)
        assertTrue(lines.all { it.endsWith("{ display: none !important; }") })
        assertEquals("", formatChunkedCosmeticCss(emptyList()))
    }
}
