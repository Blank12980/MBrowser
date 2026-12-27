package app.mbrowser.engine.book

import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal const val DEFAULT_INITIAL_AUDIO_BYTES = 32 * 1024
internal const val MIN_AUDIO_CAPACITY_BYTES = 4096
internal const val MAX_STREAM_BUFFER_BYTES = 32 * 1024 * 1024
internal const val MAX_MPEG_READER_BUF_BYTES = 2 * 1024 * 1024
internal const val BYTE_MASK = 0xFF
internal const val MICROS_PER_SECOND = 1_000_000L
internal const val MICROS_PER_MILLI = 1000L
internal const val BITS_PER_BYTE = 8
internal const val SHORT_MASK = 0xFF
internal const val BITRATE_MAX_INDEX = 15
internal const val SAMPLE_RATE_RESERVED_INDEX = 3
internal const val MPEG_VERSION_RESERVED = 1
internal const val MPEG_VERSION_1 = 3
internal const val MPEG_VERSION_2 = 2
internal const val MPEG_VERSION_25 = 0
internal const val MPEG_LAYER_III = 1
internal const val MPEG_LAYER_II = 2
internal const val MPEG_LAYER_I = 3
internal const val SAMPLES_PER_FRAME_L1 = 384
internal const val SAMPLES_PER_FRAME_L2_OR_V1 = 1152
internal const val SAMPLES_PER_FRAME_V2_L3 = 576
internal const val FRAME_COEFF_L1 = 12_000
internal const val FRAME_COEFF_L23_V1 = 144_000
internal const val FRAME_COEFF_L23_V2 = 72_000
internal const val L1_SLOT_BYTES = 4
internal const val MIN_MPEG_FRAME_BYTES = 24
internal const val MAX_MPEG_FRAME_BYTES = 16_384
internal const val MONO_CHANNEL_MODE = 3
internal const val HEADER_SYNC_BYTE_MASK = 0xE0
internal const val VERSION_SHIFT = 3
internal const val LAYER_SHIFT = 1
internal const val BITRATE_SHIFT = 4
internal const val SAMPLE_RATE_SHIFT = 2
internal const val TWO_BIT_MASK = 0x03
internal const val FOUR_BIT_MASK = 0x0F
internal const val CHANNEL_MODE_SHIFT = 6
internal const val ID3V2_HEADER_BYTES = 10
internal const val ID3V2_FOOTER_FLAG = 0x10
internal const val ID3V2_SYNCSAFE_MASK = 0x7F
internal const val ID3_OFFSET_FLAGS = 5
internal const val ID3_OFFSET_SIZE_0 = 6
internal const val ID3_OFFSET_SIZE_1 = 7
internal const val ID3_OFFSET_SIZE_2 = 8
internal const val ID3_OFFSET_SIZE_3 = 9
internal const val SYNCSAFE_SHIFT_0 = 21
internal const val SYNCSAFE_SHIFT_1 = 14
internal const val SYNCSAFE_SHIFT_2 = 7
internal const val MP3_PREFIX_SCAN_LIMIT = 2048
internal const val MIN_VBR_FRAME_BYTES = 40
internal const val VBR_HEADER_SCAN_LIMIT = 48
internal const val HEADER_FOUR_BYTES = 4
internal const val VBR_HEADER_START_OFFSET = 4
internal const val ID3V1_TAG_BYTES = 128
internal const val ID3V1_PROBE_BYTES = 129
internal const val STREAM_ENSURE_MIN_BYTES = 4096
internal const val MPEG_STREAM_INIT_BUF = 16 * 1024
internal const val RIFF_HEADER_BYTES = 12
internal const val WAVE_TAG_OFFSET = 8
internal const val WAV_CHUNK_HEADER_BYTES = 8
internal const val WAV_CHUNK_ID_LEN = 4
internal const val WAV_CHUNK_SIZE_OFFSET = 4
internal const val WAV_MIN_FMT_BYTES = 16L
internal const val WAV_MAX_FMT_BYTES = 4096L
internal const val WAV_FMT_RATE_OFFSET = 4
internal const val WAV_FMT_BITS_OFFSET = 14
internal const val WAV_PCM_BITS = 16
internal const val UINT32_MASK = 0xFFFFFFFFL
internal const val SHIFT_16 = 16
internal const val SHIFT_24 = 24
internal const val SKIP_BUFFER_BYTES = 1024

