package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.engine.AddonPermissionPrompt
import app.mbrowser.engine.AmoAddonEntry
import app.mbrowser.engine.ExtensionsAddonsPort
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.InstalledWebExtensionInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ExtensionsCoordinatorTest {

    private class FakeAddonsPort : ExtensionsAddonsPort {
        override var onAddonPermissionRequest: ((AddonPermissionPrompt) -> Unit)? = null
        override var onCancelAddonPrompt: ((String) -> Unit)? = null

        val installed = mutableListOf<InstalledWebExtensionInfo>()
        var lastExpectedExtensionId: String? = null
        var installCallCount = 0
        var pendingInstallGate: CompletableDeferred<Result<InstalledWebExtensionInfo>>? = null

        override suspend fun listInstalledUserAddons(): Result<List<InstalledWebExtensionInfo>> =
            Result.success(installed.toList())

        override suspend fun installFromUri(
            xpiUrl: String,
            allowPrivate: Boolean,
            expectedExtensionId: String?,
        ): Result<InstalledWebExtensionInfo> {
            installCallCount++
            lastExpectedExtensionId = expectedExtensionId
            val gate = pendingInstallGate
            if (gate != null) return gate.await()
            val info = InstalledWebExtensionInfo(
                id = expectedExtensionId ?: "custom@ext",
                name = "Custom Ext",
                version = "1.0",
                description = "",
                enabled = true,
                allowedInPrivateBrowsing = allowPrivate,
                homepageUrl = "",
                optionsPageUrl = "",
                amoListingUrl = "",
                permissions = emptyList(),
            )
            installed += info
            return Result.success(info)
        }

        override suspend fun setEnabled(extensionId: String, enabled: Boolean) =
            Result.failure<InstalledWebExtensionInfo>(UnsupportedOperationException())

        override suspend fun setAllowedInPrivateBrowsing(extensionId: String, allowed: Boolean) =
            Result.failure<InstalledWebExtensionInfo>(UnsupportedOperationException())

        override suspend fun uninstall(extensionId: String) = Result.success(Unit)
    }

    private fun stubProxy(): ProxyResolutionPort = object : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options =
            HttpFileTransfer.Options()
        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    @Test
    fun installGuardsOverlapDismissesStalePromptAndAllowsRetryAndPreservesDetailGuid() = runTest {
        ApplicationProvider.getApplicationContext<Application>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeAddons = FakeAddonsPort()
        val gate = CompletableDeferred<Result<InstalledWebExtensionInfo>>()
        fakeAddons.pendingInstallGate = gate
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(BrowserTabState(id = "t1", profileId = "default", title = "Tab", url = "https://example.com"))))
        val coord = ExtensionsCoordinator(
            state = state,
            addonsController = fakeAddons,
            proxyPort = stubProxy(),
            openUrlInTab = {},
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
        )

        // HIGH-7: overlapping installs are ignored while one is already active
        coord.installCustomXpi("https://extensions.example/first.xpi", allowPrivate = false)
        coord.installCustomXpi("https://extensions.example/second.xpi", allowPrivate = false)
        coord.installFromAmo(
            AmoAddonEntry(
                slug = "ublock",
                guid = "uBlock0@raymondhill.net",
                name = "uBO",
                summary = "Content blocker",
                downloadUrl = "https://addons.mozilla.org/a.xpi",
            ),
        )
        advanceUntilIdle()
        assertEquals(1, fakeAddons.installCallCount)

        // Stale permission prompt is dismissed when controller cancels it
        fakeAddons.onAddonPermissionRequest?.invoke(
            AddonPermissionPrompt(
                id = "p-1",
                extensionId = "custom@ext",
                extensionName = "Custom",
                permissions = emptyList(),
                origins = emptyList(),
                isUpdate = false,
                defaultAllowPrivate = false,
                sourceUrl = "https://extensions.example/first.xpi",
                onDecision = { _, _ -> },
            ),
        )
        assertEquals("p-1", coord.extensionsState.value.pendingPermissionPrompt?.id)
        fakeAddons.onCancelAddonPrompt?.invoke("p-1")
        assertNull(coord.extensionsState.value.pendingPermissionPrompt)

        gate.complete(Result.failure(IllegalStateException("Cancelled")))
        advanceUntilIdle()
        assertNull(coord.extensionsState.value.installingSlug)

        // Retry with AMO entry succeeds after failure
        fakeAddons.pendingInstallGate = null
        coord.installFromAmo(
            AmoAddonEntry(
                slug = "ublock",
                guid = "uBlock0@raymondhill.net",
                name = "uBO",
                summary = "Content blocker",
                downloadUrl = "https://addons.mozilla.org/a.xpi",
            ),
        )
        advanceUntilIdle()
        assertEquals(2, fakeAddons.installCallCount)
        assertEquals("uBlock0@raymondhill.net", fakeAddons.lastExpectedExtensionId)
        assertTrue(coord.extensionsState.value.installed.any { it.id == "uBlock0@raymondhill.net" })
    }
}
