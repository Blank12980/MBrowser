package app.mbrowser.ui.screens

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalDocumentFileActionsSecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeShareFileNameStripsTraversalAndSafSeparators() {
        assertEquals("pwned.txt", sanitizeShareFileName("../../files/pwned.txt", "doc.txt"))
        assertEquals("IMG_001.jpg", sanitizeShareFileName("primary:DCIM/Camera/IMG_001.jpg", "photo.jpg"))
        assertEquals("doc.txt", sanitizeShareFileName("..", "doc.txt"))
        assertEquals("doc.txt", sanitizeShareFileName(".", "doc.txt"))
        assertEquals("doc.txt", sanitizeShareFileName("", "doc.txt"))
        assertFalse(sanitizeShareFileName("a\\b\\c.pdf", "doc.pdf").contains('\\'))
    }

    @Test
    fun safeChildFileStaysInsideTargetDirectory() {
        val dir = tempFolder.newFolder("shared")
        val resolved = safeChildFile(dir, "../../files/escape.txt", "doc.txt")
        assertEquals(dir.canonicalFile, resolved.parentFile)
        assertTrue(resolved.name == "escape.txt")
    }

    @Test
    fun overwriteLocalDocumentFileReplacesAtomicallyWithoutTempLeftovers() = runTest {
        val dir = tempFolder.newFolder("docs")
        val target = File(dir, "note.txt").apply { writeText("old-content") }
        val res = overwriteLocalDocumentFile(target, "new-content".encodeToByteArray())
        assertTrue(res.isSuccess)
        assertEquals("new-content", target.readText())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun overwriteLocalDocumentFilePreservesOriginalWhenTargetIsDirectory() = runTest {
        val dir = tempFolder.newFolder("docs_fail")
        val targetDir = File(dir, "locked_dir").apply {
            mkdirs()
            File(this, "inner.txt").writeText("keep")
        }
        val res = overwriteLocalDocumentFile(targetDir, "bytes".encodeToByteArray())
        assertTrue(res.isFailure)
        assertTrue(targetDir.isDirectory)
        assertEquals("keep", File(targetDir, "inner.txt").readText())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }
}
