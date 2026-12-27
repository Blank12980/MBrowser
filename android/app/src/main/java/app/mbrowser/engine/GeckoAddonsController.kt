package app.mbrowser.engine

import app.mbrowser.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val ADDONS_TIMEOUT_MS = 35_000L
private const val INSTALL_TIMEOUT_MS = 120_000L
private const val PENDING_INSTALL_TTL_MS = 60_000L
private const val HTTPS_DEFAULT_PORT = 443

class GeckoAddonsController internal constructor(
    private val state: GeckoSharedRuntimeState,
    private val runtimeProvider: () -> GeckoRuntime,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : ExtensionsAddonsPort {
    internal data class PendingUserInstall(
        val token: String,
        val expectedUri: String,
        val expectedExtensionId: String?,
        val allowPrivate: Boolean,
        val expiresAtMs: Long,
    )

    private val cachedExtensions = ConcurrentHashMap<String, WebExtension>()
    private val pendingLock = Any()

    override var onAddonPermissionRequest: ((AddonPermissionPrompt) -> Unit)? = null
    override var onCancelAddonPrompt: ((String) -> Unit)? = null

    @Volatile
    private var promptDelegateInstalled = false

    @Volatile
    private var pendingUserInstall: PendingUserInstall? = null

    private var activeInstallToken: String? = null
    private var activePromptId: String? = null
    private var activePromptCanceller: (() -> Unit)? = null
    private val activeUpdateCancellers = ConcurrentHashMap<String, () -> Unit>()

    private val promptDelegate = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<WebExtension.PermissionPromptResponse> = handleInstallPromptRequest(
            extId = extension.id,
            extName = extension.metaData?.name?.takeIf { it.isNotBlank() } ?: extension.id,
            locationUri = extension.location,
            requestedPerms = (permissions.map { it } + dataCollectionPermissions.map { it }).filter { it.isNotBlank() },
            requestedOrigins = origins.filter { it.isNotBlank() },
        )

        override fun onUpdatePrompt(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<AllowOrDeny> {
            if (state.disposed || isProtectedCoreExtension(extension)) {
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            val newPerms = (permissions.map { it } + dataCollectionPermissions.map { it }).filter { it.isNotBlank() }
            val newOrigins = origins.map { it }.filter { it.isNotBlank() }
            if (newPerms.isEmpty() && newOrigins.isEmpty()) {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
            val handler = onAddonPermissionRequest
                ?: return GeckoResult.fromValue(AllowOrDeny.DENY)
            val result = GeckoResult<AllowOrDeny>()
            val decided = AtomicBoolean(false)
            val promptId = "addon-update-${UUID.randomUUID()}"
            val timeoutRunnable = Runnable {
                activeUpdateCancellers.remove(promptId)?.invoke()
            }
            val cancelPrompt = {
                state.mainHandler.removeCallbacks(timeoutRunnable)
                activeUpdateCancellers.remove(promptId)
                if (decided.compareAndSet(false, true)) {
                    state.runOnMain { result.complete(AllowOrDeny.DENY) }
                    state.mainHandler.post { onCancelAddonPrompt?.invoke(promptId) }
                }
            }
            activeUpdateCancellers[promptId] = cancelPrompt
            state.mainHandler.postDelayed(timeoutRunnable, INSTALL_TIMEOUT_MS)
            val extName = extension.metaData?.name?.takeIf { it.isNotBlank() } ?: extension.id
            state.mainHandler.post {
                if (state.disposed || decided.get()) {
                    cancelPrompt()
                    return@post
                }
                handler(
                    AddonPermissionPrompt(
                        id = promptId,
                        extensionId = extension.id,
                        extensionName = extName,
                        permissions = newPerms,
                        origins = newOrigins,
                        isUpdate = true,
                        defaultAllowPrivate = false,
                        onDecision = { allowed, _ ->
                            state.mainHandler.removeCallbacks(timeoutRunnable)
                            activeUpdateCancellers.remove(promptId)
                            if (decided.compareAndSet(false, true)) {
                                state.runOnMain {
                                    result.complete(if (allowed && !state.disposed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                                }
                            }
                        },
                    ),
                )
            }
            return result
        }

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.DENY)
    }

    internal fun handleInstallPromptRequest(
        extId: String,
        extName: String,
        locationUri: String?,
        requestedPerms: List<String>,
        requestedOrigins: List<String>,
    ): GeckoResult<WebExtension.PermissionPromptResponse> {
        if (state.disposed) {
            return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
        }
        val pending = matchAndConsumePendingInstall(extId, locationUri)
            ?: return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
        val handler = onAddonPermissionRequest
            ?: return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
        val result = GeckoResult<WebExtension.PermissionPromptResponse>()
        val decided = AtomicBoolean(false)
        val promptId = "addon-install-${UUID.randomUUID()}"
        val registered = registerActivePrompt(pending.token, promptId) {
            if (decided.compareAndSet(false, true)) {
                state.runOnMain {
                    result.complete(WebExtension.PermissionPromptResponse(false, false, false))
                }
            }
        }
        if (!registered) {
            return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
        }
        state.mainHandler.post {
            if (state.disposed || decided.get()) {
                if (decided.compareAndSet(false, true)) {
                    result.complete(WebExtension.PermissionPromptResponse(false, false, false))
                }
                return@post
            }
            handler(
                AddonPermissionPrompt(
                    id = promptId,
                    extensionId = extId,
                    extensionName = extName.ifBlank { extId },
                    permissions = requestedPerms,
                    origins = requestedOrigins,
                    isUpdate = false,
                    defaultAllowPrivate = pending.allowPrivate,
                    sourceUrl = pending.expectedUri,
                    onDecision = { allowed, allowPrivate ->
                        if (decided.compareAndSet(false, true)) {
                            state.runOnMain {
                                val grant = allowed && !state.disposed
                                result.complete(
                                    WebExtension.PermissionPromptResponse(grant, allowPrivate && grant, false),
                                )
                            }
                        }
                    },
                ),
            )
        }
        return result
    }

    internal fun setPendingInstallForTest(
        expectedUri: String,
        expectedExtensionId: String? = null,
        allowPrivate: Boolean = false,
        expiresAtMs: Long = nowMs() + PENDING_INSTALL_TTL_MS,
    ): String {
        val token = UUID.randomUUID().toString()
        synchronized(pendingLock) {
            activeInstallToken = token
            pendingUserInstall = PendingUserInstall(
                token = token,
                expectedUri = expectedUri,
                expectedExtensionId = expectedExtensionId,
                allowPrivate = allowPrivate,
                expiresAtMs = expiresAtMs,
            )
        }
        return token
    }

    fun dispose() {
        if (promptDelegateInstalled) {
            runCatching { runtimeProvider().webExtensionController.promptDelegate = null }
            promptDelegateInstalled = false
        }
        var installCanceller: (() -> Unit)? = null
        synchronized(pendingLock) {
            installCanceller = activePromptCanceller
            pendingUserInstall = null
            activeInstallToken = null
            activePromptId = null
            activePromptCanceller = null
        }
        installCanceller?.invoke()
        activeUpdateCancellers.values.toList().forEach { it.invoke() }
        activeUpdateCancellers.clear()
        onAddonPermissionRequest = null
        onCancelAddonPrompt = null
    }

    internal fun triggerCancelActivePromptForTest(token: String) {
        cancelActivePromptForToken(token)
    }

    private fun registerActivePrompt(token: String, promptId: String, canceller: () -> Unit): Boolean =
        synchronized(pendingLock) {
            if (activeInstallToken == token && !state.disposed) {
                activePromptId = promptId
                activePromptCanceller = canceller
                true
            } else {
                false
            }
        }

    internal fun matchAndConsumePendingInstall(
        extensionId: String,
        locationUri: String?,
        now: Long = nowMs(),
    ): PendingUserInstall? = synchronized(pendingLock) {
        val pending = pendingUserInstall ?: return@synchronized null
        if (now > pending.expiresAtMs) {
            pendingUserInstall = null
            return@synchronized null
        }
        if (!urisMatch(pending.expectedUri, locationUri)) return@synchronized null
        val expectedId = pending.expectedExtensionId
        if (expectedId != null && expectedId != extensionId) return@synchronized null
        pendingUserInstall = null
        pending
    }

    override suspend fun listInstalledUserAddons(): Result<List<InstalledWebExtensionInfo>> {
        val controller = ensureController()
        val result = awaitGeckoResultOnMain { controller.list() }
        return result.map { list ->
            val userExts = list.orEmpty().filterNot { isProtectedCoreExtension(it) }
            cachedExtensions.clear()
            userExts.forEach { ext -> cachedExtensions[ext.id] = ext }
            userExts.map(::toInfo).sortedBy { it.name.lowercase() }
        }
    }

    override suspend fun installFromUri(
        xpiUrl: String,
        allowPrivate: Boolean,
        expectedExtensionId: String?,
    ): Result<InstalledWebExtensionInfo> {
        val cleanUrl = xpiUrl.trim()
        if (!AmoCatalogClient.isAllowedCustomXpiUrl(cleanUrl)) {
            return Result.failure(
                IllegalArgumentException(
                    appStr(R.string.addons_invalid_xpi_url, "Enter a valid HTTPS URL for the .xpi file"),
                ),
            )
        }
        val controller = ensureController()
        val token = UUID.randomUUID().toString()
        val alreadyBusy = synchronized(pendingLock) {
            val active = activeInstallToken != null
            if (!active) {
                activeInstallToken = token
                pendingUserInstall = PendingUserInstall(
                    token = token,
                    expectedUri = cleanUrl,
                    expectedExtensionId = expectedExtensionId?.trim()?.takeIf { it.isNotBlank() },
                    allowPrivate = allowPrivate,
                    expiresAtMs = nowMs() + PENDING_INSTALL_TTL_MS,
                )
            }
            active
        }
        if (alreadyBusy) {
            return Result.failure(
                IllegalStateException(
                    appStr(R.string.addons_install_already_in_progress, "Another extension installation is already in progress"),
                ),
            )
        }
        return try {
            val result = awaitInstallGeckoResultOnMain(token) {
                controller.install(cleanUrl, WebExtensionController.INSTALLATION_METHOD_MANAGER)
            }
            result.map { ext ->
                cachedExtensions[ext.id] = ext
                toInfo(ext)
            }
        } finally {
            clearInstallState(token)
        }
    }

    private fun clearInstallState(token: String) {
        synchronized(pendingLock) {
            if (pendingUserInstall?.token == token) pendingUserInstall = null
            if (activeInstallToken == token) {
                activeInstallToken = null
                activePromptId = null
                activePromptCanceller = null
            }
        }
    }

    private fun cancelActivePromptForToken(token: String) {
        var promptId: String? = null
        var canceller: (() -> Unit)? = null
        synchronized(pendingLock) {
            if (activeInstallToken == token) {
                promptId = activePromptId
                canceller = activePromptCanceller
                activePromptId = null
                activePromptCanceller = null
            }
        }
        canceller?.invoke()
        promptId?.let { id -> state.mainHandler.post { onCancelAddonPrompt?.invoke(id) } }
    }

    override suspend fun setEnabled(extensionId: String, enabled: Boolean): Result<InstalledWebExtensionInfo> {
        if (extensionId == BUILTIN_CORE_EXTENSION_ID) {
            return Result.failure(
                IllegalArgumentException(
                    appStr(R.string.addons_core_cannot_disable, "Built-in mbrowser-core engine cannot be disabled."),
                ),
            )
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(
                IllegalStateException(
                    appStr(R.string.addons_not_found, "Extension %1\$s not found", extensionId),
                ),
            )
        val res = awaitGeckoResultOnMain {
            if (enabled) {
                controller.enable(ext, WebExtensionController.EnableSource.USER)
            } else {
                controller.disable(ext, WebExtensionController.EnableSource.USER)
            }
        }
        return res.map { updated ->
            cachedExtensions[updated.id] = updated
            toInfo(updated)
        }
    }

    override suspend fun setAllowedInPrivateBrowsing(
        extensionId: String,
        allowed: Boolean,
    ): Result<InstalledWebExtensionInfo> {
        if (extensionId == BUILTIN_CORE_EXTENSION_ID) {
            return Result.failure(
                IllegalArgumentException(
                    appStr(R.string.addons_core_always_incognito, "Built-in core is always active in Incognito."),
                ),
            )
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(
                IllegalStateException(
                    appStr(R.string.addons_not_found, "Extension %1\$s not found", extensionId),
                ),
            )
        val res = awaitGeckoResultOnMain { controller.setAllowedInPrivateBrowsing(ext, allowed) }
        return res.map { updated ->
            cachedExtensions[updated.id] = updated
            toInfo(updated)
        }
    }

    override suspend fun uninstall(extensionId: String): Result<Unit> {
        if (extensionId == BUILTIN_CORE_EXTENSION_ID) {
            return Result.failure(
                IllegalArgumentException(
                    appStr(R.string.addons_core_cannot_uninstall, "Built-in mbrowser-core engine cannot be removed."),
                ),
            )
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(
                IllegalStateException(
                    appStr(R.string.addons_not_found, "Extension %1\$s not found", extensionId),
                ),
            )
        val res = awaitVoidGeckoResultOnMain { controller.uninstall(ext) }
        return res.map {
            cachedExtensions.remove(extensionId)
        }
    }

    private suspend fun ensureController(): WebExtensionController = withContext(Dispatchers.Main.immediate) {
        val controller = runtimeProvider().webExtensionController
        if (!promptDelegateInstalled && !state.disposed) {
            controller.promptDelegate = promptDelegate
            promptDelegateInstalled = true
        }
        controller
    }

    private suspend fun findExtension(
        controller: WebExtensionController,
        extensionId: String,
    ): WebExtension? {
        cachedExtensions[extensionId]?.let { return it }
        val refreshed = awaitGeckoResultOnMain { controller.list() }.getOrNull().orEmpty()
        refreshed.filterNot(::isProtectedCoreExtension).forEach { cachedExtensions[it.id] = it }
        return cachedExtensions[extensionId]
    }

    private suspend fun <T> awaitGeckoResultOnMain(action: () -> GeckoResult<T>?): Result<T> =
        GeckoAddonsResultAwaiter.awaitGeckoResultOnMain(state::runOnMain, { state.disposed }, action)

    private suspend fun awaitInstallGeckoResultOnMain(token: String, action: () -> GeckoResult<WebExtension>?): Result<WebExtension> =
        GeckoAddonsResultAwaiter.awaitInstallGeckoResultOnMain(
            state::runOnMain, { state.disposed }, ::cancelActivePromptForToken, token, action,
        )

    private suspend fun awaitVoidGeckoResultOnMain(action: () -> GeckoResult<Void>?): Result<Unit> =
        GeckoAddonsResultAwaiter.awaitVoidGeckoResultOnMain(state::runOnMain, { state.disposed }, action)

    private fun toInfo(ext: WebExtension): InstalledWebExtensionInfo = GeckoAddonsResultAwaiter.toInfo(ext)

    companion object {
        const val BUILTIN_CORE_EXTENSION_ID = "mbrowser-core@mbrowser.app"

        internal fun isProtectedCoreExtension(ext: WebExtension): Boolean =
            ext.isBuiltIn || ext.id == BUILTIN_CORE_EXTENSION_ID

        internal fun isProtectedId(id: String): Boolean = id == BUILTIN_CORE_EXTENSION_ID

        internal fun canonicalizeInstallUri(raw: String?): String? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "https" || uri.rawUserInfo != null) return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port == HTTPS_DEFAULT_PORT) -1 else uri.port
            val portPart = if (port > 0) ":$port" else ""
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val queryPart = uri.rawQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$host$portPart$path$queryPart"
        }

        internal fun urisMatch(expectedUri: String, actualLocation: String?): Boolean {
            val expected = canonicalizeInstallUri(expectedUri) ?: return false
            val actual = canonicalizeInstallUri(actualLocation) ?: return false
            return expected == actual
        }
    }
}
