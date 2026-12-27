package app.mbrowser.ui

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.isAndroidPermissionResultGranted
import app.mbrowser.isSensitiveScreenState
import app.mbrowser.isUntrustedIncomingUri
import app.mbrowser.ui.screens.compareSpreadsheetCells
import app.mbrowser.ui.screens.computeCenteredCropRectForAspect
import app.mbrowser.ui.screens.dragCropRectWithAspect
import app.mbrowser.ui.screens.formatJsonPreservingTokens
import app.mbrowser.ui.screens.maskApiKeyForDisplay
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave8RegressionTest {

    @Test
    fun spreadsheetComparatorIsTotalOrderOnMixedCycleAndLargeInput() {
        val sample = listOf("2", "10", "1a", "1A", "NaN", "Infinity", "-Infinity", "", "0", "-5.5", "3.14", "alpha")
        for (a in sample) {
            assertEquals("Reflexive failed for $a", 0, compareSpreadsheetCells(a, a))
            for (b in sample) {
                val ab = compareSpreadsheetCells(a, b).coerceIn(-1, 1)
                val ba = compareSpreadsheetCells(b, a).coerceIn(-1, 1)
                assertEquals("Antisymmetry failed for ($a, $b)", -ba, ab)
                for (c in sample) {
                    val bc = compareSpreadsheetCells(b, c).coerceIn(-1, 1)
                    val ac = compareSpreadsheetCells(a, c).coerceIn(-1, 1)
                    if (ab > 0 && bc > 0) {
                        assertTrue("Transitivity failed: $a > $b > $c", ac > 0)
                    }
                    if (ab == 0 && bc == 0) {
                        assertEquals("Equality transitivity failed: $a == $b == $c", 0, ac)
                    }
                }
            }
        }
        val manyRows = (0 until 120).map { i -> listOf(sample[i % sample.size]) }
        val sorted = manyRows.sortedWith { x, y -> compareSpreadsheetCells(x[0], y[0]) }
        assertEquals(120, sorted.size)
        assertTrue(sorted.first()[0] == "-5.5")
    }

    @Test
    fun androidPermissionResultRejectsEmptyAndPartialGrants() {
        assertFalse(isAndroidPermissionResultGranted(emptyMap()))
        assertFalse(isAndroidPermissionResultGranted(mapOf("a" to true, "b" to false)))
        assertFalse(isAndroidPermissionResultGranted(mapOf("a" to false)))
        assertTrue(isAndroidPermissionResultGranted(mapOf("a" to true, "b" to true)))
    }

    @Test
    fun unformattedPercentStringsContainNoLiteralDoublePercentInEnAndRu() {
        val ids = listOf(
            R.string.mem_high_heap_sub,
            R.string.storage_quality_pct,
            R.string.storage_quality_hint,
            R.string.pt_done_100,
        )
        val baseCtx = RuntimeEnvironment.getApplication()
        for (lang in listOf("en", "ru")) {
            val cfg = baseCtx.resources.configuration.apply { setLocale(Locale.forLanguageTag(lang)) }
            val res = baseCtx.createConfigurationContext(cfg).resources
            for (id in ids) {
                val text = res.getString(id)
                assertFalse("Literal %% found in lang=$lang id=$id: $text", text.contains("%%"))
                assertTrue(
                    "Expected % or percent in lang=$lang id=$id: $text",
                    text.contains("%") || text.contains("percent"),
                )
            }
        }
    }

    @Test
    fun incomingUriRejectsEncodedAndRawTraversal() {
        val pkg = "app.mbrowser"
        val badUris = listOf(
            "content://app.mbrowser.fileprovider/shared/..%2F..%2Ffiles%2Fsecret.txt",
            "content://app.mbrowser.fileprovider/shared/..%5Csecret.txt",
            "content://app.mbrowser.fileprovider/shared/%2e%2e/secret.txt",
            "content://app.mbrowser.fileprovider/shared/a..b.pdf",
            "content://app.mbrowser.fileprovider/shared//doc.pdf",
            "content://app.mbrowser.fileprovider/private/doc.pdf",
            "file:///data/data/app.mbrowser/files/secret.txt",
        )
        for (raw in badUris) {
            assertTrue("Expected untrusted URI: $raw", isUntrustedIncomingUri(Uri.parse(raw), pkg))
        }
        assertFalse(isUntrustedIncomingUri(Uri.parse("content://app.mbrowser.fileprovider/shared/doc.pdf"), pkg))
        assertFalse(isUntrustedIncomingUri(Uri.parse("content://com.example.docs/file.pdf"), pkg))
    }

    @Test
    fun sensitiveScreensIncludeAiHubStatsDetailAndDeveloperLogs() {
        assertTrue(isSensitiveScreenState(MBrowserUiState(activeScreen = MBrowserScreen.AI_HUB)))
        assertTrue(isSensitiveScreenState(MBrowserUiState(activeScreen = MBrowserScreen.AI_STATS)))
        assertTrue(isSensitiveScreenState(MBrowserUiState(activeScreen = MBrowserScreen.AI_REQUEST_DETAIL)))
        assertTrue(isSensitiveScreenState(MBrowserUiState(activeScreen = MBrowserScreen.DEVELOPER_LOGS)))
        assertFalse(isSensitiveScreenState(MBrowserUiState(activeScreen = MBrowserScreen.BROWSER)))
    }

    @Test
    fun apiKeyMaskHidesShortKeysCompletely() {
        assertEquals("", maskApiKeyForDisplay(""))
        assertEquals("••••••••", maskApiKeyForDisplay("abcd"))
        assertEquals("••••••••", maskApiKeyForDisplay("12345678"))
        assertEquals("•••• 6789", maskApiKeyForDisplay("123456789"))
    }

    @Test
    fun jsonFormatterPreservesDuplicateKeysLargeIntsSlashesAndPrimitives() {
        val raw = """{"a":1,"a":2,"big":90071992547409931234,"url":"https://example.com/a/b"}"""
        val compact = formatJsonPreservingTokens(raw, pretty = false)
        assertEquals(raw, compact)
        val pretty = formatJsonPreservingTokens(raw, pretty = true)
        assertNotNull(pretty)
        assertTrue(pretty!!.contains(""""a": 1"""))
        assertTrue(pretty.contains(""""a": 2"""))
        assertTrue(pretty.contains("90071992547409931234"))
        assertTrue(pretty.contains("https://example.com/a/b"))
        assertEquals("true", formatJsonPreservingTokens(" true ", pretty = false))
        assertEquals("42", formatJsonPreservingTokens("42", pretty = true))
        assertEquals(null, formatJsonPreservingTokens("{bad", pretty = true))
    }

    @Test
    fun cropAspectHelpersRespectBitmapAspectRatio() {
        val centered = computeCenteredCropRectForAspect(targetAspectRatio = 1f, bitmapAspectRatio = 2f, fallback = NormalizedRect(0f, 0f, 1f, 1f))
        assertEquals(0.5f, centered.width, 0.01f)
        assertEquals(1.0f, centered.height, 0.01f)
        val dragged = dragCropRectWithAspect(
            current = centered,
            handle = 3,
            dx = -0.1f,
            dy = -0.3f,
            targetAspectRatio = 1f,
            bitmapAspectRatio = 2f,
        )
        val actualVisualRatio = (dragged.width * 2f) / dragged.height
        assertTrue("Expected ~1.0 visual ratio, got $actualVisualRatio", abs(actualVisualRatio - 1f) < 0.02f)
    }
}
