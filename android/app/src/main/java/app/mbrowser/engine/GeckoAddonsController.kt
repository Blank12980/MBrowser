package app.mbrowser.engine

import app.mbrowser.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val ADDONS_TIMEOUT_MS = 35_000L
private const val PENDING_INSTALL_TTL_MS = 60_000L

data class AddonPermissionPrompt(
    val id: String,
    val extensionId: String,
    val extensionName: String,
    val permissions: List<String>,
    val origins: List<String>,
    val isUpdate: Boolean,
    val defaultAllowPrivate: Boolean,
    val onDecision: (allowed: Boolean, allowPrivate: Boolean) -> Unit,
)

data class InstalledWebExtensionInfo(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val allowedInPrivateBrowsing: Boolean,
    val homepageUrl: String,
    val optionsPageUrl: String,
    val amoListingUrl: String,
    val permissions: List<String>,
)

/**
 * Manages user-installed Mozilla WebExtensions via GeckoView [WebExtensionController]
 * while shielding MBrowser's built-in `mbrowser-core@mbrowser.app` extension from accidental removal.
 */
class GeckoAddonsController internal constructor(
    private val state: GeckoSharedRuntimeState,
    private val runtimeProvider: () -> GeckoRuntime,
) {
    private data class PendingUserInstall(
        val expectedUri: String,
        val expectedExtensionId: String?,
        val allowPrivate: Boolean,
        val expiresAtMs: Long,
    )

    private val cachedExtensions = ConcurrentHashMap<String, WebExtension>()
    private val pendingLock = Any()

    var onAddonPermissionRequest: ((AddonPermissionPrompt) -> Unit)? = null

    @Volatile
    private var promptDelegateInstalled = false

    @Volatile
    private var pendingUserInstall: PendingUserInstall? = null

    private val promptDelegate = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<WebExtension.PermissionPromptResponse> {
            val pending = consumePendingInstallLocked()
            val extId = extension.id
            val validPending = pending != null &&
                pending.expectedUri.isNotBlank() &&
                System.currentTimeMillis() <= pending.expiresAtMs &&
                (pending.expectedExtensionId == null || pending.expectedExtensionId == extId)
            if (!validPending) {
                return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(false, false, false))
            }
            val requestedPerms = permissions.map { it }.filter { it.isNotBlank() }
            val requestedOrigins = origins.map { it }.filter { it.isNotBlank() }
            val handler = onAddonPermissionRequest
            if (handler == null) {
                return GeckoResult.fromValue(
                    WebExtension.PermissionPromptResponse(true, pending?.allowPrivate == true, false),
                )
            }
            val result = GeckoResult<WebExtension.PermissionPromptResponse>()
            val decided = AtomicBoolean(false)
            val extName = extension.metaData?.name?.takeIf { it.isNotBlank() } ?: extId
            state.mainHandler.post {
                handler(
                    AddonPermissionPrompt(
                        id = "addon-install-${UUID.randomUUID()}",
                        extensionId = extId,
                        extensionName = extName,
                        permissions = requestedPerms,
                        origins = requestedOrigins,
                        isUpdate = false,
                        defaultAllowPrivate = pending?.allowPrivate == true,
                        onDecision = { allowed, allowPrivate ->
                            if (decided.compareAndSet(false, true)) {
                                state.runOnMain {
                                    result.complete(
                                        WebExtension.PermissionPromptResponse(allowed, allowPrivate && allowed, false),
                                    )
                                }
                            }
                        },
                    ),
                )
            }
            return result
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<AllowOrDeny> {
            val newPerms = permissions.map { it }.filter { it.isNotBlank() }
            val newOrigins = origins.map { it }.filter { it.isNotBlank() }
            if (newPerms.isEmpty() && newOrigins.isEmpty()) {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
            val handler = onAddonPermissionRequest
                ?: return GeckoResult.fromValue(AllowOrDeny.DENY)
            val result = GeckoResult<AllowOrDeny>()
            val decided = AtomicBoolean(false)
            val extName = extension.metaData?.name?.takeIf { it.isNotBlank() } ?: extension.id
            state.mainHandler.post {
                handler(
                    AddonPermissionPrompt(
                        id = "addon-update-${UUID.randomUUID()}",
                        extensionId = extension.id,
                        extensionName = extName,
                        permissions = newPerms,
                        origins = newOrigins,
                        isUpdate = true,
                        defaultAllowPrivate = false,
                        onDecision = { allowed, _ ->
                            if (decided.compareAndSet(false, true)) {
                                state.runOnMain {
                                    result.complete(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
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

    private fun consumePendingInstallLocked(): PendingUserInstall? = synchronized(pendingLock) {
        val current = pendingUserInstall
        pendingUserInstall = null
        current
    }

    suspend fun listInstalledUserAddons(): Result<List<InstalledWebExtensionInfo>> {
        val controller = ensureController()
        val result = awaitGeckoResultOnMain { controller.list() }
        return result.map { list ->
            val userExts = list.orEmpty().filterNot { isProtectedCoreExtension(it) }
            cachedExtensions.clear()
            userExts.forEach { ext -> cachedExtensions[ext.id] = ext }
            userExts.map(::toInfo).sortedBy { it.name.lowercase() }
        }
    }

    suspend fun installFromUri(
        xpiUrl: String,
        allowPrivate: Boolean = false,
        expectedExtensionId: String? = null,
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
        synchronized(pendingLock) {
            pendingUserInstall = PendingUserInstall(
                expectedUri = cleanUrl,
                expectedExtensionId = expectedExtensionId?.trim()?.takeIf { it.isNotBlank() },
                allowPrivate = allowPrivate,
                expiresAtMs = System.currentTimeMillis() + PENDING_INSTALL_TTL_MS,
            )
        }
        return try {
            val result = awaitGeckoResultOnMain {
                controller.install(cleanUrl, WebExtensionController.INSTALLATION_METHOD_MANAGER)
            }
            result.map { ext ->
                cachedExtensions[ext.id] = ext
                toInfo(ext)
            }
        } finally {
            synchronized(pendingLock) {
                pendingUserInstall = null
            }
        }
    }

    suspend fun setEnabled(extensionId: String, enabled: Boolean): Result<InstalledWebExtensionInfo> {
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

    suspend fun setAllowedInPrivateBrowsing(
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

    suspend fun uninstall(extensionId: String): Result<Unit> {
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

    private fun ensureController(): WebExtensionController {
        val controller = runtimeProvider().webExtensionController
        if (!promptDelegateInstalled) {
            state.runOnMain {
                if (!promptDelegateInstalled && !state.disposed) {
                    controller.promptDelegate = promptDelegate
                    promptDelegateInstalled = true
                }
            }
        }
        return controller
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

    private suspend fun <T> awaitGeckoResultOnMain(
        action: () -> GeckoResult<T>?,
    ): Result<T> {
        val deferred = CompletableDeferred<Result<T>>()
        state.runOnMain {
            if (state.disposed) {
                deferred.complete(
                    Result.failure(
                        IllegalStateException(appStr(R.string.addons_runtime_stopped, "GeckoRuntime is already stopped")),
                    ),
                )
                return@runOnMain
            }
            val geckoResult = action()
            if (geckoResult == null) {
                deferred.complete(
                    Result.failure(IOException(appStr(R.string.addons_geckoview_no_result, "GeckoView returned no result"))),
                )
                return@runOnMain
            }
            geckoResult.accept(
                { value ->
                    if (value == null) {
                        deferred.complete(
                            Result.failure(
                                IOException(appStr(R.string.addons_empty_controller_response, "Empty WebExtensionController response")),
                            ),
                        )
                    } else {
                        deferred.complete(Result.success(value))
                    }
                },
                { err ->
                    deferred.complete(
                        Result.failure(
                            err ?: IOException(appStr(R.string.addons_controller_error, "WebExtensionController error")),
                        ),
                    )
                },
            )
        }
        return withTimeoutOrNull(ADDONS_TIMEOUT_MS) { deferred.await() }
            ?: Result.failure(
                IOException(appStr(R.string.addons_controller_timeout, "WebExtensionController operation timed out")),
            )
    }

    private suspend fun awaitVoidGeckoResultOnMain(
        action: () -> GeckoResult<Void>?,
    ): Result<Unit> {
        val deferred = CompletableDeferred<Result<Unit>>()
        state.runOnMain {
            if (state.disposed) {
                deferred.complete(
                    Result.failure(
                        IllegalStateException(appStr(R.string.addons_runtime_stopped, "GeckoRuntime is already stopped")),
                    ),
                )
                return@runOnMain
            }
            val geckoResult = action()
            if (geckoResult == null) {
                deferred.complete(
                    Result.failure(IOException(appStr(R.string.addons_geckoview_no_result, "GeckoView returned no result"))),
                )
                return@runOnMain
            }
            geckoResult.accept(
                { deferred.complete(Result.success(Unit)) },
                { err ->
                    deferred.complete(
                        Result.failure(
                            err ?: IOException(appStr(R.string.addons_controller_error, "WebExtensionController error")),
                        ),
                    )
                },
            )
        }
        return withTimeoutOrNull(ADDONS_TIMEOUT_MS) { deferred.await() }
            ?: Result.failure(
                IOException(appStr(R.string.addons_controller_timeout, "WebExtensionController operation timed out")),
            )
    }

    private fun toInfo(ext: WebExtension): InstalledWebExtensionInfo {
        val meta = ext.metaData
        val perms = meta?.requiredPermissions?.toList().orEmpty() +
            meta?.requiredOrigins?.toList().orEmpty()
        return InstalledWebExtensionInfo(
            id = ext.id,
            name = meta?.name?.takeIf { it.isNotBlank() } ?: ext.id,
            version = meta?.version.orEmpty(),
            description = meta?.description.orEmpty(),
            enabled = meta?.enabled ?: false,
            allowedInPrivateBrowsing = meta?.allowedInPrivateBrowsing ?: false,
            homepageUrl = meta?.homepageUrl.orEmpty(),
            optionsPageUrl = meta?.optionsPageUrl.orEmpty(),
            amoListingUrl = meta?.amoListingUrl.orEmpty(),
            permissions = perms.distinct(),
        )
    }

    companion object {
        const val BUILTIN_CORE_EXTENSION_ID = "mbrowser-core@mbrowser.app"

        internal fun isProtectedCoreExtension(ext: WebExtension): Boolean =
            ext.isBuiltIn || ext.id == BUILTIN_CORE_EXTENSION_ID

        internal fun isProtectedId(id: String): Boolean = id == BUILTIN_CORE_EXTENSION_ID
    }
}
