package app.mbrowser.ui.screens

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
}
