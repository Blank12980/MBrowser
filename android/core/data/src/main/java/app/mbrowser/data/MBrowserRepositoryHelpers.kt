package app.mbrowser.data

import androidx.core.util.AtomicFile
import app.mbrowser.core.data.R
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.dataStr
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException

internal fun MBrowserRepository.stageVaultRestore(entries: Map<String, String>) {
    vault.stageRestoreEntries(entries)
}

internal fun MBrowserRepository.discardPendingVaultRestore() {
    vault.discardPendingRestore()
}

private const val REPO_LOG_TAG = "MBrowserRepository"

internal fun pruneRemovedSecretsInVault(
    vault: VaultStore,
    profileId: String,
    state: PersistedProfileState,
    cache: java.util.concurrent.ConcurrentHashMap<String, String>,
    failedKeys: MutableSet<String>,
) {
    val activeApiKeys = state.aiApiKeys.mapTo(HashSet()) { "api_key_secret_${profileId}_${it.id}" }
    val activeProxyUsers = state.proxyProfiles.mapTo(HashSet()) { "proxy_user_${profileId}_${it.id}" }
    val activeProxyPasses = state.proxyProfiles.mapTo(HashSet()) { "proxy_pass_${profileId}_${it.id}" }
    val apiPrefix = "api_key_secret_${profileId}_"
    val userPrefix = "proxy_user_${profileId}_"
    val passPrefix = "proxy_pass_${profileId}_"
    runCatching {
        val removed = vault.removeEntriesMatching { key ->
            (key.startsWith(apiPrefix) && key !in activeApiKeys) ||
                (key.startsWith(userPrefix) && key !in activeProxyUsers) ||
                (key.startsWith(passPrefix) && key !in activeProxyPasses)
        }
        cache.keys.removeAll(removed)
        failedKeys.removeAll(removed)
    }
}

internal fun saveVaultSecretEntry(
    vault: VaultStore,
    vaultKey: String,
    secret: String,
    cache: java.util.concurrent.ConcurrentHashMap<String, String>,
    failedKeys: MutableSet<String>,
) {
    val current = readCachedVaultSecret(vault, vaultKey, cache, failedKeys)
    if (secret.isNotBlank()) {
        if (secret != current || vaultKey in failedKeys) {
            vault.put(vaultKey, secret)
            cache[vaultKey] = secret
            failedKeys.remove(vaultKey)
        }
    } else if (current.isNotEmpty() && vaultKey !in failedKeys && !vault.lastReadFailed) {
        vault.remove(vaultKey)
        cache[vaultKey] = ""
    }
}

internal fun readCachedVaultSecret(
    vault: VaultStore,
    vaultKey: String,
    cache: java.util.concurrent.ConcurrentHashMap<String, String>,
    failedKeys: MutableSet<String>,
): String {
    cache[vaultKey]?.let { return it }
    return runCatching { vault.get(vaultKey) }.fold(
        onSuccess = { value ->
            if (vault.lastReadFailed) {
                failedKeys.add(vaultKey)
                ""
            } else {
                val resolved = value.orEmpty()
                cache[vaultKey] = resolved
                failedKeys.remove(vaultKey)
                resolved
            }
        },
        onFailure = { err ->
            failedKeys.add(vaultKey)
            android.util.Log.w(REPO_LOG_TAG, "Vault read failed for $vaultKey: ${err.message}")
            ""
        },
    )
}

private const val LOG_IMG_EXTERNALIZE_MIN_CHARS = 4_096
private const val LOG_IMG_REF_PREFIX = "mb-log-img://"
private val HEX_SHA_REGEX = Regex("^[0-9a-f]{64}$")

