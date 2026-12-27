package app.mbrowser.engine

import android.content.Context
import app.mbrowser.core.data.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class BackupChunkInfo(
    val name: String,
    val sizeBytes: Long,
    val sha256: String = "",
)

@Serializable
data class BackupManifest(
    val formatVersion: Int = 1,
    val appVersionName: String,
    val appVersionCode: Int,
    val sourcePackageName: String,
    val sourceFilesDir: String,
    val createdAtMs: Long,
    val hasEncryptedVault: Boolean,
    val vaultEntryCount: Int,
    val profileCount: Int,
    val includedSections: List<String>,
    val totalFiles: Int,
    val totalBytes: Long,
    val payloadChunks: List<BackupChunkInfo> = emptyList(),
    val payloadEncrypted: Boolean = false,
    val vaultSha256: String = "",
    val prefsSha256: String = "",
)

@Serializable
data class BackupPrefValue(
    val type: String,
    val value: String = "",
    val stringSet: List<String> = emptyList(),
)

@Serializable
data class BackupPrefsPayload(
    val files: Map<String, Map<String, BackupPrefValue>> = emptyMap(),
)

/** Encrypts and decrypts exported SecureVault secrets with PBKDF2-HMAC-SHA256 + AES-256-GCM. */
object BackupVaultCrypto {
    private val magic = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'V'.code.toByte(), 'K'.code.toByte())
    private const val FORMAT_VERSION_V1: Byte = 1
    private const val FORMAT_VERSION_V2: Byte = 2
    private const val HEADER_BYTES = 37
    internal const val SALT_BYTES = 16
    internal const val IV_BYTES = 12
    internal const val TAG_BITS = 128
    private const val KEY_BITS = 256
    internal const val PBKDF2_ITERATIONS = 210_000
    internal const val MIN_ITERATIONS = 10_000
    internal const val MAX_ITERATIONS = 1_000_000
    internal const val PASSPHRASE_MIN_CHARS = 4
    const val NEW_PASSPHRASE_MIN_CHARS = 12
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    internal const val CIPHER_ALGORITHM = "AES/GCM/NoPadding"

    fun validateNewPassphrase(passphrase: String) {
        require(passphrase.isNotBlank() && passphrase.length >= NEW_PASSPHRASE_MIN_CHARS) {
            dataStr(
                R.string.backup_err_new_passphrase_min,
                "Set an encryption passphrase of at least %1\$d characters.",
                NEW_PASSPHRASE_MIN_CHARS,
            )
        }
    }

    fun encryptEntries(
        entries: Map<String, String>,
        passphrase: String,
        aadContext: String = "",
    ): ByteArray = encryptBytes(Json.encodeToString(entries).encodeToByteArray(), passphrase, aadContext)

    fun decryptEntries(
        payload: ByteArray,
        passphrase: String,
        aadContext: String = "",
    ): Map<String, String> {
        val decoded = decryptBytes(payload, passphrase, aadContext).decodeToString()
        return try {
            Json.decodeFromString<Map<String, String>>(decoded)
        } catch (_: SerializationException) {
            // Do not propagate raw decrypted JSON snippets into exception messages or logs.
            throw IllegalArgumentException(
                dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file."),
            )
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and BYTE_MASK) }

    private const val BYTE_MASK = 0xFF

    fun encryptBytes(plaintext: ByteArray, passphrase: String, aadContext: String = ""): ByteArray {
        validateNewPassphrase(passphrase)
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val key = deriveAesKey(passphrase, salt, PBKDF2_ITERATIONS)
        val header = ByteBuffer.allocate(HEADER_BYTES).apply {
            put(magic)
            put(FORMAT_VERSION_V2)
            putInt(PBKDF2_ITERATIONS)
            put(salt)
            put(iv)
        }.array()
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(buildV2Aad(header, aadContext))
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(HEADER_BYTES + ciphertext.size).apply {
            put(header)
            put(ciphertext)
        }.array()
    }

    fun decryptBytes(payload: ByteArray, passphrase: String, aadContext: String = ""): ByteArray {
        require(passphrase.isNotEmpty()) {
            dataStr(R.string.backup_err_passphrase_required, "Enter the passphrase to decrypt the backup.")
        }
        require(payload.size >= HEADER_BYTES + TAG_BITS / Byte.SIZE_BITS) {
            dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file.")
        }
        val header = payload.copyOfRange(0, HEADER_BYTES)
        val buf = ByteBuffer.wrap(payload)
        val fileMagic = ByteArray(magic.size).also(buf::get)
        require(fileMagic.contentEquals(magic)) {
            dataStr(R.string.backup_err_unknown_vault_fmt, "Unknown encrypted vault format.")
        }
        val version = buf.get()
        require(version == FORMAT_VERSION_V1 || version == FORMAT_VERSION_V2) {
            dataStr(
                R.string.backup_err_unsupported_enc_ver,
                "Unsupported encryption format version: %1\$d.",
                version.toInt(),
            )
        }
        val iterations = buf.getInt()
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            dataStr(R.string.backup_err_kdf, "Invalid KDF parameters in backup.")
        }
        val salt = ByteArray(SALT_BYTES).also(buf::get)
        val iv = ByteArray(IV_BYTES).also(buf::get)
        val ciphertext = ByteArray(buf.remaining()).also(buf::get)
        val key = deriveAesKey(passphrase, salt, iterations)
        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        if (version == FORMAT_VERSION_V2) {
            cipher.updateAAD(buildV2Aad(header, aadContext))
        }
        return cipher.doFinal(ciphertext)
    }

    private fun buildV2Aad(header: ByteArray, aadContext: String): ByteArray {
        if (aadContext.isEmpty()) return header
        val ctx = aadContext.encodeToByteArray()
        return ByteBuffer.allocate(header.size + ctx.size).put(header).put(ctx).array()
    }

    internal fun deriveAesKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val encoded = SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
            SecretKeySpec(encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}

