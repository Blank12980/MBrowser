package app.mbrowser.engine.translation

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranslationRetouchingTest {
    private fun uniformTextBitmap(width: Int = 64, height: Int = 32): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        for (y in 10 until 22) {
            for (x in 16 until 48) {
                bmp.setPixel(x, y, Color.BLACK)
            }
        }
        return bmp
    }

    @Test
    fun overlayAndTinyBitmapsReturnNull() = runTest {
        val bmp = uniformTextBitmap()
        TranslationRetouching(TranslationRetouch.OVERLAY, null).use { retoucher ->
            assertNull(retoucher.restore(bmp))
        }
        val tiny = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        TranslationRetouching(TranslationRetouch.FILL, null).use { retoucher ->
            assertNull(retoucher.restore(tiny))
        }
    }

    @Test
    fun fillAutoTeleaMiganAndLamaFallBackCleanlyOnUniformBackground() = runTest {
        val bmp = uniformTextBitmap()
        for (mode in listOf(
            TranslationRetouch.FILL,
            TranslationRetouch.AUTO,
            TranslationRetouch.TELEA,
            TranslationRetouch.NAVIER_STOKES,
            TranslationRetouch.MIGAN,
            TranslationRetouch.LAMA,
        )) {
            TranslationRetouching(mode, null).use { retoucher ->
                val out = retoucher.restore(bmp)
                assertNotNull("Expected restored bitmap for mode=$mode", out)
                // Dark text pixels inside uniform white box should be filled toward white.
                assertEquals(Color.WHITE, out!!.getPixel(30, 16))
                // Border pixel must stay untouched.
                assertEquals(Color.WHITE, out.getPixel(0, 0))
            }
        }
    }

    @Test
    fun blankImageWithoutTextReturnsNull() = runTest {
        val blank = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        blank.eraseColor(Color.WHITE)
        TranslationRetouching(TranslationRetouch.AUTO, null).use { retoucher ->
            assertNull(retoucher.restore(blank))
        }
    }
}
