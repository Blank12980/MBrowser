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

data class AddonPermissionPrompt(
    val id: String,
    val extensionId: String,
    val extensionName: String,
    val permissions: List<String>,
    val origins: List<String>,
    val isUpdate: Boolean,
    val defaultAllowPrivate: Boolean,
    val sourceUrl: String = "",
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

internal interface ExtensionsAddonsPort {
    var onAddonPermissionRequest: ((AddonPermissionPrompt) -> Unit)?
    var onCancelAddonPrompt: ((String) -> Unit)?
    suspend fun listInstalledUserAddons(): Result<List<InstalledWebExtensionInfo>>
    suspend fun installFromUri(
        xpiUrl: String,
        allowPrivate: Boolean = false,
        expectedExtensionId: String? = null,
    ): Result<InstalledWebExtensionInfo>
    suspend fun setEnabled(extensionId: String, enabled: Boolean): Result<InstalledWebExtensionInfo>
    suspend fun setAllowedInPrivateBrowsing(extensionId: String, allowed: Boolean): Result<InstalledWebExtensionInfo>
    suspend fun uninstall(extensionId: String): Result<Unit>
}

/**
 * Manages user-installed Mozilla WebExtensions via GeckoView [WebExtensionController]
 * while shielding MBrowser's built-in `mbrowser-core@mbrowser.app` extension from accidental removal.
 */

internal object GeckoAddonsResultAwaiter {
    private const val ADDONS_TIMEOUT_MS = 15_000L
    private const val INSTALL_TIMEOUT_MS = 120_000L

    suspend fun <T> awaitGeckoResultOnMain(
        runOnMain: (() -> Unit) -> Unit,
        isDisposed: () -> Boolean,
        action: () -> GeckoResult<T>?,
    ): Result<T> {
        val deferred = CompletableDeferred<Result<T>>()
        runOnMain {
            if (isDisposed()) {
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

    suspend fun awaitInstallGeckoResultOnMain(
        runOnMain: (() -> Unit) -> Unit,
        isDisposed: () -> Boolean,
        cancelPrompt: (String) -> Unit,
        token: String,
        action: () -> GeckoResult<WebExtension>?,
    ): Result<WebExtension> {
        val deferred = CompletableDeferred<Result<WebExtension>>()
        var launchedResult: GeckoResult<WebExtension>? = null
        runOnMain {
            if (isDisposed()) {
                deferred.complete(
                    Result.failure(
                        IllegalStateException(appStr(R.string.addons_runtime_stopped, "GeckoRuntime is already stopped")),
                    ),
                )
                return@runOnMain
            }
            val geckoResult = action()
            launchedResult = geckoResult
            if (geckoResult == null) {
                deferred.complete(
                    Result.failure(IOException(appStr(R.string.addons_geckoview_no_result, "GeckoView returned no result"))),
                )
                return@runOnMain
            }
            geckoResult.accept(
                { ext ->
                    if (ext == null) {
                        deferred.complete(
                            Result.failure(
                                IOException(appStr(R.string.addons_empty_controller_response, "Empty WebExtensionController response")),
                            ),
                        )
                    } else {
                        deferred.complete(Result.success(ext))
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
        return try {
            val outcome = withTimeoutOrNull(INSTALL_TIMEOUT_MS) { deferred.await() }
            if (outcome == null) {
                runOnMain { launchedResult?.cancel() }
                cancelPrompt(token)
                Result.failure(
                    IOException(appStr(R.string.addons_controller_timeout, "WebExtensionController operation timed out")),
                )
            } else {
                outcome
            }
        } catch (ce: CancellationException) {
            runOnMain { launchedResult?.cancel() }
            cancelPrompt(token)
            throw ce
        }
    }

    suspend fun awaitVoidGeckoResultOnMain(
        runOnMain: (() -> Unit) -> Unit,
        isDisposed: () -> Boolean,
        action: () -> GeckoResult<Void>?,
    ): Result<Unit> {
        val deferred = CompletableDeferred<Result<Unit>>()
        runOnMain {
            if (isDisposed()) {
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

    fun toInfo(ext: WebExtension): InstalledWebExtensionInfo {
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

}