/** Rewrites package-scoped internal file paths and filters transient GeckoView runtime entries. */
object BackupPathRewriter {
    private val skippedGeckoFiles = setOf(
        "lock",
        ".parentlock",
        "extensions.json",
        "addonStartup.json.lz4",
        "compatibility.ini",
    )
    private val skippedGeckoDirs = setOf(
        "Crash Reports",
        "Pending Pings",
        "crashes",
        "minidumps",
        "startupCache",
        "shader-cache",
    )
    private val jsonRewriteDirPrefixes = listOf("profiles/", "book_state/")
    private const val MIN_SOURCE_FILES_DIR_LEN = 8

    private fun buildPathCandidates(
        sourcePackageName: String,
        sourceFilesDir: String,
        targetFilesDir: String,
    ): Pair<String, List<String>> {
        val cleanTarget = targetFilesDir.trimEnd('/', '\\')
        val cleanSource = sourceFilesDir.trimEnd('/', '\\')
        val sourceLooksValid = cleanSource.length >= MIN_SOURCE_FILES_DIR_LEN &&
            !cleanSource.contains("://") &&
            (cleanSource.endsWith("/files") || cleanSource.endsWith("\\files") ||
                (sourcePackageName.isNotBlank() && cleanSource.contains(sourcePackageName)))
        val candidates = linkedSetOf<String>().apply {
            if (sourceLooksValid) add(cleanSource)
            if (sourcePackageName.isNotBlank()) {
                add("/data/user/0/$sourcePackageName/files")
                add("/data/data/$sourcePackageName/files")
            }
        }.filter { it.isNotBlank() && it != cleanTarget }
        return cleanTarget to candidates
    }

