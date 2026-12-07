package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val EXTREME_ASPECT_THRESHOLD = 2.2f
private const val MAX_EXTREME_SHORT_TARGET = 1600
private const val EXTREME_SAMPLE_PIXELS = 12_000_000
private const val MAX_DECODED_PIXELS = 16_000_000

internal suspend fun loadSampledBitmap(
    maxDimension: Int,
    path: String? = null,
    bytes: ByteArray? = null,
): Bitmap? = withContext(Dispatchers.IO) {
    if (path.isNullOrBlank() && bytes == null) return@withContext null
    fun decode(options: BitmapFactory.Options): Bitmap? =
        if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        else BitmapFactory.decodeFile(path, options)

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) return@withContext null
    val longSide = maxOf(w, h)
    val shortSide = minOf(w, h).coerceAtLeast(1)
    val aspect = longSide.toFloat() / shortSide.toFloat()
    var sample = 1
    val target = maxDimension.coerceAtLeast(1)
    if (aspect > EXTREME_ASPECT_THRESHOLD) {
        val shortTarget = target.coerceAtMost(MAX_EXTREME_SHORT_TARGET)
        while (shortSide / sample / 2 >= shortTarget && (w / sample) * (h / sample) > EXTREME_SAMPLE_PIXELS) {
            sample *= 2
        }
        while ((w / sample) * (h / sample) > MAX_DECODED_PIXELS) {
            sample *= 2
        }
    } else {
        while (longSide / sample / 2 >= target) sample *= 2
    }
    decode(BitmapFactory.Options().apply { inSampleSize = sample })
}
