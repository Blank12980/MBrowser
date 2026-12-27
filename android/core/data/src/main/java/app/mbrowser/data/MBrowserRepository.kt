package app.mbrowser.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.util.AtomicFile
import app.mbrowser.core.data.R
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.dataStr
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.util.UUID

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
            writeAtomicFile(sessionStateFile(profileId, tabId)) { stream ->
                stream.write(serializedState.encodeToByteArray())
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
            writeAtomicFile(profilesFile) { stream ->
                stream.write(json.encodeToString(profiles).encodeToByteArray())
            }
            vault.put("active_profile_id", activeProfileId)
        }
    }

    fun loadActiveProfileId(): String = try {
        vault.get("active_profile_id") ?: DefaultData.defaultProfiles.first().id
    } catch (err: GeneralSecurityException) {
        android.util.Log.w(TAG, "Vault unavailable while loading active_profile_id: ${err.message}")
        DefaultData.defaultProfiles.first().id
    } catch (err: IOException) {
        android.util.Log.w(TAG, "I/O error while loading active_profile_id: ${err.message}")
        DefaultData.defaultProfiles.first().id
    } catch (err: IllegalStateException) {
        android.util.Log.w(TAG, "Vault error while loading active_profile_id: ${err.message}")
        DefaultData.defaultProfiles.first().id
    }

    @Synchronized
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun loadProfileState(profile: BrowserProfile): PersistedProfileState {
        val file = profileStateFile(profile.id)
        if (!file.exists()) return DefaultData.initialProfileState(profile)
        val loaded = try {
            AtomicFile(file).openRead().use { json.decodeFromStream<PersistedProfileState>(it) }
        } catch (_: FileNotFoundException) {
            return DefaultData.initialProfileState(profile)
        } catch (_: SerializationException) {
            backupCorruptProfileState(file)
            return DefaultData.initialProfileState(profile)
        } catch (_: IllegalArgumentException) {
            backupCorruptProfileState(file)
            return DefaultData.initialProfileState(profile)
        }
        return sanitizeLoadedProfileState(profile, loaded)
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
        val (hydratedKeys, hydratedProxies, hydratedOcr) = hydrateProfileSecrets(profile.id, loaded)
        val validKeyIds = hydratedKeys.map { it.id }.toSet()
        val rawCleanModels = loaded.aiModels.filter { it.apiKeyId.isNotBlank() && it.apiKeyId in validKeyIds }
        val cleanVoices = pruneTtsVoices(loaded.ttsVoices, rawCleanModels)
        val cleanModels = sanitizeTtsModelVoices(rawCleanModels, cleanVoices)
        val validModelIds = cleanModels.map { it.id }.toSet()
        val validRouteWires = AiRoutingFeature.entries.map { it.wire }.toSet()
        val cleanRouting = loaded.aiFeatureRouting
            .filterKeys { it in validRouteWires }
            .filterValues { it in validModelIds || LocalLlmEntry.isLocalRoutingId(it) }
        val mergedEngines = (DefaultData.defaultSearchEngines + loaded.customization.searchEngines).distinctBy { it.id }
        val migratedFingerprint = if (loaded.fingerprintConfig.customUserAgent == FingerprintConfig.LEGACY_CHROME_UA) {
            loaded.fingerprintConfig.copy(userAgentPreset = "default", customUserAgent = "")
        } else {
            loaded.fingerprintConfig
        }
        return loaded.copy(
            tabs = migrateLegacyTabSessions(profile.id, loaded.tabs).ifEmpty { DefaultData.initialProfileState(profile).tabs },
            proxyProfiles = hydratedProxies,
            ocrSettings = hydratedOcr,
            fingerprintConfig = migratedFingerprint,
            aiApiKeys = hydratedKeys,
            aiModels = cleanModels,
            ttsVoices = cleanVoices,
            aiFeatureRouting = cleanRouting,
            agentConversations = migrateLoadedConversations(loaded),
            aiLogs = hydrateAiLogsMedia(aiLogMediaDir(profile.id), loaded.aiLogs),
            concurrencySettings = loaded.concurrencySettings.sanitized(),
            customization = loaded.customization.copy(searchEngines = mergedEngines),
        )
    }

    private fun hydrateProfileSecrets(
        profileId: String,
        loaded: PersistedProfileState,
    ): Triple<List<AiApiKey>, List<ProxyProfile>, OcrSettings> {
        val legacyMigratedFlag = "legacy_secrets_migrated_$profileId"
        val allowLegacyFallback = getVaultSecret(legacyMigratedFlag).isEmpty() && !vault.lastReadFailed
        val hydratedKeys = loaded.aiApiKeys.map { k ->
            val secret = getScopedVaultSecret("api_key_secret_${profileId}_${k.id}", "api_key_secret_${k.id}", allowLegacyFallback)
            if (secret.isNotEmpty()) k.copy(secretKey = secret) else k
        }
        val hydratedProxies = loaded.proxyProfiles.map { p ->
            val user = getScopedVaultSecret("proxy_user_${profileId}_${p.id}", "proxy_user_${p.id}", allowLegacyFallback)
            val pass = getScopedVaultSecret("proxy_pass_${profileId}_${p.id}", "proxy_pass_${p.id}", allowLegacyFallback)
            p.copy(username = user.ifEmpty { p.username }, password = pass.ifEmpty { p.password })
        }
        if (allowLegacyFallback && !vault.lastReadFailed) {
            markLegacySecretsMigrated(profileId, hydratedKeys, hydratedProxies, legacyMigratedFlag)
        }
        val storedXiaomiKey = getVaultSecret("ocr_xiaomi_api_key_$profileId")
        val hydratedOcr = if (storedXiaomiKey.isNotEmpty()) loaded.ocrSettings.copy(xiaomiApiKey = storedXiaomiKey) else loaded.ocrSettings
        return Triple(hydratedKeys, hydratedProxies, hydratedOcr)
    }

    private fun markLegacySecretsMigrated(
        profileId: String,
        keys: List<AiApiKey>,
        proxies: List<ProxyProfile>,
        flagKey: String,
    ) {
        keys.forEach { k ->
            if (k.secretKey.isNotBlank()) saveVaultSecret("api_key_secret_${profileId}_${k.id}", k.secretKey)
        }
        proxies.forEach { p ->
            if (p.username.isNotBlank()) saveVaultSecret("proxy_user_${profileId}_${p.id}", p.username)
            if (p.password.isNotBlank()) saveVaultSecret("proxy_pass_${profileId}_${p.id}", p.password)
        }
        if (flagKey !in vaultReadFailedKeys && !vault.lastReadFailed) {
            runCatching {
                vault.put(flagKey, "1")
                vaultSecretCache[flagKey] = "1"
            }
        }
    }

    private fun aiLogMediaDir(profileId: String): File {
        val valid = requireValidProfileId(profileId)
        return File(context.filesDir, "profiles/$valid/ai_log_media")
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
                aiLogMediaDir(profileId),
                state.aiLogs.map { log ->
                    val cleanProxy = AgentSecretRedactor.scrubProxyUserInfo(log.proxyUsed)
                    if (cleanProxy == log.proxyUsed) log else log.copy(proxyUsed = cleanProxy)
                },
            ),
            agentConversations = state.agentConversations.filterNot { it.isPrivate },
            agentMessages = emptyList(),
        )
        writeAtomicFile(profileStateFile(profileId)) { stream ->
            json.encodeToStream(sanitized, stream)
        }
        pruneRemovedProfileSecrets(profileId, state)
    }

    private fun pruneRemovedProfileSecrets(profileId: String, state: PersistedProfileState) {
        if (vault.lastReadFailed) return
        pruneRemovedSecretsInVault(vault, profileId, state, vaultSecretCache, vaultReadFailedKeys)
    }

    private fun saveVaultSecret(vaultKey: String, secret: String) {
        saveVaultSecretEntry(vault, vaultKey, secret, vaultSecretCache, vaultReadFailedKeys)
    }

    /**
     * Сравнение с сохранённым значением идёт при каждой записи профиля. Расшифровка из Keystore
     * дорогая, поэтому секрет читается из хранилища один раз за процесс.
     */
    private val vaultSecretCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val vaultReadFailedKeys: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun getScopedVaultSecret(
        scopedKey: String,
        legacyKey: String,
        allowLegacyFallback: Boolean,
    ): String = getVaultSecret(scopedKey).ifEmpty { if (allowLegacyFallback) getVaultSecret(legacyKey) else "" }

    private fun getVaultSecret(vaultKey: String): String =
        readCachedVaultSecret(vault, vaultKey, vaultSecretCache, vaultReadFailedKeys)

    fun loadPasswords(profileId: String = "profile-personal"): List<PasswordVaultEntry> = try {
        val raw = vault.get("passwords_vault_json_$profileId") ?: return emptyList()
        json.decodeFromString<List<PasswordVaultEntry>>(raw)
    } catch (err: GeneralSecurityException) {
        android.util.Log.w(TAG, "Vault unavailable while loading passwords: ${err.message}")
        emptyList()
    } catch (err: IOException) {
        android.util.Log.w(TAG, "I/O error while loading passwords: ${err.message}")
        emptyList()
    } catch (err: IllegalStateException) {
        android.util.Log.w(TAG, "Vault error while loading passwords: ${err.message}")
        emptyList()
    } catch (err: SerializationException) {
        android.util.Log.w(TAG, "Corrupted passwords payload: ${err.message}")
        emptyList()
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
        vaultReadFailedKeys.clear()
    }

    private fun openUriInputStream(uri: Uri): InputStream? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            android.util.Log.w(TAG, "Rejected file:// URI in openUriInputStream")
            return null
        }
        return context.contentResolver.openInputStream(uri)
    }

    fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment {
        val bytes = attachment.memoryBytes ?: return attachment
        val dir = File(context.filesDir, "agent_attachments").apply { mkdirs() }
        val safeName = sanitizeAttachmentFileName(attachment.filename, "file")
        val file = File(dir, "${UUID.randomUUID()}_$safeName")
        writeAtomicFile(file) { stream -> stream.write(bytes) }
        return attachment.copy(localPath = file.absolutePath, memoryBytes = null)
    }

    fun saveHomeBackgroundImage(uri: Uri): String? {
        return runCatching {
            val dir = File(context.filesDir, "backgrounds").apply { mkdirs() }
            val dest = File(dir, "home_bg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(SHORT_ID_LEN)}.img")
            var completed = false
            try {
                val input = openUriInputStream(uri) ?: return@runCatching null
                input.use { stream ->
                    copyBounded(stream, dest, MAX_HOME_BG_BYTES)
                }
                completed = dest.exists() && dest.length() > 0L
                dest.takeIf { completed }?.absolutePath
            } finally {
                if (!completed) dest.delete()
            }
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
            val exactKeys = setOf(
                "passwords_vault_json_$valid",
                "ocr_xiaomi_api_key_$valid",
                "sync_token_$valid",
                "sync_pass_$valid",
                "legacy_secrets_migrated_$valid",
            )
            val prefixes = listOf(
                "opds_user_${valid}_",
                "opds_pass_${valid}_",
                "api_key_secret_${valid}_",
                "proxy_user_${valid}_",
                "proxy_pass_${valid}_",
            )
            val removed = vault.removeEntriesMatching { key ->
                key in exactKeys || prefixes.any { key.startsWith(it) }
            }
            vaultSecretCache.keys.removeAll(removed)
            vaultReadFailedKeys.removeAll(removed)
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
        val cleanBase = sanitizeAttachmentFileName(rawName, if (isImage) "image" else "file")
        val name = if ('.' !in cleanBase && extFromMime != null) {
            sanitizeAttachmentFileName("$cleanBase.$extFromMime", cleanBase)
        } else {
            cleanBase
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        val detectedIsImage = isImage || mime.startsWith("image/", ignoreCase = true) || ext in IMAGE_EXTENSIONS
        val dest = File(dir, "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(SHORT_ID_LEN)}_$name")
        var completed = false
        try {
            val input = openUriInputStream(uri) ?: return@runCatching null
            input.use { stream ->
                copyBounded(stream, dest, MAX_AGENT_ATTACHMENT_BYTES)
            }
            completed = dest.exists() && dest.length() > 0L
        } finally {
            if (!completed) dest.delete()
        }
        if (!completed) return@runCatching null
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
            ""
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
        if (uri.scheme.equals("file", ignoreCase = true)) return null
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
            val queriedName = queryUriDisplayName(uri)
            val rawName = queriedName?.takeIf { it.isNotBlank() } ?: fallbackName
            val bytes = openUriInputStream(uri)?.use { input ->
                val buffer = ByteArray(SKILL_READ_BUF_BYTES)
                val bos = java.io.ByteArrayOutputStream()
                while (bos.size() < MAX_TTS_SKILL_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_TTS_SKILL_BYTES - bos.size()))
                    if (read < 0) break
                    bos.write(buffer, 0, read)
                }
                bos.toByteArray()
            } ?: return null
            if (bytes.isEmpty()) return null
            val content = decodeUtf8SafeBoundary(bytes).removePrefix("\uFEFF")
            val savedPath = saveTtsSkillText(rawName, content)
            val cleanName = rawName.substringAfterLast('/').substringAfterLast('\\')
            cleanName to savedPath
        }.getOrNull()
    }

    fun saveTtsSkillText(fileName: String, content: String): String =
        writeTtsSkillFile(ttsSkillsDirectory(), fileName, content)

    private companion object {
        const val TAG = "MBrowserRepository"
        const val SHORT_ID_LEN = 8
        const val ATTACHMENT_NAME_LIMIT = 64
        const val MAX_AGENT_ATTACHMENT_BYTES = 24L * 1024L * 1024L
        const val MAX_HOME_BG_BYTES = 24L * 1024L * 1024L
        const val SKILL_READ_BUF_BYTES = 16 * 1024
        val VALID_PROFILE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")
    }

    fun readTtsSkillContent(filePath: String, inlineFallback: String = ""): String =
        readTtsSkillFileOrFallback(ttsSkillsDirectory(), filePath, inlineFallback)

    fun deleteTtsSkillFile(filePath: String) =
        deleteTtsSkillFileInDir(ttsSkillsDirectory(), filePath)
}
