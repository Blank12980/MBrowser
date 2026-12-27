package app.mbrowser.engine.translation

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.Bitmap
import android.graphics.Color
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CancellationException
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

private const val LAMA_SIZE = 512
private const val MIGAN_SIZE = 512
private const val AUTO_MIGAN_MIN_RATIO = 0.22f
private const val AUTO_MIGAN_MIN_AREA = 20_000L
private const val AUTO_LAMA_MIN_RATIO = 0.25f
private const val AUTO_LAMA_MIN_AREA = 40_000L
private const val MIN_RETOUCH_DIMENSION_PX = 8
private const val MAX_RETOUCH_AREA_PX = 1_048_576L
private const val INPAINT_RADIUS = 3
private const val BYTES_PER_PIXEL = 4
private const val RED_BYTE_OFFSET = 0
private const val GREEN_BYTE_OFFSET = 1
private const val BLUE_BYTE_OFFSET = 2
private const val ALPHA_BYTE_OFFSET = 3
private const val UNIFORM_PERIMETER_QUANTILE = 8
private const val UNIFORM_PERIMETER_UPPER_NUMERATOR = 7
private const val UNIFORM_LUMA_DELTA_MAX = 26
private const val BINARY_LUMA_MIDPOINT = 128
private const val TEXT_CONTRAST_THRESHOLD = 46
private const val MIN_MASK_PIXELS = 3
private const val MAX_MASK_RATIO_DENOM = 2
private const val OPAQUE_MASK_BYTE = 255.toByte()
private const val LUMA_WEIGHT_RED = 299
private const val LUMA_WEIGHT_GREEN = 587
private const val LUMA_WEIGHT_BLUE = 114
private const val LUMA_DIVISOR = 1000
private const val RGB_CHANNELS = 3
private const val CHANNEL_MASK = 0xFF
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val KNOWN_BG_U8 = 255

