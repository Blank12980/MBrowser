package app.mbrowser.engine

import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

internal object JpegExifTiffParser {
    const val BYTE_MASK = 0xFF
    const val LONG_BYTE_MASK = 0xFFL
    const val SHIFT_8 = 8
    const val SHIFT_16 = 16
    const val SHIFT_24 = 24
    const val BYTE_OFFSET_3 = 3
    const val BYTE_OFFSET_4 = 4
    const val JPEG_MARKER_PREFIX = 0xFF
    const val JPEG_APP1 = 0xE1
    const val JPEG_SEG_LEN_MIN = 2

    const val EXIF_HEADER_LEN = 6
    const val EXIF_MIN_APP1_LEN = 14
    const val TIFF_MAGIC = 0x002A
    const val TIFF_HEADER_BYTES = 8
    const val IFD_ENTRY_BYTES = 12
    const val IFD_OVERHEAD_BYTES = 6 // 2-byte count + 4-byte next IFD
    const val TIFF_TYPE_BYTE = 1
    const val TIFF_TYPE_ASCII = 2
    const val TIFF_TYPE_SHORT = 3
    const val TIFF_TYPE_LONG = 4
    const val TIFF_TYPE_RATIONAL = 5

    const val TIFF_TAG_ORIENTATION = 0x0112
    const val TIFF_TAG_GPS_IFD = 0x8825
    const val GPS_TAG_VERSION = 0x0000
    const val GPS_TAG_LAT_REF = 0x0001
    const val GPS_TAG_LAT = 0x0002
    const val GPS_TAG_LON_REF = 0x0003
    const val GPS_TAG_LON = 0x0004
    const val GPS_VERSION_MAJOR = 2
    const val GPS_VERSION_MINOR = 3
    const val GPS_ENTRY_COUNT = 5
    const val GPS_RATIONAL_COMPONENTS = 3
    const val GPS_COORD_ARRAY_BYTES = 24
    const val ORIENTATION_MAX = 8
    const val TAG_VAL_OFFSET = 8
    const val TAG_COUNT_OFFSET = 4

    const val DMS_MINUTES_PER_HOUR = 60.0
    const val DMS_SECONDS_PER_HOUR = 3600.0
    const val DMS_SEC_SCALE = 10_000.0
    const val DMS_SEC_SCALE_INT = 10_000
    const val DMS_SEC_ROLLOVER = 600_000
    const val DMS_MIN_PER_DEG = 60

    fun readTiffU16(data: ByteArray, offset: Int, bigEndian: Boolean): Int =
        if (bigEndian) {
            ((data[offset].toInt() and BYTE_MASK) shl SHIFT_8) or (data[offset + 1].toInt() and BYTE_MASK)
        } else {
            (data[offset].toInt() and BYTE_MASK) or ((data[offset + 1].toInt() and BYTE_MASK) shl SHIFT_8)
        }

    private fun readTiffU32(data: ByteArray, offset: Int, bigEndian: Boolean): Long =
        if (bigEndian) {
            ((data[offset].toLong() and LONG_BYTE_MASK) shl SHIFT_24) or
                ((data[offset + 1].toLong() and LONG_BYTE_MASK) shl SHIFT_16) or
                ((data[offset + 2].toLong() and LONG_BYTE_MASK) shl SHIFT_8) or
                (data[offset + BYTE_OFFSET_3].toLong() and LONG_BYTE_MASK)
        } else {
            (data[offset].toLong() and LONG_BYTE_MASK) or
                ((data[offset + 1].toLong() and LONG_BYTE_MASK) shl SHIFT_8) or
                ((data[offset + 2].toLong() and LONG_BYTE_MASK) shl SHIFT_16) or
                ((data[offset + BYTE_OFFSET_3].toLong() and LONG_BYTE_MASK) shl SHIFT_24)
        }