    fun rewritePackagePaths(
        text: String,
        sourcePackageName: String,
        sourceFilesDir: String,
        targetFilesDir: String,
    ): String {
        val (cleanTarget, candidates) = buildPathCandidates(sourcePackageName, sourceFilesDir, targetFilesDir)
        if (candidates.isEmpty()) return text
        val escapedTarget = cleanTarget.replace("/", "\\/")
        val replacements = linkedMapOf<String, String>()
        for (src in candidates) {
            replacements[src] = cleanTarget
            replacements[src.replace("/", "\\/")] = escapedTarget
        }
        val regex = Regex(replacements.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })
        return regex.replace(text) { match -> replacements[match.value] ?: match.value }
    }

    fun rewritePackagePathsStream(
        input: InputStream,
        output: OutputStream,
        sizeBytes: Long,
        sourcePackageName: String,
        sourceFilesDir: String,
        targetFilesDir: String,
    ) {
        val (cleanTarget, candidates) = buildPathCandidates(sourcePackageName, sourceFilesDir, targetFilesDir)
        val escapedTarget = cleanTarget.replace("/", "\\/")
        val replacements = linkedMapOf<String, String>()
        for (src in candidates) {
            replacements[src] = cleanTarget
            replacements[src.replace("/", "\\/")] = escapedTarget
        }
        val regex = if (replacements.isEmpty()) null else {
            Regex(replacements.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })
        }
        val maxPatternLen = replacements.keys.maxOfOrNull { it.length } ?: 0
        val bounded = object : InputStream() {
            private var remaining = sizeBytes
            override fun read(): Int {
                if (remaining <= 0L) return -1
                val b = input.read()
                if (b >= 0) remaining--
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L) return -1
                val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
                if (n > 0) remaining -= n
                return n
            }
        }
        if (regex == null) {
            bounded.copyTo(output, bufferSize = STREAM_REWRITE_BUF_CHARS)
            return
        }
        BufferedReader(InputStreamReader(bounded, Charsets.UTF_8), STREAM_REWRITE_BUF_CHARS).use { reader ->
            BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8), STREAM_REWRITE_BUF_CHARS).use { writer ->
                streamReplaceWithOverlap(reader, writer, regex, replacements, maxPatternLen)
            }
        }
    }

    private fun streamReplaceWithOverlap(
        reader: BufferedReader,
        writer: BufferedWriter,
        regex: Regex,
        replacements: Map<String, String>,
        maxPatternLen: Int,
    ) {
        val readBuf = CharArray(STREAM_REWRITE_BUF_CHARS)
        val window = StringBuilder(STREAM_REWRITE_BUF_CHARS * 2)
        while (true) {
            val read = reader.read(readBuf)
            if (read > 0) {
                window.appendRange(readBuf, 0, read)
                flushSafeWindowPrefix(window, writer, regex, replacements, maxPatternLen, eof = false)
            } else {
                flushSafeWindowPrefix(window, writer, regex, replacements, maxPatternLen, eof = true)
                break
            }
        }
    }

    private fun flushSafeWindowPrefix(
        window: StringBuilder,
        writer: BufferedWriter,
        regex: Regex,
        replacements: Map<String, String>,
        maxPatternLen: Int,
        eof: Boolean,
    ) {
        val safeEnd = if (eof) window.length else (window.length - maxPatternLen).coerceAtLeast(0)
        if (safeEnd == 0) return
        val out = StringBuilder(safeEnd)
        var cursor = 0
        val iter = regex.findAll(window).iterator()
        var stopScanning = false
        while (iter.hasNext() && !stopScanning) {
            val match = iter.next()
            if (!eof && match.range.first >= safeEnd) {
                stopScanning = true
            } else {
                out.append(window, cursor, match.range.first)
                out.append(replacements[match.value] ?: match.value)
                cursor = match.range.last + 1
                if (cursor >= safeEnd && !eof) stopScanning = true
            }
        }
        val flushUpTo = if (eof) window.length else maxOf(cursor, safeEnd)
        if (cursor < flushUpTo) {
            out.append(window, cursor, flushUpTo)
            cursor = flushUpTo
        }
        if (out.isNotEmpty()) writer.write(out.toString())
        window.delete(0, cursor)
    }

    private const val STREAM_REWRITE_BUF_CHARS = 65_536

    fun shouldRewriteJsonPath(relativePath: String): Boolean {
        val clean = relativePath.replace('\\', '/').trimStart('/')
        return clean == "profiles_registry.json" ||
            (clean.endsWith(".json", ignoreCase = true) && jsonRewriteDirPrefixes.any { clean.startsWith(it) }) ||
            (clean.startsWith("book_audio/") && clean.endsWith("/manifest.json", ignoreCase = true))
    }

    fun shouldSkipGeckoEntry(
        relativePath: String,
        isDirectory: Boolean,
        isSymlink: Boolean,
    ): Boolean {
        val clean = relativePath.replace('\\', '/').trim('/')
        val segments = clean.split('/').filter { it.isNotEmpty() }
        val leafName = segments.lastOrNull().orEmpty()
        return isSymlink ||
            (!isDirectory && leafName in skippedGeckoFiles) ||
            segments.any { it in skippedGeckoDirs }
    }

    fun sanitizeRelativePath(raw: String): String {
        val normalized = raw.replace('\\', '/')
        require(normalized.isNotBlank() && !normalized.startsWith("/")) {
            dataStr(R.string.backup_err_bad_rel_path, "Invalid relative archive path: %1\$s", raw)
        }
        val segments = normalized.split('/')
        require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
            dataStr(R.string.backup_err_forbidden_path, "Forbidden backup path: %1\$s", raw)
        }
        return segments.joinToString("/")
    }
}

