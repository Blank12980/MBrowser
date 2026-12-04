package app.mbrowser.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.util.AtomicFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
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
class MBrowserRepository(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val encryptedPrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "mbrowser_secure_vault",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val profilesFile: File
        get() = File(context.filesDir, "profiles_registry.json")

    private fun profileStateFile(profileId: String): File {
        val dir = File(context.filesDir, "profiles/$profileId")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "state.json")
    }

    private fun sessionStatesDir(profileId: String): File {
        val dir = File(context.filesDir, "profiles/$profileId/session_states")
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
            } catch (e: Exception) {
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
            profilesFile.writeText(json.encodeToString(profiles))
            encryptedPrefs.edit().putString("active_profile_id", activeProfileId).apply()
        }
    }

    fun loadActiveProfileId(): String =
        encryptedPrefs.getString("active_profile_id", DefaultData.defaultProfiles.first().id)
            ?: DefaultData.defaultProfiles.first().id

    @Synchronized
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun loadProfileState(profile: BrowserProfile): PersistedProfileState {
        val file = profileStateFile(profile.id)
        if (!file.exists()) return DefaultData.initialProfileState(profile)
        return runCatching {
            val loaded = AtomicFile(file).openRead().use { json.decodeFromStream<PersistedProfileState>(it) }
            val hydratedKeys = loaded.aiApiKeys.map { k ->
                val storedSecret = getApiKeySecret(k.id)
                if (storedSecret.isNotEmpty()) k.copy(secretKey = storedSecret) else k
            }
            // Strip any legacy template models without an apiKeyId
            val validKeyIds = hydratedKeys.map { it.id }.toSet()
            val rawCleanModels = loaded.aiModels.filter { it.apiKeyId.isNotBlank() && it.apiKeyId in validKeyIds }
            val cleanVoices = pruneTtsVoices(loaded.ttsVoices, rawCleanModels)
            val cleanModels = rawCleanModels.map { m ->
                val defaultVoiceId = m.ttsConfig.defaultVoiceEntityId
                if (m.role == AiModelRole.TTS && defaultVoiceId != null &&
                    voicesForTtsModel(cleanVoices, m.id).none { it.id == defaultVoiceId }
                ) {
                    m.copy(ttsConfig = m.ttsConfig.copy(defaultVoiceEntityId = null))
                } else {
                    m
                }
            }
            val validModelIds = cleanModels.map { it.id }.toSet()
            val validRouteWires = AiRoutingFeature.entries.map { it.wire }.toSet()
            val cleanRouting = loaded.aiFeatureRouting
                .filterKeys { it in validRouteWires }
                .filterValues { it in validModelIds }
            val cleanTabs = loaded.tabs.filterNot { it.incognito }.map { tab ->
                val legacyState = tab.savedSessionState
                if (!legacyState.isNullOrBlank()) {
                    saveTabSessionState(profile.id, tab.id, legacyState)
                    tab.copy(savedSessionState = null)
                } else tab
            }
            val mergedEngines = (DefaultData.defaultSearchEngines + loaded.customization.searchEngines)
                .distinctBy { it.id }
            val cleanConversations = loaded.agentConversations.filterNot { it.isPrivate }.ifEmpty {
                if (loaded.agentMessages.isNotEmpty() && loaded.tabs.any { it.id == loaded.activeTabId && !it.incognito }) {
                    listOf(
                        AgentConversation(
                            id = "conv-migrated",
                            title = loaded.agentMessages.firstOrNull { it.isUser }?.text?.take(56) ?: "Беседа",
                            messages = loaded.agentMessages,
                            updatedAtMs = loaded.agentMessages.last().createdAtMs,
                        )
                    )
                } else emptyList()
            }
            val migratedFingerprint = if (loaded.fingerprintConfig.customUserAgent == FingerprintConfig.LEGACY_CHROME_UA) {
                loaded.fingerprintConfig.copy(userAgentPreset = "default", customUserAgent = "")
            } else loaded.fingerprintConfig
            loaded.copy(
                tabs = cleanTabs.ifEmpty { DefaultData.initialProfileState(profile).tabs },
                fingerprintConfig = migratedFingerprint,
                aiApiKeys = hydratedKeys,
                aiModels = cleanModels,
                ttsVoices = cleanVoices,
                aiFeatureRouting = cleanRouting,
                agentConversations = cleanConversations,
                customization = loaded.customization.copy(searchEngines = mergedEngines),
            )
        }.getOrElse { DefaultData.initialProfileState(profile) }
    }

    @Synchronized
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun saveProfileState(profileId: String, state: PersistedProfileState) {
        runCatching {
            // Never persist Incognito tabs, private chats, or plaintext API keys in unencrypted JSON
            val sanitizedKeys = state.aiApiKeys.map { k ->
                saveApiKeySecret(k.id, k.secretKey)
                k.copy(secretKey = "")
            }
            val sanitized = state.copy(
                tabs = state.tabs.filterNot { it.incognito }.map {
                    if (it.savedSessionState != null) it.copy(savedSessionState = null) else it
                },
                closedTabs = state.closedTabs.filterNot { it.tab.incognito }.map {
                    if (it.tab.savedSessionState != null) it.copy(tab = it.tab.copy(savedSessionState = null)) else it
                },
                aiApiKeys = sanitizedKeys,
                agentConversations = state.agentConversations.filterNot { it.isPrivate },
                agentMessages = emptyList(),
            )
            val file = AtomicFile(profileStateFile(profileId))
            val stream = file.startWrite()
            try {
                json.encodeToStream(sanitized, stream)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }
    }

    private fun saveApiKeySecret(keyId: String, secret: String) {
        if (secret.isNotBlank() && secret != getApiKeySecret(keyId)) {
            encryptedPrefs.edit().putString("api_key_secret_$keyId", secret).apply()
            apiKeySecretCache[keyId] = secret
        }
    }

    /**
     * Сравнение с сохранённым значением идёт при каждой записи профиля. Расшифровка из Keystore
     * дорогая, поэтому секрет читается из EncryptedSharedPreferences один раз за процесс.
     */
    private val apiKeySecretCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun getApiKeySecret(keyId: String): String =
        apiKeySecretCache.getOrPut(keyId) {
            encryptedPrefs.getString("api_key_secret_$keyId", "") ?: ""
        }

    fun loadPasswords(profileId: String = "profile-personal"): List<PasswordVaultEntry> {
        val scopedKey = "passwords_vault_json_$profileId"
        val raw = encryptedPrefs.getString(scopedKey, null) ?: run {
            if (profileId == "profile-personal") {
                encryptedPrefs.getString("passwords_vault_json", null)?.also { legacy ->
                    encryptedPrefs.edit().putString(scopedKey, legacy).apply()
                }
            } else {
                null
            }
        } ?: return emptyList()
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
        encryptedPrefs.edit()
            .putString("passwords_vault_json_$profileId", json.encodeToString(entries))
            .apply()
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
        } catch (e: Exception) {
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
        runCatching { File(context.filesDir, "profiles/$profileId").deleteRecursively() }
        runCatching {
            val safeId = profileId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
            File(context.cacheDir, "mbrowser_rust_cache/$safeId").deleteRecursively()
        }
        runCatching { encryptedPrefs.edit().remove("passwords_vault_json_$profileId").apply() }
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
    ): AgentAttachment? {
        return runCatching {
            val dir = File(context.filesDir, "agent_attachments").apply { mkdirs() }
            val isFileUri = uri.scheme.equals("file", ignoreCase = true)
            val mime = if (isFileUri) {
                val ext = uri.path?.substringAfterLast('.', "")?.lowercase().orEmpty()
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext).orEmpty()
            } else {
                context.contentResolver.getType(uri).orEmpty()
            }
            var queriedName: String? = if (isFileUri) uri.path?.let { File(it).name } else null
            if (queriedName.isNullOrBlank() && !isFileUri) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) queriedName = cursor.getString(idx)
                        }
                    }
                }
            }
            val extFromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.takeIf { it.isNotBlank() }
            val rawName = queriedName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: if (isImage || mime.startsWith("image/", true)) "image_${System.currentTimeMillis()}" else "file_${System.currentTimeMillis()}"
            val cleanBase = rawName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(64)
                .ifBlank { if (isImage) "image" else "file" }
            val name = if ('.' !in cleanBase && extFromMime != null) "$cleanBase.$extFromMime" else cleanBase
            val detectedIsImage = isImage ||
                mime.startsWith("image/", ignoreCase = true) ||
                name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")
            val dest = File(dir, "${System.currentTimeMillis()}_$name")
            openUriInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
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

    fun saveTtsSkillText(fileName: String, content: String): String {
        val dir = ttsSkillsDirectory()
        val safeBase = fileName.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").take(80)
            .ifBlank { "tts_skill.md" }
        val finalName = if (safeBase.endsWith(".md", true) || safeBase.endsWith(".txt", true)) safeBase else "$safeBase.md"
        val dest = File(dir, finalName)
        val atomic = AtomicFile(dest)
        val stream = atomic.startWrite()
        try {
            stream.write(content.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        return dest.absolutePath
    }

    fun readTtsSkillContent(filePath: String, inlineFallback: String = ""): String {
        if (filePath.isNotBlank()) {
            val file = File(filePath)
            if (file.isFile) {
                return runCatching { file.readText(Charsets.UTF_8) }.getOrDefault(inlineFallback)
            }
        }
        return inlineFallback
    }

    fun deleteTtsSkillFile(filePath: String) {
        if (filePath.isBlank()) return
        runCatching {
            val dir = ttsSkillsDirectory().canonicalFile
            val target = File(filePath).canonicalFile
            if (target.parentFile == dir && target.isFile) {
                target.delete()
            }
        }
    }
}
