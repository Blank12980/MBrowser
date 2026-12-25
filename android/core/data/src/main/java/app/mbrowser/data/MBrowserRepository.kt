package app.mbrowser.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.util.AtomicFile
import app.mbrowser.core.data.R
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.dataStr
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.InputStream

/**
 * Encrypted local storage for passwords & AI API keys (Android Keystore AES-256-GCM)
 * and per-profile JSON session persistence (tabs, groups, bookmarks, reading list, OOP AI config, settings).
 */
class MBrowserRepository(
    private val context: Context,
    vaultOverride: VaultStore? = null,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    internal val vault: VaultStore by lazy { vaultOverride ?: SecureVault(context) }

    private val profilesFile: File
        get() = File(context.filesDir, "profiles_registry.json")

    private fun requireValidProfileId(profileId: String): String {
        require(VALID_PROFILE_ID_REGEX.matches(profileId)) { "Invalid profileId" }
        return profileId
    }

    private fun profileStateFile(profileId: String): File {
        val valid = requireValidProfileId(profileId)
        val dir = File(context.filesDir, "profiles/$valid")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "state.json")
    }

    private fun sessionStatesDir(profileId: String): File {
        val valid = requireValidProfileId(profileId)
        val dir = File(context.filesDir, "profiles/$valid/session_states")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun sessionStateFile(profileId: String, tabId: String): File {
        val safeId = tabId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(sessionStatesDir(profileId), "$safeId.state")
    }

    fun saveTabSessionState(profileId: String, tabId: String, serializedState: String) {
        if (profileId.isBlank() || tabId.isBlank() || serializedState.isBlank()) return
        runCatching {
            val file = AtomicFile(sessionStateFile(profileId, tabId))
            val stream = file.startWrite()
            try {
                stream.write(serializedState.encodeToByteArray())
                file.finishWrite(stream)
            } catch (e: java.io.IOException) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    fun loadTabSessionState(profileId: String, tabId: String): String? {
        if (profileId.isBlank() || tabId.isBlank()) return null
        val file = sessionStateFile(profileId, tabId)
        if (!file.exists()) return null
        return runCatching {
            AtomicFile(file).readFully().decodeToString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun deleteTabSessionState(profileId: String, tabId: String) {
        if (profileId.isBlank() || tabId.isBlank()) return
        runCatching {
            val file = sessionStateFile(profileId, tabId)
            if (file.exists()) file.delete()
        }
    }

    fun pruneTabSessionStates(profileId: String, validTabIds: Set<String>) {
        if (profileId.isBlank()) return
        runCatching {
            val dir = sessionStatesDir(profileId)
            val validNames = validTabIds.map { "${it.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.state" }.toSet()
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".state") && f.name !in validNames) {
                    f.delete()
                }
            }
        }
    }

    fun clearProfileSessionStates(profileId: String) {
        if (profileId.isBlank()) return
        runCatching {
            sessionStatesDir(profileId).deleteRecursively()
        }
    }

    fun loadProfiles(): List<BrowserProfile> {
        val file = profilesFile
        if (!file.exists()) return DefaultData.defaultProfiles
        return runCatching {
            json.decodeFromString<List<BrowserProfile>>(file.readText())
        }.getOrElse { DefaultData.defaultProfiles }
    }

    fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) {
        runCatching {
            val atomic = AtomicFile(profilesFile)
            val stream = atomic.startWrite()
            try {
                stream.write(json.encodeToString(profiles).encodeToByteArray())
                atomic.finishWrite(stream)
            } catch (e: java.io.IOException) {
                atomic.failWrite(stream)
                throw e
            }
            vault.put("active_profile_id", activeProfileId)
        }
    }

    fun loadActiveProfileId(): String =
        vault.get("active_profile_id")
            ?: DefaultData.defaultProfiles.first().id

    @Synchronized
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun loadProfileState(profile: BrowserProfile): PersistedProfileState {
        val file = profileStateFile(profile.id)
        if (!file.exists()) return DefaultData.initialProfileState(profile)
        return runCatching {
            val loaded = AtomicFile(file).openRead().use { json.decodeFromStream<PersistedProfileState>(it) }
            sanitizeLoadedProfileState(profile, loaded)
        }.getOrElse {
            backupCorruptProfileState(file)
            DefaultData.initialProfileState(profile)
        }
    }

    private fun backupCorruptProfileState(file: File) {
        runCatching {
            if (file.isFile && file.length() > 0L) {
                val backup = File(file.parentFile, "state.json.corrupt.${System.currentTimeMillis()}")
                file.copyTo(backup, overwrite = true)
            }
        }
    }

    private fun sanitizeLoadedProfileState(
        profile: BrowserProfile,
        loaded: PersistedProfileState,
    ): PersistedProfileState {
        val hydratedKeys = loaded.aiApiKeys.map { k ->
            val storedSecret = getScopedVaultSecret("api_key_secret_${profile.id}_${k.id}", "api_key_secret_${k.id}")
            if (storedSecret.isNotEmpty()) k.copy(secretKey = storedSecret) else k
        }
        val hydratedProxies = loaded.proxyProfiles.map { p ->
            val storedUser = getScopedVaultSecret("proxy_user_${profile.id}_${p.id}", "proxy_user_${p.id}")
            val storedPass = getScopedVaultSecret("proxy_pass_${profile.id}_${p.id}", "proxy_pass_${p.id}")
            p.copy(
                username = storedUser.ifEmpty { p.username },
                password = storedPass.ifEmpty { p.password },
            )
        }
        val storedXiaomiKey = getVaultSecret("ocr_xiaomi_api_key_${profile.id}")
        val hydratedOcr = if (storedXiaomiKey.isNotEmpty()) {
            loaded.ocrSettings.copy(xiaomiApiKey = storedXiaomiKey)
        } else {
            loaded.ocrSettings
        }
        val validKeyIds = hydratedKeys.map { it.id }.toSet()
        val rawCleanModels = loaded.aiModels.filter { it.apiKeyId.isNotBlank() && it.apiKeyId in validKeyIds }
        val cleanVoices = pruneTtsVoices(loaded.ttsVoices, rawCleanModels)
        val cleanModels = sanitizeTtsModelVoices(rawCleanModels, cleanVoices)
        val validModelIds = cleanModels.map { it.id }.toSet()
        val validRouteWires = AiRoutingFeature.entries.map { it.wire }.toSet()
        val cleanRouting = loaded.aiFeatureRouting
            .filterKeys { it in validRouteWires }
            .filterValues { it in validModelIds || LocalLlmEntry.isLocalRoutingId(it) }
        val cleanTabs = migrateLegacyTabSessions(profile.id, loaded.tabs)
        val mergedEngines = (DefaultData.defaultSearchEngines + loaded.customization.searchEngines).distinctBy { it.id }
        val cleanConversations = migrateLoadedConversations(loaded)
        val migratedFingerprint = if (loaded.fingerprintConfig.customUserAgent == FingerprintConfig.LEGACY_CHROME_UA) {
            loaded.fingerprintConfig.copy(userAgentPreset = "default", customUserAgent = "")
        } else {
            loaded.fingerprintConfig
        }
        return loaded.copy(
            tabs = cleanTabs.ifEmpty { DefaultData.initialProfileState(profile).tabs },
            proxyProfiles = hydratedProxies,
            ocrSettings = hydratedOcr,
            fingerprintConfig = migratedFingerprint,
            aiApiKeys = hydratedKeys,
            aiModels = cleanModels,
            ttsVoices = cleanVoices,
            aiFeatureRouting = cleanRouting,
            agentConversations = cleanConversations,
            aiLogs = hydrateAiLogsMedia(profile.id, loaded.aiLogs),
            concurrencySettings = loaded.concurrencySettings.sanitized(),
            customization = loaded.customization.copy(searchEngines = mergedEngines),
        )
    }

    private fun aiLogMediaDir(profileId: String): File =
        File(context.filesDir, "profiles/$profileId/ai_log_media")

    private fun hydrateAiLogsMedia(
        profileId: String,
        logs: List<app.mbrowser.rust.AiRequestTelemetryDto>,
    ): List<app.mbrowser.rust.AiRequestTelemetryDto> {
        val dir = aiLogMediaDir(profileId)
        if (!dir.isDirectory) return logs
        fun resolveRef(img: app.mbrowser.rust.PromptImageRefDto): app.mbrowser.rust.PromptImageRefDto {
            val hash = img.dataUrl.removePrefix(LOG_IMG_REF_PREFIX).takeIf {
                img.dataUrl.startsWith(LOG_IMG_REF_PREFIX) && it.matches(HEX_SHA_REGEX)
            } ?: return img
            val file = File(dir, "$hash.txt")
            return if (file.isFile) img.copy(dataUrl = file.readText(Charsets.UTF_8)) else img.copy(dataUrl = "")
        }
        return logs.map { log ->
            if (log.promptImages.isEmpty() && log.responseImages.isEmpty()) log
            else log.copy(
                promptImages = log.promptImages.map(::resolveRef),
                responseImages = log.responseImages.map(::resolveRef),
            )
        }
    }

    private fun externalizeAiLogsMedia(
        profileId: String,
        logs: List<app.mbrowser.rust.AiRequestTelemetryDto>,
    ): List<app.mbrowser.rust.AiRequestTelemetryDto> {
        val dir = aiLogMediaDir(profileId)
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
            if (!out.isFile) out.writeText(raw, Charsets.UTF_8)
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

    private fun migrateLegacyTabSessions(profileId: String, tabs: List<BrowserTabState>): List<BrowserTabState> =
        tabs.filterNot { it.incognito }.map { tab ->
            val legacyState = tab.savedSessionState
            if (!legacyState.isNullOrBlank()) {
                saveTabSessionState(profileId, tab.id, legacyState)
                tab.copy(savedSessionState = null, readerMode = false)
            } else if (tab.readerMode) {
                tab.copy(readerMode = false)
            } else {
                tab
            }
        }

    @Synchronized
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun saveProfileState(profileId: String, state: PersistedProfileState) {
        // Never persist Incognito tabs/downloads, private chats, or plaintext secrets in unencrypted JSON.
        val sanitizedKeys = state.aiApiKeys.map { k ->
            saveVaultSecret("api_key_secret_${profileId}_${k.id}", k.secretKey)
            k.copy(secretKey = "")
        }
        val sanitizedProxies = state.proxyProfiles.map { p ->
            saveVaultSecret("proxy_user_${profileId}_${p.id}", p.username)
            saveVaultSecret("proxy_pass_${profileId}_${p.id}", p.password)
            if (p.username.isNotEmpty() || p.password.isNotEmpty()) p.copy(username = "", password = "") else p
        }
        saveVaultSecret("ocr_xiaomi_api_key_$profileId", state.ocrSettings.xiaomiApiKey)
        val sanitizedOcr = if (state.ocrSettings.xiaomiApiKey.isNotEmpty()) {
            state.ocrSettings.copy(xiaomiApiKey = "")
        } else {
            state.ocrSettings
        }
        val sanitized = state.copy(
            tabs = state.tabs.filterNot { it.incognito }.map {
                if (it.savedSessionState != null || it.readerMode) it.copy(savedSessionState = null, readerMode = false) else it
            },
            closedTabs = state.closedTabs.filterNot { it.tab.incognito }.map {
                if (it.tab.savedSessionState != null || it.tab.readerMode) {
                    it.copy(tab = it.tab.copy(savedSessionState = null, readerMode = false))
                } else {
                    it
                }
            },
            downloads = state.downloads.filterNot { it.notificationPrivate },
            proxyProfiles = sanitizedProxies,
            ocrSettings = sanitizedOcr,
            aiApiKeys = sanitizedKeys,
            aiLogs = externalizeAiLogsMedia(
                profileId,
                state.aiLogs.map { log ->
                    val cleanProxy = AgentSecretRedactor.scrubProxyUserInfo(log.proxyUsed)
                    if (cleanProxy == log.proxyUsed) log else log.copy(proxyUsed = cleanProxy)
                },
            ),
            agentConversations = state.agentConversations.filterNot { it.isPrivate },
            agentMessages = emptyList(),
        )
        val file = AtomicFile(profileStateFile(profileId))
        val stream = file.startWrite()
        try {
            json.encodeToStream(sanitized, stream)
            file.finishWrite(stream)
        } catch (e: java.io.IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun saveVaultSecret(vaultKey: String, secret: String) {
        val current = getVaultSecret(vaultKey)
        if (secret.isNotBlank()) {
            if (secret != current) {
                vault.put(vaultKey, secret)
                vaultSecretCache[vaultKey] = secret
            }
        } else if (current.isNotEmpty()) {
            vault.remove(vaultKey)
            vaultSecretCache[vaultKey] = ""
        }
    }

    /**
     * Сравнение с сохранённым значением идёт при каждой записи профиля. Расшифровка из Keystore
     * дорогая, поэтому секрет читается из хранилища один раз за процесс.
     */
    private val vaultSecretCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun getScopedVaultSecret(scopedKey: String, legacyKey: String): String {
        val scoped = getVaultSecret(scopedKey)
        return scoped.ifEmpty { getVaultSecret(legacyKey) }
    }

    private fun getVaultSecret(vaultKey: String): String {
        vaultSecretCache[vaultKey]?.let { return it }
        val loaded = runCatching { vault.get(vaultKey) }
        return loaded.fold(
            onSuccess = { value ->
                val resolved = value.orEmpty()
                vaultSecretCache[vaultKey] = resolved
                resolved
            },
            onFailure = { err ->
                android.util.Log.w("MBrowserRepository", "Vault read failed for $vaultKey: ${err.message}")
                ""
            },
        )
    }

    fun loadPasswords(profileId: String = "profile-personal"): List<PasswordVaultEntry> {
        val raw = vault.get("passwords_vault_json_$profileId") ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<PasswordVaultEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun updatePasswords(
        profileId: String = "profile-personal",
        edit: (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>,
    ): List<PasswordVaultEntry> {
        val entries = edit(loadPasswords(profileId))
        savePasswords(profileId, entries)
        return entries
    }

    private fun savePasswords(profileId: String, entries: List<PasswordVaultEntry>) {
        vault.put("passwords_vault_json_$profileId", json.encodeToString(entries))
    }

    fun exportVaultEntries(): Map<String, String> = vault.exportAllEntries()

    fun replaceVaultEntries(entries: Map<String, String>) {
        vault.replaceAllEntries(entries)
        vaultSecretCache.clear()
    }

    private fun openUriInputStream(uri: Uri): InputStream? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return null
            val file = File(path)
            return if (file.isFile) file.inputStream() else null
        }
        return context.contentResolver.openInputStream(uri)
    }

    fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment {
        val bytes = attachment.memoryBytes ?: return attachment
        val dir = File(context.filesDir, "agent_attachments").apply { mkdirs() }
        val safeName = attachment.filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(80)
        val file = File(dir, "${java.util.UUID.randomUUID()}_$safeName")
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: java.io.IOException) {
            atomic.failWrite(stream)
            throw e
        }
        return attachment.copy(localPath = file.absolutePath, memoryBytes = null)
    }

    fun saveHomeBackgroundImage(uri: Uri): String? {
        return runCatching {
            val dir = File(context.filesDir, "backgrounds").apply { mkdirs() }
            val dest = File(dir, "home_bg_${System.currentTimeMillis()}.img")
            openUriInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            dest.takeIf { it.exists() && it.length() > 0 }?.absolutePath
        }.getOrNull()
    }

    fun cacheDirectoryPath(profileId: String = "profile-personal"): String {
        val safeId = profileId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        val dir = File(context.cacheDir, "mbrowser_rust_cache/$safeId")
        if (!dir.exists()) dir.mkdirs()
        return dir.absolutePath
    }

    fun deleteProfileFiles(profileId: String) {
        val valid = runCatching { requireValidProfileId(profileId) }.getOrNull() ?: return
        runCatching { File(context.filesDir, "profiles/$valid").deleteRecursively() }
        runCatching {
            val safeId = valid.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
            File(context.cacheDir, "mbrowser_rust_cache/$safeId").deleteRecursively()
        }
        runCatching {
            val entries = vault.exportAllEntries().toMutableMap()
            val exactKeys = setOf(
                "passwords_vault_json_$valid",
                "ocr_xiaomi_api_key_$valid",
                "sync_token_$valid",
                "sync_pass_$valid",
            )
            val opdsUserPrefix = "opds_user_${valid}_"
            val opdsPassPrefix = "opds_pass_${valid}_"
            val apiKeyPrefix = "api_key_secret_${valid}_"
            val proxyUserPrefix = "proxy_user_${valid}_"
            val proxyPassPrefix = "proxy_pass_${valid}_"
            val keysToRemove = entries.keys.filter { key ->
                key in exactKeys ||
                    key.startsWith(opdsUserPrefix) ||
                    key.startsWith(opdsPassPrefix) ||
                    key.startsWith(apiKeyPrefix) ||
                    key.startsWith(proxyUserPrefix) ||
                    key.startsWith(proxyPassPrefix)
            }
            if (keysToRemove.isNotEmpty()) {
                keysToRemove.forEach { entries.remove(it) }
                vault.replaceAllEntries(entries)
                vaultSecretCache.keys.removeAll(keysToRemove.toSet())
            }
        }
    }

    fun archivesDirectory(): File {
        val dir = File(context.filesDir, "archives")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun downloadsDirectory(): File {
        val dir = File(context.filesDir, "downloads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun saveAgentAttachmentFromUri(
        uri: Uri,
        isImage: Boolean,
        uncompressed: Boolean = false,
    ): AgentAttachment? = runCatching {
        val dir = File(context.filesDir, "agent_attachments").apply { mkdirs() }
        val mime = resolveUriMime(uri)
        val rawName = resolveAttachmentDisplayName(uri, isImage, mime)
        val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
        val cleanBase = rawName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(ATTACHMENT_NAME_LIMIT)
            .ifBlank { if (isImage) "image" else "file" }
        val name = if ('.' !in cleanBase && extFromMime != null) "$cleanBase.$extFromMime" else cleanBase
        val ext = name.substringAfterLast('.', "").lowercase()
        val detectedIsImage = isImage || mime.startsWith("image/", ignoreCase = true) || ext in IMAGE_EXTENSIONS
        val dest = File(dir, "${System.currentTimeMillis()}_$name")
        var copied = 0L
        openUriInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    copied += read
                    if (copied > MAX_AGENT_ATTACHMENT_BYTES) {
                        dest.delete()
                        error("Attachment exceeds 24 MiB limit")
                    }
                    output.write(buf, 0, read)
                }
            }
        }
        if (!dest.exists() || dest.length() == 0L) return null
        AgentAttachment(
            filename = name,
            localPath = dest.absolutePath,
            sizeBytes = dest.length(),
            isImage = detectedIsImage,
            uncompressed = uncompressed,
        )
    }.getOrNull()

    private fun resolveUriMime(uri: Uri): String =
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val ext = uri.path?.substringAfterLast('.', "")?.lowercase().orEmpty()
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext).orEmpty()
        } else {
            context.contentResolver.getType(uri).orEmpty()
        }

    private fun resolveAttachmentDisplayName(uri: Uri, isImage: Boolean, mime: String): String {
        val queried = queryUriDisplayName(uri)
        if (!queried.isNullOrBlank()) return queried
        val seg = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        if (seg != null) return seg
        val ts = System.currentTimeMillis()
        return if (isImage || mime.startsWith("image/", true)) "image_$ts" else "file_$ts"
    }

    private fun queryUriDisplayName(uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) return uri.path?.let { File(it).name }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && idx >= 0) cursor.getString(idx) else null
            }
        }.getOrNull()
    }

    private fun ttsSkillsDirectory(): File = File(context.filesDir, "tts_skills").apply { mkdirs() }

    fun importTtsSkillFromUri(uri: Uri, fallbackName: String = "tts_skill.md"): Pair<String, String>? {
        return runCatching {
            var queriedName: String? = if (uri.scheme.equals("file", ignoreCase = true)) {
                uri.path?.let { File(it).name }
            } else null
            if (queriedName.isNullOrBlank()) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) queriedName = cursor.getString(idx)
                        }
                    }
                }
            }
            val rawName = queriedName?.takeIf { it.isNotBlank() } ?: fallbackName
            val bytes = openUriInputStream(uri)?.use { input ->
                val maxBytes = 256 * 1024
                val buffer = ByteArray(16 * 1024)
                val bos = java.io.ByteArrayOutputStream()
                while (bos.size() < maxBytes) {
                    val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - bos.size()))
                    if (read < 0) break
                    bos.write(buffer, 0, read)
                }
                bos.toByteArray()
            } ?: return null
            if (bytes.isEmpty()) return null
            val content = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            val savedPath = saveTtsSkillText(rawName, content)
            val cleanName = rawName.substringAfterLast('/').substringAfterLast('\\')
            cleanName to savedPath
        }.getOrNull()
    }

    fun saveTtsSkillText(fileName: String, content: String): String =
        writeTtsSkillFile(ttsSkillsDirectory(), fileName, content)

    private companion object {
        const val ATTACHMENT_NAME_LIMIT = 64
        const val MAX_AGENT_ATTACHMENT_BYTES = 24L * 1024L * 1024L
        const val LOG_IMG_EXTERNALIZE_MIN_CHARS = 4_096
        const val LOG_IMG_REF_PREFIX = "mb-log-img://"
        val VALID_PROFILE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
        val HEX_SHA_REGEX = Regex("^[0-9a-f]{64}$")
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")
    }

    fun readTtsSkillContent(filePath: String, inlineFallback: String = ""): String =
        readTtsSkillFileOrFallback(filePath, inlineFallback)

    fun deleteTtsSkillFile(filePath: String) =
        deleteTtsSkillFileInDir(ttsSkillsDirectory(), filePath)
}

