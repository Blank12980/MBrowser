package app.mbrowser.engine

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val ARCHIVE_MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
private val ENCRYPTED_STREAM_MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'E'.code.toByte(), '2'.code.toByte())
private const val ARCHIVE_VERSION: Byte = 1
private const val STREAM_CRYPTO_VERSION: Byte = 1
private const val ENTRY_FILE: Byte = 1
private const val ENTRY_EOF: Byte = 0
private const val IO_BUFFER_BYTES = 262_144
private const val FRAME_PLAINTEXT_BYTES = 262_144
private const val MAX_FRAME_CIPHERTEXT_BYTES = FRAME_PLAINTEXT_BYTES + 1024
private const val NONCE_LONG_OFFSET = 4
private const val AAD_BYTES = 9
private const val BYTE_MASK = 0xFF
private const val CHUNK_MIME_TYPE = "application/octet-stream"
private const val DEFAULT_CHUNK_BYTES = 1_073_741_824L

/** Streams arbitrary files across size-bounded chunks inside a [BackupTree]. */
class BackupChunkWriter(
    private val targetTree: BackupTree,
    private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES,
    passphrase: String? = null,
) {
    private val chunks = mutableListOf<BackupChunkInfo>()
    private val chunkStream = ChunkedOutputStream()
    private val payloadSink: OutputStream = if (!passphrase.isNullOrBlank()) {
        EncryptedBackupOutputStream(chunkStream, passphrase)
    } else {
        chunkStream
    }
    private val dataOut = DataOutputStream(BufferedOutputStream(payloadSink, IO_BUFFER_BYTES))
    private val copyBuf = ByteArray(IO_BUFFER_BYTES)

    init {
        dataOut.write(ARCHIVE_MAGIC)
        dataOut.writeByte(ARCHIVE_VERSION.toInt())
    }

    fun writeFile(
        rootKind: Byte,
        relativePath: String,
        source: File,
        onBytesCopied: (Int) -> Unit,
    ) {
        val cleanPath = BackupPathRewriter.sanitizeRelativePath(relativePath)
        val pathBytes = cleanPath.encodeToByteArray()
        val expectedSize = source.length()
        dataOut.writeByte(ENTRY_FILE.toInt())
        dataOut.writeByte(rootKind.toInt())
        dataOut.writeInt(pathBytes.size)
        dataOut.write(pathBytes)
        dataOut.writeLong(expectedSize)

        var copied = 0L
        source.inputStream().use { input ->
            while (copied < expectedSize) {
                val maxRead = minOf(copyBuf.size.toLong(), expectedSize - copied).toInt()
                val read = input.read(copyBuf, 0, maxRead)
                if (read < 0) break
                dataOut.write(copyBuf, 0, read)
                copied += read
                onBytesCopied(read)
            }
        }
        check(copied == expectedSize) {
            "Размер файла изменился при копировании: $cleanPath ($copied != $expectedSize)"
        }
    }

    fun finish(): List<BackupChunkInfo> {
        dataOut.writeByte(ENTRY_EOF.toInt())
        dataOut.flush()
        dataOut.close()
        return chunks.toList()
    }

    private inner class ChunkedOutputStream : OutputStream() {
        private var currentStream: OutputStream? = null
        private var currentDigest: MessageDigest? = null
        private var currentName: String = ""
        private var currentBytes: Long = 0L
        private var chunkIndex: Int = 0

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var cursor = off
            var remaining = len
            while (remaining > 0) {
                if (currentStream == null || currentBytes >= maxChunkBytes) {
                    closeCurrentChunk()
                    val desired = String.format(Locale.US, "payload_%03d.mbb", chunkIndex++)
                    val created = targetTree.createFile(desired, CHUNK_MIME_TYPE)
                    currentName = created.actualName
                    currentStream = created.openOutput()
                    currentDigest = MessageDigest.getInstance("SHA-256")
                    currentBytes = 0L
                }
                val room = (maxChunkBytes - currentBytes).coerceAtMost(remaining.toLong()).toInt()
                currentStream!!.write(b, cursor, room)
                currentDigest?.update(b, cursor, room)
                currentBytes += room
                cursor += room
                remaining -= room
            }
        }

        override fun close() {
            closeCurrentChunk()
        }

        private fun closeCurrentChunk() {
            val stream = currentStream ?: return
            currentStream = null
            val shaHex = currentDigest?.digest()?.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and BYTE_MASK) }.orEmpty()
            currentDigest = null
            stream.flush()
            stream.close()
            if (currentBytes > 0L) {
                chunks += BackupChunkInfo(name = currentName, sizeBytes = currentBytes, sha256 = shaHex)
            }
        }
    }
}