class StreamingAudioBuffer(initialCapacity: Int = DEFAULT_INITIAL_AUDIO_BYTES) {
    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()

    private var buf = ByteArray(initialCapacity.coerceAtLeast(MIN_AUDIO_CAPACITY_BYTES))
    private var size = 0
    private var completed = false
    private var cancelled = false
    private var error: Throwable? = null

    val currentSize: Int
        get() = lock.withLock { size }

    val isCompleted: Boolean
        get() = lock.withLock { completed }

    val isCancelled: Boolean
        get() = lock.withLock { cancelled }

    val failure: Throwable?
        get() = lock.withLock { error }

    fun append(src: ByteArray, offset: Int = 0, length: Int = src.size) {
        if (length <= 0) return
        require(offset >= 0 && offset <= src.size - length) { "Invalid buffer slice" }
        lock.withLock {
            if (completed || cancelled || error != null) return
            val neededLong = size.toLong() + length.toLong()
            if (neededLong > MAX_STREAM_BUFFER_BYTES.toLong()) {
                val limitErr = IOException(docStr(R.string.doc_doc_too_large, "File exceeds built-in viewer limit"))
                error = limitErr
                completed = true
                dataAvailable.signalAll()
                throw limitErr
            }
            val needed = neededLong.toInt()
            if (needed > buf.size) {
                var newCapLong = buf.size.toLong()
                while (newCapLong < neededLong) {
                    newCapLong = minOf(MAX_STREAM_BUFFER_BYTES.toLong(), newCapLong * 2L)
                }
                buf = buf.copyOf(newCapLong.toInt())
            }
            System.arraycopy(src, offset, buf, size, length)
            size += length
            dataAvailable.signalAll()
        }
    }

    fun complete() {
        lock.withLock {
            if (!completed) {
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    fun fail(t: Throwable) {
        lock.withLock {
            if (error == null) {
                error = t
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    fun cancel() {
        lock.withLock {
            if (!cancelled) {
                cancelled = true
                completed = true
                dataAvailable.signalAll()
            }
        }
    }

    /**
     * Blocks until at least [minBytes] are buffered or the stream completes/fails/cancels.
     */
    fun waitUntilAvailableOrComplete(minBytes: Int): Int = lock.withLock {
        while (size < minBytes && !hasStreamEnded()) {
            try {
                dataAvailable.await()
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException(docStr(R.string.doc_stream_interrupted, "Audio stream wait interrupted"), ie)
            }
        }
        error?.let { throw IOException(it.message ?: docStr(R.string.doc_stream_error, "Audio stream error"), it) }
        size
    }

    /**
     * Reads at least 1 byte starting at [position], blocking until data arrives or EOF (-1).
     */
    fun readAt(position: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (length <= 0 || position < 0L) return if (length <= 0) 0 else -1
        return lock.withLock {
            var interrupted = false
            while (position >= size.toLong() && !hasStreamEnded() && !interrupted) {
                try {
                    dataAvailable.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted = true
                }
            }
            when {
                interrupted || cancelled -> -1
                position >= size.toLong() -> {
                    error?.let { throw IOException(it.message ?: docStr(R.string.doc_stream_error, "Audio stream error"), it) }
                    -1
                }
                else -> {
                    val posInt = position.toInt()
                    val toCopy = minOf(length, size - posInt)
                    System.arraycopy(buf, posInt, dest, destOffset, toCopy)
                    toCopy
                }
            }
        }
    }

    private fun hasStreamEnded(): Boolean = completed || cancelled || error != null

    fun snapshotBytes(): ByteArray = lock.withLock { buf.copyOf(size) }

    fun availableFrom(position: Long): Int = lock.withLock {
        if (position < 0L || position >= size.toLong()) 0 else (size - position.toInt())
    }

    fun openInputStream(startOffset: Long = 0L): InputStream = object : InputStream() {
        private var pos = startOffset.coerceAtLeast(0L)

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and BYTE_MASK
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = readAt(pos, b, off, len)
            if (n > 0) pos += n.toLong()
            return n
        }
    }
}

