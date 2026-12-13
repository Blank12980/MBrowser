package app.mbrowser.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Abstraction over key-value credential storage for testability and migration. */
interface VaultStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun exportAllEntries(): Map<String, String>
    fun replaceAllEntries(entries: Map<String, String>)
}

/** A device-bound, authenticated vault for the small set of saved credentials. */
class SecureVault(private val context: Context) : VaultStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "mbrowser_vault_v1"))

    @Volatile
    private var cachedEntries: Map<String, String>? = null
    private var legacyChecked = false

    override fun get(key: String): String? = synchronized(lock) { read()[key] }

    override fun put(key: String, value: String) = update(key, value)

    override fun remove(key: String) = update(key, null)

    override fun exportAllEntries(): Map<String, String> = synchronized(lock) { read().toMap() }

    override fun replaceAllEntries(entries: Map<String, String>) = synchronized(lock) { write(entries.toMap()) }

    private fun update(key: String, value: String?) = synchronized(lock) {
        val entries = read().toMutableMap()
        if (entries[key] == value) return@synchronized
        if (value == null) entries.remove(key) else entries[key] = value
        write(entries)
    }

    private fun read(): Map<String, String> {
        cachedEntries?.let { return it }
        val bytes = try {
            file.readFully()
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists()) throw missing
            return migrateLegacy().also {
                cachedEntries = it
                legacyChecked = true
            }
        }
        check(bytes.size >= NONCE_BYTES + TAG_BITS / Byte.SIZE_BITS) { "Invalid MBrowser vault" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES))
        val clear = cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        val parsed = Json.decodeFromString<Map<String, String>>(clear.decodeToString())
        if (!legacyChecked) {
            legacyChecked = true
            if (context.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE).all.isNotEmpty()) {
                context.deleteSharedPreferences(LEGACY_NAME)
            }
        }
        cachedEntries = parsed
        return parsed
    }

    @Suppress("TooGenericExceptionCaught") // Abort the atomic write on any exception before the commit.
    private fun write(entries: Map<String, String>) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyStoreKey(create = true))
        check(cipher.iv.size == NONCE_BYTES) { "Unexpected MBrowser vault nonce size" }
        val bytes = cipher.iv + cipher.doFinal(Json.encodeToString(entries).encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        check(file.readFully().contentEquals(bytes)) { "MBrowser vault write failed" }
        cachedEntries = entries.toMap()
        legacyChecked = true
    }

    private fun keyStoreKey(create: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "MBrowser vault key is unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(KEY_BITS)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    @Suppress("DEPRECATION") // Only called for an existing pre-migration vault.
    private fun migrateLegacy(): Map<String, String> {
        if (context.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE).all.isEmpty()) return emptyMap()
        val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        val legacy = EncryptedSharedPreferences.create(
            context,
            LEGACY_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        val entries = legacy.all.mapValuesTo(mutableMapOf()) { (_, value) ->
            checkNotNull(value as? String) { "Unsupported entry in the legacy MBrowser vault" }
        }
        entries.remove("passwords_vault_json")?.let { entries.putIfAbsent("passwords_vault_json_profile-personal", it) }
        write(entries)
        context.deleteSharedPreferences(LEGACY_NAME)
        return entries
    }

    private companion object {
        val lock = Any()
        const val LEGACY_NAME = "mbrowser_secure_vault"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "app.mbrowser.vault.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
