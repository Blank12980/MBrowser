package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    if (aspect > 2.2f) {
        val shortTarget = target.coerceAtMost(1600)
        while (shortSide / sample / 2 >= shortTarget && (w / sample) * (h / sample) > 12_000_000) {
            sample *= 2
        }
        while ((w / sample) * (h / sample) > 16_000_000) {
            sample *= 2
        }
    } else {
        while (longSide / sample / 2 >= target) sample *= 2
    }
    decode(BitmapFactory.Options().apply { inSampleSize = sample })
}
