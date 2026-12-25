package app.mbrowser.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAccessHelperTest {
    @Test
    fun distinguishesPublicFcFdDomainsFromPrivateIpv6AndMappedIpv4() {
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("fdroid.org"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("fdic.gov"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("fc2.com"))
        assertFalse(LocalNetworkAccessHelper.isPrivateLanHost("::ffff:8.8.8.8"))

        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("calibre.local."))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("192.168.1.10"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("10.0.0.1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("172.16.0.5"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("fe80::1%wlan0"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("febf::1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("fc00::1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("fd12::34"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("::ffff:192.168.1.1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("::ffff:c0a8:0101"))
    }
}
