package app.mbrowser.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Abstraction over key-value credential storage for testability and migration. */
interface VaultStore {
    val lastReadFailed: Boolean get() = false

    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun exportAllEntries(): Map<String, String>
    fun replaceAllEntries(entries: Map<String, String>)

    fun removeEntriesMatching(predicate: (String) -> Boolean): Set<String> {
        val current = exportAllEntries()
        val removed = current.keys.filterTo(LinkedHashSet(), predicate)
        if (removed.isNotEmpty()) {
            replaceAllEntries(current.filterKeys { it !in removed })
        }
        return removed
    }

    fun stageRestoreEntries(entries: Map<String, String>) {
        replaceAllEntries(entries)
    }

    fun applyPendingRestoreIfPresent(): Boolean = false

    fun discardPendingRestore() = Unit
}

/** A device-bound, authenticated vault for the small set of saved credentials. */
class SecureVault(private val context: Context) : VaultStore {
    private val vaultFile = File(context.noBackupFilesDir, VAULT_FILE_NAME)
    private val pendingFile = File(context.noBackupFilesDir, PENDING_VAULT_FILE_NAME)
    private val file = AtomicFile(vaultFile)
    private val pendingAtomicFile = AtomicFile(pendingFile)
    private val cacheKey: String get() = runCatching { vaultFile.canonicalPath }.getOrDefault(vaultFile.absolutePath)

    override val lastReadFailed: Boolean
        get() = synchronized(lock) { cacheKey in lastReadFailedPaths }

    override fun get(key: String): String? = synchronized(lock) { read()[key] }

    override fun put(key: String, value: String) = update(key, value)

    override fun remove(key: String) = update(key, null)

    override fun exportAllEntries(): Map<String, String> = synchronized(lock) { read().toMap() }

    override fun replaceAllEntries(entries: Map<String, String>) = synchronized(lock) {
        writeTo(file, entries.toMap(), AAD_LIVE, updateLiveCache = true)
    }

    override fun removeEntriesMatching(predicate: (String) -> Boolean): Set<String> = synchronized(lock) {
        val entries = read().toMutableMap()
        val removed = entries.keys.filterTo(LinkedHashSet(), predicate)
        if (removed.isNotEmpty()) {
            removed.forEach(entries::remove)
            writeTo(file, entries, AAD_LIVE, updateLiveCache = true)
        }
        removed
    }

    override fun stageRestoreEntries(entries: Map<String, String>) = synchronized(lock) {
        writeTo(pendingAtomicFile, entries.toMap(), AAD_PENDING, updateLiveCache = false)
    }

    override fun applyPendingRestoreIfPresent(): Boolean = synchronized(lock) {
        if (!pendingFile.exists()) return@synchronized false
        val entries = readFrom(pendingAtomicFile, AAD_PENDING)
        writeTo(file, entries, AAD_LIVE, updateLiveCache = true)
        pendingAtomicFile.delete()
        true
    }

    override fun discardPendingRestore() = synchronized(lock) {
        if (pendingFile.exists() || File("${pendingFile.path}.new").exists()) {
            pendingAtomicFile.delete()
        }
    }

    private fun update(key: String, value: String?) = synchronized(lock) {
        val entries = read().toMutableMap()
        if (entries[key] == value) return@synchronized
        if (value == null) entries.remove(key) else entries[key] = value
        writeTo(file, entries, AAD_LIVE, updateLiveCache = true)
    }

    private fun read(): Map<String, String> {
        cachedEntriesByPath[cacheKey]?.let { return it }
        var succeeded = false
        var missingNewVault = false
        return try {
            val bytes = try {
                file.readFully()
            } catch (missing: FileNotFoundException) {
                if (file.baseFile.exists()) throw missing
                missingNewVault = true
                return migrateLegacy().also {
                    cachedEntriesByPath[cacheKey] = it
                    legacyCheckedPaths.add(cacheKey)
                    lastReadFailedPaths.remove(cacheKey)
                    succeeded = true
                }
            }
            val parsed = decryptVaultPayload(bytes, AAD_LIVE)
            cleanupLegacyPrefsIfNeeded()
            cachedEntriesByPath[cacheKey] = parsed
            lastReadFailedPaths.remove(cacheKey)
            succeeded = true
            parsed
        } finally {
            if (!succeeded && !missingNewVault) {
                lastReadFailedPaths.add(cacheKey)
            }
        }
    }

