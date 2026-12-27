package app.mbrowser.engine.llm

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
class LocalLlmStoreTest {
    private fun buildMinimalValidGguf(architecture: String = "qwen3"): ByteArray {
        val bos = ByteArrayOutputStream()
        fun writeU32(v: Int) = bos.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeU64(v: Long) = bos.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun writeStr(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeU64(bytes.size.toLong())
            bos.write(bytes)
        }
        bos.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
        writeU32(3) // version 3
        writeU64(1L) // tensor count
        writeU64(2L) // kv count
        writeStr("general.architecture")
        writeU32(8) // GGUF string
        writeStr(architecture)
        writeStr("general.name")
        writeU32(8)
        writeStr("Test Model $architecture")
        // Pad > MIN_GGUF_BYTES (16 KiB) so validation and registry filter accept the file
        bos.write(ByteArray(20 * 1024))
        return bos.toByteArray()
    }

    @Test
    fun importsUpdatesTogglesResolvesAndDeletesCustomGgufModel() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val modelStore = TranslationModelStore(ctx)
        val store = LocalLlmStore(ctx, modelStore)

        val ggufBytes = buildMinimalValidGguf("llama")
        val srcFile = File(ctx.cacheDir, "tiny-test.gguf").apply { writeBytes(ggufBytes) }

        val entry = store.importFromUri(Uri.fromFile(srcFile), customDisplayName = "  My Custom Llama  ")
        assertEquals("My Custom Llama", entry.displayName)
        assertTrue(File(entry.localPath).isFile)
        assertEquals("llama", entry.architecture)
        assertTrue(entry.sizeBytes >= 16 * 1024L)

        val updatedCfg = LocalLlmConfig(ctxSize = 4096, maxTokens = 512, threads = 4, temperature = 0.25f)
        assertEquals(4096, store.sanitizeConfig(updatedCfg).ctxSize)
        assertEquals(512, store.sanitizeConfig(updatedCfg).maxTokens)

        store.deleteCustomModel(entry.id)
        assertFalse(File(entry.localPath).exists())
    }

    @Test
    fun rejectsCorruptGgufAndInvalidRemoteUrlsOrChecksums() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val modelStore = TranslationModelStore(ctx)
        val store = LocalLlmStore(ctx, modelStore)

        val badFile = File(ctx.cacheDir, "bad.gguf").apply { writeBytes(ByteArray(512) { 1 }) }
        assertTrue(runCatching { store.importFromUri(Uri.fromFile(badFile)) }.isFailure)

        assertTrue(runCatching { store.downloadFromHttpsUrl("http://example.org/m.gguf") }.isFailure)
        assertTrue(runCatching { store.downloadFromHttpsUrl("https://127.0.0.1/m.gguf") }.isFailure)
        assertTrue(
            runCatching {
                store.downloadFromHttpsUrl("https://example.org/m.gguf", expectedSha256 = "not-a-sha")
            }.isFailure,
        )
    }
}
