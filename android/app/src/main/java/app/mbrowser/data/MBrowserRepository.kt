package app.mbrowser.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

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

    fun loadProfileState(profile: BrowserProfile): PersistedProfileState {
        val file = profileStateFile(profile.id)
        if (!file.exists()) return DefaultData.initialProfileState(profile)
        return runCatching {
            val loaded = json.decodeFromString<PersistedProfileState>(file.readText())
            val hydratedKeys = loaded.aiApiKeys.map { k ->
                val storedSecret = getApiKeySecret(k.id)
                if (storedSecret.isNotEmpty()) k.copy(secretKey = storedSecret) else k
            }
            // Strip any legacy template models without an apiKeyId
            val validKeyIds = hydratedKeys.map { it.id }.toSet()
            val cleanModels = loaded.aiModels.filter { it.apiKeyId.isNotBlank() && it.apiKeyId in validKeyIds }
            val cleanTabs = loaded.tabs.filterNot { it.incognito }
            val mergedEngines = (DefaultData.defaultSearchEngines + loaded.customization.searchEngines)
                .distinctBy { it.id }
            val cleanConversations = loaded.agentConversations.filterNot { it.isPrivate }.ifEmpty {
                if (loaded.agentMessages.isNotEmpty()) {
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
            loaded.copy(
                tabs = cleanTabs.ifEmpty { DefaultData.initialProfileState(profile).tabs },
                aiApiKeys = hydratedKeys,
                aiModels = cleanModels,
                agentConversations = cleanConversations,
                customization = loaded.customization.copy(searchEngines = mergedEngines),
            )
        }.getOrElse { DefaultData.initialProfileState(profile) }
    }

    fun saveProfileState(profileId: String, state: PersistedProfileState) {
        runCatching {
            // Never persist Incognito tabs, private chats, or plaintext API keys in unencrypted JSON
            val sanitizedKeys = state.aiApiKeys.map { k ->
                saveApiKeySecret(k.id, k.secretKey)
                k.copy(secretKey = "")
            }
            val sanitized = state.copy(
                tabs = state.tabs.filterNot { it.incognito },
                closedTabs = state.closedTabs.filterNot { it.tab.incognito },
                aiApiKeys = sanitizedKeys,
                agentConversations = state.agentConversations.filterNot { it.isPrivate },
            )
            profileStateFile(profileId).writeText(json.encodeToString(sanitized))
        }
    }

    private fun saveApiKeySecret(keyId: String, secret: String) {
        if (secret.isNotBlank()) {
            encryptedPrefs.edit().putString("api_key_secret_$keyId", secret).apply()
        }
    }

    private fun getApiKeySecret(keyId: String): String =
        encryptedPrefs.getString("api_key_secret_$keyId", "") ?: ""

    fun loadPasswords(): List<PasswordVaultEntry> {
        val raw = encryptedPrefs.getString("passwords_vault_json", null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<PasswordVaultEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    fun savePasswords(entries: List<PasswordVaultEntry>) {
        encryptedPrefs.edit()
            .putString("passwords_vault_json", json.encodeToString(entries))
            .apply()
    }

    fun saveHomeBackgroundImage(uri: Uri): String? {
        return runCatching {
            val dir = File(context.filesDir, "backgrounds").apply { mkdirs() }
            val dest = File(dir, "home_bg_${System.currentTimeMillis()}.img")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            dest.takeIf { it.exists() && it.length() > 0 }?.absolutePath
        }.getOrNull()
    }

    fun cacheDirectoryPath(): String {
        val dir = File(context.cacheDir, "mbrowser_rust_cache")
        if (!dir.exists()) dir.mkdirs()
        return dir.absolutePath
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

    fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean): AgentAttachment? {
        return runCatching {
            val dir = File(context.filesDir, "agent_attachments").apply { mkdirs() }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.take(48)?.ifBlank { null }
                ?: if (isImage) "image_${System.currentTimeMillis()}.jpg" else "file_${System.currentTimeMillis()}.bin"
            val dest = File(dir, "${System.currentTimeMillis()}_$name")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            if (!dest.exists()) return null
            AgentAttachment(
                filename = name,
                localPath = dest.absolutePath,
                sizeBytes = dest.length(),
                isImage = isImage,
            )
        }.getOrNull()
    }
}
