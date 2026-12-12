package app.mbrowser.engine.translation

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
                check(++count <= MAX_ENTRIES) { "Слишком много файлов в архиве" }
                val entry = checkNotNull(tar.nextEntry) { "В архиве нет нужных файлов модели" }
                val file = remaining.remove(entry.name.removePrefix("./")) ?: continue
                check(entry.isFile && !entry.isSparse && !entry.isLink && !entry.isSymbolicLink && entry.size == file.bytes) {
                    "Неверная запись в архиве модели"
                }
                extract(file, tar)
            }
        }
    }
}
