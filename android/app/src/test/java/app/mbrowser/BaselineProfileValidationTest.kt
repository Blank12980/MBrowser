package app.mbrowser

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BaselineProfileValidationTest {

    @Test
    fun baselineAndStartupProfilesContainValidRulesAndCoreClasses() {
        val baseDir = listOf(
            File("src/main"),
            File("app/src/main"),
        ).firstOrNull { it.isDirectory }
        requireNotNull(baseDir) { "Could not locate app/src/main directory" }

        val baselineLines = File(baseDir, "baseline-prof.txt").readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }
        val startupLines = File(baseDir, "startup-prof.txt").readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }

        assertTrue("baseline-prof.txt must define rules", baselineLines.size >= 15)
        assertTrue(
            "Every baseline-prof rule must start with H/S/P/L",
            baselineLines.all { it.first() in setOf('H', 'S', 'P', 'L') },
        )
        assertTrue(baselineLines.any { it.contains("app/mbrowser/MainActivity") })
        assertTrue(baselineLines.any { it.contains("app/mbrowser/engine/E2eeSyncEngine") })

        assertTrue("startup-prof.txt must define startup classes", startupLines.size >= 8)
        assertTrue(startupLines.all { it.startsWith("L") && it.endsWith(";") })
    }
}