    fun isExifApp1Payload(payload: ByteArray): Boolean =
        payload.size >= EXIF_MIN_APP1_LEN &&
            payload[0] == 'E'.code.toByte() &&
            payload[1] == 'x'.code.toByte() &&
            payload[2] == 'i'.code.toByte() &&
            payload[BYTE_OFFSET_3] == 'f'.code.toByte() &&
            payload[BYTE_OFFSET_4] == 0.toByte() &&
            payload[EXIF_HEADER_LEN - 1] == 0.toByte()

    fun parseTiffEndianness(payload: ByteArray): Boolean? = when {
        payload.size < EXIF_MIN_APP1_LEN -> null
        payload[EXIF_HEADER_LEN] == 'M'.code.toByte() && payload[EXIF_HEADER_LEN + 1] == 'M'.code.toByte() -> true
        payload[EXIF_HEADER_LEN] == 'I'.code.toByte() && payload[EXIF_HEADER_LEN + 1] == 'I'.code.toByte() -> false
        else -> null
    }

    fun readTiffU32Bounded(data: ByteArray, offset: Int, bigEndian: Boolean): Int? {
        if (offset < 0 || offset + BYTE_OFFSET_4 > data.size) return null
        val u32 = readTiffU32(data, offset, bigEndian)
        return if (u32 > Int.MAX_VALUE.toLong() - EXIF_HEADER_LEN - IFD_ENTRY_BYTES) null else u32.toInt()
    }

    fun parseOrientationFromExifPayload(payload: ByteArray): Int? {
        if (!isExifApp1Payload(payload)) return null
        val bigEndian = parseTiffEndianness(payload) ?: return null
        if (readTiffU16(payload, EXIF_HEADER_LEN + 2, bigEndian) != TIFF_MAGIC) return null
        val ifd0Rel = readTiffU32Bounded(payload, EXIF_HEADER_LEN + TAG_COUNT_OFFSET, bigEndian) ?: return null
        val ifd0 = EXIF_HEADER_LEN + ifd0Rel
        if (ifd0Rel < TIFF_HEADER_BYTES || ifd0 + 2 > payload.size) return null
        val count = readTiffU16(payload, ifd0, bigEndian)
        for (i in 0 until count) {
            val entry = ifd0 + 2 + i * IFD_ENTRY_BYTES
            if (entry + IFD_ENTRY_BYTES > payload.size) break
            val isOrientation = readTiffU16(payload, entry, bigEndian) == TIFF_TAG_ORIENTATION &&
                readTiffU16(payload, entry + 2, bigEndian) == TIFF_TYPE_SHORT &&
                readTiffU32(payload, entry + TAG_COUNT_OFFSET, bigEndian) == 1L
            if (isOrientation) {
                val orient = readTiffU16(payload, entry + TAG_VAL_OFFSET, bigEndian)
                if (orient in 1..ORIENTATION_MAX) return orient
            }
        }
        return null
    }

    private fun toDmsRationals(coordAbs: Double): List<Pair<Int, Int>> {
        val clamped = coordAbs.coerceAtLeast(0.0)
        val deg = floor(clamped).toInt()
        val minFloat = (clamped - deg) * DMS_MINUTES_PER_HOUR
        var min = floor(minFloat).toInt()
        var secScaled = ((minFloat - min) * DMS_MINUTES_PER_HOUR * DMS_SEC_SCALE).roundToLong().toInt()
        if (secScaled >= DMS_SEC_ROLLOVER) {
            secScaled -= DMS_SEC_ROLLOVER
            min += 1
        }
        return if (min >= DMS_MIN_PER_DEG) {
            listOf((deg + 1) to 1, 0 to 1, 0 to DMS_SEC_SCALE_INT)
        } else {
            listOf(deg to 1, min to 1, secScaled to DMS_SEC_SCALE_INT)
        }
    }

    private class TiffStreamWriter {
        private val buf = ByteArrayOutputStream()

        fun writeByte(b: Int) = buf.write(b)

        fun writeU16(v: Int) {
            buf.write((v ushr SHIFT_8) and BYTE_MASK)
            buf.write(v and BYTE_MASK)
        }

