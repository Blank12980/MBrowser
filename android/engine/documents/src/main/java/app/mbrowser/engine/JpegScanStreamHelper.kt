package app.mbrowser.engine

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream

/**
 * Streaming JPEG scan-data copier that preserves entropy-coded scans (including multi-scan
 * progressive JPEGs), strips inter-scan `APPn`/`COM` metadata segments, and stops strictly at EOI.
 */
internal object JpegScanStreamHelper {
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val JPEG_MARKER_PREFIX = 0xFF
    private const val JPEG_SOI = 0xD8
    private const val JPEG_EOI = 0xD9
    private const val JPEG_SOS = 0xDA
    private const val JPEG_RST_START = 0xD0
    private const val JPEG_RST_END = 0xD7
    private const val JPEG_APP0 = 0xE0
    private const val JPEG_APP1 = 0xE1
    private const val JPEG_APP15 = 0xEF
    private const val JPEG_COM = 0xFE
    private const val JPEG_SEG_LEN_MIN = 2
    private const val JPEG_SEG_HEADER_BYTES = 4
    private const val JPEG_SEG_LEN_LO_OFFSET = 3
    private const val JPEG_MAX_SEGMENT_SCAN = 512
    private const val STREAM_BUF_BYTES = 64 * 1024

    fun copyCleanScanData(
        jpegBytes: ByteArray,
        scanOffset: Int,
        out: OutputStream,
        stripDeviceMetadata: Boolean,
    ): Boolean {
        val state = ScanState(jpegBytes, scanOffset, out, stripDeviceMetadata)
        while (state.pos < jpegBytes.size && state.result == null) {
            if (state.inEntropy) state.stepEntropy() else state.stepMarker()
        }
        return state.result == true
    }

