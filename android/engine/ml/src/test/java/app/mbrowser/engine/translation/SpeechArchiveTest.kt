package app.mbrowser.engine.translation

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SpeechArchiveTest {
    private val pack = TranslationModelPackage(
        id = "voice", runtime = "speech", revision = "1", licenseId = "", repository = "sample",
        files = listOf(TranslationModelFile("model.onnx", "", 3, "")),
    )

    private fun archive(path: String, data: String): ByteArray {
        val output = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(output)).use { tar ->
            for (name in listOf("sample/test_wavs/demo.wav", path)) {
                tar.putArchiveEntry(TarArchiveEntry(name).also { it.size = data.length.toLong() })
                tar.write(data.toByteArray())
                tar.closeArchiveEntry()
            }
        }
        return output.toByteArray()
    }

    @Test
    fun selectOnlyExpectedModelWithPinnedSize() = runBlocking {
        val result = mutableListOf<String>()
        extractSpeechArchive(archive("sample/model.onnx", "abc").inputStream(), pack) { file, input ->
            result += file.name + "=" + input.readBytes().decodeToString()
        }
        assertEquals(listOf("model.onnx=abc"), result)
        for ((name, content) in listOf("other/model.onnx" to "abc", "sample/model.onnx" to "abcd")) {
            val bad = runCatching {
                extractSpeechArchive(archive(name, content).inputStream(), pack) { _, _ -> result += "unexpected" }
            }
            assertTrue(bad.isFailure)
        }
        assertEquals(1, result.size)
    }
}
