package app.mbrowser.engine.llm

import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

data class GgufInspectionResult(
    val formatVersion: Int,
    val tensorCount: Long,
    val architecture: String,
    val name: String,
    val contextLength: Int,
    val hasChatTemplate: Boolean,
    val quantizationHint: String,
)

/**
 * Pure-Kotlin streaming GGUF v2/v3 header reader with strict size and allocation bounds.
 * Avoids loading weights into memory so SAF imports and local model cards stay safe and responsive.
 */
object GgufHeaderInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MIN_VERSION = 2
    private const val MAX_VERSION = 3
    private const val MAX_KV_PAIRS = 4096L
    private const val MAX_TENSOR_COUNT = 65_536L
    private const val MAX_ARRAY_ITEMS = 1_048_576L
    private const val MAX_TOTAL_HEADER_BYTES = 128L * 1024L * 1024L
    private const val MAX_STRING_BYTES = 128 * 1024L
    private const val MAX_CHAT_TEMPLATE_BYTES = 512 * 1024L
    private const val MAX_SKIP_STRING_BYTES = 2 * 1024 * 1024L
    private const val DEFAULT_CTX = 4096
    private const val MIN_FILE_BYTES = 16L
    private const val MIN_CTX_VAL = 128L
    private const val MAX_REASONABLE_CTX = 1_048_576L
    private const val UINT32_MASK = 0xFFFF_FFFFL
    private const val MAX_ARRAY_DEPTH = 4
    private const val SCRATCH_BYTES = 8
    private const val INT_BYTES = 4
    private const val LONG_BYTES = 8
    private const val SHORT_BYTES = 2
    private const val SKIP_BUF_SIZE = 4096

    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    private val FILE_TYPE_LABELS = mapOf(
        0 to "F32",
        1 to "F16",
        2 to "Q4_0",
        3 to "Q4_1",
        7 to "Q8_0",
        12 to "Q4_K_S",
        15 to "Q4_K_M",
        17 to "Q5_K_M",
        18 to "Q6_K",
    )

    private val AUX_CONTEXT_PREFIXES = setOf("clip", "vision", "mmproj", "audio", "encoder")

    fun inspect(file: File, isCancelled: () -> Boolean = { false }): Result<GgufInspectionResult> = runCatching {
        require(file.isFile && file.length() > MIN_FILE_BYTES) {
            mlStr(R.string.ml_gguf_unavailable, "GGUF model file is unavailable or empty")
        }
        file.inputStream().buffered().use { inspectStream(it, isCancelled) }
    }.onFailure { if (it is CancellationException) throw it }

    fun inspectStream(input: InputStream, isCancelled: () -> Boolean = { false }): GgufInspectionResult {
        val reader = BoundedLeReader(input, isCancelled)
        val magic = reader.readInt()
        require(magic == GGUF_MAGIC) { mlStr(R.string.ml_gguf_invalid, "File is not a valid GGUF model") }
        val version = reader.readInt()
        require(version in MIN_VERSION..MAX_VERSION) {
            mlStr(R.string.ml_gguf_version, "Unsupported GGUF version: %1\$d", version)
        }
        val tensorCount = reader.readLong()
        require(tensorCount in 1..MAX_TENSOR_COUNT) {
            mlStr(R.string.ml_gguf_tensors, "Invalid GGUF tensor count")
        }
        val kvCount = reader.readLong()
        require(kvCount in 0..MAX_KV_PAIRS) {
            mlStr(R.string.ml_gguf_kv_limit, "Too many GGUF metadata entries")
        }

        var arch = ""
        var name = ""
        val contextByPrefix = LinkedHashMap<String, Int>()
        var hasChatTemplate = false
        var fileType = -1
        for (i in 0 until kvCount.toInt()) {
            if (isCancelled()) throw CancellationException("GGUF inspection cancelled")
            val key = reader.readString(MAX_STRING_BYTES)
            val valueType = reader.readInt()
            when {
                key == "general.architecture" && valueType == TYPE_STRING ->
                    arch = reader.readString(MAX_STRING_BYTES).trim()
                key == "general.name" && valueType == TYPE_STRING ->
                    name = reader.readString(MAX_STRING_BYTES).trim()
                key == "general.file_type" && (valueType == TYPE_UINT32 || valueType == TYPE_INT32) ->
                    fileType = reader.readInt()
                key == "tokenizer.chat_template" && valueType == TYPE_STRING -> {
                    val tmpl = reader.readString(MAX_CHAT_TEMPLATE_BYTES)
                    hasChatTemplate = tmpl.isNotBlank()
                }
                key.endsWith(".context_length") && isIntScalar(valueType) -> {
                    val rawCtx = reader.readScalarLong(valueType)
                    if (rawCtx in MIN_CTX_VAL..MAX_REASONABLE_CTX) {
                        contextByPrefix[key.removeSuffix(".context_length")] = rawCtx.toInt()
                    }
                }
                else -> reader.skipValue(valueType, depth = 0)
            }
        }
        val resolvedCtx = resolveContextLength(arch, contextByPrefix)
        return GgufInspectionResult(
            formatVersion = version,
            tensorCount = tensorCount,
            architecture = arch,
            name = name,
            contextLength = resolvedCtx,
            hasChatTemplate = hasChatTemplate,
            quantizationHint = FILE_TYPE_LABELS[fileType].orEmpty(),
        )
    }

    private fun resolveContextLength(arch: String, contextByPrefix: Map<String, Int>): Int {
        if (arch.isNotBlank()) contextByPrefix[arch]?.let { return it }
        return contextByPrefix.entries.firstOrNull { (prefix, _) ->
            val root = prefix.substringBefore('.').lowercase(java.util.Locale.ROOT)
            root !in AUX_CONTEXT_PREFIXES
        }?.value ?: DEFAULT_CTX
    }

    private fun isIntScalar(valueType: Int): Boolean =
        valueType == TYPE_UINT32 || valueType == TYPE_INT32 || valueType == TYPE_UINT64 || valueType == TYPE_INT64

    private class BoundedLeReader(
        private val input: InputStream,
        private val isCancelled: () -> Boolean,
    ) {
        private val scratch = ByteArray(SCRATCH_BYTES)
        private val scratchBuf = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        private val skipBuf = ByteArray(SKIP_BUF_SIZE)
        private var consumedBytes = 0L

        private fun accountBytes(delta: Long) {
            consumedBytes += delta
            require(consumedBytes <= MAX_TOTAL_HEADER_BYTES) {
                mlStr(R.string.ml_gguf_array, "GGUF array too large")
            }
        }

        fun readFully(dst: ByteArray, length: Int) {
            accountBytes(length.toLong())
            var offset = 0
            while (offset < length) {
                if (isCancelled()) throw CancellationException("GGUF inspection cancelled")
                val n = input.read(dst, offset, length - offset)
                if (n < 0) throw EOFException(mlStr(R.string.ml_gguf_eof_hdr, "Unexpected end of GGUF header"))
                offset += n
            }
        }

        fun skipFully(bytes: Long) {
            accountBytes(bytes)
            var remaining = bytes
            while (remaining > 0L) {
                if (isCancelled()) throw CancellationException("GGUF inspection cancelled")
                val chunk = minOf(remaining, skipBuf.size.toLong()).toInt()
                val n = input.read(skipBuf, 0, chunk)
                if (n < 0) throw EOFException(mlStr(R.string.ml_gguf_eof_kv, "Unexpected end of GGUF metadata"))
                remaining -= n
            }
        }

        fun readByte(): Int {
            accountBytes(1L)
            val b = input.read()
            if (b < 0) throw EOFException(mlStr(R.string.ml_gguf_eof, "Unexpected end of GGUF file"))
            return b
        }

        fun readInt(): Int {
            readFully(scratch, INT_BYTES)
            return scratchBuf.getInt(0)
        }

        fun readLong(): Long {
            readFully(scratch, LONG_BYTES)
            return scratchBuf.getLong(0)
        }

        fun readScalarLong(valueType: Int): Long = when (valueType) {
            TYPE_UINT32 -> readInt().toLong() and UINT32_MASK
            TYPE_INT32 -> readInt().toLong()
            else -> readLong()
        }

        fun readString(maxLen: Long): String {
            val len = readLong()
            require(len in 0..maxLen) {
                mlStr(R.string.ml_gguf_str_too_long, "GGUF string too long (%1\$d)", len)
            }
            if (len == 0L) return ""
            val bytes = ByteArray(len.toInt())
            readFully(bytes, bytes.size)
            return bytes.toString(Charsets.UTF_8)
        }

        fun skipValue(type: Int, depth: Int) {
            require(depth <= MAX_ARRAY_DEPTH) { mlStr(R.string.ml_gguf_depth, "GGUF nesting too deep") }
            when (type) {
                TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> readByte()
                TYPE_UINT16, TYPE_INT16 -> skipFully(SHORT_BYTES.toLong())
                TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skipFully(INT_BYTES.toLong())
                TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skipFully(LONG_BYTES.toLong())
                TYPE_STRING -> {
                    val len = readLong()
                    require(len in 0..MAX_SKIP_STRING_BYTES) {
                        mlStr(R.string.ml_gguf_str_len, "Invalid GGUF string length")
                    }
                    skipFully(len)
                }
                TYPE_ARRAY -> {
                    val elemType = readInt()
                    val count = readLong()
                    require(count in 0..MAX_ARRAY_ITEMS) { mlStr(R.string.ml_gguf_array, "GGUF array too large") }
                    val fixedWidth = scalarWidthOrNull(elemType)
                    if (fixedWidth != null) {
                        skipFully(count * fixedWidth)
                    } else {
                        repeat(count.toInt()) { skipValue(elemType, depth + 1) }
                    }
                }
                else -> error(mlStr(R.string.ml_gguf_kv_type, "Unknown GGUF metadata type: %1\$d", type))
            }
        }

        private fun scalarWidthOrNull(type: Int): Long? = when (type) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
            TYPE_UINT16, TYPE_INT16 -> SHORT_BYTES.toLong()
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> INT_BYTES.toLong()
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> LONG_BYTES.toLong()
            else -> null
        }
    }
}