    private fun readFrom(target: AtomicFile, aadContext: ByteArray): Map<String, String> =
        decryptVaultPayload(target.readFully(), aadContext)

    private fun decryptVaultPayload(bytes: ByteArray, aadContext: ByteArray): Map<String, String> {
        val isV2 = bytes.size >= V2_HEADER_BYTES + TAG_BITS / Byte.SIZE_BITS &&
            bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val clear = if (isV2) {
            val version = bytes[MAGIC.size]
            check(version == FORMAT_VERSION_V2) { "Unsupported MBrowser vault version: $version" }
            val header = bytes.copyOfRange(0, V2_HEADER_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(TAG_BITS, bytes, MAGIC.size + 1, NONCE_BYTES))
            cipher.updateAAD(header + aadContext)
            cipher.doFinal(bytes, V2_HEADER_BYTES, bytes.size - V2_HEADER_BYTES)
        } else {
            check(aadContext.contentEquals(AAD_LIVE)) { "Invalid staged MBrowser vault format" }
            check(bytes.size >= NONCE_BYTES + TAG_BITS / Byte.SIZE_BITS) { "Invalid MBrowser vault" }
            cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES))
            cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES)
        }
        return try {
            Json.decodeFromString<Map<String, String>>(clear.decodeToString())
        } catch (_: SerializationException) {
            throw IllegalStateException("Corrupted MBrowser vault payload")
        }
    }

    private fun cleanupLegacyPrefsIfNeeded() {
        if (cacheKey !in legacyCheckedPaths) {
            legacyCheckedPaths.add(cacheKey)
            if (context.getSharedPreferences(LEGACY_NAME, Context.MODE_PRIVATE).all.isNotEmpty()) {
                context.deleteSharedPreferences(LEGACY_NAME)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Abort the atomic write on any exception before the commit.
    private fun writeTo(
        target: AtomicFile,
        entries: Map<String, String>,
        aadContext: ByteArray,
        updateLiveCache: Boolean,
    ) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyStoreKey(create = true))
        check(cipher.iv.size == NONCE_BYTES) { "Unexpected MBrowser vault nonce size" }
        val header = ByteArray(V2_HEADER_BYTES)
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.size)
        header[MAGIC.size] = FORMAT_VERSION_V2
        System.arraycopy(cipher.iv, 0, header, MAGIC.size + 1, NONCE_BYTES)
        cipher.updateAAD(header + aadContext)
        val bytes = header + cipher.doFinal(Json.encodeToString(entries).encodeToByteArray())
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        check(target.readFully().contentEquals(bytes)) { "MBrowser vault write failed" }
        if (updateLiveCache) {
            cachedEntriesByPath[cacheKey] = entries.toMap()
            lastReadFailedPaths.remove(cacheKey)
            cleanupLegacyPrefsIfNeeded()
        }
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
                    .build(),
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
        writeTo(file, entries, AAD_LIVE, updateLiveCache = true)
        context.deleteSharedPreferences(LEGACY_NAME)
        return entries
    }

    companion object {
        const val VAULT_FILE_NAME = "mbrowser_vault_v1"
        const val PENDING_VAULT_FILE_NAME = "mbrowser_vault_v1.pending"
        private val lock = Any()
        private val cachedEntriesByPath = mutableMapOf<String, Map<String, String>>()
        private val legacyCheckedPaths = mutableSetOf<String>()
        private val lastReadFailedPaths = mutableSetOf<String>()
        private val MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'V'.code.toByte(), 'S'.code.toByte())
        private val AAD_LIVE = "mbrowser:vault:v2".encodeToByteArray()
        private val AAD_PENDING = "mbrowser:vault:pending:v2".encodeToByteArray()
        private const val FORMAT_VERSION_V2: Byte = 2
        private const val V2_HEADER_BYTES = 17
        const val LEGACY_NAME = "mbrowser_secure_vault"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "app.mbrowser.vault.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128

        internal fun clearCacheForTests() = synchronized(lock) {
            cachedEntriesByPath.clear()
            legacyCheckedPaths.clear()
            lastReadFailedPaths.clear()
        }
    }
}