/** Reads entries sequentially from concatenated payload chunks without loading them into memory. */
class BackupChunkReader(
    private val sourceTree: BackupTree,
    private val chunks: List<BackupChunkInfo>,
    private val passphrase: String? = null,
) {
    fun readAll(onEntry: (rootKind: Byte, relativePath: String, sizeBytes: Long, data: InputStream) -> Unit) {
        require(chunks.isNotEmpty()) { "В резервной копии отсутствуют файлы данных." }
        DataInputStream(openPayloadStream()).use { dataIn ->
            val magic = ByteArray(ARCHIVE_MAGIC.size)
            dataIn.readFully(magic)
            require(magic.contentEquals(ARCHIVE_MAGIC)) { "Неверный формат архива резервной копии." }
            val version = dataIn.readByte()
            require(version == ARCHIVE_VERSION) { "Неподдерживаемая версия архива: $version." }

            while (true) {
                val recordType = dataIn.readByte()
                if (recordType == ENTRY_EOF) break
                require(recordType == ENTRY_FILE) { "Повреждённая запись в архиве: $recordType" }
                val rootKind = dataIn.readByte()
                val pathLen = dataIn.readInt()
                require(pathLen in 1..MAX_PATH_BYTES) { "Некорректная длина пути: $pathLen" }
                val pathBytes = ByteArray(pathLen).also(dataIn::readFully)
                val cleanPath = BackupPathRewriter.sanitizeRelativePath(pathBytes.decodeToString())
                val sizeBytes = dataIn.readLong()
                require(sizeBytes >= 0L) { "Отрицательный размер файла: $cleanPath" }
                val entryStream = BoundedEntryStream(dataIn, sizeBytes)
                onEntry(rootKind, cleanPath, sizeBytes, entryStream)
                entryStream.drainRemaining()
            }
        }
    }

    private fun openPayloadStream(): InputStream {
        val raw = BufferedInputStream(ChunkedInputStream(), IO_BUFFER_BYTES)
        raw.mark(ENCRYPTED_STREAM_MAGIC.size)
        val probe = ByteArray(ENCRYPTED_STREAM_MAGIC.size)
        val n = raw.read(probe)
        raw.reset()
        return if (n == ENCRYPTED_STREAM_MAGIC.size && probe.contentEquals(ENCRYPTED_STREAM_MAGIC)) {
            val pass = passphrase?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("Введите пароль для расшифровки резервной копии.")
            BufferedInputStream(EncryptedBackupInputStream(raw, pass), IO_BUFFER_BYTES)
        } else {
            raw
        }
    }

    private inner class ChunkedInputStream : InputStream() {
        private var index = 0
        private var current: InputStream? = null
        private var currentChunk: BackupChunkInfo? = null
        private var currentDigest: MessageDigest? = null

        override fun read(): Int {
            val single = ByteArray(1)
            val count = read(single, 0, 1)
            return if (count == 1) single[0].toInt() and BYTE_MASK else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var result = if (len == 0) 0 else -1
            while (len > 0 && result < 0) {
                val stream = current ?: openNext() ?: break
                val read = stream.read(b, off, len)
                if (read >= 0) {
                    currentDigest?.update(b, off, read)
                    result = read
                } else {
                    stream.close()
                    current = null
                    verifyCompletedChunk()
                }
            }
            return result
        }

        override fun close() {
            current?.close()
            current = null
            currentChunk = null
            currentDigest = null
        }

        private fun openNext(): InputStream? {
            if (index >= chunks.size) return null
            val info = chunks[index++]
            val resolved = sourceTree.findFileByExactOrPrefix(info.name) ?: info.name
            currentChunk = info
            currentDigest = if (info.sha256.isNotBlank()) MessageDigest.getInstance("SHA-256") else null
            return sourceTree.openInputStream(resolved).also { current = it }
        }

        private fun verifyCompletedChunk() {
            val expected = currentChunk?.sha256.orEmpty()
            val name = currentChunk?.name.orEmpty()
            val digest = currentDigest
            currentChunk = null
            currentDigest = null
            if (expected.isNotBlank() && digest != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and BYTE_MASK) }
                check(actual.equals(expected, ignoreCase = true)) {
                    "Повреждён или изменён файл резервной копии: $name"
                }
            }
        }
    }

    private class BoundedEntryStream(
        private val delegate: DataInputStream,
        private val totalSize: Long,
    ) : InputStream() {
        private var readSoFar = 0L

        override fun read(): Int {
            if (readSoFar >= totalSize) return -1
            val value = delegate.read()
            if (value < 0) throw EOFException("Неожиданный конец архива резервной копии")
            readSoFar++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var result = -1
            if (readSoFar < totalSize) {
                val maxRead = minOf(len.toLong(), totalSize - readSoFar).toInt()
                val count = delegate.read(b, off, maxRead)
                if (count < 0) throw EOFException("Неожиданный конец архива резервной копии")
                readSoFar += count
                result = count
            }
            return result
        }

        fun drainRemaining() {
            val skipBuf = ByteArray(SKIP_BUFFER_BYTES)
            while (readSoFar < totalSize) {
                read(skipBuf, 0, skipBuf.size)
            }
        }
    }

    private companion object {
        const val MAX_PATH_BYTES = 4096
        const val SKIP_BUFFER_BYTES = 8192
    }
}

