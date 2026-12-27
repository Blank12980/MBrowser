package app.mbrowser.engine

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val TEMP_PREFIX_MAX_LEN = 32
private const val TEMP_PREFIX_MIN_LEN = 3

/**
 * Writes content to a unique sibling temp file, calls `fsync`, and atomically replaces [target]
 * without deleting [target] beforehand. Cleans up the temp file on any failure.
 */
internal fun writeFileAtomically(target: File, writeContent: (FileOutputStream) -> Unit) {
    val parent = target.parentFile ?: File(".")
    if (!parent.exists()) parent.mkdirs()
    val safeName = target.name.take(TEMP_PREFIX_MAX_LEN).ifBlank { "tmp" }.padEnd(TEMP_PREFIX_MIN_LEN, '_')
    val tmp = File.createTempFile("mb_${safeName}_", ".tmp", parent)
    try {
        FileOutputStream(tmp).use { fos ->
            writeContent(fos)
            fos.flush()
            fos.fd.sync()
        }
        if (!moveFileAtomically(tmp, target)) {
            throw IOException("Failed to atomically replace ${target.name}")
        }
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}

internal fun writeBytesAtomically(target: File, bytes: ByteArray) {
    writeFileAtomically(target) { fos -> fos.write(bytes) }
}

internal fun writeTextAtomically(target: File, text: String, charset: Charset = Charsets.UTF_8) {
    writeBytesAtomically(target, text.toByteArray(charset))
}

internal fun moveFileAtomically(tmp: File, target: File): Boolean {
    if (tmp.renameTo(target)) return true
    return try {
        Files.move(
            tmp.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        true
    } catch (_: AtomicMoveNotSupportedException) {
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: IOException) {
            false
        }
    } catch (_: IOException) {
        false
    }
}
