package app.mbrowser.rust

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

object PluginHookMask {
    const val BEFORE_REQUEST = 1L shl 0
    const val RESPONSE_HEADERS = 1L shl 1
    const val RESOLVE_PROXY = 1L shl 2
    const val ADBLOCK_CHECK = 1L shl 3
    const val CLEAN_URL = 1L shl 4
    const val FINGERPRINT_POLICY = 1L shl 5
    const val BEFORE_NAVIGATE = 1L shl 6
    const val PAGE_EVENT = 1L shl 7
    const val TAB_EVENT = 1L shl 8
    const val DOWNLOAD_INTERCEPT = 1L shl 9
    const val AI_PROMPT = 1L shl 10
    const val AI_RESPONSE = 1L shl 11
    const val AI_TOOL_CALL = 1L shl 12
    const val TRANSLATE_BLOCKS = 1L shl 13
    const val DOCUMENT_TEXT = 1L shl 14
    const val UI_RENDER = 1L shl 15
    const val UI_ACTION = 1L shl 16
    const val SETTINGS_CHANGED = 1L shl 17
    const val AI_MODEL_CATALOG = 1L shl 18
    const val AI_ROUTE_SELECT = 1L shl 19
    const val AI_LIST_TOOLS = 1L shl 20
    const val AI_TRANSPORT_RESOLVE = 1L shl 21
    const val AI_TOOL_INTERCEPT = 1L shl 22
}

@Serializable
data class PluginSettingOptionDto(
    val value: String = "",
    val label: String = "",
    val labelRu: String = "",
)

@Serializable
data class PluginSettingFieldDto(
    val key: String = "",
    val label: String = "",
    val labelRu: String = "",
    val description: String = "",
    val descriptionRu: String = "",
    val kind: String = "text",
    val defaultValue: JsonElement? = null,
    val options: List<PluginSettingOptionDto> = emptyList(),
    val min: Double? = null,
    val max: Double? = null,
)

@Serializable
data class PluginAiToolDeclDto(
    val name: String = "",
    val description: String = "",
    val parametersSchema: JsonElement? = null,
)

@Serializable
data class PluginManifestDto(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val apiVersion: Int = 1,
    val author: String = "",
    val description: String = "",
    val descriptionRu: String = "",
    val homepage: String = "",
    val minMbrowserVersion: String = "",
    val defaultPriority: Int = 100,
    val capabilities: List<String> = emptyList(),
    val hooks: List<String> = emptyList(),
    val settingsSchema: List<PluginSettingFieldDto> = emptyList(),
    val aiTools: List<PluginAiToolDeclDto> = emptyList(),
    val memoryLimitMb: Int? = null,
    val fuelLimit: Long? = null,
)

@Serializable
data class PluginTelemetryDto(
    val invocations: Long = 0L,
    val totalDurationUs: Long = 0L,
    val totalFuel: Long = 0L,
    val faultCount: Long = 0L,
    val consecutiveFaults: Int = 0,
    val faultDisabled: Boolean = false,
    val lastError: String? = null,
)

@Serializable
data class InstalledPluginDto(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val apiVersion: Int = 1,
    val author: String = "",
    val description: String = "",
    val descriptionRu: String = "",
    val homepage: String = "",
    val runtime: String = "wasm",
    val enabled: Boolean = false,
    val allowIncognito: Boolean = false,
    val priority: Int = 100,
    val declaredCapabilities: List<String> = emptyList(),
    val grantedCapabilities: List<String> = emptyList(),
    val hooks: List<String> = emptyList(),
    val settingsSchema: List<PluginSettingFieldDto> = emptyList(),
    val settings: Map<String, JsonElement> = emptyMap(),
    val aiTools: List<PluginAiToolDeclDto> = emptyList(),
    val packageSha256: String = "",
    val wasmSha256: String = "",
    val sourceLabel: String = "",
    val installedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val allowApiKeyForwarding: Boolean = false,
    val telemetry: PluginTelemetryDto = PluginTelemetryDto(),
)

@Serializable
data class PluginPackageInspectionDto(
    val valid: Boolean = false,
    val error: String? = null,
    val manifest: PluginManifestDto? = null,
    val packageSha256: String = "",
    val wasmSha256: String = "",
    val wasmBytesLen: Int = 0,
    val isUpdate: Boolean = false,
    val escalatedCapabilities: List<String> = emptyList(),
)

@Serializable
data class PluginMutationResponseDto(
    val ok: Boolean = false,
    val error: String? = null,
    val plugin: InstalledPluginDto? = null,
)

@Serializable
data class PluginLogEntryDto(
    val timestampMs: Long = 0L,
    val level: String = "INFO",
    val message: String = "",
)

