package app.mbrowser.engine.translation

import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.io.input.BoundedInputStream
import java.io.InputStream

private const val EXTRA_BYTES = 64L * 1024 * 1024
private const val MAX_ENTRIES = 4096

// The publisher also ships samples and dictionaries. Only catalog entries can reach disk.
internal suspend fun extractSpeechArchive(
    source: InputStream,
    pack: TranslationModelPackage,
    extract: suspend (TranslationModelFile, InputStream) -> Unit,
) {
    val remaining = pack.files.associateBy { "${pack.repository}/${it.name}" }.toMutableMap()
    BZip2CompressorInputStream(source).use { decoded ->
        val bounded = BoundedInputStream.builder().setInputStream(decoded).setMaxCount(pack.bytes + EXTRA_BYTES).get()
        TarArchiveInputStream(bounded).use { tar ->
            var count = 0
            while (remaining.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                check(++count <= MAX_ENTRIES) { mlStr(R.string.ml_archive_too_many, "Too many files in archive") }
                val entry = checkNotNull(tar.nextEntry) {
                    mlStr(R.string.ml_archive_missing_files, "Required model files missing from archive")
                }
                val file = remaining.remove(entry.name.removePrefix("./")) ?: continue
                check(entry.isFile && !entry.isSparse && !entry.isLink && !entry.isSymbolicLink && entry.size == file.bytes) {
                    mlStr(R.string.ml_archive_bad_entry, "Invalid entry in model archive")
                }
                extract(file, tar)
            }
        }
    }
}
