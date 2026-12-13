package app.mbrowser.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val ADDONS_TIMEOUT_MS = 35_000L
private const val PENDING_INSTALL_TTL_MS = 60_000L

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
        val allowPrivate: Boolean,
        val expiresAtMs: Long,
    )

    private val cachedExtensions = ConcurrentHashMap<String, WebExtension>()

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
            val pending = pendingUserInstall
            val valid = pending != null && System.currentTimeMillis() <= pending.expiresAtMs
            val response = if (valid) {
                WebExtension.PermissionPromptResponse(true, pending?.allowPrivate == true, false)
            } else {
                WebExtension.PermissionPromptResponse(false, false, false)
            }
            return GeckoResult.fromValue(response)
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<out String>,
            origins: Array<out String>,
            dataCollectionPermissions: Array<out String>,
        ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.DENY)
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
    ): Result<InstalledWebExtensionInfo> {
        val cleanUrl = xpiUrl.trim()
        if (!AmoCatalogClient.isAllowedCustomXpiUrl(cleanUrl)) {
            return Result.failure(IllegalArgumentException("Укажите корректный HTTPS URL файла .xpi"))
        }
        val controller = ensureController()
        pendingUserInstall = PendingUserInstall(
            allowPrivate = allowPrivate,
            expiresAtMs = System.currentTimeMillis() + PENDING_INSTALL_TTL_MS,
        )
        return try {
            val result = awaitGeckoResultOnMain {
                controller.install(cleanUrl, WebExtensionController.INSTALLATION_METHOD_MANAGER)
            }
            result.map { ext ->
                cachedExtensions[ext.id] = ext
                toInfo(ext)
            }
        } finally {
            pendingUserInstall = null
        }
    }

    suspend fun setEnabled(extensionId: String, enabled: Boolean): Result<InstalledWebExtensionInfo> {
        if (extensionId == BUILTIN_CORE_EXTENSION_ID) {
            return Result.failure(IllegalArgumentException("Встроенное ядро mbrowser-core нельзя отключать."))
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(IllegalStateException("Расширение $extensionId не найдено"))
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
            return Result.failure(IllegalArgumentException("Встроенное ядро всегда активно в инкогнито."))
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(IllegalStateException("Расширение $extensionId не найдено"))
        val res = awaitGeckoResultOnMain { controller.setAllowedInPrivateBrowsing(ext, allowed) }
        return res.map { updated ->
            cachedExtensions[updated.id] = updated
            toInfo(updated)
        }
    }

    suspend fun uninstall(extensionId: String): Result<Unit> {
        if (extensionId == BUILTIN_CORE_EXTENSION_ID) {
            return Result.failure(IllegalArgumentException("Нельзя удалить встроенное ядро mbrowser-core."))
        }
        val controller = ensureController()
        val ext = findExtension(controller, extensionId)
            ?: return Result.failure(IllegalStateException("Расширение $extensionId не найдено"))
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
                deferred.complete(Result.failure(IllegalStateException("GeckoRuntime уже остановлен")))
                return@runOnMain
            }
            val geckoResult = action()
            if (geckoResult == null) {
                deferred.complete(Result.failure(IOException("GeckoView не вернул результат")))
                return@runOnMain
            }
            geckoResult.accept(
                { value ->
                    if (value == null) {
                        deferred.complete(Result.failure(IOException("Пустой ответ WebExtensionController")))
                    } else {
                        deferred.complete(Result.success(value))
                    }
                },
                { err ->
                    deferred.complete(Result.failure(err ?: IOException("Ошибка WebExtensionController")))
                },
            )
        }
        return withTimeoutOrNull(ADDONS_TIMEOUT_MS) { deferred.await() }
            ?: Result.failure(IOException("Таймаут операции WebExtensionController"))
    }

    private suspend fun awaitVoidGeckoResultOnMain(
        action: () -> GeckoResult<Void>?,
    ): Result<Unit> {
        val deferred = CompletableDeferred<Result<Unit>>()
        state.runOnMain {
            if (state.disposed) {
                deferred.complete(Result.failure(IllegalStateException("GeckoRuntime уже остановлен")))
                return@runOnMain
            }
            val geckoResult = action()
            if (geckoResult == null) {
                deferred.complete(Result.failure(IOException("GeckoView не вернул результат")))
                return@runOnMain
            }
            geckoResult.accept(
                { deferred.complete(Result.success(Unit)) },
                { err -> deferred.complete(Result.failure(err ?: IOException("Ошибка WebExtensionController"))) },
            )
        }
        return withTimeoutOrNull(ADDONS_TIMEOUT_MS) { deferred.await() }
            ?: Result.failure(IOException("Таймаут операции WebExtensionController"))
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
