package app.mbrowser.engine

import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.SiteProxyRule
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyRoutingTest {
    @Test
    fun linkHostsAreNormalizedAndExcludeNonWebSchemesAndMalformedTargets() {
        assertEquals("sub.example", proxySiteHost("https://Sub.Example.:8443/a?b=c#d"))
        assertEquals("xn--e1afmkfd.xn--p1ai", proxySiteHost("https://пример.рф/news"))
        assertEquals("[2001:db8::1]", proxySiteHost("http://[2001:db8::1]:8000/test"))
        listOf("javascript:alert(1)", "mailto:user@example.org", "file:///page", "http://", "https://host:65536")
            .forEach { assertNull(proxySiteHost(it)) }
        assertNull(normalizedProxyPattern("https://example.org/path"))
        assertEquals("2001:db8::1", proxyEndpointHost("[2001:db8::1]"))
        assertTrue(isLoopbackProxyHost("127.0.0.1"))
        assertTrue(isLoopbackProxyHost("[::1]"))
        assertFalse(isLoopbackProxyHost("target.invalid"))
    }

    @Test
    fun olderProfilesKeepRoutesAndNewSettingsSurviveARestart() {
        val old = Json.decodeFromString<PersistedProfileState>(
            """
            {
              "globalProxyId":"socks-nl",
              "siteProxyRules":[{"id":"r","domainPattern":"secure.example","proxyProfileId":"http-edge"}],
              "downloads":[{"id":"d","filename":"a","sourceUrl":"https://cdn.example/a","localPath":"a"}]
            }
            """.trimIndent(),
        )
        assertTrue(old.proxyKillSwitch)
        assertNull(old.downloads.single().requiredProxyId)
        val updated = old.copy(
            proxyKillSwitch = false,
            downloads = listOf(old.downloads.single().copy(requiredProxyId = "http-edge")),
        )
        val restored = Json.decodeFromString<PersistedProfileState>(Json.encodeToString(PersistedProfileState.serializer(), updated))
        assertFalse(restored.proxyKillSwitch)
        assertEquals("socks-nl", restored.globalProxyId)
        assertEquals("http-edge", restored.siteProxyRules.single().proxyProfileId)
        assertEquals("http-edge", restored.downloads.single().requiredProxyId)
    }

    @Test
    fun protectedDocumentOwnsItsResourcesButDocumentOnlyRulesStayScoped() {
        val tab = BrowserTabState("page", "personal", url = "https://site.example/")
        val policy = ProxyRouting(
            DefaultData.defaultProxyProfiles,
            listOf(
                SiteProxyRule("legacy", "пример.рф", "socks-nl"),
                SiteProxyRule("cdn", "cdn.example", "direct"),
                SiteProxyRule("site", "site.example", "socks-nl"),
                SiteProxyRule("doc", "document.example", "http-edge", proxyAllSubresources = false),
            ),
            "direct", "socks-nl", true,
        )
        assertEquals("socks-nl", policy.downloadRoute("https://cdn.example/file", tab).profile?.id)
        assertEquals("socks-nl", policy.resolve("https://cdn.example/script", false, false, tab.url).profile?.id)
        assertNull(policy.resolve("https://cdn.example/script", false, false, "https://document.example").profile)
        assertEquals("http-edge", policy.resolve("https://document.example", false, false).profile?.id)
        assertEquals("socks-nl", policy.resolve("https://пример.рф/", false, false).profile?.id)
        assertTrue(policy.route("missing").blocked)
        assertNull(policy.resolve("http://127.0.0.1/page", true, true).profile)
        // A loopback subresource requested from a public proxied document must NOT bypass the proxy.
        assertEquals("socks-nl", policy.resolve("http://127.0.0.1/probe", false, false, "https://site.example/").profile?.id)
    }
}