@Serializable
data class PluginStatePatchDto(
    val enabled: Boolean? = null,
    val allowIncognito: Boolean? = null,
    val priority: Int? = null,
    val grantedCapabilities: List<String>? = null,
    val allowApiKeyForwarding: Boolean? = null,
)

@Serializable
data class PluginMenuItemWireDto(
    val pluginId: String = "",
    val actionId: String = "",
    val label: String = "",
    val labelRu: String = "",
    val subtitle: String = "",
    val subtitleRu: String = "",
    val icon: String = "",
    val badge: String = "",
)

@Serializable
data class PluginWidgetCardWireDto(
    val pluginId: String = "",
    val widgetId: String = "",
    val title: String = "",
    val titleRu: String = "",
    val body: String = "",
    val bodyRu: String = "",
    val badge: String = "",
    val actionId: String = "",
    val actionLabel: String = "",
    val actionLabelRu: String = "",
)

@Serializable
data class PluginThemeOverrideWireDto(
    val accentColorHex: String = "",
    val pluginId: String = "",
)

@Serializable
data class PluginProxyRuleWireDto(
    val domainPattern: String = "",
    val proxyUri: String = "",
    val proxyAllSubresources: Boolean = false,
    val pluginId: String = "",
)

@Serializable
data class PluginUiSnapshotWireDto(
    val menuItems: List<PluginMenuItemWireDto> = emptyList(),
    val widgets: List<PluginWidgetCardWireDto> = emptyList(),
    val themeOverride: PluginThemeOverrideWireDto? = null,
    val extraCosmeticCss: String = "",
    val proxyRules: List<PluginProxyRuleWireDto> = emptyList(),
)

/**
 * JNI bridge for the hybrid native + WASM Rust plugin engine inside `libmbrowser_core.so`.
 */
object RustPluginBridge {
    private val json = RustBridge.json

    private fun handleOrZero(): Long = if (RustBridge.isNativeLoaded) RustBridge.kernelHandle else 0L

    fun initDir(pluginsDir: String, profileId: String) {
        val h = handleOrZero()
        if (h == 0L) return
        runCatching { nativePluginInitDir(h, pluginsDir, profileId) }
    }

    fun activeHookMask(): Long {
        val h = handleOrZero()
        if (h == 0L) return 0L
        return runCatching { nativePluginActiveMask(h) }.getOrDefault(0L)
    }

    fun hasHook(bit: Long): Boolean = (activeHookMask() and bit) != 0L

    fun stateVersion(): Long {
        val h = handleOrZero()
        if (h == 0L) return 0L
        return runCatching { nativePluginStateVersion(h) }.getOrDefault(0L)
    }

    fun setNetworkPolicy(policyJson: String) {
        val h = handleOrZero()
        if (h == 0L) return
        runCatching { nativePluginSetNetworkPolicy(h, policyJson) }
    }

    fun listPlugins(): List<InstalledPluginDto> {
        val h = handleOrZero()
        if (h == 0L) return emptyList()
        return runCatching {
            json.decodeFromString<List<InstalledPluginDto>>(nativePluginList(h))
        }.getOrElse { err ->
            System.err.println("RustPluginBridge: failed decoding plugin list: ${err.message}")
            emptyList()
        }
    }

    fun inspectPackage(packageBytes: ByteArray): PluginPackageInspectionDto {
        val h = handleOrZero()
        if (h == 0L) {
            return PluginPackageInspectionDto(valid = false, error = "Native plugin runtime unavailable")
        }
        return runCatching {
            json.decodeFromString<PluginPackageInspectionDto>(nativePluginInspectPackage(h, packageBytes))
        }.getOrElse {
            PluginPackageInspectionDto(valid = false, error = it.message ?: "Inspection failed")
        }
    }

    fun installPackage(
        packageBytes: ByteArray,
        grantedCapabilities: List<String>,
        allowIncognito: Boolean,
        sourceLabel: String,
    ): PluginMutationResponseDto {
        val h = handleOrZero()
        if (h == 0L) return PluginMutationResponseDto(ok = false, error = "Native plugin runtime unavailable")
        return runCatching {
            val capsJson = json.encodeToString(grantedCapabilities)
            json.decodeFromString<PluginMutationResponseDto>(
                nativePluginInstallPackage(h, packageBytes, capsJson, allowIncognito, sourceLabel),
            )
        }.getOrElse {
            PluginMutationResponseDto(ok = false, error = it.message ?: "Install failed")
        }
    }

    fun uninstall(pluginId: String): Boolean {
        val h = handleOrZero()
        if (h == 0L) return false
        return runCatching { nativePluginUninstall(h, pluginId) }.getOrDefault(false)
    }

