package app.mbrowser.engine

import androidx.exifinterface.media.ExifInterface
import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

internal object JpegExifMetadataCodec {
    private const val BYTE_MASK = 0xFF
    private const val LONG_BYTE_MASK = 0xFFL
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val BYTE_OFFSET_3 = 3
    private const val BYTE_OFFSET_4 = 4

    private const val JPEG_MARKER_PREFIX = 0xFF
    private const val JPEG_SOI = 0xD8
    private const val JPEG_EOI = 0xD9
    private const val JPEG_SOS = 0xDA
    private const val JPEG_RST_START = 0xD0
    private const val JPEG_RST_END = 0xD7
    private const val JPEG_APP0 = 0xE0
    private const val JPEG_APP1 = 0xE1
    private const val JPEG_APP2 = 0xE2
    private const val JPEG_APP13 = 0xED
    private const val JPEG_COM = 0xFE
    private const val JPEG_FRAME_START = 0xC0
    private const val JPEG_FRAME_END = 0xCF
    private const val JPEG_DQT = 0xDB
    private const val JPEG_EXP = 0xDF
    private const val JPEG_MIN_FILE_BYTES = 4
    private const val JPEG_SEG_LEN_MIN = 2
    private const val JPEG_MAX_SEGMENT_SCAN = 512

    private const val EXIF_HEADER_LEN = 6
    private const val EXIF_MIN_APP1_LEN = 14
    private const val TIFF_MAGIC = 0x002A
    private const val TIFF_HEADER_BYTES = 8
    private const val IFD_ENTRY_BYTES = 12
    private const val IFD_OVERHEAD_BYTES = 6 // 2-byte count + 4-byte next IFD
    private const val TIFF_TYPE_BYTE = 1
    private const val TIFF_TYPE_ASCII = 2
    private const val TIFF_TYPE_SHORT = 3
    private const val TIFF_TYPE_LONG = 4
    private const val TIFF_TYPE_RATIONAL = 5

    private const val TIFF_TAG_ORIENTATION = 0x0112
    private const val TIFF_TAG_GPS_IFD = 0x8825
    private const val GPS_TAG_VERSION = 0x0000
    private const val GPS_TAG_LAT_REF = 0x0001
    private const val GPS_TAG_LAT = 0x0002
    private const val GPS_TAG_LON_REF = 0x0003
    private const val GPS_TAG_LON = 0x0004
    private const val GPS_VERSION_MAJOR = 2
    private const val GPS_VERSION_MINOR = 3
    private const val GPS_ENTRY_COUNT = 5
    private const val GPS_RATIONAL_COMPONENTS = 3
    private const val GPS_COORD_ARRAY_BYTES = 24
    private const val ORIENTATION_MAX = 8
    private const val TAG_VAL_OFFSET = 8
    private const val TAG_COUNT_OFFSET = 4

    private const val DMS_MINUTES_PER_HOUR = 60.0
    private const val DMS_SECONDS_PER_HOUR = 3600.0
    private const val DMS_SEC_SCALE = 10_000.0
    private const val DMS_SEC_SCALE_INT = 10_000
    private const val DMS_SEC_ROLLOVER = 600_000
    private const val DMS_MIN_PER_DEG = 60

