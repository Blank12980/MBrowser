package app.mbrowser.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

@SmallTest
class SecureVaultDeviceTest {
    @Test
    @Suppress("DEPRECATION")
    fun migratesExistingCredentialsAndKeepsUpdatesEncrypted() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(target.noBackupFilesDir.toPath(), "vault-test-").toFile()
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                super.getSharedPreferences("${directory.name}-$name", mode)

            override fun deleteSharedPreferences(name: String): Boolean =
                super.deleteSharedPreferences("${directory.name}-$name")
        }
        val legacyName = "mbrowser_secure_vault"
        try {
            val legacy = EncryptedSharedPreferences.create(
                context,
                legacyName,
                MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            assertTrue(
                legacy.edit()
                    .putString("active_profile_id", "profile-work")
                    .putString("api_key_secret_test", "previous-api-secret")
                    .putString("passwords_vault_json", "previous-browser-password")
                    .commit()
            )

            val vault = SecureVault(context)
            assertEquals("profile-work", vault.get("active_profile_id"))
            assertEquals("previous-api-secret", vault.get("api_key_secret_test"))
            assertEquals("previous-browser-password", vault.get("passwords_vault_json_profile-personal"))
            assertTrue(context.getSharedPreferences(legacyName, Context.MODE_PRIVATE).all.isEmpty())

            vault.put("api_key_secret_test", "replacement-api-secret")
            vault.remove("passwords_vault_json_profile-personal")
            assertEquals("replacement-api-secret", SecureVault(context).get("api_key_secret_test"))
            assertNull(SecureVault(context).get("passwords_vault_json_profile-personal"))
            val ciphertext = File(directory, "mbrowser_vault_v1").readBytes().decodeToString()
            assertFalse(ciphertext.contains("api_key_secret_test"))
            assertFalse(ciphertext.contains("replacement-api-secret"))
        } finally {
            context.deleteSharedPreferences(legacyName)
            directory.deleteRecursively()
        }
    }
}