    fun setState(pluginId: String, patch: PluginStatePatchDto): PluginMutationResponseDto {
        val h = handleOrZero()
        if (h == 0L) return PluginMutationResponseDto(ok = false, error = "Native plugin runtime unavailable")
        return runCatching {
            json.decodeFromString<PluginMutationResponseDto>(
                nativePluginSetState(h, pluginId, json.encodeToString(patch)),
            )
        }.getOrElse {
            PluginMutationResponseDto(ok = false, error = it.message ?: "Update failed")
        }
    }

    fun updateSettings(pluginId: String, settings: JsonObject): PluginMutationResponseDto {
        val h = handleOrZero()
        if (h == 0L) return PluginMutationResponseDto(ok = false, error = "Native plugin runtime unavailable")
        return runCatching {
            json.decodeFromString<PluginMutationResponseDto>(
                nativePluginUpdateSettings(h, pluginId, json.encodeToString(settings)),
            )
        }.getOrElse {
            PluginMutationResponseDto(ok = false, error = it.message ?: "Settings update failed")
        }
    }

    fun resetFaults(pluginId: String): Boolean {
        val h = handleOrZero()
        if (h == 0L) return false
        return runCatching { nativePluginResetFaults(h, pluginId) }.getOrDefault(false)
    }

    fun clearStorage(pluginId: String): Boolean {
        val h = handleOrZero()
        if (h == 0L) return false
        return runCatching { nativePluginClearStorage(h, pluginId) }.getOrDefault(false)
    }

    fun dispatchHook(hookName: String, payloadJson: String): String {
        val h = handleOrZero()
        if (h == 0L) return "{}"
        return runCatching { nativePluginDispatchHook(h, hookName, payloadJson) }.getOrDefault("{}")
    }

    fun logs(pluginId: String): List<PluginLogEntryDto> {
        val h = handleOrZero()
        if (h == 0L) return emptyList()
        return runCatching {
            json.decodeFromString<List<PluginLogEntryDto>>(nativePluginLogs(h, pluginId))
        }.getOrDefault(emptyList())
    }

    fun updateBrowserSnapshot(snapshotJson: String) {
        val h = handleOrZero()
        if (h == 0L || snapshotJson.isBlank()) return
        runCatching { nativePluginUpdateBrowserSnapshot(h, snapshotJson) }
    }

    fun listAiTools(
        mode: String,
        pageHost: String,
        isIncognito: Boolean,
        isOffline: Boolean,
    ): List<PluginListedAiToolDto> {
        val h = handleOrZero()
        if (h == 0L) return emptyList()
        return runCatching {
            json.decodeFromString<List<PluginListedAiToolDto>>(
                nativePluginListAiTools(h, mode, pageHost, isIncognito, isOffline),
            )
        }.getOrDefault(emptyList())
    }

    fun getAiCatalog(isIncognito: Boolean): PluginAiCatalogDto {
        val h = handleOrZero()
        if (h == 0L || !hasHook(PluginHookMask.AI_MODEL_CATALOG)) return PluginAiCatalogDto()
        return runCatching {
            json.decodeFromString<PluginAiCatalogDto>(nativePluginGetAiCatalog(h, isIncognito))
        }.getOrDefault(PluginAiCatalogDto())
    }

    private external fun nativePluginInitDir(handle: Long, pluginsDir: String, profileId: String)
    private external fun nativePluginActiveMask(handle: Long): Long
    private external fun nativePluginStateVersion(handle: Long): Long
    private external fun nativePluginSetNetworkPolicy(handle: Long, policyJson: String)
    private external fun nativePluginList(handle: Long): String
    private external fun nativePluginInspectPackage(handle: Long, packageBytes: ByteArray): String
    private external fun nativePluginInstallPackage(
        handle: Long,
        packageBytes: ByteArray,
        grantedCapsJson: String,
        allowIncognito: Boolean,
        sourceLabel: String,
    ): String
    private external fun nativePluginUninstall(handle: Long, pluginId: String): Boolean
    private external fun nativePluginSetState(handle: Long, pluginId: String, payloadJson: String): String
    private external fun nativePluginUpdateSettings(handle: Long, pluginId: String, settingsJson: String): String
    private external fun nativePluginResetFaults(handle: Long, pluginId: String): Boolean
    private external fun nativePluginClearStorage(handle: Long, pluginId: String): Boolean
    private external fun nativePluginDispatchHook(handle: Long, hookName: String, payloadJson: String): String
    private external fun nativePluginLogs(handle: Long, pluginId: String): String
    private external fun nativePluginUpdateBrowserSnapshot(handle: Long, snapshotJson: String)
    private external fun nativePluginListAiTools(
        handle: Long,
        mode: String,
        pageHost: String,
        isIncognito: Boolean,
        isOffline: Boolean,
    ): String
    private external fun nativePluginGetAiCatalog(handle: Long, isIncognito: Boolean): String
}
