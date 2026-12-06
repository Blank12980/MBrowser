package app.mbrowser.engine

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

private val ARCHIVE_MAGIC = byteArrayOf('M'.code.toByte(), 'B'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
private const val ARCHIVE_VERSION: Byte = 1
private const val ENTRY_FILE: Byte = 1
private const val ENTRY_EOF: Byte = 0
private const val IO_BUFFER_BYTES = 262_144
private const val BYTE_MASK = 0xFF
private const val CHUNK_MIME_TYPE = "application/octet-stream"
private const val DEFAULT_CHUNK_BYTES = 1_073_741_824L

/** Streams arbitrary files across size-bounded chunks inside a [BackupTree]. */
class BackupChunkWriter(
    private val targetTree: BackupTree,
    private val maxChunkBytes: Long = DEFAULT_CHUNK_BYTES,
) {
    private val chunks = mutableListOf<BackupChunkInfo>()
    private val chunkStream = ChunkedOutputStream()
    private val dataOut = DataOutputStream(BufferedOutputStream(chunkStream, IO_BUFFER_BYTES))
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
                    currentBytes = 0L
                }
                val room = (maxChunkBytes - currentBytes).coerceAtMost(remaining.toLong()).toInt()
                currentStream!!.write(b, cursor, room)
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
            stream.flush()
            stream.close()
            if (currentBytes > 0L) {
                chunks += BackupChunkInfo(name = currentName, sizeBytes = currentBytes)
            }
        }
    }
}

/** Reads entries sequentially from concatenated payload chunks without loading them into memory. */
class BackupChunkReader(
    private val sourceTree: BackupTree,
    private val chunks: List<BackupChunkInfo>,
) {
    fun readAll(onEntry: (rootKind: Byte, relativePath: String, sizeBytes: Long, data: InputStream) -> Unit) {
        require(chunks.isNotEmpty()) { "В резервной копии отсутствуют файлы данных." }
        DataInputStream(BufferedInputStream(ChunkedInputStream(), IO_BUFFER_BYTES)).use { dataIn ->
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

    private inner class ChunkedInputStream : InputStream() {
        private var index = 0
        private var current: InputStream? = null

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
                    result = read
                } else {
                    stream.close()
                    current = null
                }
            }
            return result
        }

        override fun close() {
            current?.close()
            current = null
        }

        private fun openNext(): InputStream? {
            if (index >= chunks.size) return null
            val name = chunks[index++].name
            val resolved = sourceTree.findFileByExactOrPrefix(name) ?: name
            return sourceTree.openInputStream(resolved).also { current = it }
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