private fun deriveFrameNonce(baseNonce: ByteArray, frameIndex: Long): ByteArray {
    val nonce = baseNonce.copyOf()
    val indexBuf = ByteBuffer.allocate(Long.SIZE_BYTES).putLong(frameIndex).array()
    for (i in 0 until Long.SIZE_BYTES) {
        nonce[NONCE_LONG_OFFSET + i] = (nonce[NONCE_LONG_OFFSET + i].toInt() xor indexBuf[i].toInt()).toByte()
    }
    return nonce
}

private fun frameAad(frameIndex: Long, isFinal: Boolean): ByteArray =
    ByteBuffer.allocate(AAD_BYTES).putLong(frameIndex).put(if (isFinal) 1.toByte() else 0.toByte()).array()

private class EncryptedBackupOutputStream(
    private val delegate: OutputStream,
    passphrase: String,
) : OutputStream() {
    private val key: SecretKeySpec
    private val baseNonce = ByteArray(BackupVaultCrypto.IV_BYTES)
    private val buffer = ByteArray(FRAME_PLAINTEXT_BYTES)
    private var pos = 0
    private var frameIndex = 0L
    private var closed = false

    init {
        require(passphrase.length >= BackupVaultCrypto.PASSPHRASE_MIN_CHARS) {
            "Пароль резервной копии должен содержать не менее ${BackupVaultCrypto.PASSPHRASE_MIN_CHARS} символов."
        }
        val rng = SecureRandom()
        val salt = ByteArray(BackupVaultCrypto.SALT_BYTES).also(rng::nextBytes)
        rng.nextBytes(baseNonce)
        key = BackupVaultCrypto.deriveAesKey(passphrase, salt, BackupVaultCrypto.PBKDF2_ITERATIONS)
        DataOutputStream(delegate).apply {
            write(ENCRYPTED_STREAM_MAGIC)
            writeByte(STREAM_CRYPTO_VERSION.toInt())
            writeInt(BackupVaultCrypto.PBKDF2_ITERATIONS)
            write(salt)
            write(baseNonce)
            flush()
        }
    }

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var cursor = off
        var remaining = len
        while (remaining > 0) {
            if (pos == buffer.size) flushFrame(isFinal = false)
            val copy = minOf(remaining, buffer.size - pos)
            System.arraycopy(b, cursor, buffer, pos, copy)
            pos += copy
            cursor += copy
            remaining -= copy
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        flushFrame(isFinal = true)
        delegate.close()
    }

    private fun flushFrame(isFinal: Boolean) {
        val cipher = Cipher.getInstance(BackupVaultCrypto.CIPHER_ALGORITHM)
        val nonce = deriveFrameNonce(baseNonce, frameIndex)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(BackupVaultCrypto.TAG_BITS, nonce))
        cipher.updateAAD(frameAad(frameIndex, isFinal))
        val encrypted = cipher.doFinal(buffer, 0, pos)
        pos = 0
        frameIndex++
        DataOutputStream(delegate).apply {
            writeInt(encrypted.size)
            writeByte(if (isFinal) 1 else 0)
            write(encrypted)
            flush()
        }
    }
}