internal fun hydrateAiLogsMedia(
    dir: File,
    logs: List<app.mbrowser.rust.AiRequestTelemetryDto>,
): List<app.mbrowser.rust.AiRequestTelemetryDto> {
    if (!dir.isDirectory) return logs
    fun resolveRef(img: app.mbrowser.rust.PromptImageRefDto): app.mbrowser.rust.PromptImageRefDto {
        val hash = img.dataUrl.removePrefix(LOG_IMG_REF_PREFIX).takeIf {
            img.dataUrl.startsWith(LOG_IMG_REF_PREFIX) && it.matches(HEX_SHA_REGEX)
        } ?: return img
        val file = File(dir, "$hash.txt")
        val text = if (file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""
        return img.copy(dataUrl = text)
    }
    return logs.map { log ->
        if (log.promptImages.isEmpty() && log.responseImages.isEmpty()) log
        else log.copy(
            promptImages = log.promptImages.map(::resolveRef),
            responseImages = log.responseImages.map(::resolveRef),
        )
    }
}

internal fun externalizeAiLogsMedia(
    dir: File,
    logs: List<app.mbrowser.rust.AiRequestTelemetryDto>,
): List<app.mbrowser.rust.AiRequestTelemetryDto> {
    val liveFiles = hashSetOf<String>()
    val md = java.security.MessageDigest.getInstance("SHA-256")
    fun offload(img: app.mbrowser.rust.PromptImageRefDto): app.mbrowser.rust.PromptImageRefDto {
        val raw = img.dataUrl
        if (raw.length < LOG_IMG_EXTERNALIZE_MIN_CHARS || !raw.startsWith("data:")) return img
        val hash = md.digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        if (!dir.isDirectory) dir.mkdirs()
        val fileName = "$hash.txt"
        liveFiles += fileName
        val out = File(dir, fileName)
        if (!out.isFile) {
            writeAtomicFile(out) { stream -> stream.write(raw.toByteArray(Charsets.UTF_8)) }
        }
        return img.copy(dataUrl = "$LOG_IMG_REF_PREFIX$hash")
    }
    val mapped = logs.map { log ->
        if (log.promptImages.isEmpty() && log.responseImages.isEmpty()) log
        else log.copy(
            promptImages = log.promptImages.map(::offload),
            responseImages = log.responseImages.map(::offload),
        )
    }
    if (dir.isDirectory) {
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in liveFiles) f.delete()
        }
    }
    return mapped
}

private const val REPO_MIGRATED_TITLE_LEN = 56
private const val REPO_TTS_SKILL_NAME_LIMIT = 80
internal const val MAX_TTS_SKILL_BYTES = 256 * 1024
private const val ATTACHMENT_SAFE_LEN = 64
private const val UTF8_CONT_MASK = 0xC0
private const val UTF8_CONT_PREFIX = 0x80
private val SAFE_FILENAME_REGEX = Regex("[^a-zA-Z0-9а-яА-ЯёЁ._-]")

internal fun writeAtomicFile(target: File, writeBody: (java.io.FileOutputStream) -> Unit) {
    val atomic = AtomicFile(target)
    val stream = atomic.startWrite()
    var finished = false
    try {
        writeBody(stream)
        atomic.finishWrite(stream)
        finished = true
    } finally {
        if (!finished) atomic.failWrite(stream)
    }
}

internal fun copyBounded(input: InputStream, dest: File, maxBytes: Long) {
    var copied = 0L
    dest.outputStream().use { output ->
        val buf = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            copied += read
            if (copied > maxBytes) {
                throw IOException("File exceeds maximum allowed size")
            }
            output.write(buf, 0, read)
        }
    }
}

internal fun sanitizeAttachmentFileName(rawName: String, fallback: String): String {
    val cleaned = rawName.replace(SAFE_FILENAME_REGEX, "_").trim('.')
    if (cleaned.isBlank()) return fallback
    if (cleaned.length <= ATTACHMENT_SAFE_LEN) return cleaned
    val dotIdx = cleaned.lastIndexOf('.')
    val hasExt = dotIdx > 0 && cleaned.length - dotIdx <= 12
    return if (hasExt) {
        val ext = cleaned.substring(dotIdx)
        val baseBudget = (ATTACHMENT_SAFE_LEN - ext.length).coerceAtLeast(1)
        cleaned.substring(0, baseBudget) + ext
    } else {
        cleaned.take(ATTACHMENT_SAFE_LEN)
    }
}