    private class ScanState(
        val bytes: ByteArray,
        var pos: Int,
        val out: OutputStream,
        val stripDeviceMetadata: Boolean,
        var inEntropy: Boolean = false,
        var result: Boolean? = null,
    ) {
        fun stepMarker() {
            if ((bytes[pos].toInt() and BYTE_MASK) != JPEG_MARKER_PREFIX) {
                result = false
                return
            }
            var markerPos = pos
            while (markerPos < bytes.size && (bytes[markerPos].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) {
                markerPos++
            }
            if (markerPos >= bytes.size) {
                result = false
                return
            }
            val marker = bytes[markerPos].toInt() and BYTE_MASK
            handleMarkerByte(markerPos, marker)
        }

        private fun handleMarkerByte(markerPos: Int, marker: Int) {
            val isStandalone = marker == 0x00 || marker == 0x01 || marker in JPEG_RST_START..JPEG_RST_END
            when {
                marker == JPEG_EOI -> {
                    out.write(bytes, pos, markerPos + 1 - pos)
                    result = true
                }
                isStandalone -> {
                    out.write(bytes, pos, markerPos + 1 - pos)
                    pos = markerPos + 1
                }
                else -> copyOrDropLengthSegment(markerPos, marker)
            }
        }

        private fun copyOrDropLengthSegment(markerPos: Int, marker: Int) {
            val lenPos = markerPos + 1
            if (lenPos + JPEG_SEG_LEN_MIN > bytes.size) {
                result = false
                return
            }
            val segLen = ((bytes[lenPos].toInt() and BYTE_MASK) shl SHIFT_8) or (bytes[lenPos + 1].toInt() and BYTE_MASK)
            val segEnd = lenPos + segLen
            if (segLen < JPEG_SEG_LEN_MIN || segEnd > bytes.size) {
                result = false
                return
            }
            val dropInterScan = marker == JPEG_COM ||
                marker in JPEG_APP1..JPEG_APP15 ||
                (stripDeviceMetadata && marker == JPEG_APP0)
            if (!dropInterScan) out.write(bytes, pos, segEnd - pos)
            pos = segEnd
            if (marker == JPEG_SOS) inEntropy = true
        }

        fun stepEntropy() {
            val nextFf = findNextMarkerOffset(pos)
            if (nextFf < 0) {
                out.write(bytes, pos, bytes.size - pos)
                result = false
                return
            }
            out.write(bytes, pos, nextFf - pos)
            val markerByteIdx = skipMarkerFill(nextFf)
            if (markerByteIdx >= bytes.size) {
                result = false
                return
            }
            val marker = bytes[markerByteIdx].toInt() and BYTE_MASK
            when {
                marker == 0x00 || marker in JPEG_RST_START..JPEG_RST_END -> {
                    out.write(bytes, nextFf, markerByteIdx + 1 - nextFf)
                    pos = markerByteIdx + 1
                }
                marker == JPEG_EOI -> {
                    out.write(bytes, nextFf, markerByteIdx + 1 - nextFf)
                    result = true
                }
                else -> {
                    pos = nextFf
                    inEntropy = false
                }
            }
        }

        private fun findNextMarkerOffset(start: Int): Int {
            for (i in start until bytes.size) {
                if ((bytes[i].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) return i
            }
            return -1
        }

        private fun skipMarkerFill(start: Int): Int {
            var i = start
            while (i < bytes.size && (bytes[i].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) i++
            return i
        }
    }

    /**
     * Reads JPEG header segments from [file] directly from disk without buffering the entire file
     * into RAM, filters segments via [onSegment], and streams the remaining scan data to [out].
     */
    fun streamRewriteJpeg(
        file: File,
        out: OutputStream,
        stripDeviceMetadata: Boolean,
        headerSegmentsOut: MutableList<ByteArray>,
        maxHeaderSegmentBytes: Int,
        onSegment: (marker: Int, segmentBytes: ByteArray, payloadStart: Int) -> Boolean,
        writeHeader: (OutputStream, List<ByteArray>) -> Unit,
    ): Boolean {
        BufferedInputStream(FileInputStream(file), STREAM_BUF_BYTES).use { input ->
            val b0 = input.read()
            val b1 = input.read()
            if (b0 != JPEG_MARKER_PREFIX || b1 != JPEG_SOI) return false
            val firstScanByte = readHeaderSegments(
                input = input,
                headerSegmentsOut = headerSegmentsOut,
                maxHeaderSegmentBytes = maxHeaderSegmentBytes,
                onSegment = onSegment,
            ) ?: return false
            out.write(JPEG_MARKER_PREFIX)
            out.write(JPEG_SOI)
            writeHeader(out, headerSegmentsOut)
            return streamCopyScanFromInput(firstScanByte, input, out, stripDeviceMetadata)
        }
    }

    private fun readHeaderSegments(
        input: BufferedInputStream,
        headerSegmentsOut: MutableList<ByteArray>,
        maxHeaderSegmentBytes: Int,
        onSegment: (Int, ByteArray, Int) -> Boolean,
    ): Int? {
        var totalHeaderBytes = 0
        var scanned = 0
        while (scanned < JPEG_MAX_SEGMENT_SCAN) {
            scanned++
            val marker = readNextMarkerByte(input) ?: return null
            if (marker == JPEG_SOS || marker == JPEG_EOI) return marker
            val isStandalone = marker == 0x00 || marker == 0x01 || marker in JPEG_RST_START..JPEG_RST_END
            if (!isStandalone) {
                val seg = readLengthSegmentBytes(input, marker) ?: return null
                totalHeaderBytes += seg.size
                if (totalHeaderBytes > maxHeaderSegmentBytes) return null
                if (onSegment(marker, seg, JPEG_SEG_LEN_MIN + JPEG_SEG_LEN_MIN)) {
                    headerSegmentsOut.add(seg)
                }
            }
        }
        return null
    }

    private fun readNextMarkerByte(input: BufferedInputStream): Int? {
        var b = input.read()
        if (b != JPEG_MARKER_PREFIX) return null
        while (b == JPEG_MARKER_PREFIX) b = input.read()
        return if (b < 0) null else b
    }

    private fun readLengthSegmentBytes(input: BufferedInputStream, marker: Int): ByteArray? {
        val hi = input.read()
        val lo = input.read()
        if (hi < 0 || lo < 0) return null
        val segLen = (hi shl SHIFT_8) or lo
        if (segLen < JPEG_SEG_LEN_MIN) return null
        val seg = ByteArray(JPEG_SEG_LEN_MIN + segLen)
        seg[0] = JPEG_MARKER_PREFIX.toByte()
        seg[1] = marker.toByte()
        seg[2] = hi.toByte()
        seg[JPEG_SEG_LEN_LO_OFFSET] = lo.toByte()
        return if (readFully(input, seg, JPEG_SEG_HEADER_BYTES, segLen - JPEG_SEG_LEN_MIN)) seg else null
    }

    private fun readFully(input: BufferedInputStream, buf: ByteArray, offset: Int, len: Int): Boolean {
        var readTotal = 0
        while (readTotal < len) {
            val n = input.read(buf, offset + readTotal, len - readTotal)
            if (n < 0) return false
            readTotal += n
        }
        return true
    }

    private fun streamCopyScanFromInput(
        initialMarker: Int,
        input: BufferedInputStream,
        out: OutputStream,
        stripDeviceMetadata: Boolean,
    ): Boolean {
        if (initialMarker == JPEG_EOI) {
            out.write(JPEG_MARKER_PREFIX)
            out.write(JPEG_EOI)
            return true
        }
        var marker: Int? = initialMarker
        var result: Boolean? = null
        while (result == null) {
            val cur = marker
            if (cur == null) {
                result = false
            } else if (cur == JPEG_EOI) {
                out.write(JPEG_MARKER_PREFIX)
                out.write(JPEG_EOI)
                result = true
            } else {
                val seg = readLengthSegmentBytes(input, cur)
                if (seg == null) {
                    result = false
                } else {
                    val drop = cur == JPEG_COM || cur in JPEG_APP1..JPEG_APP15 || (stripDeviceMetadata && cur == JPEG_APP0)
                    if (!drop) out.write(seg)
                    marker = if (cur == JPEG_SOS) copyEntropyUntilNextMarker(input, out) else readNextMarkerByte(input)
                }
            }
        }
        return result
    }

    private fun copyEntropyUntilNextMarker(input: BufferedInputStream, out: OutputStream): Int? {
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b != JPEG_MARKER_PREFIX) {
                out.write(b)
            } else {
                var ffCount = 1
                var next = input.read()
                while (next == JPEG_MARKER_PREFIX) {
                    ffCount++
                    next = input.read()
                }
                if (next < 0) return null
                if (next == 0x00 || next in JPEG_RST_START..JPEG_RST_END) {
                    repeat(ffCount) { out.write(JPEG_MARKER_PREFIX) }
                    out.write(next)
                } else {
                    return next
                }
            }
        }
    }
}
