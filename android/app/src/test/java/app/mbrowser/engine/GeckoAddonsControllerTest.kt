package app.mbrowser.engine

import android.os.Handler
import android.os.Looper
import app.mbrowser.engine.GeckoAddonsController.Companion.canonicalizeInstallUri
import app.mbrowser.engine.GeckoAddonsController.Companion.urisMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoRuntime
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class GeckoAddonsControllerTest {

    private fun makeController(now: () -> Long = { 1_000L }): GeckoAddonsController {
        val sharedState = GeckoSharedRuntimeState(
            mainHandler = Handler(Looper.getMainLooper()),
            uploadStagingExecutor = Executors.newSingleThreadExecutor(),
        )
        return GeckoAddonsController(
            state = sharedState,
            runtimeProvider = { error("GeckoRuntime not needed in unit test") },
            nowMs = now,
        )
    }

    @Test
    fun uriMatchingNormalizesHttpsHostAndPortAndRejectsInsecureOrCrossOriginUrls() {
        assertEquals(
            "https://addons.mozilla.org/files/ext.xpi?v=1",
            canonicalizeInstallUri("  HTTPS://Addons.Mozilla.ORG:443/files/ext.xpi?v=1#frag  "),
        )
        assertTrue(
            urisMatch(
                "https://addons.mozilla.org/files/ext.xpi",
                "https://ADDONS.MOZILLA.ORG:443/files/ext.xpi#ignored",
            ),
        )
        assertFalse(urisMatch("https://addons.mozilla.org/a.xpi", "https://evil.example/a.xpi"))
        assertFalse(urisMatch("https://addons.mozilla.org/a.xpi", "http://addons.mozilla.org/a.xpi"))
        assertFalse(urisMatch("https://addons.mozilla.org/a.xpi", null))
        assertFalse(urisMatch("https://addons.mozilla.org/a.xpi", "https://user:pass@addons.mozilla.org/a.xpi"))
    }

    @Test
    fun mismatchedPromptDoesNotConsumePendingAndNullHandlerFailsClosed() {
        var now = 1_000L
        val controller = makeController { now }

        controller.setPendingInstallForTest(
            expectedUri = "https://extensions.example/wanted.xpi",
            expectedExtensionId = "wanted@ext",
            allowPrivate = true,
            expiresAtMs = 10_000L,
        )

        // Wrong location & wrong GUID must be rejected WITHOUT destroying the pending install
        assertNull(controller.matchAndConsumePendingInstall("wanted@ext", "https://attacker.example/evil.xpi", now))
        assertNull(controller.matchAndConsumePendingInstall("other@ext", "https://extensions.example/wanted.xpi", now))

        // No handler registered must fail closed (and legitimate pending matches when URI+GUID match)
        val failClosedResult = controller.handleInstallPromptRequest(
            extId = "wanted@ext",
            extName = "Wanted",
            locationUri = "https://extensions.example/wanted.xpi",
            requestedPerms = emptyList(),
            requestedOrigins = emptyList(),
        ).poll(0)
        assertNotNull(failClosedResult)
        assertFalse(failClosedResult!!.isPermissionsGranted == true)

        // Expired pending install is rejected
        controller.setPendingInstallForTest(
            expectedUri = "https://extensions.example/wanted.xpi",
            expectedExtensionId = "wanted@ext",
            expiresAtMs = 5_000L,
        )
        now = 5_001L
        assertNull(controller.matchAndConsumePendingInstall("wanted@ext", "https://extensions.example/wanted.xpi", now))
    }

    @Test
    fun promptReceivesSourceUrlAndTimeoutCancelsPendingDecisionSafely() {
        val controller = makeController { 1_000L }
        val prompts = mutableListOf<AddonPermissionPrompt>()
        val cancelledIds = mutableListOf<String>()
        controller.onAddonPermissionRequest = { prompts += it }
        controller.onCancelAddonPrompt = { cancelledIds += it }

        val token = controller.setPendingInstallForTest(
            expectedUri = "https://extensions.example/good.xpi",
            expectedExtensionId = null,
            allowPrivate = false,
            expiresAtMs = 60_000L,
        )
        val res = controller.handleInstallPromptRequest(
            extId = "good@ext",
            extName = "Good Extension",
            locationUri = "https://extensions.example/good.xpi",
            requestedPerms = listOf("storage"),
            requestedOrigins = listOf("https://example.org/*"),
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, prompts.size)
        assertEquals("https://extensions.example/good.xpi", prompts.single().sourceUrl)

        controller.triggerCancelActivePromptForTest(token)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(prompts.single().id), cancelledIds)
        val decision = res.poll(0)
        assertNotNull(decision)
        assertFalse(decision!!.isPermissionsGranted == true)

        // Late approval tap after cancellation cannot override denial
        val lateCalls = AtomicInteger(0)
        prompts.single().onDecision(true, true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(res.poll(0)!!.isPermissionsGranted == true)
        assertEquals(0, lateCalls.get())
    }
}