internal fun decodeUtf8SafeBoundary(bytes: ByteArray): String {
    var end = minOf(bytes.size, MAX_TTS_SKILL_BYTES)
    if (end < bytes.size) {
        while (end > 0 && (bytes[end].toInt() and UTF8_CONT_MASK) == UTF8_CONT_PREFIX) {
            end--
        }
    }
    return String(bytes, 0, end, Charsets.UTF_8)
}

internal fun sanitizeTtsModelVoices(
    models: List<AiModelConfig>,
    cleanVoices: List<TtsVoice>,
): List<AiModelConfig> = models.map { m ->
    val defaultVoiceId = m.ttsConfig.defaultVoiceEntityId
    if (m.role == AiModelRole.TTS && defaultVoiceId != null &&
        voicesForTtsModel(cleanVoices, m.id).none { it.id == defaultVoiceId }
    ) {
        m.copy(ttsConfig = m.ttsConfig.copy(defaultVoiceEntityId = null))
    } else {
        m
    }
}

internal fun migrateLoadedConversations(loaded: PersistedProfileState): List<AgentConversation> =
    loaded.agentConversations.filterNot { it.isPrivate }.ifEmpty {
        if (loaded.agentMessages.isNotEmpty() && loaded.tabs.any { it.id == loaded.activeTabId && !it.incognito }) {
            listOf(
                AgentConversation(
                    id = "conv-migrated",
                    title = loaded.agentMessages.firstOrNull { it.isUser }?.text?.take(REPO_MIGRATED_TITLE_LEN)
                        ?: dataStr(R.string.repo_default_chat_title, "Chat"),
                    messages = loaded.agentMessages,
                    updatedAtMs = loaded.agentMessages.last().createdAtMs,
                ),
            )
        } else {
            emptyList()
        }
    }

internal fun writeTtsSkillFile(dir: File, fileName: String, content: String): String {
    val safeBase = fileName.replace(SAFE_FILENAME_REGEX, "_").take(REPO_TTS_SKILL_NAME_LIMIT)
        .ifBlank { "tts_skill.md" }
    val finalName = if (safeBase.endsWith(".md", true) || safeBase.endsWith(".txt", true)) safeBase else "$safeBase.md"
    val dest = File(dir, finalName)
    writeAtomicFile(dest) { stream -> stream.write(content.toByteArray(Charsets.UTF_8)) }
    return dest.absolutePath
}

internal fun readTtsSkillFileOrFallback(dir: File, filePath: String, inlineFallback: String): String {
    if (filePath.isBlank()) return inlineFallback
    return runCatching {
        val canonicalDir = dir.canonicalFile
        val target = File(filePath).canonicalFile
        if (target.parentFile != canonicalDir || !target.isFile) return inlineFallback
        val buf = ByteArray(MAX_TTS_SKILL_BYTES)
        val read = target.inputStream().use { input ->
            var offset = 0
            while (offset < buf.size) {
                val n = input.read(buf, offset, buf.size - offset)
                if (n < 0) break
                offset += n
            }
            offset
        }
        if (read == 0) return inlineFallback
        decodeUtf8SafeBoundary(if (read == buf.size) buf else buf.copyOf(read))
    }.getOrDefault(inlineFallback)
}

internal fun deleteTtsSkillFileInDir(dir: File, filePath: String) {
    if (filePath.isBlank()) return
    runCatching {
        val canonicalDir = dir.canonicalFile
        val target = File(filePath).canonicalFile
        if (target.parentFile == canonicalDir && target.isFile) {
            target.delete()
        }
    }
}
