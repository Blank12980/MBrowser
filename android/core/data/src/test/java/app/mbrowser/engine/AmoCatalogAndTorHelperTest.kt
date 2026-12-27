package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Locale
import kotlin.concurrent.thread

class AmoCatalogAndTorHelperTest {

    @Test
    fun amoCatalogParsesDetailAndSearchJsonAndValidatesXpiUrls() {
        val detailJson = """
            {
              "slug": "ublock-origin",
              "guid": "uBlock0@raymondhill.net",
              "name": {"ru": "uBlock Origin RU", "en-US": "uBlock Origin"},
              "summary": {"en-US": "Efficient blocker"},
              "homepage": {"en-US": "https://ublockorigin.com"},
              "ratings": {"average": 4.8},
              "average_daily_users": 5000000,
              "current_version": {
                "version": "1.61.2",
                "file": {
                  "url": "https://addons.mozilla.org/firefox/downloads/file/12345/ublock_origin-1.61.2.xpi"
                }
              }
            }
        """.trimIndent()

        val previousLocale = Locale.getDefault()
        AppLocaleManager.resetForTests()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            val entry = AmoCatalogClient.parseAddonDetailJson(detailJson)
            assertNotNull(entry)
            assertEquals("uBlock Origin RU", entry?.name)
            assertEquals("Efficient blocker", entry?.summary)
            assertEquals("1.61.2", entry?.version)
            assertTrue(entry?.isCurated == true)
            assertTrue(AmoCatalogClient.isTrustedAmoXpiUrl(entry!!.downloadUrl))

            Locale.setDefault(Locale.US)
            val enEntry = AmoCatalogClient.parseAddonDetailJson(detailJson)
            assertEquals("uBlock Origin", enEntry?.name)
            assertEquals("Efficient blocker", enEntry?.summary)
        } finally {
            Locale.setDefault(previousLocale)
            AppLocaleManager.resetForTests()
        }

        val searchJson = """{"results": [$detailJson]}"""
        assertEquals(1, AmoCatalogClient.parseSearchResultsJson(searchJson).size)

        assertFalse(AmoCatalogClient.isTrustedAmoXpiUrl("http://addons.mozilla.org/file.xpi"))
        assertFalse(AmoCatalogClient.isTrustedAmoXpiUrl("https://evil.example/addon.xpi"))
        assertFalse(AmoCatalogClient.isTrustedAmoXpiUrl("https://addons.mozilla.org/page.html"))
        assertTrue(AmoCatalogClient.isAllowedCustomXpiUrl("https://selfhost.example/ext.xpi"))
        assertFalse(AmoCatalogClient.isAllowedCustomXpiUrl("http://selfhost.example/ext.xpi"))
    }

    @Test
    fun torProbeHandshakesSocks5LoopbackAndRejectsNonLoopbackOrDeniedAuth() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { okServer ->
            val okThread = thread {
                okServer.accept().use { client ->
                    val buf = ByteArray(3)
                    client.getInputStream().read(buf)
                    client.getOutputStream().write(byteArrayOf(0x05, 0x00))
                }
            }
            val okRes = TorTransportHelper.probeLocalSocks5("127.0.0.1", okServer.localPort, timeoutMs = 1500)
            okThread.join(1500)
            assertTrue(okRes.reachable)
        }

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { rejectServer ->
            val rejThread = thread {
                rejectServer.accept().use { client ->
                    val buf = ByteArray(3)
                    client.getInputStream().read(buf)
                    client.getOutputStream().write(byteArrayOf(0x05, 0xFF.toByte()))
                }
            }
            val rejRes = TorTransportHelper.probeLocalSocks5("127.0.0.1", rejectServer.localPort, timeoutMs = 1500)
            rejThread.join(1500)
            assertFalse(rejRes.reachable)
        }

        assertFalse(TorTransportHelper.probeLocalSocks5("192.168.1.5", 9050).reachable)
    }

    @Test
    fun localNetworkAccessClassifiesLanVsLoopbackAndPublicHosts() {
        assertFalse(LocalNetworkAccessHelper.requiresRuntimePermission(36))
        assertTrue(LocalNetworkAccessHelper.requiresRuntimePermission(37))

        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("192.168.1.50"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("10.0.0.5"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("172.16.4.1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("169.254.10.20"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("fe80::1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("fd12:3456::1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("calibre.local"))

        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("127.0.0.1"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("localhost"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("::1"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("8.8.8.8"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("172.32.0.1"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("example.org"))
    }
}
