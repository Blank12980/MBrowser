package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginPackageRepositoryTest {
    @Test
    fun downloadEnforcesHttpsAndSha256() {
        val payload = "demo-wasm-package".encodeToByteArray()
        val sha = PluginPackageRepository.sha256Hex(payload)

        val rejectedHttp = PluginPackageRepository.downloadPackageFromUrl("http://example.org/p.mbplugin", null) {
            error("Should not fetch HTTP")
        }
        assertTrue(rejectedHttp.isFailure)

        val badSha = PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", "0".repeat(64)) {
            ProxyHttpResponse(statusCode = 200, headers = emptyMap(), bodyBytes = payload)
        }
        assertTrue(badSha.isFailure)

        val ok = PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", sha) {
            ProxyHttpResponse(statusCode = 200, headers = emptyMap(), bodyBytes = payload)
        }
        assertTrue(ok.isSuccess)
        assertEquals(payload.toList(), ok.getOrThrow().toList())
    }

    @Test
    fun downloadRejectsNon200AndInvalidDigestFormat() {
        val non200 = PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", null) {
            ProxyHttpResponse(statusCode = 404, headers = emptyMap(), bodyBytes = byteArrayOf())
        }
        assertTrue(non200.isFailure)

        val badFormat = PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", "not-a-sha") {
            ProxyHttpResponse(statusCode = 200, headers = emptyMap(), bodyBytes = byteArrayOf(1, 2, 3))
        }
        assertTrue(badFormat.isFailure)
    }

    @Test
    fun profileIdAndRemoteUrlBlockTraversalAndSsrf() {
        assertTrue(PluginPackageRepository.validateProfileId("prof-work_1"))
        org.junit.Assert.assertFalse(PluginPackageRepository.validateProfileId(".."))
        org.junit.Assert.assertFalse(PluginPackageRepository.validateProfileId("."))
        org.junit.Assert.assertFalse(PluginPackageRepository.validateProfileId("a..b"))

        val ssrfHosts = listOf(
            "https://127.0.0.1/p.mbplugin",
            "https://localhost/p.mbplugin",
            "https://[::1]/p.mbplugin",
            "https://169.254.169.254/p.mbplugin",
            "https://127.0.0.1.nip.io/p.mbplugin",
        )
        ssrfHosts.forEach { bad ->
            assertTrue(
                "Expected SSRF URL to be rejected: $bad",
                PluginPackageRepository.downloadPackageFromUrl(bad, null) {
                    error("Must not fetch $bad")
                }.isFailure,
            )
        }
    }
}