private class EncryptedBackupInputStream(
    delegate: InputStream,
    passphrase: String,
) : InputStream() {
    private val dataIn = DataInputStream(delegate)
    private val key: SecretKeySpec
    private val baseNonce = ByteArray(BackupVaultCrypto.IV_BYTES)
    private var frameIndex = 0L
    private var plain = ByteArray(0)
    private var plainPos = 0
    private var finished = false

    init {
        val magic = ByteArray(ENCRYPTED_STREAM_MAGIC.size).also(dataIn::readFully)
        require(magic.contentEquals(ENCRYPTED_STREAM_MAGIC)) { "Неверный заголовок шифрования резервной копии." }
        val version = dataIn.readByte()
        require(version == STREAM_CRYPTO_VERSION) { "Неподдерживаемая версия шифрования архива: $version." }
        val iterations = dataIn.readInt()
        require(iterations in BackupVaultCrypto.MIN_ITERATIONS..BackupVaultCrypto.MAX_ITERATIONS) {
            "Некорректные параметры KDF в резервной копии."
        }
        val salt = ByteArray(BackupVaultCrypto.SALT_BYTES).also(dataIn::readFully)
        dataIn.readFully(baseNonce)
        key = BackupVaultCrypto.deriveAesKey(passphrase, salt, iterations)
    }

    override fun read(): Int {
        val single = ByteArray(1)
        val n = read(single, 0, 1)
        return if (n == 1) single[0].toInt() and BYTE_MASK else -1
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (plainPos >= plain.size) {
            if (finished) return -1
            readNextFrame()
        }
        val copy = minOf(len, plain.size - plainPos)
        System.arraycopy(plain, plainPos, b, off, copy)
        plainPos += copy
        return copy
    }

    override fun close() {
        dataIn.close()
    }

    private fun readNextFrame() {
        val ctLen = dataIn.readInt()
        require(ctLen in 1..MAX_FRAME_CIPHERTEXT_BYTES) { "Некорректный размер блока архива: $ctLen" }
        val isFinal = dataIn.readByte() == 1.toByte()
        val ciphertext = ByteArray(ctLen).also(dataIn::readFully)
        val cipher = Cipher.getInstance(BackupVaultCrypto.CIPHER_ALGORITHM)
        val nonce = deriveFrameNonce(baseNonce, frameIndex)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(BackupVaultCrypto.TAG_BITS, nonce))
        cipher.updateAAD(frameAad(frameIndex, isFinal))
        plain = cipher.doFinal(ciphertext)
        plainPos = 0
        frameIndex++
        if (isFinal) finished = true
    }
}
