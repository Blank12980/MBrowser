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

    @Test
    fun geckoConfigUsesGenerousTimeoutsAndMangaSafeImageCacheLimits() {
        val yaml = buildGeckoConfigYaml()
        assertTrue(yaml.contains("network.http.connection-timeout: 90"))
        assertTrue(yaml.contains("network.http.response.timeout: 300"))
        assertTrue(yaml.contains("network.http.tls-handshake-timeout: 30"))
        assertTrue(yaml.contains("network.http.keep-alive.timeout: 115"))
        assertTrue(yaml.contains("network.http.tcp_keepalive.long_lived_idle_time: 120"))
        assertTrue(yaml.contains("image.mem.surfacecache.max_size_kb: 262144"))
        assertTrue(yaml.contains("image.mem.surfacecache.min_expiration_ms: 60000"))
        assertTrue(yaml.contains("image.mem.shared.unmap.min_expiration_ms: 60000"))
        assertTrue(yaml.contains("browser.cache.memory.capacity: 98304"))
        assertTrue(yaml.contains("browser.cache.memory.max_entry_size: 16384"))
        assertFalse(yaml.contains("image.mem.surfacecache.discard_factor: 2"))
    }

    @Test
    fun networkTransitionIgnoresFormatMismatchAndBumpsOnRealChanges() {
        val (s1, b1) = evaluateNetworkTransition(NetworkObserverState(), "101", null)
        assertFalse(b1)

        val (s2, b2) = evaluateNetworkTransition(s1, "101", false)
        assertFalse(b2)

        val (s3, b3) = evaluateNetworkTransition(s2, "101", null)
        assertFalse(b3)

        val (s4, b4) = evaluateNetworkTransition(s3, "102", null)
        assertTrue(b4)

        val (_, b5) = evaluateNetworkTransition(s4, "102", true)
        assertTrue(b5)
    }

    @Test
    fun liveImageCacheIsPreservedDuringNonAggressiveForegroundTrim() {
        assertFalse(shouldClearLiveImageCache(clearImageCache = true, aggressive = false, appInForeground = true))
        assertTrue(shouldClearLiveImageCache(clearImageCache = true, aggressive = false, appInForeground = false))
        assertTrue(shouldClearLiveImageCache(clearImageCache = false, aggressive = true, appInForeground = true))
    }

    @Test
    fun slowScriptDecisionAllowsBriefStallsBeforeStopping() {
        val windowMs = 30_000L
        val maxContinues = 2
        val (t1, stop1) = nextSlowScriptDecision(null, 1_000L, windowMs, maxContinues)
        assertFalse(stop1)

        val (t2, stop2) = nextSlowScriptDecision(t1, 10_000L, windowMs, maxContinues)
        assertFalse(stop2)

        val (t3, stop3) = nextSlowScriptDecision(t2, 20_000L, windowMs, maxContinues)
        assertTrue(stop3)

        val (_, stopAfterReset) = nextSlowScriptDecision(t3, 60_000L, windowMs, maxContinues)
        assertFalse(stopAfterReset)
    }
}
