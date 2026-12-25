package app.mbrowser.engine.llm

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.LocalLlmSource
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalLlmStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var translationModels: TranslationModelStore
    private lateinit var store: LocalLlmStore
    private lateinit var prevLocale: Locale

    @Before
    fun setUp() {
        prevLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "local_llms").deleteRecursively()
        translationModels = TranslationModelStore(app)
        store = LocalLlmStore(app, translationModels)
    }

    @After
    fun tearDown() {
        File(app.filesDir, "local_llms").deleteRecursively()
        Locale.setDefault(prevLocale)
    }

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

    private fun buildSyntheticGgufFile(
        name: String,
        magic: Int = 0x46554747,
        padToBytes: Int = 18 * 1024,
        arch: String = "qwen2",
        modelName: String = "Qwen2.5-0.5B-Instruct",
        ctxLength: Int = 8192,
    ): File {
        val out = ByteArrayOutputStream()
        writeLeInt(out, magic)
        writeLeInt(out, 3)
        writeLeLong(out, 64L)
        writeLeLong(out, 4L)

        writeGgufString(out, "general.architecture")
        writeLeInt(out, 8)
        writeGgufString(out, arch)

        writeGgufString(out, "general.name")
        writeLeInt(out, 8)
        writeGgufString(out, modelName)

        writeGgufString(out, "tokenizer.chat_template")
        writeLeInt(out, 8)
        writeGgufString(out, "{% for m in messages %}{{ m.content }}{% endfor %}")

        writeGgufString(out, "$arch.context_length")
        writeLeInt(out, 4)
        writeLeInt(out, ctxLength)

        while (out.size() < padToBytes) out.write(0)
        return tempFolder.newFile(name).apply { writeBytes(out.toByteArray()) }
    }

    @Test
    fun curatedLocalLlmCatalogUsesHttpsAndValidSha256() {
        val catalog = translationModels.localLlmPackages()
        assertEquals(7, catalog.size)
        val shaRegex = Regex("^[0-9a-f]{64}$")
        for (pack in catalog) {
            assertTrue("Expected non-empty files for ${pack.id}", pack.files.isNotEmpty())
            for (file in pack.files) {
                assertTrue("Expected https URL for ${pack.id}: ${file.url}", file.url.startsWith("https://"))
                assertTrue("Expected valid sha256 for ${pack.id}", shaRegex.matches(file.sha256.lowercase(Locale.ROOT)))
            }
        }
    }

    @Test
    fun importResolveConfigureToggleAndDeleteCustomGgufModel() = runBlocking {
        val gguf = buildSyntheticGgufFile("my unsafe model.gguf")
        val initialRev = store.revision.value

        val imported = store.importFromUri(
            uri = Uri.fromFile(gguf),
            customDisplayName = "  My Model.gguf  ",
        )

        assertEquals(LocalLlmSource.IMPORTED, imported.source)
        assertEquals("My Model", imported.displayName)
        assertTrue(imported.enabled)
        assertFalse(imported.fileName.contains(" "))
        assertFalse(imported.fileName.contains("/"))
        assertFalse(imported.fileName.contains("\\"))
        assertTrue(
            File(imported.localPath).canonicalPath.startsWith(File(app.filesDir, "local_llms/weights").canonicalPath),
        )
        assertTrue(LocalLlmCapability.AGENT in imported.capabilities)
        assertTrue(LocalLlmCapability.CHAT in imported.capabilities)
        assertTrue(store.revision.value > initialRev)

        val resolvedById = store.resolveInstalledEntry(imported.id)
        val resolvedByRoute = store.resolveInstalledEntry(imported.routingId)
        assertNotNull(resolvedById)
        assertEquals(imported.id, resolvedById?.id)
        assertEquals(imported.id, resolvedByRoute?.id)
        assertEquals(imported.id, store.defaultAgentEntry()?.id)

        store.updateConfig(
            imported.id,
            LocalLlmConfig(
                ctxSize = 999_999,
                threads = 999,
                maxTokens = 999_999,
                temperature = 9.0f,
                topP = 0.01f,
                repeatPenalty = 9.0f,
            ),
        )
        val updated = store.resolveInstalledEntry(imported.id)!!
        assertEquals(32_768, updated.config.ctxSize)
        assertEquals(16, updated.config.threads)
        assertEquals(4096, updated.config.maxTokens)
        assertEquals(2.0f, updated.config.temperature, 0.001f)
        assertEquals(0.05f, updated.config.topP, 0.001f)
        assertEquals(1.5f, updated.config.repeatPenalty, 0.001f)

        store.toggleEnabled(imported.id)
        assertNull(store.resolveInstalledEntry(imported.id))
        assertNull(store.defaultAgentEntry())

        store.toggleEnabled(imported.id)
        assertNotNull(store.resolveInstalledEntry(imported.id))

        store.deleteCustomModel(imported.id)
        assertTrue(store.listInstalledEntries().none { it.id == imported.id })
        assertFalse(File(imported.localPath).exists())
    }

    @Test
    fun rejectsTooSmallOrCorruptGgufImports() = runBlocking {
        val tiny = buildSyntheticGgufFile("tiny.gguf", padToBytes = 4096)
        val tinyResult = runCatching { store.importFromUri(Uri.fromFile(tiny)) }
        assertTrue(tinyResult.isFailure)

        val corrupt = buildSyntheticGgufFile("corrupt.gguf", magic = 0x11223344, padToBytes = 20 * 1024)
        val corruptResult = runCatching { store.importFromUri(Uri.fromFile(corrupt)) }
        assertTrue(corruptResult.isFailure)
        assertTrue(store.listInstalledEntries().isEmpty())
    }

    @Test
    fun downloadFromHttpsUrlRejectsInsecureHostsSchemesAndBadSha() = runBlocking {
        val blockedInputs = listOf(
            "http://example.org/model.gguf" to null,
            "file:///data/local/tmp/model.gguf" to null,
            "https://user:secret@example.org/model.gguf" to null,
            "https://localhost/model.gguf" to null,
            "https://127.0.0.1/model.gguf" to null,
            "https://10.0.2.2/model.gguf" to null,
            "https://internal.service.local/model.gguf" to null,
            "https://metadata.internal/model.gguf" to null,
            "https://[fd00::1]/model.gguf" to null,
            "https://100.64.0.1/model.gguf" to null,
            "https://127.0.0.1.nip.io/model.gguf" to null,
            "https://93.184.216.34/model.gguf" to "not-a-valid-sha256",
        )
        for ((url, badSha) in blockedInputs) {
            val res = runCatching {
                store.downloadFromHttpsUrl(rawUrl = url, expectedSha256 = badSha)
            }
            assertTrue("Expected failure for $url (sha=$badSha)", res.isFailure)
            if (badSha != null) {
                assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("SHA-256"))
            }
        }
    }
}
