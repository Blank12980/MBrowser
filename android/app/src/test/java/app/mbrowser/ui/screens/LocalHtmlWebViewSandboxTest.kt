package app.mbrowser.ui.screens

import android.app.Application
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalHtmlWebViewSandboxTest {

    private fun fakeRequest(
        url: String,
        mainFrame: Boolean = true,
        gesture: Boolean = true,
    ): WebResourceRequest = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = mainFrame
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = gesture
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }

    @Test
    fun shouldInterceptRequestAllowsOnlyLocalSchemesAndBlocksNetworkOrFiles() {
        val webView = WebView(ApplicationProvider.getApplicationContext<Application>())
        val client = SandboxedHtmlWebViewClient()
        try {
            assertNull(client.shouldInterceptRequest(webView, fakeRequest("about:blank")))
            assertNull(client.shouldInterceptRequest(webView, fakeRequest("data:image/png;base64,AAAA")))
            assertNull(client.shouldInterceptRequest(webView, fakeRequest("blob:null/1234")))

            for (blocked in listOf(
                "https://example.org/tracker.js",
                "http://example.org/pixel.png",
                "file:///etc/hosts",
                "content://app.mbrowser/secret",
            )) {
                val resp = client.shouldInterceptRequest(webView, fakeRequest(blocked))
                assertNotNull("Expected 403 block for $blocked", resp)
                assertEquals(403, resp!!.statusCode)
            }
        } finally {
            webView.destroy()
        }
    }

    @Test
    fun shouldOverrideUrlLoadingEnforcesBlankAnchorsExternalCallbackAndBlocksUnsafeSchemes() {
        val webView = WebView(ApplicationProvider.getApplicationContext<Application>())
        val externals = mutableListOf<String>()
        val anchors = mutableListOf<String>()
        var blockedCount = 0
        val client = SandboxedHtmlWebViewClient(
            onExternalLink = { externals += it },
            onBlockedLink = { blockedCount++ },
            onAnchorLink = { anchors += it },
        )
        try {
            assertFalse(client.shouldOverrideUrlLoading(webView, fakeRequest("about:blank")))
            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("about:blank#sec-1")))
            assertEquals(listOf("sec-1"), anchors)

            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("https://example.org/docs")))
            assertEquals(listOf("https://example.org/docs"), externals)

            // Subframes and non-gesture redirects must not trigger the external link confirmation banner.
            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("https://evil.example/auto", gesture = false)))
            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("https://evil.example/sub", mainFrame = false)))
            assertEquals(listOf("https://example.org/docs"), externals)

            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("javascript:alert(1)")))
            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("file:///etc/passwd")))
            assertTrue(client.shouldOverrideUrlLoading(webView, fakeRequest("about:srcdoc")))
            assertEquals(3, blockedCount)
        } finally {
            webView.destroy()
        }
    }

    @Test
    fun highlightSyntaxStylesMarkupAndCodeTokens() {
        val accent = Color(0xFF155B5D)
        val muted = Color(0xFF545D52)
        val strColor = Color(0xFF365F3D)
        val ink = Color(0xFF20251F)

        val htmlOut = highlightSyntax(
            code = "<!DOCTYPE html><!-- note --><a href=\"https://example.org\">hi</a>",
            language = "xhtml",
            ink = ink,
            accent = accent,
            muted = muted,
            stringColor = strColor,
        )
        assertTrue(htmlOut.spanStyles.any { it.item.color == accent })
        assertTrue(htmlOut.spanStyles.any { it.item.color == muted })
        assertTrue(htmlOut.spanStyles.any { it.item.color == strColor })

        val ktOut = highlightSyntax(
            code = listOf("val answer = 42 // comment", """val s = "ok"""").joinToString("\n"),
            language = "kt",
            ink = ink,
            accent = accent,
            muted = muted,
            stringColor = strColor,
        )
        assertTrue(ktOut.spanStyles.any { it.item.color == accent })
        assertTrue(ktOut.spanStyles.any { it.item.color == muted })
        assertTrue(ktOut.spanStyles.any { it.item.color == strColor })
    }
}