object BackupPrefsCodec {
    private val corePrefs = listOf("mbrowser_book_prefs", "mbrowser_reader_prefs", "mbrowser_app_prefs")
    private const val MLKIT_DOWNLOAD_PREFS = "com.google.mlkit.translate.download_manager"
    private val allowedPrefNames = (corePrefs + MLKIT_DOWNLOAD_PREFS).toSet()

    fun exportPrefsPayload(context: Context, includeModels: Boolean): BackupPrefsPayload {
        val prefNames = if (includeModels) corePrefs + MLKIT_DOWNLOAD_PREFS else corePrefs
        val files = linkedMapOf<String, Map<String, BackupPrefValue>>()
        for (prefName in prefNames) {
            val all = context.getSharedPreferences(prefName, Context.MODE_PRIVATE).all
            val serialized = linkedMapOf<String, BackupPrefValue>()
            for ((k, v) in all) {
                val mapped = when (v) {
                    is String -> BackupPrefValue("string", v)
                    is Boolean -> BackupPrefValue("boolean", v.toString())
                    is Int -> BackupPrefValue("int", v.toString())
                    is Long -> BackupPrefValue("long", v.toString())
                    is Float -> BackupPrefValue("float", v.toString())
                    is Set<*> -> BackupPrefValue("string_set", stringSet = v.filterIsInstance<String>().sorted())
                    else -> null
                }
                if (mapped != null) serialized[k] = mapped
            }
            if (serialized.isNotEmpty()) files[prefName] = serialized
        }
        return BackupPrefsPayload(files = files)
    }

    fun applyPrefsPayload(context: Context, payload: BackupPrefsPayload, manifest: BackupManifest) {
        val targetFilesDir = context.filesDir.absolutePath
        for ((prefName, entries) in payload.files) {
            if (prefName !in allowedPrefNames) continue
            val editor = context.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear()
            for ((k, item) in entries) {
                when (item.type) {
                    "string" -> editor.putString(
                        k,
                        BackupPathRewriter.rewritePackagePaths(
                            item.value,
                            manifest.sourcePackageName,
                            manifest.sourceFilesDir,
                            targetFilesDir,
                        ),
                    )
                    "boolean" -> editor.putBoolean(k, item.value.toBoolean())
                    "int" -> item.value.toIntOrNull()?.let { editor.putInt(k, it) }
                    "long" -> item.value.toLongOrNull()?.let { editor.putLong(k, it) }
                    "float" -> item.value.toFloatOrNull()?.let { editor.putFloat(k, it) }
                    "string_set" -> editor.putStringSet(k, item.stringSet.toSet())
                }
            }
            check(editor.commit()) {
                dataStr(R.string.backup_err_prefs_commit, "Failed to save restored preferences: %1\$s", prefName)
            }
        }
    }
}
