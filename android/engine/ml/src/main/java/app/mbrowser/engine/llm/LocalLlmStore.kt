package app.mbrowser.engine.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.util.AtomicFile
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.LocalLlmSource
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.NetworkAddressPolicy
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

@Serializable
internal data class LocalLlmCatalogOverride(
    val enabled: Boolean = true,
    val config: LocalLlmConfig = LocalLlmConfig(),
)

@Serializable
internal data class LocalLlmRegistryState(
    val entries: List<LocalLlmEntry> = emptyList(),
    val catalogOverrides: Map<String, LocalLlmCatalogOverride> = emptyMap(),
)

/**
 * Manages multiple on-device GGUF LLMs across curated catalog downloads,
 * SAF file imports, and user-supplied HTTPS URL downloads.
 */
class LocalLlmStore(
    context: Context,
    private val translationModels: TranslationModelStore,
) {
    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, "local_llms")
    private val weightsDir = File(rootDir, "weights")
    private val registryFile = File(rootDir, "registry.json")
    private val mutex = Mutex()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun listInstalledEntries(): List<LocalLlmEntry> {
        val persisted = readRegistry()
        val catalogEntries = translationModels.localLlmPackages()
            .filter(translationModels::installed)
            .mapNotNull { pack -> buildCatalogEntry(pack, persisted.catalogOverrides[pack.id]) }
        val customEntries = persisted.entries.filter { entry ->
            File(entry.localPath).let { it.isFile && it.length() > MIN_GGUF_BYTES }
        }
        return catalogEntries + customEntries
    }

    fun resolveInstalledEntry(modelIdOrRoute: String?): LocalLlmEntry? {
        if (modelIdOrRoute.isNullOrBlank()) return null
        val targetId = LocalLlmEntry.stripRoutingPrefix(modelIdOrRoute.trim())
        return listInstalledEntries().firstOrNull { (it.id == targetId || it.routingId == modelIdOrRoute) && it.enabled }
    }

    fun defaultAgentEntry(): LocalLlmEntry? {
        val installed = listInstalledEntries().filter { it.enabled && LocalLlmCapability.AGENT in it.capabilities }
        return installed.firstOrNull { it.id == "offline-agent-qwen35" } ?: installed.firstOrNull()
    }

    suspend fun importFromUri(
        uri: Uri,
        customDisplayName: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): LocalLlmEntry = withContext(Dispatchers.IO) {
        val sourceInfo = queryUriMeta(uri)
        val rawName = customDisplayName?.trim().takeIf { !it.isNullOrBlank() } ?: sourceInfo.first
        val cleanName = sanitizeDisplayName(rawName)
        mutex.withLock {
            weightsDir.mkdirs()
            val staging = File(weightsDir, ".import-${UUID.randomUUID()}.gguf")
            try {
                val (sizeBytes, sha256) = copyFromUri(uri, staging, sourceInfo.second, onProgress)
                registerValidatedGgufFile(
                    staging = staging,
                    meta = PendingGgufMeta(
                        id = "custom-${UUID.randomUUID().toString().take(ID_SUFFIX_LEN)}",
                        displayName = cleanName,
                        fileName = cleanFileName(sourceInfo.first),
                        sizeBytes = sizeBytes,
                        sha256 = sha256,
                        source = LocalLlmSource.IMPORTED,
                    ),
                )
            } finally {
                if (staging.exists()) staging.delete()
            }
        }
    }

    suspend fun downloadFromHttpsUrl(
        rawUrl: String,
        customDisplayName: String? = null,
        expectedSha256: String? = null,
        proxy: Proxy = Proxy.NO_PROXY,
        transfer: HttpFileTransfer = HttpFileTransfer(),
        transferOptions: HttpFileTransfer.Options? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): LocalLlmEntry = withContext(Dispatchers.IO) {
        val baseOptions = transferOptions ?: HttpFileTransfer.Options(proxy = proxy)
        val effectiveProxy = baseOptions.proxy
        val parsed = validatePublicHttpsUrl(rawUrl, effectiveProxy)
        val urlFile = parsed.path.substringAfterLast('/').ifBlank { "model.gguf" }
        val cleanName = sanitizeDisplayName(customDisplayName?.trim().takeIf { !it.isNullOrBlank() } ?: urlFile)
        val expectedHex = expectedSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        require(expectedHex == null || SHA256_REGEX.matches(expectedHex)) {
            mlStr(R.string.ml_llm_bad_sha, "Invalid SHA-256 format")
        }
        val priorCheck = baseOptions.checkDestination
        val hardenedOptions = baseOptions.copy(
            checkDestination = { hopUrl ->
                validatePublicHttpsUrl(hopUrl, effectiveProxy)
                priorCheck?.invoke(hopUrl)
            },
        )
        mutex.withLock {
            weightsDir.mkdirs()
            val staging = File(weightsDir, ".download-${UUID.randomUUID()}.gguf")
            try {
                transfer.download(
                    source = parsed.toASCIIString(),
                    destination = staging,
                    options = hardenedOptions,
                    onProgress = { progress ->
                        check(progress.bytes <= MAX_GGUF_BYTES && (progress.total <= 0L || progress.total <= MAX_GGUF_BYTES)) {
                            mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
                        }
                        onProgress(progress.bytes, progress.total)
                    },
                )
                val sha256 = computeSha256(staging)
                if (expectedHex != null) {
                    check(sha256 == expectedHex) { mlStr(R.string.ml_llm_sha_mismatch, "SHA-256 checksum mismatch") }
                }
                registerValidatedGgufFile(
                    staging = staging,
                    meta = PendingGgufMeta(
                        id = "dl-${UUID.randomUUID().toString().take(ID_SUFFIX_LEN)}",
                        displayName = cleanName,
                        fileName = cleanFileName(urlFile),
                        sizeBytes = staging.length(),
                        sha256 = sha256,
                        source = LocalLlmSource.DOWNLOADED,
                    ),
                )
            } finally {
                if (staging.exists()) staging.delete()
            }
        }
    }

    suspend fun updateConfig(modelId: String, config: LocalLlmConfig) = withContext(Dispatchers.IO) {
        val id = LocalLlmEntry.stripRoutingPrefix(modelId)
        val bounded = sanitizeConfig(config)
        mutex.withLock {
            val state = readRegistry()
            val updated = if (isCatalogId(id)) {
                val prev = state.catalogOverrides[id] ?: LocalLlmCatalogOverride()
                state.copy(catalogOverrides = state.catalogOverrides + (id to prev.copy(config = bounded)))
            } else {
                state.copy(entries = state.entries.map { if (it.id == id) it.copy(config = bounded) else it })
            }
            writeRegistry(updated)
        }
    }

    suspend fun toggleEnabled(modelId: String) = withContext(Dispatchers.IO) {
        val id = LocalLlmEntry.stripRoutingPrefix(modelId)
        mutex.withLock {
            val state = readRegistry()
            val updated = if (isCatalogId(id)) {
                val prev = state.catalogOverrides[id] ?: LocalLlmCatalogOverride()
                state.copy(catalogOverrides = state.catalogOverrides + (id to prev.copy(enabled = !prev.enabled)))
            } else {
                state.copy(entries = state.entries.map { if (it.id == id) it.copy(enabled = !it.enabled) else it })
            }
            writeRegistry(updated)
        }
    }

    suspend fun deleteCustomModel(modelId: String) = withContext(Dispatchers.IO) {
        val id = LocalLlmEntry.stripRoutingPrefix(modelId)
        mutex.withLock {
            val state = readRegistry()
            val target = state.entries.firstOrNull { it.id == id } ?: return@withLock
            File(target.localPath).delete()
            writeRegistry(state.copy(entries = state.entries.filterNot { it.id == id }))
        }
    }

    private fun buildCatalogEntry(
        pack: TranslationModelPackage,
        override: LocalLlmCatalogOverride?,
    ): LocalLlmEntry? {
        val dir = translationModels.installedPath(pack.id) ?: return null
        val file = pack.files.firstOrNull()?.let { File(dir, it.name) }?.takeIf(File::isFile) ?: return null
        val baseConfig = override?.config ?: LocalLlmConfig()
        return LocalLlmEntry(
            id = pack.id,
            displayName = pack.displayTitle,
            fileName = file.name,
            localPath = file.absolutePath,
            sizeBytes = file.length(),
            sha256 = pack.files.first().sha256,
            source = LocalLlmSource.CATALOG,
            capabilities = setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT),
            license = pack.licenseLabel,
            enabled = override?.enabled ?: true,
            config = baseConfig,
            addedAtMs = dir.lastModified(),
        )
    }

    private data class PendingGgufMeta(
        val id: String,
        val displayName: String,
        val fileName: String,
        val sizeBytes: Long,
        val sha256: String,
        val source: LocalLlmSource,
    )

    private fun registerValidatedGgufFile(
        staging: File,
        meta: PendingGgufMeta,
    ): LocalLlmEntry {
        require(meta.sizeBytes in MIN_GGUF_BYTES..MAX_GGUF_BYTES) {
            mlStr(R.string.ml_llm_bad_size, "Invalid GGUF file size")
        }
        val inspection = GgufHeaderInspector.inspect(staging).getOrThrow()
        val dest = File(weightsDir, "${meta.id}.gguf")
        Files.move(staging.toPath(), dest.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        val entry = LocalLlmEntry(
            id = meta.id,
            displayName = meta.displayName,
            fileName = meta.fileName,
            localPath = dest.absolutePath,
            sizeBytes = meta.sizeBytes,
            sha256 = meta.sha256,
            source = meta.source,
            architecture = inspection.architecture,
            contextLength = inspection.contextLength,
            parameterLabel = inspection.quantizationHint,
            hasChatTemplate = inspection.hasChatTemplate,
            capabilities = setOf(LocalLlmCapability.AGENT, LocalLlmCapability.CHAT),
            license = if (meta.source == LocalLlmSource.IMPORTED) {
                mlStr(R.string.ml_llm_src_custom, "Custom file")
            } else {
                mlStr(R.string.ml_llm_src_https, "HTTPS download")
            },
            config = LocalLlmConfig(ctxSize = inspection.contextLength.coerceIn(MIN_CTX_SIZE, DEFAULT_MAX_CTX)),
        )
        val cur = readRegistry()
        writeRegistry(cur.copy(entries = cur.entries.filterNot { it.id == meta.id } + entry))
        return entry
    }

    private suspend fun copyFromUri(
        uri: Uri,
        dest: File,
        expectedBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Pair<Long, String> {
        val stream: InputStream = appContext.contentResolver.openInputStream(uri)
            ?: error(mlStr(R.string.ml_llm_open_err, "Failed to open selected GGUF file"))
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        stream.use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(COPY_BUF_SIZE)
                var n = input.read(buf)
                while (n >= 0) {
                    currentCoroutineContext().ensureActive()
                    total += n
                    check(total <= MAX_GGUF_BYTES) {
                        mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
                    }
                    if (n > 0) {
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                    }
                    onProgress(total, expectedBytes)
                    n = input.read(buf)
                }
            }
        }
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "model.gguf"
        var size = -1L
        if (uri.scheme == "content") {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    internal fun validatePublicHttpsUrl(rawUrl: String, proxy: Proxy = Proxy.NO_PROXY): URI {
        val parsed = runCatching { URI(rawUrl.trim()).parseServerAuthority() }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_bad_url, "Invalid download URL"))
        val host = NetworkAddressPolicy.normalizeHost(parsed.host.orEmpty())
        requirePublicHttpsShape(parsed, host)
        val literalAddr = NetworkAddressPolicy.parseIpLiteralOrNull(host)
        if (literalAddr != null) {
            require(!NetworkAddressPolicy.isNonPublicAddress(literalAddr)) {
                mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
            }
            return parsed
        }
        if (proxy != Proxy.NO_PROXY) return parsed
        val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: error(mlStr(R.string.ml_llm_dns_err, "Failed to resolve host %1\$s", host))
        require(addrs.isNotEmpty() && addrs.none(NetworkAddressPolicy::isNonPublicAddress)) {
            mlStr(R.string.ml_llm_private_ip, "Local and private network addresses are not allowed")
        }
        return parsed
    }

    private fun requirePublicHttpsShape(parsed: URI, host: String) {
        val isHttps = parsed.scheme.equals("https", ignoreCase = true)
        val hasUserInfo = parsed.rawUserInfo != null
        val isDisallowed = NetworkAddressPolicy.isDisallowedHostName(host)
        require(isHttps && !hasUserInfo && !isDisallowed) {
            mlStr(R.string.ml_llm_https_only, "Only public HTTPS links are allowed")
        }
    }

    internal fun isNonPublicAddress(addr: InetAddress): Boolean =
        NetworkAddressPolicy.isNonPublicAddress(addr)

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(COPY_BUF_SIZE)
            var n = input.read(buf)
            while (n >= 0) {
                if (n > 0) digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isCatalogId(id: String): Boolean =
        translationModels.localLlmPackages().any { it.id == id }

    private fun sanitizeConfig(cfg: LocalLlmConfig): LocalLlmConfig = cfg.copy(
        ctxSize = cfg.ctxSize.coerceIn(MIN_CTX_SIZE, MAX_CFG_CTX),
        threads = cfg.threads.coerceIn(0, MAX_THREADS),
        maxTokens = cfg.maxTokens.coerceIn(MIN_TOKENS, MAX_CFG_TOKENS),
        temperature = cfg.temperature.coerceIn(0f, MAX_TEMP),
        topP = cfg.topP.coerceIn(MIN_TOP_P, 1f),
        repeatPenalty = cfg.repeatPenalty.coerceIn(1f, MAX_REPEAT_PENALTY),
    )

    private fun sanitizeDisplayName(raw: String): String =
        raw.removeSuffix(".gguf").removeSuffix(".GGUF").trim().take(MAX_NAME_LEN).ifBlank { "Local LLM" }

    private fun cleanFileName(raw: String): String =
        raw.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "model.gguf" }

    private fun readRegistry(): LocalLlmRegistryState {
        if (!registryFile.isFile) return LocalLlmRegistryState()
        return runCatching {
            AtomicFile(registryFile).openRead().use { stream ->
                RustBridge.json.decodeFromString<LocalLlmRegistryState>(stream.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrDefault(LocalLlmRegistryState())
    }

    private fun writeRegistry(state: LocalLlmRegistryState) {
        rootDir.mkdirs()
        val atomic = AtomicFile(registryFile)
        val out = atomic.startWrite()
        try {
            out.write(RustBridge.json.encodeToString(state).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
            _revision.value += 1
        } catch (io: java.io.IOException) {
            atomic.failWrite(out)
            throw io
        }
    }

    private companion object {
        const val ID_SUFFIX_LEN = 8
        const val MIN_GGUF_BYTES = 16 * 1024L
        const val MAX_GGUF_BYTES = 16L * 1024L * 1024L * 1024L
        const val COPY_BUF_SIZE = 65_536
        const val MIN_CTX_SIZE = 512
        const val DEFAULT_MAX_CTX = 8192
        const val MAX_CFG_CTX = 32_768
        const val MAX_THREADS = 16
        const val MIN_TOKENS = 32
        const val MAX_CFG_TOKENS = 4096
        const val MAX_TEMP = 2.0f
        const val MIN_TOP_P = 0.05f
        const val MAX_REPEAT_PENALTY = 1.5f
        const val MAX_NAME_LEN = 80
        val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    }
}
