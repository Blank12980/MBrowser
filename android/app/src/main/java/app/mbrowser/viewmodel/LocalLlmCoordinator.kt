package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.engine.llm.LocalLlmStore
import app.mbrowser.engine.translation.ModelDownloads
import app.mbrowser.engine.translation.ModelTransferPhase
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Coordinates lifecycle, catalog downloads, SAF imports, HTTPS downloads,
 * and per-model tuning for multiple local GGUF LLMs.
 */
class LocalLlmCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val logger: AppEventLogger,
    private val proxyPort: ProxyResolutionPort,
    private val translationModels: TranslationModelStore,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pluginAiCatalogProvider: () -> app.mbrowser.rust.PluginAiCatalogDto = {
        app.mbrowser.rust.PluginAiCatalogDto()
    },
) {
    val store: LocalLlmStore = LocalLlmStore(appContext, translationModels)
    val revision = store.revision

    private val _transfers = MutableStateFlow<Map<String, ModelTransferProgress>>(emptyMap())
    val transfers = _transfers.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()

    fun installedModels(): List<LocalLlmEntry> = store.listInstalledEntries()

    fun catalogPackages(): List<TranslationModelPackage> = translationModels.localLlmPackages()

    fun pluginLocalCatalogItems(): List<app.mbrowser.data.LocalLlmCatalogItem> =
        PluginAiBridgeHelper.pluginLocalLlmCatalogItems(pluginAiCatalogProvider())

    fun resolveModel(modelIdOrRoute: String?): LocalLlmEntry? = store.resolveInstalledEntry(modelIdOrRoute)

    fun defaultAgentModel(): LocalLlmEntry? = store.defaultAgentEntry()

    fun importFromUri(uri: Uri, customDisplayName: String? = null) {
        val opId = "import-${UUID.randomUUID().toString().take(SHORT_OP_LEN)}"
        if (opId in jobs) return
        val label = customDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: (uri.lastPathSegment ?: "GGUF")
        launchTransfer(opId, appStr(R.string.local_llm_import_failed, "Could not import GGUF")) {
            _transfers.update {
                it + (opId to ModelTransferProgress(
                    packageId = opId,
                    label = label,
                    phase = ModelTransferPhase.VERIFYING,
                    isImport = true,
                    indeterminate = true,
                ))
            }
            val entry = store.importFromUri(uri, customDisplayName) { bytes, total ->
                _transfers.update { cur ->
                    val prev = cur[opId] ?: return@update cur
                    cur + (opId to prev.copy(downloadedBytes = bytes, totalBytes = total.coerceAtLeast(0L), indeterminate = total <= 0L))
                }
            }
            logger.notifyStatus(appStr(R.string.local_llm_added_named, "Local LLM added: %1\$s", entry.displayName))
        }
    }

    fun downloadFromHttpsUrl(rawUrl: String, customDisplayName: String? = null, expectedSha256: String? = null) {
        val opId = "dl-${UUID.randomUUID().toString().take(SHORT_OP_LEN)}"
        val label = customDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: appStr(R.string.local_llm_downloading_label, "Downloading GGUF")
        val profile = state.value
        val transfer = HttpFileTransfer()
        launchTransfer(opId, appStr(R.string.local_llm_download_failed, "Could not download GGUF")) {
            val options = proxyPort.modelTransferOptions(rawUrl, profile)
            _transfers.update {
                it + (opId to ModelTransferProgress(
                    packageId = opId,
                    label = label,
                    phase = ModelTransferPhase.DOWNLOADING,
                    indeterminate = true,
                ))
            }
            val entry = store.downloadFromHttpsUrl(
                rawUrl = rawUrl,
                customDisplayName = customDisplayName,
                expectedSha256 = expectedSha256,
                proxy = options.proxy,
                transfer = transfer,
                transferOptions = options,
            ) { bytes, total ->
                _transfers.update { cur ->
                    val prev = cur[opId] ?: return@update cur
                    cur + (opId to prev.copy(downloadedBytes = bytes, totalBytes = total.coerceAtLeast(0L), indeterminate = total <= 0L))
                }
            }
            logger.notifyStatus(appStr(R.string.local_llm_downloaded_named, "Local LLM downloaded: %1\$s", entry.displayName))
        }
    }

    fun cancelTransfer(opId: String) {
        jobs.remove(opId)?.cancel()
        _transfers.update { it - opId }
    }

    fun updateConfig(modelId: String, config: LocalLlmConfig) {
        scope.launch {
            if (OfflineMlRuntimePool.activeLocalLlmPath == resolveModel(modelId)?.localPath) {
                OfflineMlRuntimePool.clearLocalSlm()
            }
            store.updateConfig(modelId, config)
            logger.notifyStatus(appStr(R.string.local_llm_config_saved, "Local model settings saved"))
        }
    }

    fun toggleEnabled(modelId: String) {
        scope.launch {
            val targetPath = resolveModel(modelId)?.localPath
            store.toggleEnabled(modelId)
            val nowEnabled = resolveModel(modelId)?.enabled == true
            if (!nowEnabled && targetPath != null && OfflineMlRuntimePool.activeLocalLlmPath == targetPath) {
                OfflineMlRuntimePool.clearLocalSlm()
            }
        }
    }

    fun deleteModel(modelId: String) {
        val rawId = LocalLlmEntry.stripRoutingPrefix(modelId)
        val selected = state.value.agentSelectedModelId
        val isSelectedBusy = selected == modelId || selected == rawId || selected == OFFLINE_AGENT_ID
        if (state.value.isAgentBusy && isSelectedBusy) {
            logger.notifyStatus(
                appStr(
                    R.string.local_llm_stop_agent_before_delete,
                    "Stop the active assistant request before deleting the model",
                ),
            )
            return
        }
        val catalogPack = translationModels.localLlmPackages().firstOrNull { it.id == rawId }
        launchTransfer("del-$rawId", appStr(R.string.local_llm_delete_failed, "Could not delete local model")) {
            OfflineMlRuntimePool.clearLocalSlm()
            if (catalogPack != null) {
                translationModels.delete(catalogPack.id)
                ModelDownloads.catalogChanged()
                logger.notifyStatus(
                    appStr(R.string.local_llm_deleted_named, "Model deleted: %1\$s", catalogPack.displayTitle),
                )
            } else {
                store.deleteCustomModel(rawId)
                logger.notifyStatus(appStr(R.string.local_llm_custom_deleted, "Custom model deleted"))
            }
        }
    }

    private fun launchTransfer(opId: String, errorPrefix: String, block: suspend () -> Unit) {
        jobs[opId]?.cancel()
        val catLocalModels = appStr(R.string.log_cat_local_models, "Local models")
        val job = scope.launch {
            try {
                withContext(ioDispatcher) { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: IllegalArgumentException) {
                val msg = "$errorPrefix: ${err.message ?: appStr(R.string.local_llm_invalid_data, "invalid data")}"
                logger.log(catLocalModels, "ERROR", msg)
                logger.notifyStatus(msg)
            } catch (err: IllegalStateException) {
                val msg = "$errorPrefix: ${err.message ?: appStr(R.string.common_error, "error")}"
                logger.log(catLocalModels, "ERROR", msg)
                logger.notifyStatus(msg)
            } catch (err: SecurityException) {
                val msg = "$errorPrefix: ${err.message ?: appStr(R.string.local_llm_io_error, "I/O error")}"
                logger.log(catLocalModels, "ERROR", msg)
                logger.notifyStatus(msg)
            } catch (err: java.io.IOException) {
                val msg = "$errorPrefix: ${err.message ?: appStr(R.string.local_llm_io_error, "I/O error")}"
                logger.log(catLocalModels, "ERROR", msg)
                logger.notifyStatus(msg)
            } finally {
                _transfers.update { it - opId }
                jobs.remove(opId)
            }
        }
        jobs[opId] = job
    }

    private companion object {
        const val SHORT_OP_LEN = 8
    }
}