private const val REPO_MIGRATED_TITLE_LEN = 56
private const val REPO_TTS_SKILL_NAME_LIMIT = 80

private fun sanitizeTtsModelVoices(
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

private fun migrateLoadedConversations(loaded: PersistedProfileState): List<AgentConversation> =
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

private fun writeTtsSkillFile(dir: File, fileName: String, content: String): String {
    val safeBase = fileName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(REPO_TTS_SKILL_NAME_LIMIT)
        .ifBlank { "tts_skill.md" }
    val finalName = if (safeBase.endsWith(".md", true) || safeBase.endsWith(".txt", true)) safeBase else "$safeBase.md"
    val dest = File(dir, finalName)
    val atomic = AtomicFile(dest)
    val stream = atomic.startWrite()
    try {
        stream.write(content.toByteArray(Charsets.UTF_8))
        atomic.finishWrite(stream)
    } catch (e: java.io.IOException) {
        atomic.failWrite(stream)
        throw e
    }
    return dest.absolutePath
}

private fun readTtsSkillFileOrFallback(filePath: String, inlineFallback: String): String {
    if (filePath.isNotBlank()) {
        val file = File(filePath)
        if (file.isFile) {
            return runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(inlineFallback)
        }
    }
    return inlineFallback
}

private fun deleteTtsSkillFileInDir(dir: File, filePath: String) {
    if (filePath.isBlank()) return
    runCatching {
        val canonicalDir = dir.canonicalFile
        val target = File(filePath).canonicalFile
        if (target.parentFile == canonicalDir && target.isFile) {
            target.delete()
        }
    }
}