class TranslationRetouching(
    private val mode: TranslationRetouch,
    private val directory: File?,
    private val miganDir: File? = null,
) : AutoCloseable {
    suspend fun restore(bitmap: Bitmap): Bitmap? {
        val validDimensions = bitmap.width >= MIN_RETOUCH_DIMENSION_PX &&
            bitmap.height >= MIN_RETOUCH_DIMENSION_PX &&
            bitmap.width.toLong() * bitmap.height <= MAX_RETOUCH_AREA_PX
        if (mode == TranslationRetouch.OVERLAY || !validDimensions) return null
        val mask = deriveTextMask(bitmap) ?: return null
        val area = bitmap.width.toLong() * bitmap.height.toLong()
        val maskRatio = mask.values.count { it != 0.toByte() }.toFloat() / mask.values.size.coerceAtLeast(1)
        return when (mode) {
            TranslationRetouch.AUTO -> restoreAuto(bitmap, mask, area, maskRatio)
            TranslationRetouch.FILL -> if (mask.uniformBackground) fill(bitmap, mask) else null
            TranslationRetouch.TELEA, TranslationRetouch.NAVIER_STOKES ->
                restoreNativeInpaint(bitmap, mask.values) ?: fill(bitmap, mask)
            TranslationRetouch.MIGAN ->
                if (mask.uniformBackground) fill(bitmap, mask) else restoreMiganWithFallback(bitmap, mask)
            TranslationRetouch.LAMA ->
                if (mask.uniformBackground) fill(bitmap, mask) else restoreLamaWithFallback(bitmap, mask)
            TranslationRetouch.OVERLAY -> null
        }
    }

    private suspend fun restoreAuto(
        bitmap: Bitmap,
        mask: TextMask,
        area: Long,
        maskRatio: Float,
    ): Bitmap? = when {
        mask.uniformBackground -> fill(bitmap, mask)
        miganDir != null && maskRatio > AUTO_MIGAN_MIN_RATIO && area >= AUTO_MIGAN_MIN_AREA ->
            restoreMiganWithFallback(bitmap, mask)
        directory != null && maskRatio > AUTO_LAMA_MIN_RATIO && area >= AUTO_LAMA_MIN_AREA ->
            restoreLamaWithFallback(bitmap, mask)
        else -> restoreNativeInpaint(bitmap, mask.values) ?: fill(bitmap, mask)
    }

    private suspend fun restoreMiganWithFallback(bitmap: Bitmap, mask: TextMask): Bitmap? {
        val dir = miganDir
        if (dir != null) {
            val restored = runCatching { restoreMigan(bitmap, mask.values, dir) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            if (restored != null) return restored
        }
        return restoreLamaWithFallback(bitmap, mask)
    }

    private suspend fun restoreLamaWithFallback(bitmap: Bitmap, mask: TextMask): Bitmap? {
        val dir = directory
        if (dir != null) {
            val restored = runCatching { restoreLama(bitmap, mask.values, dir) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            if (restored != null) return restored
        }
        return restoreNativeInpaint(bitmap, mask.values) ?: fill(bitmap, mask)
    }

    private fun fill(bitmap: Bitmap, mask: TextMask): Bitmap =
        bitmap.copy(Bitmap.Config.ARGB_8888, true).also { copy ->
            val data = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (i in data.indices) if (mask.values[i] != 0.toByte()) data[i] = mask.background
            copy.setPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }

    private fun restoreNativeInpaint(img: Bitmap, mask: ByteArray): Bitmap? {
        val count = img.width * img.height
        val argb = IntArray(count)
        img.getPixels(argb, 0, img.width, 0, 0, img.width, img.height)
        val rgba = ByteArray(count * BYTES_PER_PIXEL)
        for (i in 0 until count) {
            val px = argb[i]
            val off = i * BYTES_PER_PIXEL
            rgba[off + RED_BYTE_OFFSET] = ((px ushr RED_SHIFT) and CHANNEL_MASK).toByte()
            rgba[off + GREEN_BYTE_OFFSET] = ((px ushr GREEN_SHIFT) and CHANNEL_MASK).toByte()
            rgba[off + BLUE_BYTE_OFFSET] = (px and CHANNEL_MASK).toByte()
            rgba[off + ALPHA_BYTE_OFFSET] = ((px ushr ALPHA_SHIFT) and CHANNEL_MASK).toByte()
        }
        val inpainted = RustBridge.MediaOps.inpaintRgba(
            rgba = rgba,
            mask = mask,
            width = img.width,
            height = img.height,
            radius = INPAINT_RADIUS,
            navierStokes = mode == TranslationRetouch.NAVIER_STOKES,
        ) ?: return null
        if (inpainted.size != rgba.size) return null
        val outPixels = IntArray(count) { i ->
            val off = i * BYTES_PER_PIXEL
            Color.argb(
                inpainted[off + ALPHA_BYTE_OFFSET].toInt() and CHANNEL_MASK,
                inpainted[off + RED_BYTE_OFFSET].toInt() and CHANNEL_MASK,
                inpainted[off + GREEN_BYTE_OFFSET].toInt() and CHANNEL_MASK,
                inpainted[off + BLUE_BYTE_OFFSET].toInt() and CHANNEL_MASK,
            )
        }
        return Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, img.width, 0, 0, img.width, img.height)
        }
    }

    private suspend fun restoreMigan(img: Bitmap, mask: ByteArray, dir: File): Bitmap =
        OfflineMlRuntimePool.withMigan(dir) { session ->
            val env = OrtEnvironment.getEnvironment()
            val side = MIGAN_SIZE
            val area = side * side
            val scaled = Bitmap.createScaledBitmap(img, side, side, true)
            val pixels = IntArray(area)
            try {
                scaled.getPixels(pixels, 0, side, 0, 0, side, side)
            } finally {
                if (scaled !== img) scaled.recycle()
            }
            val imgBuf = ByteBuffer.allocateDirect(area * RGB_CHANNELS)
            val maskBuf = ByteBuffer.allocateDirect(area)
            for (i in 0 until area) {
                val p = pixels[i]
                imgBuf.put(i, ((p ushr RED_SHIFT) and CHANNEL_MASK).toByte())
                imgBuf.put(area + i, ((p ushr GREEN_SHIFT) and CHANNEL_MASK).toByte())
                imgBuf.put(area * 2 + i, (p and CHANNEL_MASK).toByte())
                val sx = (i % side) * img.width / side
                val sy = (i / side) * img.height / side
                // migan_pipeline_v2.onnx UINT8 convention: 0 = hole to inpaint, 255 = known background
                maskBuf.put(i, if (mask[sy * img.width + sx] == 0.toByte()) KNOWN_BG_U8.toByte() else 0.toByte())
            }
            imgBuf.rewind()
            maskBuf.rewind()
            val imgShape = longArrayOf(1L, RGB_CHANNELS.toLong(), side.toLong(), side.toLong())
            val maskShape = longArrayOf(1L, 1L, side.toLong(), side.toLong())
            OnnxTensor.createTensor(env, imgBuf, imgShape, OnnxJavaType.UINT8).use { imgT ->
                OnnxTensor.createTensor(env, maskBuf, maskShape, OnnxJavaType.UINT8).use { maskT ->
                    val imgName = session.inputNames.firstOrNull { it.contains("image") } ?: "image"
                    val maskName = session.inputNames.firstOrNull { it.contains("mask") } ?: "mask"
                    session.run(mapOf(imgName to imgT, maskName to maskT)).use { output ->
                        val outBuf = (output.get(0) as OnnxTensor).byteBuffer
                        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                        try {
                            val outPixels = IntArray(area) { index ->
                                Color.rgb(
                                    outBuf.get(index).toInt() and CHANNEL_MASK,
                                    outBuf.get(area + index).toInt() and CHANNEL_MASK,
                                    outBuf.get(area * 2 + index).toInt() and CHANNEL_MASK,
                                )
                            }
                            out.setPixels(outPixels, 0, side, 0, 0, side, side)
                            Bitmap.createScaledBitmap(out, img.width, img.height, true)
                        } finally {
                            if (!out.isRecycled) out.recycle()
                        }
                    }
                }
            }
        }

    private suspend fun restoreLama(img: Bitmap, mask: ByteArray, dir: File): Bitmap =
        OfflineMlRuntimePool.withLama(dir) { session ->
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
                    session.run(mapOf("image" to input, "mask" to selection)).use { output ->
                        val rgb = (output.get(0) as OnnxTensor).floatBuffer
                        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                        try {
                            val values = IntArray(area) { index ->
                                Color.rgb(
                                    rgb[index].toChannelByte(),
                                    rgb[area + index].toChannelByte(),
                                    rgb[area * 2 + index].toChannelByte(),
                                )
                            }
                            out.setPixels(values, 0, side, 0, 0, side, side)
                            Bitmap.createScaledBitmap(out, img.width, img.height, true)
                        } finally {
                            if (!out.isRecycled) out.recycle()
                        }
                    }
                }
            }
        }

    override fun close() = Unit
}

