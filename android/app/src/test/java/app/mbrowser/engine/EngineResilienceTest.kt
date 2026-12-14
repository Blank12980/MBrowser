package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.WebRequestError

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
        assertTrue(yaml.contains("network.http.http2.ping-timeout: 45"))
        assertTrue(yaml.contains("network.http.http2.ping-threshold: 120"))
        assertTrue(yaml.contains("network.http.tcp_keepalive.short_lived_time: 60"))
        assertTrue(yaml.contains("network.http.tcp_keepalive.short_lived_idle_time: 30"))
        assertTrue(yaml.contains("network.http.max-persistent-connections-per-proxy: 32"))
        assertTrue(yaml.contains("image.mem.surfacecache.max_size_kb: 262144"))
        assertTrue(yaml.contains("image.mem.surfacecache.min_expiration_ms: 60000"))
        assertTrue(yaml.contains("image.mem.shared.unmap.min_expiration_ms: 60000"))
        assertTrue(yaml.contains("browser.cache.memory.capacity: 98304"))
        assertTrue(yaml.contains("browser.cache.memory.max_entry_size: 16384"))
        assertTrue(yaml.contains("media.memory_cache_max_size: 8192"))
        assertTrue(yaml.contains("media.memory_caches_combined_limit_kb: 16384"))
        assertTrue(yaml.contains("javascript.options.mem.high_water_mark: 32"))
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
    fun liveImageCacheIsPreservedDuringActiveForegroundLoad() {
        assertFalse(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = true,
                hasActiveForegroundLoad = true,
            )
        )
        assertTrue(
            shouldClearLiveImageCache(
                clearImageCache = true,
                aggressive = true,
                appInForeground = false,
                hasActiveForegroundLoad = true,
            )
        )
    }

    @Test
    fun preCommitWatchdogCancelsOnDocumentCommitPaintAndCompleteProgress() {
        val initial = PageLoadPhaseState(seq = 1L, url = "https://manga.example/ch1")
        assertTrue(shouldArmPreCommitWatchdog(initial))

        val (progressed, action1) = onNavigationProgress(initial, 35)
        assertEquals(WatchdogAction.RESCHEDULE, action1)
        assertEquals(35, progressed!!.lastProgress)

        val (sameProgress, action2) = onNavigationProgress(progressed, 35)
        assertEquals(WatchdogAction.KEEP, action2)
        assertEquals(35, sameProgress!!.lastProgress)

        val committed = onDocumentCommitted(sameProgress, "https://manga.example/ch1")
        assertFalse(shouldArmPreCommitWatchdog(committed))
        assertEquals(AutoRetryDecision.None, decideWatchdogRetry(committed, isNetworkOnline = true, currentAttempt = 0))

        val (_, postCommitProgressAction) = onNavigationProgress(committed, 70)
        assertEquals(WatchdogAction.CANCEL, postCommitProgressAction)

        val painted = onContentVisiblyRendered(initial)
        assertFalse(shouldArmPreCommitWatchdog(painted))
        assertEquals(AutoRetryDecision.None, decideWatchdogRetry(painted, isNetworkOnline = true, currentAttempt = 0))

        val (_, completeAction) = onNavigationProgress(initial, 100)
        assertEquals(WatchdogAction.CANCEL, completeAction)
    }

    @Test
    fun watchdogRetryScalesTimeoutPreservesCacheAndDefersWhenOffline() {
        assertEquals(22_000L, computeWatchdogTimeoutMs(0))
        assertEquals(30_000L, computeWatchdogTimeoutMs(1))
        assertEquals(38_000L, computeWatchdogTimeoutMs(2))
        assertEquals(38_000L, computeWatchdogTimeoutMs(5))

        val phase = PageLoadPhaseState(seq = 2L, url = "https://cdn.example/page.jpg")
        val offlineDecision = decideWatchdogRetry(phase, isNetworkOnline = false, currentAttempt = 0)
        assertTrue(offlineDecision is AutoRetryDecision.DeferUntilOnline)

        val retry1 = decideWatchdogRetry(phase, isNetworkOnline = true, currentAttempt = 0)
            as AutoRetryDecision.Retry
        assertEquals(1, retry1.nextAttempt)
        assertEquals(3, retry1.maxAttempts)
        assertFalse(retry1.bypassCache)
        assertFalse(retry1.recycleSession)

        val retry3 = decideWatchdogRetry(phase, isNetworkOnline = true, currentAttempt = 2)
            as AutoRetryDecision.Retry
        assertEquals(3, retry3.nextAttempt)
        assertFalse(retry3.bypassCache)
        assertTrue(retry3.recycleSession)

        assertEquals(AutoRetryDecision.None, decideWatchdogRetry(phase, isNetworkOnline = true, currentAttempt = 3))
    }

    @Test
    fun loadErrorRetryUsesBackoffAndPreservesCache() {
        val retry1 = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_NET_RESET,
            errorCategory = WebRequestError.ERROR_CATEGORY_NETWORK,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = true,
            currentAttempt = 0,
        ) as AutoRetryDecision.Retry
        assertEquals(1, retry1.nextAttempt)
        assertEquals(600L, retry1.delayMs)
        assertFalse(retry1.bypassCache)
        assertTrue(retry1.bumpEpoch)
        assertFalse(retry1.recycleSession)

        val dnsRetry = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_UNKNOWN_HOST,
            errorCategory = WebRequestError.ERROR_CATEGORY_NETWORK,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = true,
            currentAttempt = 1,
        ) as AutoRetryDecision.Retry
        assertEquals(2, dnsRetry.nextAttempt)
        assertEquals(1_800L, dnsRetry.delayMs)
        assertFalse(dnsRetry.bumpEpoch)

        val proxyFinal = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_PROXY_CONNECTION_REFUSED,
            errorCategory = WebRequestError.ERROR_CATEGORY_PROXY,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = true,
            currentAttempt = 2,
        ) as AutoRetryDecision.Retry
        assertEquals(3, proxyFinal.nextAttempt)
        assertEquals(3_500L, proxyFinal.delayMs)
        assertTrue(proxyFinal.recycleSession)
    }

    @Test
    fun loadErrorRetryDefersOfflineAndIgnoresPermanentErrors() {
        val offlineDeferred = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_OFFLINE,
            errorCategory = WebRequestError.ERROR_CATEGORY_NETWORK,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = true,
            currentAttempt = 0,
        )
        assertTrue(offlineDeferred is AutoRetryDecision.DeferUntilOnline)

        val droppedOffline = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_NET_INTERRUPT,
            errorCategory = WebRequestError.ERROR_CATEGORY_NETWORK,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = false,
            currentAttempt = 0,
        )
        assertTrue(droppedOffline is AutoRetryDecision.DeferUntilOnline)

        val permanentError = decideLoadErrorRetry(
            errorCode = WebRequestError.ERROR_MALFORMED_URI,
            errorCategory = WebRequestError.ERROR_CATEGORY_URI,
            isHttp = true,
            appInForeground = true,
            isNetworkOnline = true,
            currentAttempt = 0,
        )
        assertEquals(AutoRetryDecision.None, permanentError)
    }

    @Test
    fun foregroundResumePreservesWarmConnectionsAndCommittedLoads() {
        assertFalse(shouldBumpEpochOnForegroundResume(15_000L))
        assertTrue(shouldBumpEpochOnForegroundResume(60_000L))

        assertFalse(
            shouldReloadOnForegroundResume(
                stalledProgress = 40,
                elapsedMs = 30_000L,
                hasFirstPaint = false,
                isCommitted = false,
            )
        )
        assertFalse(
            shouldReloadOnForegroundResume(
                stalledProgress = 10,
                elapsedMs = 30_000L,
                hasFirstPaint = false,
                isCommitted = true,
            )
        )
        assertFalse(
            shouldReloadOnForegroundResume(
                stalledProgress = 10,
                elapsedMs = 30_000L,
                hasFirstPaint = true,
                isCommitted = false,
            )
        )
        assertFalse(
            shouldReloadOnForegroundResume(
                stalledProgress = 10,
                elapsedMs = 20_000L,
                hasFirstPaint = false,
                isCommitted = false,
            )
        )
        assertTrue(
            shouldReloadOnForegroundResume(
                stalledProgress = 10,
                elapsedMs = 26_000L,
                hasFirstPaint = false,
                isCommitted = false,
            )
        )
    }

    @Test
    fun sameBaseHttpUrlValidationHandlesFragmentsAndRejectsMismatches() {
        assertTrue(isSameBaseHttpUrl("https://site.example/page#part1", "https://site.example/page#part2"))
        assertFalse(isSameBaseHttpUrl("https://site.example/page1", "https://site.example/page2"))
        assertFalse(isSameBaseHttpUrl("file:///data/page.html", "file:///data/page.html"))
        assertFalse(isSameBaseHttpUrl(null, "https://site.example/page"))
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
