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
    val dimension = maxOf(bounds.outWidth, bounds.outHeight)
    if (dimension <= 0) return@withContext null
    var sample = 1
    val target = maxDimension.coerceAtLeast(1)
    while (dimension / sample / 2 >= target) sample *= 2
    decode(BitmapFactory.Options().apply { inSampleSize = sample })
}
