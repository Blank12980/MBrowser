package app.mbrowser.engine.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.Bitmap
import android.graphics.Color
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

private const val LAMA_SIZE = 512

internal class TranslationRetouching(private val mode: TranslationRetouch, private val directory: File?) : AutoCloseable {
    private val lama = lazy {
        ortSession(File(checkNotNull(directory) { "Скачайте модель LaMa" }, "lama_fp32.onnx"))
    }
    private val openCv by lazy { OpenCVLoader.initLocal() }

    fun restore(bitmap: Bitmap): Bitmap? {
        if (mode == TranslationRetouch.OVERLAY || bitmap.width < 8 || bitmap.height < 8 ||
            bitmap.width.toLong() * bitmap.height > 1_048_576
        ) return null
        val mask = deriveTextMask(bitmap) ?: return null
        return when (mode) {
            TranslationRetouch.AUTO -> when {
                mask.uniformBackground -> fill(bitmap, mask)
                directory != null && mask.values.count { it != 0.toByte() } > mask.values.size / 6 -> restoreLama(bitmap, mask.values)
                openCv -> restoreOpenCv(bitmap, mask.values)
                else -> null
            }
            TranslationRetouch.FILL -> if (mask.uniformBackground) fill(bitmap, mask) else null
            TranslationRetouch.TELEA, TranslationRetouch.NAVIER_STOKES ->
                if (openCv) restoreOpenCv(bitmap, mask.values) else null
            TranslationRetouch.LAMA -> restoreLama(bitmap, mask.values)
            TranslationRetouch.OVERLAY -> null
        }
    }

    private fun fill(bitmap: Bitmap, mask: TextMask): Bitmap =
        bitmap.copy(Bitmap.Config.ARGB_8888, true).also { copy ->
            val data = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (i in data.indices) if (mask.values[i] != 0.toByte()) data[i] = mask.background
            copy.setPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

    private fun restoreOpenCv(img: Bitmap, mask: ByteArray): Bitmap {
        val rgba = Mat()
        val rgb = Mat()
        val result = Mat()
        val selected = Mat(img.height, img.width, CvType.CV_8UC1)
        try {
            Utils.bitmapToMat(img, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            selected.put(0, 0, mask)
            Photo.inpaint(rgb, selected, result, 3.0,
                if (mode == TranslationRetouch.NAVIER_STOKES) Photo.INPAINT_NS else Photo.INPAINT_TELEA)
            return Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(result, it)
            }
        } finally {
            rgba.release()
            rgb.release()
            result.release()
            selected.release()
        }
    }

    private fun restoreLama(img: Bitmap, mask: ByteArray): Bitmap {
        val env = OrtEnvironment.getEnvironment()
        val side = LAMA_SIZE
        val area = side * side
        val alpha = FloatArray(area) { index ->
            val x = index % side * img.width / side
            val y = index / side * img.height / side
            if (mask[y * img.width + x] == 0.toByte()) 0f else 1f
        }
        val pixels = imageTensor(img, side, side) { it / 255f }
        pixels.use { input ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(alpha), longArrayOf(1, 1, side.toLong(), side.toLong())).use { selection ->
                lama.value.run(mapOf("image" to input, "mask" to selection)).use { output ->
                    val rgb = (output.get(0) as OnnxTensor).floatBuffer
                    val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                    val values = IntArray(area) { index ->
                        Color.rgb(rgb[index].roundToInt().coerceIn(0, 255),
                            rgb[area + index].roundToInt().coerceIn(0, 255),
                            rgb[area * 2 + index].roundToInt().coerceIn(0, 255))
                    }
                    out.setPixels(values, 0, side, 0, 0, side, side)
                    return Bitmap.createScaledBitmap(out, img.width, img.height, true).also {
                        if (it !== out) out.recycle()
                    }
                }
            }
        }
    }

    override fun close() { if (lama.isInitialized()) lama.value.close() }
}

private data class TextMask(val values: ByteArray, val background: Int, val uniformBackground: Boolean)

private fun deriveTextMask(bitmap: Bitmap): TextMask? {
    val width = bitmap.width
    val height = bitmap.height
    val perimeter = buildList {
        for (x in 0 until width) {
            add(bitmap.getPixel(x, 0))
            add(bitmap.getPixel(x, height - 1))
        }
        for (y in 1 until height - 1) {
            add(bitmap.getPixel(0, y))
            add(bitmap.getPixel(width - 1, y))
        }
    }.sortedBy(::brightness)
    val background = perimeter[perimeter.size / 2]
    val backgroundLightness = brightness(background)
    val uniform = abs(brightness(perimeter[perimeter.size / 8]) - brightness(perimeter[perimeter.size * 7 / 8])) < 26
    val raw = BooleanArray(width * height)
    var count = 0
    for (index in raw.indices) {
        val pixel = brightness(bitmap.getPixel(index % width, index / width))
        val contrast = if (backgroundLightness >= 128) backgroundLightness - pixel else pixel - backgroundLightness
        if (contrast > 46) {
            raw[index] = true
            count++
        }
    }
    if (count < 3 || count * 2 > raw.size) return null
    val mask = ByteArray(raw.size)
    for (i in raw.indices) {
        if (!raw[i]) continue
        val x = i % width
        val y = i / width
        for (dy in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
            for (dx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) mask[dy * width + dx] = 255.toByte()
        }
    }
    return TextMask(mask, background, uniform)
}

internal fun brightness(color: Int): Int = (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