private fun Float.toChannelByte(): Int = if (isFinite()) roundToInt().coerceIn(0, CHANNEL_MASK) else 0

private data class TextMask(val values: ByteArray, val background: Int, val uniformBackground: Boolean)

private fun deriveTextMask(bitmap: Bitmap): TextMask? {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

    val perimeter = ArrayList<Int>(width * 2 + height * 2)
    for (x in 0 until width) {
        perimeter += pixels[x]
        perimeter += pixels[(height - 1) * width + x]
    }
    for (y in 1 until height - 1) {
        perimeter += pixels[y * width]
        perimeter += pixels[y * width + (width - 1)]
    }
    perimeter.sortBy(::brightness)
    val background = perimeter[perimeter.size / 2]
    val backgroundLightness = brightness(background)
    val lowerQuantile = brightness(perimeter[perimeter.size / UNIFORM_PERIMETER_QUANTILE])
    val upperQuantile = brightness(perimeter[perimeter.size * UNIFORM_PERIMETER_UPPER_NUMERATOR / UNIFORM_PERIMETER_QUANTILE])
    val uniform = abs(lowerQuantile - upperQuantile) < UNIFORM_LUMA_DELTA_MAX
    val raw = BooleanArray(pixels.size)
    var count = 0
    for (index in pixels.indices) {
        val pixel = brightness(pixels[index])
        val contrast = if (backgroundLightness >= BINARY_LUMA_MIDPOINT) {
            backgroundLightness - pixel
        } else {
            pixel - backgroundLightness
        }
        if (contrast > TEXT_CONTRAST_THRESHOLD) {
            raw[index] = true
            count++
        }
    }
    if (count < MIN_MASK_PIXELS || count * MAX_MASK_RATIO_DENOM > raw.size) return null
    val mask = ByteArray(raw.size)
    for (i in raw.indices) {
        if (!raw[i]) continue
        val x = i % width
        val y = i / width
        for (dy in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
            for (dx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) mask[dy * width + dx] = OPAQUE_MASK_BYTE
        }
    }
    return TextMask(mask, background, uniform)
}

fun brightness(color: Int): Int =
    (Color.red(color) * LUMA_WEIGHT_RED + Color.green(color) * LUMA_WEIGHT_GREEN + Color.blue(color) * LUMA_WEIGHT_BLUE) /
        LUMA_DIVISOR
