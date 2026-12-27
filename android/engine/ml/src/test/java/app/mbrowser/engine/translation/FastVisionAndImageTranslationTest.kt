package app.mbrowser.engine.translation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.mbrowser.engine.ocr.NormalizedRect
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FastVisionAndImageTranslationTest {
    @Test
    fun dedupDomBlocksMapsDuplicatesToRepresentativeId() {
        val blocks = listOf(
            TranslationBlock("b1", "  Hello   world ", "en"),
            TranslationBlock("b2", "Hello world", "en"),
            TranslationBlock("b3", "   ", "en"),
            TranslationBlock("", "Ignored", "en"),
            TranslationBlock("b4", "Unique line", "en"),
        )
        val res = dedupDomBlocks(blocks)
        assertEquals(listOf("b1", "b4"), res.unique.map { it.id })
        assertEquals(listOf("b1", "b2"), res.fanout["b1"])
        assertEquals(listOf("b4"), res.fanout["b4"])
    }

    @Test
    fun gutterSlicesSobelEnergyAndSomAtlasPackerWorkOnBitmaps() {
        val flat = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertEquals(1, computeGutterSlices(flat).size)
        assertFalse(tileHasTextEnergy(flat))

        val tallStrip = Bitmap.createBitmap(200, 1600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val canvas = Canvas(tallStrip)
        val paint = Paint().apply { color = Color.BLACK }
        for (i in 0 until 6) {
            canvas.drawRect(10f, i * 260f + 10f, 190f, i * 260f + 220f, paint)
        }
        val slices = computeGutterSlices(tallStrip, aspectThreshold = 2.0f, minHeight = 1000, tileRatio = 2.0f)
        assertTrue(slices.size >= 2)
        assertEquals(0, slices.first().yStart)
        assertEquals(1600, slices.last().yStart + slices.last().height)
        assertTrue(tileHasTextEnergy(tallStrip))

        assertTrue(buildSomAtlases(emptyList()).isEmpty())
        val cropBmp = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        val crops = (0 until 10).map { idx ->
            AtlasCrop("c$idx", "img1", "r$idx", cropBmp, isSfx = idx % 2 == 0, ocrHint = "hint$idx")
        }
        val atlases = buildSomAtlases(crops, expressCount = 8, expressSize = 512, atlasSize = 768)
        assertTrue(atlases.isNotEmpty())
        assertTrue(atlases.first().isExpress)
        assertEquals(crops.map { it.cropId }.toSet(), atlases.flatMap { it.cropIds }.toSet())
    }

    @Test
    fun imageTextRegionMappingSoundEffectsFingerprintAndDecodeWork() = runTest {
        val base = ImageTextRegion(
            block = TranslationBlock("r1", "BOOM", "ja", kind = "sfx"),
            bounds = NormalizedRect(0.2f, 0.2f, 0.6f, 0.4f),
            speechBubble = NormalizedRect(0.1f, 0.1f, 0.7f, 0.5f),
        )
        val placed = base.atSource("doc1", "p1", "img1")
        assertEquals(TranslationSourceKind.RASTER, placed.block.source?.kind)
        val mapped = placed.inPage(NormalizedRect(0.5f, 0.0f, 1.0f, 0.5f))
        assertTrue(mapped.bounds.left >= 0.5f)
        assertTrue(mapped.bounds.bottom <= 0.5f)

        assertTrue(listOf(base).withSoundEffects(ComicSoundEffects.KEEP_ORIGINAL).isEmpty())
        assertEquals(1, listOf(base).withSoundEffects(ComicSoundEffects.TRANSLATE).size)
        val sub = listOf(base).withSoundEffects(ComicSoundEffects.SUBTITLE).single()
        assertTrue(sub.subtitle)
        val overlay = sub.overlay("БУМ")
        assertEquals("БУМ", overlay.translatedText)
        assertTrue(overlay.yPct > 0.0)

        val cached = listOf(CachedImageText(text = "Hi", bounds = NormalizedRect(0.1f, 0.1f, 0.5f, 0.2f), kind = "dialogue"))
        val regions = cached.asImageRegions("grp", "")
        assertEquals("grp:0", regions.single().block.id)
        assertEquals("und", regions.single().block.sourceLanguage)

        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val fp1 = bitmapFingerprint(bmp)
        val fp2 = bitmapFingerprint(bmp)
        assertEquals(fp1, fp2)
        assertTrue(fp1.startsWith("16x16:"))

        val bos = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val pngBytes = bos.toByteArray()
        assertNotNull(decodeOcrBitmap(pngBytes, 640))
        assertNotNull(decodeOriginalTranslationBitmap(pngBytes))
    }
}
