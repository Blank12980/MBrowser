package app.mbrowser.engine.sts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal class SenseVoiceFeatures(metadata: Map<String, String>) {
    private companion object {
        const val WINDOW = 400
        const val STRIDE = 160
        const val FFT = 512
        const val BINS = 80
        const val FLOOR = 1.1920929e-7f
        const val PRE = .97f
        const val MEL_OFFSET = 700.0
        const val START_HZ = 20.0
        const val HAMMING_A = .54
        const val HAMMING_B = .46
    }

    private val width = metadata.getValue("lfr_window_size").toInt()
    private val shift = metadata.getValue("lfr_window_shift").toInt()
    private val means = metadata.getValue("neg_mean").split(',').map(String::toFloat).toFloatArray()
    private val scales = metadata.getValue("inv_stddev").split(',').map(String::toFloat).toFloatArray()
    private val cosine = FloatArray(FFT) { cos(2 * PI * it / FFT).toFloat() }
    private val sine = FloatArray(FFT) { -sin(2 * PI * it / FFT).toFloat() }
    private val taper = FloatArray(WINDOW) { (HAMMING_A - HAMMING_B * cos(2 * PI * it / (WINDOW - 1))).toFloat() }
    private val filters = Array(BINS) { band ->
        val low = ln(1 + START_HZ / MEL_OFFSET)
        val step = (ln(1 + RATE / (2 * MEL_OFFSET)) - low) / (BINS + 1)
        FloatArray(FFT / 2 + 1) { k ->
            val freq = k.toDouble() * RATE / FFT
            val x = (ln(1 + freq / MEL_OFFSET) - low) / step - band
            max(0.0, min(x, 2.0 - x)).toFloat()
        }
    }

    fun extract(samples: FloatArray): Array<FloatArray> {
        val count = 1 + max(0, samples.size - WINDOW) / STRIDE
        val real = FloatArray(FFT)
        val imag = FloatArray(FFT)
        val frames = Array(count) { frame ->
            val from = frame * STRIDE
            var mean = 0f
            for (j in 0 until WINDOW) {
                real[j] = (samples.getOrNull(from + j) ?: 0f) * FULL_SCALE
                mean += real[j]
            }
            mean /= WINDOW
            for (j in WINDOW - 1 downTo 0) {
                real[j] = ((real[j] - mean) - PRE * (real[max(0, j - 1)] - mean)) * taper[j]
            }
            real.fill(0f, WINDOW)
            imag.fill(0f)
            fft(real, imag)
            for (j in 0..FFT / 2) real[j] = real[j] * real[j] + imag[j] * imag[j]
            FloatArray(BINS) { band ->
                val weights = filters[band]
                var energy = 0f
                for (j in weights.indices) energy += weights[j] * real[j]
                ln(max(FLOOR, energy))
            }
        }
        return Array((count + shift - 1) / shift) { i ->
            FloatArray(BINS * width) { k ->
                val j = (i * shift + k / BINS - (width - 1) / 2).coerceIn(frames.indices)
                (frames[j][k % BINS] + means[k]) * scales[k]
            }
        }
    }

    private fun fft(real: FloatArray, imag: FloatArray) {
        val bits = Integer.numberOfTrailingZeros(FFT)
        for (i in real.indices) {
            val j = Integer.reverse(i) ushr (Int.SIZE_BITS - bits)
            if (j > i) {
                val tmp = real[i]
                real[i] = real[j]
                real[j] = tmp
            }
        }
        var half = 1
        while (half < FFT) {
            for (base in real.indices step half * 2) {
                for (k in 0 until half) {
                    val p = base + k
                    val q = p + half
                    val angle = k * (FFT / (half * 2))
                    val re = real[q] * cosine[angle] - imag[q] * sine[angle]
                    val im = real[q] * sine[angle] + imag[q] * cosine[angle]
                    real[q] = real[p] - re
                    imag[q] = imag[p] - im
                    real[p] += re
                    imag[p] += im
                }
            }
            half *= 2
        }
    }
}
