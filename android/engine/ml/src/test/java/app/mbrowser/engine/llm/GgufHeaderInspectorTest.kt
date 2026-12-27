package app.mbrowser.engine.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufHeaderInspectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
    }

    private fun writeLeLong(out: ByteArrayOutputStream, value: Long) {
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
    }

    private fun writeGgufString(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeLeLong(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun buildSyntheticGguf(
        magic: Int = 0x46554747,
        version: Int = 3,
        tensorCount: Long = 128L,
        kvEntries: List<(ByteArrayOutputStream) -> Unit> = emptyList(),
        padToBytes: Int = 64,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        writeLeInt(out, magic)
        writeLeInt(out, version)
        writeLeLong(out, tensorCount)
        writeLeLong(out, kvEntries.size.toLong())
        kvEntries.forEach { it(out) }
        while (out.size() < padToBytes) out.write(0)
        return out.toByteArray()
    }

    private fun kvString(key: String, value: String): (ByteArrayOutputStream) -> Unit = { out ->
        writeGgufString(out, key)
        writeLeInt(out, 8) // TYPE_STRING
        writeGgufString(out, value)
    }

    private fun kvUInt32(key: String, value: Int): (ByteArrayOutputStream) -> Unit = { out ->
        writeGgufString(out, key)
        writeLeInt(out, 4) // TYPE_UINT32
        writeLeInt(out, value)
    }

    private fun kvStringArray(key: String, items: List<String>): (ByteArrayOutputStream) -> Unit = { out ->
        writeGgufString(out, key)
        writeLeInt(out, 9) // TYPE_ARRAY
        writeLeInt(out, 8) // elem TYPE_STRING
        writeLeLong(out, items.size.toLong())
        items.forEach { writeGgufString(out, it) }
    }

    @Test
    fun inspectsValidGgufV2AndV3MetadataAndQuantization() {
        val v3Bytes = buildSyntheticGguf(
            version = 3,
            tensorCount = 311L,
            kvEntries = listOf(
                kvString("general.architecture", "qwen2"),
                kvString("general.name", "Qwen2.5-1.5B-Instruct"),
                kvUInt32("general.file_type", 15), // Q4_K_M
                kvString("tokenizer.chat_template", "{% for m in messages %}{{ m.content }}{% endfor %}"),
                kvUInt32("qwen2.context_length", 32768),
                kvStringArray("tokenizer.ggml.tokens", listOf("<bos>", "<eos>", "hello")),
            ),
        )
        val fileV3 = tempFolder.newFile("qwen.gguf").apply { writeBytes(v3Bytes) }
        val resV3 = GgufHeaderInspector.inspect(fileV3).getOrThrow()
        assertEquals(3, resV3.formatVersion)
        assertEquals(311L, resV3.tensorCount)
        assertEquals("qwen2", resV3.architecture)
        assertEquals("Qwen2.5-1.5B-Instruct", resV3.name)
        assertEquals(32768, resV3.contextLength)
        assertTrue(resV3.hasChatTemplate)
        assertEquals("Q4_K_M", resV3.quantizationHint)

        val v2Bytes = buildSyntheticGguf(
            version = 2,
            tensorCount = 42L,
            kvEntries = listOf(
                kvString("general.architecture", "llama"),
                kvString("general.name", "TinyLlama"),
            ),
        )
        val resV2 = GgufHeaderInspector.inspectStream(v2Bytes.inputStream())
        assertEquals(2, resV2.formatVersion)
        assertEquals("llama", resV2.architecture)
        assertEquals(4096, resV2.contextLength)
        assertFalse(resV2.hasChatTemplate)
    }

    @Test
    fun rejectsInvalidMagicVersionLimitsTruncatedAndEmptyFiles() {
        val emptyFile = tempFolder.newFile("tiny.gguf").apply { writeBytes(ByteArray(12)) }
        assertTrue(GgufHeaderInspector.inspect(emptyFile).isFailure)
        assertTrue(GgufHeaderInspector.inspect(tempFolder.newFolder("not-a-file")).isFailure)

        val badMagic = buildSyntheticGguf(magic = 0x12345678)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(badMagic.inputStream()) }.isFailure)

        val badV1 = buildSyntheticGguf(version = 1)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(badV1.inputStream()) }.isFailure)

        val badV4 = buildSyntheticGguf(version = 4)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(badV4.inputStream()) }.isFailure)

        val excessTensors = buildSyntheticGguf(tensorCount = 1_000_000L)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(excessTensors.inputStream()) }.isFailure)

        val truncated = buildSyntheticGguf().copyOfRange(0, 6)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(truncated.inputStream()) }.exceptionOrNull() is EOFException)
    }

    @Test
    fun acceptsLargeModernTokenizerArraysWithFastScalarSkip() {
        val count = 100_000
        val out = ByteArrayOutputStream()
        writeGgufString(out, "tokenizer.ggml.scores")
        writeLeInt(out, 9) // TYPE_ARRAY
        writeLeInt(out, 6) // TYPE_FLOAT32
        writeLeLong(out, count.toLong())
        out.write(ByteArray(count * 4))
        val bytes = buildSyntheticGguf(
            version = 3,
            tensorCount = 200L,
            kvEntries = listOf(
                kvString("general.architecture", "qwen3"),
                { dst -> dst.write(out.toByteArray()) },
                kvUInt32("qwen3.context_length", 40960),
            ),
        )
        val res = GgufHeaderInspector.inspectStream(bytes.inputStream())
        assertEquals("qwen3", res.architecture)
        assertEquals(40960, res.contextLength)
    }

    @Test
    fun rejectsZeroTensorsSupportsCancellationIgnoresClipCtxAndAllows512KibTemplate() {
        val zeroTensors = buildSyntheticGguf(tensorCount = 0L)
        assertTrue(runCatching { GgufHeaderInspector.inspectStream(zeroTensors.inputStream()) }.isFailure)

        val largeTemplate = "x".repeat(200 * 1024)
        val withClipAndTemplate = buildSyntheticGguf(
            version = 3,
            tensorCount = 12L,
            kvEntries = listOf(
                kvString("general.architecture", "qwen2"),
                kvUInt32("qwen2.context_length", 8192),
                kvUInt32("clip.vision.context_length", 576),
                kvString("tokenizer.chat_template", largeTemplate),
            ),
        )
        val parsed = GgufHeaderInspector.inspectStream(withClipAndTemplate.inputStream())
        assertEquals(8192, parsed.contextLength)
        assertTrue(parsed.hasChatTemplate)

        var checks = 0
        val cancelled = runCatching {
            GgufHeaderInspector.inspectStream(withClipAndTemplate.inputStream()) {
                checks++
                checks >= 2
            }
        }.exceptionOrNull()
        assertTrue(cancelled is java.util.concurrent.CancellationException)
    }
}
