package app.mbrowser.engine.book

import app.mbrowser.engine.book.BookAudioChunkStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookAudioChunkStoreSecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun clearBookCacheCannotTraverseOutsideBaseDir() {
        val filesDir = tempFolder.newFolder("files")
        val sentinel = File(filesDir, "sentinel.txt").apply { writeText("keep") }
        val baseDir = File(filesDir, "book_audio").apply { mkdirs() }
        val store = BookAudioChunkStore(baseDir)

        store.clearBookCache("..")
        store.clearBookCache(".")
        store.clearBookCache("../../files")

        assertTrue("sentinel must not be deleted", sentinel.exists())
        assertTrue("baseDir must remain intact", baseDir.exists())
    }

    @Test
    fun saveAndGetChunkRejectUnsafeExtensionAndManifestTraversal() {
        val filesDir = tempFolder.newFolder("files2")
        val baseDir = File(filesDir, "book_audio").apply { mkdirs() }
        val victim = File(filesDir, "victim.wav").apply { writeText("secret") }
        val store = BookAudioChunkStore(baseDir)
        val plan = TtsChunkPlan(
            sectionIndex = 0,
            chunkIndex = 0,
            startParagraphIndex = 0,
            endParagraphIndex = 0,
            text = "Hello",
            previousContext = "",
            textHash = "abcdef123456",
        )

        val (saved, meta) = store.saveChunk(
            bookId = "../evil",
            profileKey = "..",
            bookTitle = "Book",
            ttsModelName = "tts",
            skillName = "",
            plan = plan,
            audioBytes = byteArrayOf(1, 2, 3),
            fileExtension = "../wav/../../x",
            mimeType = "audio/wav",
            markedText = "Hello",
            emotionSummary = "",
            usedToolCall = false,
        )
        assertTrue(saved.canonicalFile.toPath().startsWith(baseDir.canonicalFile.toPath()))
        assertFalse(meta.fileName.contains(".."))

        val manifestFile = File(saved.parentFile, "manifest.json")
        manifestFile.writeText(manifestFile.readText().replace(meta.fileName, "../../victim.wav"))
        val storeReloaded = BookAudioChunkStore(baseDir)
        assertNull(storeReloaded.getChunkFile("../evil", "..", plan))
        storeReloaded.deleteChunk("../evil", "..", plan)
        assertTrue("victim file outside store must survive", victim.exists())
    }
}
