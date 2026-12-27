package app.mbrowser

import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProfileStateWriter
import app.mbrowser.data.isStaleTemporaryFile
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.tabsToSleep
import app.mbrowser.engine.HttpProxyAuthentication
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.viewmodel.ChromeVisibilityPolicy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class Wave4CoreModelTest {

    @Test
    fun syncPayloadTombstonesDefaultEmptyAndRoundTrip() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<CloudSyncPayload>("""{"formatVersion":1,"exportedAtMs":10}""")
        assertTrue(legacy.deletedBookmarks.isEmpty())
        assertTrue(legacy.deletedPasswords.isEmpty())

        val withTombstones = CloudSyncPayload(
            deletedBookmarks = mapOf("bm-1" to 42L),
            deletedPasswords = mapOf("bank.test|alice" to 99L),
        )
        val decoded = json.decodeFromString<CloudSyncPayload>(json.encodeToString(withTombstones))
        assertEquals(mapOf("bm-1" to 42L), decoded.deletedBookmarks)
        assertEquals(mapOf("bank.test|alice" to 99L), decoded.deletedPasswords)
    }

    @Test
    fun httpProxyCredentialsRejectColonAndCtlsAndRejectBlankRequestingHost() {
        assertTrue(runCatching { HttpProxyCredentials("bad:user", "pw") }.isFailure)
        assertTrue(runCatching { HttpProxyCredentials("user\r\n", "pw") }.isFailure)
        assertTrue(runCatching { HttpProxyCredentials("user", "pw\n") }.isFailure)

        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example", 8080))
        HttpProxyAuthentication.use(proxy, HttpProxyCredentials("alice", "secret")).use {
            val blankHostResult = Authenticator.requestPasswordAuthentication(
                "",
                null,
                8080,
                "http",
                "Proxy",
                "Basic",
                null,
                Authenticator.RequestorType.PROXY,
            )
            assertNull(blankHostResult)
        }
    }

    @Test
    fun profileStateWriterFlushNowAndWaitReportsFailureAndAllowsRetry() = runBlocking {
        val attempts = AtomicInteger(0)
        val writer = ProfileStateWriter { _, _ ->
            if (attempts.incrementAndGet() == 1) throw IOException("disk full")
        }
        writer.use {
            val ok1 = it.flushNowAndWait("p1", PersistedProfileState(activeTabId = "t1"))
            assertFalse(ok1)
            assertFalse(it.lastWriteSucceeded)

            val ok2 = it.flushNowAndWait("p1", PersistedProfileState(activeTabId = "t1"))
            assertTrue(ok2)
            assertTrue(it.lastWriteSucceeded)
            assertEquals(2, attempts.get())
        }
    }

    @Test
    fun modelValidationSanitizationChromePolicyLocaleAndDataMemoryFixes() {
        val primary = AiModelConfig(
            id = "m-main",
            modelId = "gpt-test",
            displayName = "Main",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            supportsVision = true,
            priority = 1,
        )
        val decisionOnly = AiModelConfig(
            id = "m-dec",
            modelId = "pplx-decider-v1",
            displayName = "Dec",
            apiKeyId = "k1",
            role = AiModelRole.LLM,
            priority = 2,
        )
        val route = resolveFeatureModelConfigs(
            feature = AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
            models = listOf(primary, decisionOnly),
            routing = mapOf(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION.wire to "m-main"),
            enableFallbackModel = true,
        )
        assertEquals("m-main", route.primary?.id)
        assertNull(route.fallback)

        val autoRoute = resolveFeatureModelConfigs(
            feature = AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION,
            models = listOf(decisionOnly),
            routing = emptyMap(),
            enableFallbackModel = true,
        )
        assertNull(autoRoute.primary)

        val clamped = ConcurrencyAndCacheSettings(
            maxParallelAiRequests = 999,
            textChunkMinChars = 0,
            textChunkMaxChars = 5,
            maxRetries = -2,
            webpQuality = 200,
            maxImageDimensionPx = 4,
            maxCacheBudgetMb = 10,
            perSiteQuotaMb = 500,
            cacheTtlHours = 0,
            autoSleepTabsMinutes = 99_999,
            downloadConnections = 99,
        ).sanitized()
        assertEquals(32, clamped.maxParallelAiRequests)
        assertEquals(1, clamped.textChunkMinChars)
        assertEquals(5, clamped.textChunkMaxChars)
        assertEquals(0, clamped.maxRetries)
        assertEquals(100, clamped.webpQuality)
        assertEquals(64, clamped.maxImageDimensionPx)
        assertEquals(10, clamped.maxCacheBudgetMb)
        assertEquals(10, clamped.perSiteQuotaMb)
        assertEquals(1, clamped.cacheTtlHours)
        assertEquals(10_080, clamped.autoSleepTabsMinutes)
        assertEquals(16, clamped.downloadConnections)

        val cust = CustomizationConfig(
            keepChromeHiddenOnSameHostNavigation = true,
            chromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                cust,
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://user:pass@[::1]:8080/a",
                nextUrl = "https://[::1]:8080/b",
            ),
        )
        assertTrue(
            ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
                cust,
                currentlyHidden = true,
                manuallyHidden = false,
                previousUrl = "https://example.com./a",
                nextUrl = "https://www.example.com/b",
            ),
        )

        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("paddle-v5-ko", TranslationSettings(sourceLanguage = "KO").effectivePaddleRecPack())
            assertEquals("paddle-v5-cyrillic", TranslationSettings(sourceLanguage = "RU-ru").effectivePaddleRecPack())
        } finally {
            Locale.setDefault(prevLocale)
        }

        val tabs = listOf(
            BrowserTabState(id = "active", profileId = "p", url = "https://a.test"),
            BrowserTabState(id = "bad-scheme", profileId = "p", url = "httpfoo://example.test"),
            BrowserTabState(id = "real", profileId = "p", url = "https://b.test"),
        )
        assertEquals(listOf("real"), tabsToSleep(tabs, activeTabId = "active").map { it.id })
        assertFalse(isStaleTemporaryFile(lastModifiedMs = 0L, nowMs = 10_000L, minAgeMs = 100L))
        assertTrue(isStaleTemporaryFile(lastModifiedMs = 1_000L, nowMs = 10_000L, minAgeMs = 5_000L))
        assertFalse(LocalLlmEntry.isLocalRoutingId("local:"))
        assertFalse(LocalLlmEntry.isLocalRoutingId("local:   "))
        assertTrue(LocalLlmEntry.isLocalRoutingId("local:qwen3"))
    }
}
