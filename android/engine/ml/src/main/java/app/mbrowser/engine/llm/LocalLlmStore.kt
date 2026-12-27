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
import app.mbrowser.engine.translation.OfflineMlRuntimePool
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
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory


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
        if (sourceInfo.second > 0L) {
            check(sourceInfo.second <= MAX_GGUF_BYTES) {
                mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
            }
        }
        weightsDir.mkdirs()
        val requiredBytes = sourceInfo.second.takeIf { it > 0L } ?: MIN_GGUF_BYTES
        check(weightsDir.usableSpace >= requiredBytes) {
            mlStr(R.string.ml_llm_no_space, "Not enough free space for GGUF model")
        }
        val staging = File(weightsDir, ".import-${UUID.randomUUID()}.gguf")
        try {
            val (sizeBytes, sha256) = copyFromUri(uri, staging, sourceInfo.second, onProgress)
            val meta = PendingGgufMeta(
                id = "custom-${UUID.randomUUID().toString().take(ID_SUFFIX_LEN)}",
                displayName = cleanName,
                fileName = cleanFileName(sourceInfo.first),
                sizeBytes = sizeBytes,
                sha256 = sha256,
                source = LocalLlmSource.IMPORTED,
            )
            val inspection = GgufHeaderInspector.inspect(staging).getOrThrow()
            mutex.withLock { registerValidatedGgufFileLocked(staging, meta, inspection) }
        } finally {
            if (staging.exists()) staging.delete()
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
        weightsDir.mkdirs()
        check(weightsDir.usableSpace >= MIN_GGUF_BYTES) {
            mlStr(R.string.ml_llm_no_space, "Not enough free space for GGUF model")
        }
        val staging = File(weightsDir, ".download-${UUID.randomUUID()}.gguf")
        try {
            performDownloadTransfer(parsed, staging, hardenedOptions, transfer, onProgress)
            val sha256 = computeSha256(staging)
            if (expectedHex != null) {
                check(sha256 == expectedHex) { mlStr(R.string.ml_llm_sha_mismatch, "SHA-256 checksum mismatch") }
            }
            val meta = PendingGgufMeta(
                id = "dl-${UUID.randomUUID().toString().take(ID_SUFFIX_LEN)}",
                displayName = cleanName,
                fileName = cleanFileName(urlFile),
                sizeBytes = staging.length(),
                sha256 = sha256,
                source = LocalLlmSource.DOWNLOADED,
            )
            val inspection = GgufHeaderInspector.inspect(staging).getOrThrow()
            mutex.withLock { registerValidatedGgufFileLocked(staging, meta, inspection) }
        } finally {
            cleanupDownloadArtifacts(staging)
        }
    }

    private suspend fun performDownloadTransfer(
        parsed: URI,
        staging: File,
        hardenedOptions: HttpFileTransfer.Options,
        transfer: HttpFileTransfer,
        onProgress: (Long, Long) -> Unit,
    ) {
        if (hardenedOptions.proxy == Proxy.NO_PROXY) {
            PinnedHttpsDownloader.download(
                startUrl = parsed.toASCIIString(),
                destination = staging,
                userAgent = hardenedOptions.userAgent,
                checkDestination = hardenedOptions.checkDestination,
                onProgress = onProgress,
            )
            return
        }
        transfer.download(
            source = parsed.toASCIIString(),
            destination = staging,
            options = hardenedOptions,
            onProgress = { progress ->
                check(progress.bytes <= MAX_GGUF_BYTES && (progress.total <= 0L || progress.total <= MAX_GGUF_BYTES)) {
                    mlStr(R.string.ml_llm_size_limit, "GGUF file exceeds allowed limit")
                }
                if (progress.total > progress.bytes) {
                    check(weightsDir.usableSpace >= progress.total - progress.bytes) {
                        mlStr(R.string.ml_llm_no_space, "Not enough free space for GGUF model")
                    }
                }
                onProgress(progress.bytes, progress.total)
            },
        )
    }

    private fun cleanupDownloadArtifacts(staging: File) {
        if (staging.exists()) staging.delete()
        val part = File(staging.parentFile, "${staging.name}.mbrowser-part")
        val ranges = File(part.path + ".ranges")
        val rangesNew = File(ranges.path + ".new")
        if (part.exists()) part.delete()
        if (ranges.exists()) ranges.delete()
        if (rangesNew.exists()) rangesNew.delete()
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
        var disabledPath: String? = null
        mutex.withLock {
            val state = readRegistry()
            val updated = if (isCatalogId(id)) {
                val prev = state.catalogOverrides[id] ?: LocalLlmCatalogOverride()
                val nextEnabled = !prev.enabled
                if (!nextEnabled) disabledPath = translationModels.installedPath(id)?.absolutePath
                state.copy(catalogOverrides = state.catalogOverrides + (id to prev.copy(enabled = nextEnabled)))
            } else {
                state.copy(entries = state.entries.map {
                    if (it.id == id) {
                        val nextEnabled = !it.enabled
                        if (!nextEnabled) disabledPath = it.localPath
                        it.copy(enabled = nextEnabled)
                    } else it
                })
            }
            writeRegistry(updated)
        }
        val activePath = OfflineMlRuntimePool.activeLocalLlmPath
        if (disabledPath != null && activePath != null && activePath.startsWith(disabledPath)) {
            OfflineMlRuntimePool.clearLocalSlm()
        }
    }

    suspend fun deleteCustomModel(modelId: String) = withContext(Dispatchers.IO) {
        val id = LocalLlmEntry.stripRoutingPrefix(modelId)
        OfflineMlRuntimePool.tryEvictIdle()
        mutex.withLock {
            val state = readRegistry()
            val target = state.entries.firstOrNull { it.id == id } ?: return@withLock
            val targetFile = File(target.localPath)
            check(!OfflineMlRuntimePool.isFileInUse(targetFile)) {
                mlStr(R.string.ml_store_wait_tr, "Wait for translation to finish")
            }
            check(!targetFile.exists() || targetFile.delete()) {
                mlStr(R.string.ml_store_delete_err, "Failed to delete model")
            }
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

    private fun registerValidatedGgufFileLocked(
        staging: File,
        meta: PendingGgufMeta,
        inspection: GgufInspectionResult,
    ): LocalLlmEntry {
        require(meta.sizeBytes in MIN_GGUF_BYTES..MAX_GGUF_BYTES) {
            mlStr(R.string.ml_llm_bad_size, "Invalid GGUF file size")
        }
        val dest = File(weightsDir, "${meta.id}.gguf")
        moveAtomicOrReplace(staging, dest)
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
            config = sanitizeConfig(LocalLlmConfig(ctxSize = inspection.contextLength.coerceIn(MIN_CTX_SIZE, DEFAULT_MAX_CTX))),
        )
        val cur = readRegistry()
        writeRegistry(cur.copy(entries = cur.entries.filterNot { it.id == meta.id } + entry))
        return entry
    }

    private fun moveAtomicOrReplace(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), REPLACE_EXISTING)
        }
    }

    private suspend fun copyFromUri(
        uri: Uri,
        dest: File,
        expectedBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Pair<Long, String> {
        val stream: InputStream = try {
            appContext.contentResolver.openInputStream(uri)
        } catch (se: SecurityException) {
            throw IllegalStateException(mlStr(R.string.ml_llm_open_err, "Failed to open selected GGUF file"), se)
        } ?: error(mlStr(R.string.ml_llm_open_err, "Failed to open selected GGUF file"))
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        var lastEmitMs = 0L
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
                    val now = System.nanoTime() / NANOS_PER_MS
                    if (lastEmitMs == 0L || now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                        lastEmitMs = now
                        onProgress(total, expectedBytes)
                    }
                    n = input.read(buf)
                }
            }
        }
        onProgress(total, expectedBytes.takeIf { it > 0L } ?: total)
        return total to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "model.gguf"
        var size = -1L
        if (uri.scheme == "content") {
            runCatching {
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
        }
        return name to size
    }

    internal fun validatePublicHttpsUrl(rawUrl: String, proxy: Proxy = Proxy.NO_PROXY): URI =
        PinnedHttpsDownloader.validatePublicHttpsUrl(rawUrl, proxy)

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

    internal fun sanitizeConfig(cfg: LocalLlmConfig): LocalLlmConfig {
        val boundedCtx = cfg.ctxSize.coerceIn(MIN_CTX_SIZE, MAX_CFG_CTX)
        val maxAllowedTokens = (boundedCtx * MAX_TOKENS_CTX_NUM / MAX_TOKENS_CTX_DEN).coerceAtLeast(MIN_TOKENS)
        return cfg.copy(
            ctxSize = boundedCtx,
            threads = cfg.threads.coerceIn(0, MAX_THREADS),
            maxTokens = cfg.maxTokens.coerceIn(MIN_TOKENS, minOf(MAX_CFG_TOKENS, maxAllowedTokens)),
            temperature = finiteOr(cfg.temperature, DEFAULT_TEMP, 0f, MAX_TEMP),
            topP = finiteOr(cfg.topP, DEFAULT_TOP_P, MIN_TOP_P, 1f),
            repeatPenalty = finiteOr(cfg.repeatPenalty, DEFAULT_REPEAT_PENALTY, 1f, MAX_REPEAT_PENALTY),
            systemPrompt = cfg.systemPrompt.take(MAX_SYSTEM_PROMPT_LEN),
            chatTemplateOverride = cfg.chatTemplateOverride.take(MAX_CHAT_TEMPLATE_LEN),
        )
    }

    private fun finiteOr(value: Float, fallback: Float, min: Float, max: Float): Float =
        if (value.isFinite()) value.coerceIn(min, max) else fallback

    private fun sanitizeDisplayName(raw: String): String =
        raw.removeSuffix(".gguf").removeSuffix(".GGUF").trim().take(MAX_NAME_LEN).ifBlank { "Local LLM" }

    private fun cleanFileName(raw: String): String =
        raw.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "model.gguf" }

    private fun readRegistry(): LocalLlmRegistryState {
        if (!registryFile.isFile) return LocalLlmRegistryState()
        return try {
            AtomicFile(registryFile).openRead().use { stream ->
                RustBridge.json.decodeFromString<LocalLlmRegistryState>(stream.readBytes().toString(Charsets.UTF_8))
            }
        } catch (_: SerializationException) {
            quarantineCorruptRegistry()
            LocalLlmRegistryState()
        } catch (_: IOException) {
            quarantineCorruptRegistry()
            LocalLlmRegistryState()
        }
    }

    private fun quarantineCorruptRegistry() {
        val quarantine = File(rootDir, "registry.json.corrupt.${System.currentTimeMillis()}")
        runCatching { registryFile.renameTo(quarantine) }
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
        const val MAX_TOKENS_CTX_NUM = 3
        const val MAX_TOKENS_CTX_DEN = 4
        const val DEFAULT_TEMP = 0.7f
        const val DEFAULT_TOP_P = 0.9f
        const val DEFAULT_REPEAT_PENALTY = 1.05f
        const val MAX_TEMP = 2.0f
        const val MIN_TOP_P = 0.05f
        const val MAX_REPEAT_PENALTY = 1.5f
        const val MAX_SYSTEM_PROMPT_LEN = 4_000
        const val MAX_CHAT_TEMPLATE_LEN = 8_192
        const val MAX_NAME_LEN = 80
        const val NANOS_PER_MS = 1_000_000L
        const val PROGRESS_THROTTLE_MS = 100L
        val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    }
}