        fun writeU32(v: Long) {
            buf.write(((v ushr SHIFT_24) and LONG_BYTE_MASK).toInt())
            buf.write(((v ushr SHIFT_16) and LONG_BYTE_MASK).toInt())
            buf.write(((v ushr SHIFT_8) and LONG_BYTE_MASK).toInt())
            buf.write((v and LONG_BYTE_MASK).toInt())
        }

        fun writeShortEntry(tag: Int, value: Int) {
            writeU16(tag)
            writeU16(TIFF_TYPE_SHORT)
            writeU32(1L)
            writeU16(value)
            writeU16(0)
        }

        fun writeLongEntry(tag: Int, value: Long) {
            writeU16(tag)
            writeU16(TIFF_TYPE_LONG)
            writeU32(1L)
            writeU32(value)
        }

        fun writeRationalPointerEntry(tag: Int, offset: Long) {
            writeU16(tag)
            writeU16(TIFF_TYPE_RATIONAL)
            writeU32(GPS_RATIONAL_COMPONENTS.toLong())
            writeU32(offset)
        }

        fun writeAsciiInlineEntry(tag: Int, c0: Char) {
            writeU16(tag)
            writeU16(TIFF_TYPE_ASCII)
            writeU32(2L)
            buf.write(c0.code and BYTE_MASK)
            buf.write(0)
            buf.write(0)
            buf.write(0)
        }

        fun writeBytes4Entry(tag: Int, b0: Int, b1: Int, b2: Int, b3: Int) {
            writeU16(tag)
            writeU16(TIFF_TYPE_BYTE)
            writeU32(TAG_COUNT_OFFSET.toLong())
            buf.write(b0)
            buf.write(b1)
            buf.write(b2)
            buf.write(b3)
        }

        fun writeRationals(coordAbs: Double) {
            for ((num, den) in toDmsRationals(coordAbs)) {
                writeU32(num.toLong())
                writeU32(den.toLong())
            }
        }

        fun toByteArray(): ByteArray = buf.toByteArray()
    }

    fun buildCleanApp1Segment(orientation: Int, location: EffectiveCameraLocation?): ByteArray {
        val writer = TiffStreamWriter()
        writer.writeByte('M'.code)
        writer.writeByte('M'.code)
        writer.writeU16(TIFF_MAGIC)
        writer.writeU32(TIFF_HEADER_BYTES.toLong())

        val ifd0Count = if (location != null) 2 else 1
        val ifd0Size = IFD_OVERHEAD_BYTES + ifd0Count * IFD_ENTRY_BYTES
        val gpsIfdOffset = TIFF_HEADER_BYTES + ifd0Size

        writer.writeU16(ifd0Count)
        writer.writeShortEntry(TIFF_TAG_ORIENTATION, orientation.coerceIn(1, ORIENTATION_MAX))
        if (location != null) writer.writeLongEntry(TIFF_TAG_GPS_IFD, gpsIfdOffset.toLong())
        writer.writeU32(0L)

        if (location != null) {
            val gpsIfdSize = IFD_OVERHEAD_BYTES + GPS_ENTRY_COUNT * IFD_ENTRY_BYTES
            val latDataOffset = gpsIfdOffset + gpsIfdSize
            val lonDataOffset = latDataOffset + GPS_COORD_ARRAY_BYTES
            writer.writeU16(GPS_ENTRY_COUNT)
            writer.writeBytes4Entry(GPS_TAG_VERSION, GPS_VERSION_MAJOR, GPS_VERSION_MINOR, 0, 0)
            writer.writeAsciiInlineEntry(GPS_TAG_LAT_REF, if (location.latitude >= 0.0) 'N' else 'S')
            writer.writeRationalPointerEntry(GPS_TAG_LAT, latDataOffset.toLong())
            writer.writeAsciiInlineEntry(GPS_TAG_LON_REF, if (location.longitude >= 0.0) 'E' else 'W')
            writer.writeRationalPointerEntry(GPS_TAG_LON, lonDataOffset.toLong())
            writer.writeU32(0L)
            writer.writeRationals(abs(location.latitude))
            writer.writeRationals(abs(location.longitude))
        }

        val tiffBytes = writer.toByteArray()
        val segLen = JPEG_SEG_LEN_MIN + EXIF_HEADER_LEN + tiffBytes.size
        return ByteArrayOutputStream(JPEG_SEG_LEN_MIN + segLen).apply {
            write(JPEG_MARKER_PREFIX)
            write(JPEG_APP1)
            write((segLen ushr SHIFT_8) and BYTE_MASK)
            write(segLen and BYTE_MASK)
            write('E'.code)
            write('x'.code)
            write('i'.code)
            write('f'.code)
            write(0)
            write(0)
            write(tiffBytes)
        }.toByteArray()
    }


