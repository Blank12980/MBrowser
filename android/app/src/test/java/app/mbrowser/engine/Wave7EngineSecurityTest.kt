package app.mbrowser.engine

import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
class Wave7EngineSecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeMediaSession(session: GeckoSession) : MediaSession(session) {
        override fun play() = Unit
        override fun pause() = Unit
        override fun stop() = Unit
    }

    private class FakePositionState(
        duration: Double,
        position: Double,
        playbackRate: Double,
    ) : MediaSession.PositionState(duration, position, playbackRate)

    @Before
    fun setUp() {
        WebMediaControlRegistry.serviceRunning = false
        WebMediaControlRegistry.latestState.value = WebMediaState()
        WebMediaControlRegistry.bridge = null
    }

    @After
    fun tearDown() {
        WebMediaControlRegistry.serviceRunning = false
        WebMediaControlRegistry.latestState.value = WebMediaState()
        WebMediaControlRegistry.bridge = null
    }

    private fun sendRawHttp(port: Int, raw: String, shutdownOutput: Boolean = false): String =
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            socket.getOutputStream().write(raw.toByteArray(Charsets.ISO_8859_1))
            socket.getOutputStream().flush()
            if (shutdownOutput) socket.shutdownOutput()
            val out = ByteArrayOutputStream()
            socket.getInputStream().copyTo(out)
            out.toString(Charsets.ISO_8859_1.name())
        }

    private fun httpReq(vararg lines: String, body: String = "", sep: String = "\r\n"): String =
        lines.joinToString(separator = sep, postfix = "$sep$sep$body")

    @Test
    fun dubbingServerRotatesTokenOnClearSessionAndHardensHttpFraming() = runBlocking {
        val server = LocalDubbingStreamServer()
        try {
            val port = server.baseUrl().substringAfterLast(':').toInt()
            val oldToken = server.token

            // Unauthenticated OPTIONS must not reflect arbitrary https Origin (B213)
            val evilOptions = sendRawHttp(
                port,
                httpReq("OPTIONS /cue?session=s1&id=c1 HTTP/1.1", "Host: 127.0.0.1", "Origin: https://evil.example"),
            )
            assertFalse("Must not reflect arbitrary Origin: $evilOptions", evilOptions.contains("https://evil.example"))

            // Registered session origin is allowed for OPTIONS preflight, mismatched origins are rejected (B213)
            server.registerSessionOrigin("s-cors", "https://video.example")
            val okOptions = sendRawHttp(
                port,
                httpReq("OPTIONS /cue?session=s-cors&id=c1 HTTP/1.1", "Host: 127.0.0.1", "Origin: https://video.example"),
            )
            assertTrue("Expected matching session Origin reflected: $okOptions", okOptions.contains("Access-Control-Allow-Origin: https://video.example"))
            val wrongOptions = sendRawHttp(
                port,
                httpReq("OPTIONS /cue?session=s-cors&id=c1 HTTP/1.1", "Host: 127.0.0.1", "Origin: https://evil.example"),
            )
            assertFalse("Must not reflect mismatched Origin: $wrongOptions", wrongOptions.contains("https://evil.example"))

            // Strict CRLF & header validation (B225)
            val dupCl = sendRawHttp(
                port,
                httpReq(
                    "POST /upload?session=s1&req=r1 HTTP/1.1",
                    "Host: 127.0.0.1",
                    "X-MBrowser-Token: $oldToken",
                    "Content-Length: 1",
                    "Content-Length: 2",
                    body = "ab",
                ),
            )
            assertTrue("Duplicate Content-Length should be 400: $dupCl", dupCl.startsWith("HTTP/1.1 400"))

            val chunked = sendRawHttp(
                port,
                httpReq(
                    "POST /upload?session=s1&req=r1 HTTP/1.1",
                    "Host: 127.0.0.1",
                    "X-MBrowser-Token: $oldToken",
                    "Transfer-Encoding: chunked",
                    body = "0\r\n\r\n",
                ),
            )
            assertTrue("Transfer-Encoding should be 400: $chunked", chunked.startsWith("HTTP/1.1 400"))

            val bareLf = sendRawHttp(
                port,
                httpReq("GET /cue?session=s1&id=c1 HTTP/1.1", "Host: 127.0.0.1", "X-MBrowser-Token: $oldToken", sep = "\n"),
            )
            assertTrue("Bare LF should be 400: $bareLf", bareLf.startsWith("HTTP/1.1 400"))

            val missingColon = sendRawHttp(
                port,
                httpReq("GET /cue?session=s1&id=c1 HTTP/1.1", "Host 127.0.0.1", "X-MBrowser-Token: $oldToken"),
            )
            assertTrue("Missing colon header should be 400: $missingColon", missingColon.startsWith("HTTP/1.1 400"))

            // Premature EOF without CRLF must be rejected as 400 (B225)
            val eofLine = sendRawHttp(port, "GET /cue?session=s1&id=c1 HTTP/1.1", shutdownOutput = true)
            assertTrue("Premature EOF should be 400 or empty: $eofLine", eofLine.startsWith("HTTP/1.1 400"))

            // Unknown upload req rejected before body buffering (B213)
            val unknownUpload = sendRawHttp(
                port,
                httpReq(
                    "POST /upload?session=missing&req=none HTTP/1.1",
                    "Host: 127.0.0.1",
                    "X-MBrowser-Token: $oldToken",
                    "Content-Length: 4",
                    body = "test",
                ),
            )
            assertTrue("Unknown upload should be 404: $unknownUpload", unknownUpload.startsWith("HTTP/1.1 404"))

            // Structured UploadKey prevents ":" collisions (B213)
            val d1 = server.registerUpload("a:b", "c")
            val d2 = server.registerUpload("a", "b:c")
            val r1 = sendRawHttp(
                port,
                httpReq(
                    "POST /upload?session=a%3Ab&req=c HTTP/1.1",
                    "Host: 127.0.0.1",
                    "X-MBrowser-Token: $oldToken",
                    "Content-Length: 2",
                    body = "OK",
                ),
            )
            val r2 = sendRawHttp(
                port,
                httpReq(
                    "POST /upload?session=a&req=b%3Ac HTTP/1.1",
                    "Host: 127.0.0.1",
                    "X-MBrowser-Token: $oldToken",
                    "Content-Length: 2",
                    body = "NO",
                ),
            )
            assertTrue(r1.startsWith("HTTP/1.1 200"))
            assertTrue(r2.startsWith("HTTP/1.1 200"))
            assertArrayEquals("OK".toByteArray(), d1.await())
            assertArrayEquals("NO".toByteArray(), d2.await())

            // Full live channel returns 503 (B213)
            val liveCh = server.openLivePcmChannel("live1")
            var saw503 = false
            repeat(80) {
                val resp = sendRawHttp(
                    port,
                    httpReq(
                        "POST /live-pcm?session=live1&at=0&rate=16000 HTTP/1.1",
                        "Host: 127.0.0.1",
                        "X-MBrowser-Token: $oldToken",
                        "Content-Length: 2",
                        body = "\u0001\u0000",
                    ),
                )
                if (resp.startsWith("HTTP/1.1 503")) saw503 = true
            }
            assertTrue("Expected 503 when live PCM channel fills up", saw503)
            liveCh.close()

            // clearSession rotates token so oldToken gets 403 (B213)
            server.clearSession("live1")
            assertNotEquals(oldToken, server.token)
            val staleTokenResp = sendRawHttp(
                port,
                httpReq("GET /cue?session=s1&id=c1 HTTP/1.1", "Host: 127.0.0.1", "X-MBrowser-Token: $oldToken"),
            )
            assertTrue("Old token after clearSession must get 403: $staleTokenResp", staleTokenResp.startsWith("HTTP/1.1 403"))
        } finally {
            server.close()
        }
    }

    @Test
    fun parseContentDispositionHandlesRfc5987AndQuotedSemicolon() {
        assertEquals(
            "report 1.pdf",
            parseContentDispositionFilename("attachment; filename=\"fallback.pdf\"; filename*=UTF-8'en'report%201.pdf"),
        )
        assertEquals(
            "a;b.txt",
            parseContentDispositionFilename("attachment; filename=\"a;b.txt\""),
        )
    }

    @Test
    fun geckoEnginePoliciesStripTrailingFqdnDot() {
        assertEquals("example.org", parseHttpHost("https://Example.ORG.:443/path"))
        assertEquals("https://example.org", parseHttpOriginKey("https://Example.ORG.:443/path"))
    }

    @Test
    fun configBuilderRespectsUBlockExceptionAndGlobalFingerprintCache() {
        val state = GeckoSharedRuntimeState(Handler(Looper.getMainLooper()), Executors.newSingleThreadExecutor())
        val builder = GeckoExtensionConfigBuilder(state)
        val adBlock = AdBlockConfig(
            adGuardEnabled = false,
            uBlockEnabled = true,
            customRules = listOf("||ads.example^", "@@||ads.example^", "||tracker.example^"),
        )
        val fp = FingerprintConfig(canvasNoise = true, audioContextNoise = true)
        builder.buildConfigPayload(
            adBlock = adBlock,
            proxyProfiles = emptyList(),
            siteRules = emptyList(),
            globalProxyId = "direct",
            incognitoDefaultProxyId = "direct",
            proxyKillSwitch = true,
            tabs = listOf(BrowserTabState(id = "t1", profileId = "default", desktopMode = true)),
            fingerprint = fp,
            siteCachedImageHosts = emptyList(),
            cachedImagesDefault = false,
        )
        assertFalse(builder.fastBlockedHosts.contains("ads.example"))
        assertTrue(builder.fastBlockedHosts.contains("tracker.example"))
    }

    @Test
    fun adBlockedBatchDropsIncognitoAndUnknownTabEventsWithoutInflatingCount() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val state = GeckoSharedRuntimeState(Handler(Looper.getMainLooper()), Executors.newSingleThreadExecutor())
        state.lastKnownTabs["pub"] = BrowserTabState(id = "pub", profileId = "default", incognito = false)
        state.lastKnownTabs["priv"] = BrowserTabState(id = "priv", profileId = "default", incognito = true)
        val engine = MBrowserGeckoEngine(app)
        val captured = mutableListOf<Pair<List<BlockedTrackerEvent>, Int>>()
        engine.onAdsBlocked = { list, count -> captured += list to count }
        val handler = GeckoExtensionMessageHandler(
            engine = engine,
            state = state,
            imageDocumentPorts = java.util.concurrent.ConcurrentHashMap(),
            completeTabCommand = { _, _, _ -> },
            onConfigAppliedRevision = {},
            cancelLoadWatchdog = {},
        )

        // Whole incognito batch dropped
        handler.handle(
            JSONObject()
                .put("type", "adBlockedBatch")
                .put("tabId", "priv")
                .put("count", 5)
                .put("events", JSONArray().put(JSONObject().put("domain", "evil.example"))),
        )
        assertTrue(captured.isEmpty())

        // Mixed batch keeps only verified non-incognito event and uses kept size as count
        handler.handle(
            JSONObject()
                .put("type", "adBlockedBatch")
                .put("count", 10)
                .put(
                    "events",
                    JSONArray()
                        .put(JSONObject().put("tabId", "pub").put("domain", "ok.example"))
                        .put(JSONObject().put("tabId", "priv").put("domain", "secret.example"))
                        .put(JSONObject().put("tabId", "unknown").put("domain", "unknown.example")),
                ),
        )
        assertEquals(1, captured.size)
        assertEquals(listOf("ok.example"), captured.single().first.map { it.domain })
        assertEquals(1, captured.single().second)
    }

    @Test
    fun mediaSessionBridgeProtectsActivePlaybackClampsNonFiniteAndClearsOnStopDispose() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bridge = GeckoMediaSessionBridge(app, isLiveSession = { _, _ -> true }) { _, _ -> }
        WebMediaControlRegistry.bridge = bridge
        val sessionA = GeckoSession()
        val sessionB = GeckoSession()
        val msA = FakeMediaSession(sessionA)
        val msB = FakeMediaSession(sessionB)
        val delA = bridge.buildDelegate("A", false, { "A" }) { _, _, _ -> }
        val delB = bridge.buildDelegate("B", false, { "B" }) { _, _, _ -> }

        delA.onActivated(sessionA, msA)
        delA.onPlay(sessionA, msA)
        delA.onPositionState(sessionA, msA, FakePositionState(Double.NaN, Double.POSITIVE_INFINITY, Double.NaN))
        assertEquals(0.0, bridge.mediaState.value.durationSec, 0.0)
        assertEquals(0.0, bridge.mediaState.value.positionSec, 0.0)

        // Activating a non-playing tab must not steal active playback controls
        delB.onActivated(sessionB, msB)
        assertEquals("A", bridge.mediaState.value.tabId)

        bridge.stop()
        assertFalse(bridge.isTabMediaActive("A"))
        assertFalse(bridge.isTabMediaActive("B"))

        bridge.dispose()
        assertNull(WebMediaControlRegistry.bridge)
    }

    @Test
    fun tabPreviewStoreReplacesAtomicallyAndNeverPersistsIncognito() {
        val store = TabPreviewStore(tempFolder.newFolder("previews"))
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        store.put("pub", bmp, incognito = false)
        store.put("pub", bmp, incognito = false)
        store.put("priv", bmp, incognito = true)
        store.flushDiskWritesForTest()

        val dir = tempFolder.root.resolve("previews/tab_previews")
        val names = dir.listFiles().orEmpty().map { it.name }
        assertTrue(names.any { it.contains("pub") })
        assertFalse(names.any { it.contains("priv") })

        store.clearIncognito(listOf("priv"))
        assertNull(store.get("priv", incognito = true))
        assertNotNull(store.get("pub", incognito = false))
    }
}