    private val ALL_GPS_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
    )

    private fun readTiffU16(data: ByteArray, offset: Int, bigEndian: Boolean): Int =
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

    private fun isExifApp1Payload(payload: ByteArray): Boolean =
        payload.size >= EXIF_MIN_APP1_LEN &&
            payload[0] == 'E'.code.toByte() &&
            payload[1] == 'x'.code.toByte() &&
            payload[2] == 'i'.code.toByte() &&
            payload[BYTE_OFFSET_3] == 'f'.code.toByte() &&
            payload[BYTE_OFFSET_4] == 0.toByte() &&
            payload[EXIF_HEADER_LEN - 1] == 0.toByte()

    private fun parseTiffEndianness(payload: ByteArray): Boolean? = when {
        payload.size < EXIF_MIN_APP1_LEN -> null
        payload[EXIF_HEADER_LEN] == 'M'.code.toByte() && payload[EXIF_HEADER_LEN + 1] == 'M'.code.toByte() -> true
        payload[EXIF_HEADER_LEN] == 'I'.code.toByte() && payload[EXIF_HEADER_LEN + 1] == 'I'.code.toByte() -> false
        else -> null
    }

    private fun readTiffU32Bounded(data: ByteArray, offset: Int, bigEndian: Boolean): Int? {
        if (offset < 0 || offset + BYTE_OFFSET_4 > data.size) return null
        val u32 = readTiffU32(data, offset, bigEndian)
        return if (u32 > Int.MAX_VALUE.toLong() - EXIF_HEADER_LEN - IFD_ENTRY_BYTES) null else u32.toInt()
    }

    private fun parseOrientationFromExifPayload(payload: ByteArray): Int? {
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

    private fun buildCleanApp1Segment(orientation: Int, location: EffectiveCameraLocation?): ByteArray {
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

    private fun isJpegHeaderStart(jpegBytes: ByteArray): Boolean =
        jpegBytes.size >= JPEG_MIN_FILE_BYTES &&
            (jpegBytes[0].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX &&
            (jpegBytes[1].toInt() and BYTE_MASK) == JPEG_SOI

    private data class JpegSegmentParseResult(
        val scanOffset: Int,
        val preservedOrientation: Int?,
        val keptSegments: List<ByteArray>,
    )

    private sealed interface JpegSegmentStep {
        data object SkipMarker : JpegSegmentStep
        data class TerminateScan(val offset: Int) : JpegSegmentStep
        data class AppSegment(val marker: Int, val segStart: Int, val payloadStart: Int, val payloadEnd: Int) : JpegSegmentStep
    }

    private fun readNextJpegSegmentStep(jpegBytes: ByteArray, startPos: Int): JpegSegmentStep? {
        if ((jpegBytes[startPos].toInt() and BYTE_MASK) != JPEG_MARKER_PREFIX) return null
        var pos = startPos
        while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) pos++
        if (pos >= jpegBytes.size) return null
        val marker = jpegBytes[pos++].toInt() and BYTE_MASK
        val isStandalone = marker == 0x00 || marker == 0x01 || marker in JPEG_RST_START..JPEG_RST_END
        val isEnd = marker == JPEG_EOI || marker == JPEG_SOS
        return when {
            isStandalone -> JpegSegmentStep.SkipMarker
            isEnd -> JpegSegmentStep.TerminateScan(pos - JPEG_SEG_LEN_MIN)
            pos + JPEG_SEG_LEN_MIN > jpegBytes.size -> null
            else -> readLengthSegment(jpegBytes, marker, pos)
        }
    }

    private fun readLengthSegment(jpegBytes: ByteArray, marker: Int, lenPos: Int): JpegSegmentStep? {
        val segLen = ((jpegBytes[lenPos].toInt() and BYTE_MASK) shl SHIFT_8) or (jpegBytes[lenPos + 1].toInt() and BYTE_MASK)
        if (segLen < JPEG_SEG_LEN_MIN || lenPos + segLen > jpegBytes.size) return null
        return JpegSegmentStep.AppSegment(marker, lenPos - JPEG_SEG_LEN_MIN, lenPos + JPEG_SEG_LEN_MIN, lenPos + segLen)
    }

    private fun advancePastMarkerBytes(jpegBytes: ByteArray, startPos: Int): Int {
        var pos = startPos
        while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) pos++
        return (pos + 1).coerceAtMost(jpegBytes.size)
    }

    private fun scanJpegSegmentsForSanitize(
        jpegBytes: ByteArray,
        stripDeviceMetadata: Boolean,
        keepExifApp1: Boolean = false,
    ): JpegSegmentParseResult? {
        var preservedOrientation: Int? = null
        val kept = mutableListOf<ByteArray>()
        var pos = JPEG_SEG_LEN_MIN
        var scanOffset = -1
        var failed = false

        var count = 0
        while (shouldContinueJpegScan(pos, jpegBytes.size, scanOffset, failed, count)) {
            count++
            when (val step = readNextJpegSegmentStep(jpegBytes, pos)) {
                null -> failed = true
                JpegSegmentStep.SkipMarker -> pos = advancePastMarkerBytes(jpegBytes, pos)
                is JpegSegmentStep.TerminateScan -> scanOffset = step.offset
                is JpegSegmentStep.AppSegment -> {
                    preservedOrientation = collectSegmentIfKept(
                        jpegBytes, step.marker, step.segStart, step.payloadStart, step.payloadEnd,
                        stripDeviceMetadata, keepExifApp1, preservedOrientation, kept,
                    )
                    pos = step.payloadEnd
                }
            }
        }
        return if (!failed && scanOffset >= 0) JpegSegmentParseResult(scanOffset, preservedOrientation, kept) else null
    }

    private fun shouldContinueJpegScan(
        pos: Int,
        totalSize: Int,
        scanOffset: Int,
        failed: Boolean,
        count: Int,
    ): Boolean = pos < totalSize && scanOffset < 0 && !failed && count < JPEG_MAX_SEGMENT_SCAN

    private fun isAllowedSanitizedMarker(marker: Int): Boolean =
        marker in JPEG_FRAME_START..JPEG_FRAME_END ||
            marker in JPEG_DQT..JPEG_EXP ||
            marker == JPEG_APP0 ||
            marker == JPEG_APP2

    private fun hasLocationSensitiveXmpOrIptc(payload: ByteArray): Boolean {
        val text = String(payload, Charsets.ISO_8859_1).lowercase()
        return "exif:gps" in text ||
            "gpslatitude" in text ||
            "gpslongitude" in text ||
            "photoshop:city" in text ||
            "photoshop:country" in text ||
            "iptc4xmp" in text ||
            "http://ns.adobe.com/xap/" in text ||
            "8bim" in text
    }

    private fun collectSegmentIfKept(
        jpegBytes: ByteArray,
        marker: Int,
        segmentStart: Int,
        payloadStart: Int,
        payloadEnd: Int,
        stripDeviceMetadata: Boolean,
        keepExifApp1: Boolean,
        preservedOrientation: Int?,
        kept: MutableList<ByteArray>,
    ): Int? {
        var nextOrientation = preservedOrientation
        when {
            marker == JPEG_APP1 -> {
                val payload = jpegBytes.copyOfRange(payloadStart, payloadEnd)
                if (nextOrientation == null) nextOrientation = parseOrientationFromExifPayload(payload)
                val safeXmp = !hasLocationSensitiveXmpOrIptc(payload)
                val keepExif = keepExifApp1 || !isExifApp1Payload(payload)
                if (!stripDeviceMetadata && safeXmp && keepExif) {
                    kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
                }
            }
            marker == JPEG_APP13 -> {
                val payload = jpegBytes.copyOfRange(payloadStart, payloadEnd)
                if (!stripDeviceMetadata && !hasLocationSensitiveXmpOrIptc(payload)) {
                    kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
                }
            }
            stripDeviceMetadata -> if (isAllowedSanitizedMarker(marker)) {
                kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
            }
            else -> kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
        }
        return nextOrientation
    }

    private fun findScanEoiEnd(jpegBytes: ByteArray, scanOffset: Int): Int {
        if (scanOffset + 1 >= jpegBytes.size) return jpegBytes.size
        val firstMarker = jpegBytes[scanOffset + 1].toInt() and BYTE_MASK
        if (firstMarker == JPEG_EOI) return (scanOffset + JPEG_SEG_LEN_MIN).coerceAtMost(jpegBytes.size)
        var pos = scanOffset + JPEG_SEG_LEN_MIN
        if (firstMarker == JPEG_SOS && pos + JPEG_SEG_LEN_MIN <= jpegBytes.size) {
            val sosLen = ((jpegBytes[pos].toInt() and BYTE_MASK) shl SHIFT_8) or (jpegBytes[pos + 1].toInt() and BYTE_MASK)
            if (sosLen >= JPEG_SEG_LEN_MIN && pos + sosLen <= jpegBytes.size) {
                pos += sosLen
            }
        }
        var eoiEnd: Int? = null
        while (pos + 1 < jpegBytes.size && eoiEnd == null) {
            if ((jpegBytes[pos].toInt() and BYTE_MASK) != JPEG_MARKER_PREFIX) {
                pos++
            } else {
                var nextPos = pos + 1
                while (nextPos < jpegBytes.size && (jpegBytes[nextPos].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) {
                    nextPos++
                }
                if (nextPos >= jpegBytes.size) {
                    pos = nextPos
                } else if ((jpegBytes[nextPos].toInt() and BYTE_MASK) == JPEG_EOI) {
                    eoiEnd = (nextPos + 1).coerceAtMost(jpegBytes.size)
                } else {
                    pos = nextPos + 1
                }
            }
        }
        return eoiEnd ?: jpegBytes.size
    }

    fun sanitizeJpegBytes(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray =
        sanitizeJpegBytesOrNull(jpegBytes, config) ?: jpegBytes

    fun sanitizeJpegBytesOrNull(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray? {
        if (!isJpegHeaderStart(jpegBytes)) return null
        val parsed = scanJpegSegmentsForSanitize(jpegBytes, config.stripDeviceMetadata) ?: return null
        val effectiveLoc = CameraMetadataEngine.resolveEffectiveLocation(config)
        val app1 = buildCleanApp1Segment(parsed.preservedOrientation ?: 1, effectiveLoc)
        val scanEnd = findScanEoiEnd(jpegBytes, parsed.scanOffset)

        val out = ByteArrayOutputStream(scanEnd + app1.size)
        out.write(JPEG_MARKER_PREFIX)
        out.write(JPEG_SOI)
        val hasApp0First = parsed.keptSegments.firstOrNull()?.let { it.size >= 2 && (it[1].toInt() and BYTE_MASK) == JPEG_APP0 } == true
        var insertedExif = false
        if (!hasApp0First) {
            out.write(app1)
            insertedExif = true
        }
        for (seg in parsed.keptSegments) {
            out.write(seg)
            if (!insertedExif && seg.size >= 2 && (seg[1].toInt() and BYTE_MASK) == JPEG_APP0) {
                out.write(app1)
                insertedExif = true
            }
        }
        out.write(jpegBytes, parsed.scanOffset, scanEnd - parsed.scanOffset)
        return out.toByteArray()
    }

    fun applyPhotoMetadataToFile(file: File, config: CameraPrivacyConfig): Boolean {
        if (!file.isFile || file.length() < JPEG_MIN_FILE_BYTES) return false
        if (config.stripDeviceMetadata) {
            val raw = runCatching { file.readBytes() }.getOrNull() ?: return false
            val sanitized = sanitizeJpegBytesOrNull(raw, config) ?: return false
            return atomicWriteBytes(file, sanitized)
        }
        val exifUpdated = runCatching {
            val exif = ExifInterface(file)
            ALL_GPS_EXIF_TAGS.forEach { exif.setAttribute(it, null) }
            CameraMetadataEngine.resolveEffectiveLocation(config)?.let { loc ->
                exif.setLatLong(loc.latitude, loc.longitude)
            }
            exif.saveAttributes()
            true
        }.getOrDefault(false)
        if (!exifUpdated) return false
        val stripped = stripXmpIptcAndTrailingAfterEoi(file)
        return stripped
    }

    private fun stripXmpIptcAndTrailingAfterEoi(file: File): Boolean {
        val jpegBytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        if (!isJpegHeaderStart(jpegBytes)) return false
        val parsed = scanJpegSegmentsForSanitize(
            jpegBytes,
            stripDeviceMetadata = false,
            keepExifApp1 = true,
        ) ?: return false
        val scanEnd = findScanEoiEnd(jpegBytes, parsed.scanOffset)
        val out = ByteArrayOutputStream(scanEnd)
        out.write(JPEG_MARKER_PREFIX)
        out.write(JPEG_SOI)
        for (seg in parsed.keptSegments) {
            out.write(seg)
        }
        out.write(jpegBytes, parsed.scanOffset, scanEnd - parsed.scanOffset)
        return atomicWriteBytes(file, out.toByteArray())
    }

    private fun atomicWriteBytes(file: File, bytes: ByteArray): Boolean {
        val tmp = File(file.parentFile, "${file.name}.meta.tmp")
        return runCatching {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrElse {
            tmp.delete()
            false
        }
    }

    fun extractJpegOrientation(jpegBytes: ByteArray): Int {
        val app1 = findExifApp1Payload(jpegBytes) ?: return 1
        return parseOrientationFromExifPayload(app1) ?: 1
    }

    fun extractJpegGpsLocation(jpegBytes: ByteArray): Pair<Double, Double>? {
        val payload = findExifApp1Payload(jpegBytes) ?: return null
        val bigEndian = parseTiffEndianness(payload) ?: return null
        val ifd0Rel = readTiffU32Bounded(payload, EXIF_HEADER_LEN + TAG_COUNT_OFFSET, bigEndian) ?: return null
        val ifd0 = EXIF_HEADER_LEN + ifd0Rel
        val gpsRel = findGpsIfdPointer(payload, ifd0, bigEndian) ?: return null
        val gpsOffset = EXIF_HEADER_LEN + gpsRel
        if (gpsOffset + 2 > payload.size) return null
        return parseGpsCoordsFromIfd(payload, gpsOffset, bigEndian)
    }

    private fun findGpsIfdPointer(payload: ByteArray, ifd0: Int, bigEndian: Boolean): Int? {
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

    private fun parseGpsCoordsFromIfd(payload: ByteArray, gpsOffset: Int, bigEndian: Boolean): Pair<Double, Double>? {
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

    private fun findExifApp1Payload(jpegBytes: ByteArray): ByteArray? {
        if (!isJpegHeaderStart(jpegBytes)) return null
        var pos = JPEG_SEG_LEN_MIN
        var found: ByteArray? = null
        var stop = false
        while (pos < jpegBytes.size && !stop) {
            when (val step = readNextJpegSegmentStep(jpegBytes, pos)) {
                null, is JpegSegmentStep.TerminateScan -> stop = true
                JpegSegmentStep.SkipMarker -> pos = advancePastMarkerBytes(jpegBytes, pos)
                is JpegSegmentStep.AppSegment -> {
                    val candidate = if (step.marker == JPEG_APP1) jpegBytes.copyOfRange(step.payloadStart, step.payloadEnd) else null
                    if (candidate != null && isExifApp1Payload(candidate)) {
                        found = candidate
                        stop = true
                    } else {
                        pos = step.payloadEnd
                    }
                }
            }
        }
        return found
    }
}