    fun findGpsIfdPointer(payload: ByteArray, ifd0: Int, bigEndian: Boolean): Int? {
        if (ifd0 < 0 || ifd0 + 2 > payload.size) return null
        val count0 = readTiffU16(payload, ifd0, bigEndian)
        for (i in 0 until count0) {
            val entry = ifd0 + 2 + i * IFD_ENTRY_BYTES
            if (entry + IFD_ENTRY_BYTES > payload.size) break
            if (readTiffU16(payload, entry, bigEndian) == TIFF_TAG_GPS_IFD) {
                return readTiffU32Bounded(payload, entry + TAG_VAL_OFFSET, bigEndian)
            }
        }
        return null
    }

    fun parseGpsCoordsFromIfd(payload: ByteArray, gpsOffset: Int, bigEndian: Boolean): Pair<Double, Double>? {
        val gpsCount = readTiffU16(payload, gpsOffset, bigEndian)
        var latRef: Char? = null
        var lonRef: Char? = null
        var latOffset: Int? = null
        var lonOffset: Int? = null
        for (i in 0 until gpsCount) {
            val entry = gpsOffset + 2 + i * IFD_ENTRY_BYTES
            if (entry + IFD_ENTRY_BYTES > payload.size) break
            when (readTiffU16(payload, entry, bigEndian)) {
                GPS_TAG_LAT_REF -> latRef = (payload[entry + TAG_VAL_OFFSET].toInt() and BYTE_MASK).toChar()
                GPS_TAG_LAT -> latOffset = readTiffU32Bounded(payload, entry + TAG_VAL_OFFSET, bigEndian)
                    ?.let { EXIF_HEADER_LEN + it }
                GPS_TAG_LON_REF -> lonRef = (payload[entry + TAG_VAL_OFFSET].toInt() and BYTE_MASK).toChar()
                GPS_TAG_LON -> lonOffset = readTiffU32Bounded(payload, entry + TAG_VAL_OFFSET, bigEndian)
                    ?.let { EXIF_HEADER_LEN + it }
            }
        }
        val lat = if (latOffset != null && latRef != null) readCoordRationals(payload, latOffset, latRef, bigEndian) else null
        val lon = if (lonOffset != null && lonRef != null) readCoordRationals(payload, lonOffset, lonRef, bigEndian) else null
        return if (lat != null && lon != null) lat to lon else null
    }

    private fun readCoordRationals(payload: ByteArray, offset: Int, ref: Char, bigEndian: Boolean): Double? {
        if (offset < 0 || offset + GPS_COORD_ARRAY_BYTES > payload.size) return null
        val nums = DoubleArray(GPS_RATIONAL_COMPONENTS)
        for (idx in 0 until GPS_RATIONAL_COMPONENTS) {
            val pos = offset + idx * TIFF_HEADER_BYTES
            val den = readTiffU32(payload, pos + TAG_COUNT_OFFSET, bigEndian).toDouble()
            if (den == 0.0) return null
            nums[idx] = readTiffU32(payload, pos, bigEndian).toDouble() / den
        }
        val absVal = nums[0] + nums[1] / DMS_MINUTES_PER_HOUR + nums[2] / DMS_SECONDS_PER_HOUR
        return if (ref == 'S' || ref == 'W') -absVal else absVal
    }

}
