package app.mbrowser.engine

import androidx.exifinterface.media.ExifInterface
import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream
import java.io.File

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
    private const val JPEG_APP3 = 0xE3
    private const val JPEG_APP11 = 0xEB
    private const val JPEG_APP13 = 0xED
    private const val JPEG_APP15 = 0xEF
    private const val JPEG_COM = 0xFE
    private const val JPEG_FRAME_START = 0xC0
    private const val JPEG_FRAME_END = 0xCF
    private const val JPEG_DQT = 0xDB
    private const val JPEG_EXP = 0xDF
    private const val JPEG_MIN_FILE_BYTES = 4
    private const val JPEG_SEG_LEN_MIN = 2
    private const val JPEG_MAX_SEGMENT_SCAN = 512
    private const val MAX_JPEG_FILE_BYTES = 64L * 1024L * 1024L
    private const val MAX_JPEG_HEADER_BYTES = 16 * 1024 * 1024
    private const val JFIF_HEADER_LEN = 5
    private const val STREAM_COPY_BUF_BYTES = 64 * 1024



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
            marker in JPEG_DQT..JPEG_EXP

    private fun isJfifApp0Payload(payload: ByteArray): Boolean =
        payload.size >= JFIF_HEADER_LEN &&
            payload[0] == 'J'.code.toByte() &&
            payload[1] == 'F'.code.toByte() &&
            payload[2] == 'I'.code.toByte() &&
            payload[BYTE_OFFSET_3] == 'F'.code.toByte() &&
            payload[BYTE_OFFSET_4] == 0.toByte()

    private fun hasLocationSensitiveXmpOrIptc(payload: ByteArray): Boolean {
        val candidates = listOf(
            String(payload, Charsets.ISO_8859_1).lowercase(),
            String(payload, Charsets.UTF_16LE).lowercase(),
            String(payload, Charsets.UTF_16BE).lowercase(),
        )
        return candidates.any { text ->
            "exif:gps" in text ||
                "gpslatitude" in text ||
                "gpslongitude" in text ||
                "photoshop:city" in text ||
                "photoshop:country" in text ||
                "iptc4xmp" in text ||
                "http://ns.adobe.com/xap/" in text ||
                "http://ns.adobe.com/xmp/extension/" in text ||
                "8bim" in text ||
                "jumb" in text ||
                "c2pa" in text
        }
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
        val payload = jpegBytes.copyOfRange(payloadStart, payloadEnd)
        when {
            marker == JPEG_APP1 -> {
                val isExif = JpegExifTiffParser.isExifApp1Payload(payload)
                if (isExif && nextOrientation == null) nextOrientation = JpegExifTiffParser.parseOrientationFromExifPayload(payload)
                val keep = when {
                    stripDeviceMetadata -> false
                    isExif -> keepExifApp1
                    else -> !hasLocationSensitiveXmpOrIptc(payload)
                }
                if (keep) kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
            }
            marker == JPEG_APP0 -> {
                if (isJfifApp0Payload(payload)) kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
            }
            stripDeviceMetadata -> {
                if (isAllowedSanitizedMarker(marker)) kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
            }
            marker == JPEG_APP11 || marker == JPEG_APP13 || marker == JPEG_COM -> Unit
            marker in JPEG_APP2..JPEG_APP15 -> {
                if (!hasLocationSensitiveXmpOrIptc(payload) && marker != JPEG_APP3) {
                    kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
                }
            }
            else -> kept.add(jpegBytes.copyOfRange(segmentStart, payloadEnd))
        }
        return nextOrientation
    }

    fun sanitizeJpegBytes(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray =
        sanitizeJpegBytesOrNull(jpegBytes, config)
            ?: throw IllegalArgumentException("Unable to safely sanitize JPEG metadata")

    fun sanitizeJpegBytesOrNull(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray? {
        if (!isJpegHeaderStart(jpegBytes)) return null
        val parsed = scanJpegSegmentsForSanitize(jpegBytes, config.stripDeviceMetadata) ?: return null
        val effectiveLoc = CameraMetadataEngine.resolveEffectiveLocation(config)
        val app1 = JpegExifTiffParser.buildCleanApp1Segment(parsed.preservedOrientation ?: 1, effectiveLoc)

        val out = ByteArrayOutputStream(jpegBytes.size + app1.size)
        out.write(JPEG_MARKER_PREFIX)
        out.write(JPEG_SOI)
        writeKeptSegmentsWithOptionalApp1(out, parsed.keptSegments, app1)
        val scanOk = JpegScanStreamHelper.copyCleanScanData(jpegBytes, parsed.scanOffset, out, config.stripDeviceMetadata)
        return if (scanOk) out.toByteArray() else null
    }

    fun applyPhotoMetadataToFile(file: File, config: CameraPrivacyConfig): Boolean {
        val validFile = file.isFile && file.length() in JPEG_MIN_FILE_BYTES..MAX_JPEG_FILE_BYTES
        if (!validFile) return false
        if (config.stripDeviceMetadata) {
            return rewriteJpegFileStreaming(file, config, keepExifApp1 = false)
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
        return exifUpdated && rewriteJpegFileStreaming(file, config, keepExifApp1 = true)
    }

    private fun rewriteJpegFileStreaming(
        file: File,
        config: CameraPrivacyConfig,
        keepExifApp1: Boolean,
    ): Boolean {
        var preservedOrientation: Int? = null
        val stripDev = !keepExifApp1 && config.stripDeviceMetadata
        val kept = mutableListOf<ByteArray>()
        return runCatching {
            writeFileAtomically(file) { fos ->
                val out = fos.buffered(STREAM_COPY_BUF_BYTES)
                val ok = JpegScanStreamHelper.streamRewriteJpeg(
                    file = file,
                    out = out,
                    stripDeviceMetadata = stripDev,
                    headerSegmentsOut = kept,
                    maxHeaderSegmentBytes = MAX_JPEG_HEADER_BYTES,
                    onSegment = { marker, seg, payloadStart ->
                        val beforeSize = kept.size
                        preservedOrientation = collectSegmentIfKept(
                            seg, marker, 0, payloadStart, seg.size,
                            stripDev, keepExifApp1, preservedOrientation, kept,
                        )
                        val shouldKeep = kept.size > beforeSize
                        if (shouldKeep) kept.removeAt(kept.lastIndex)
                        shouldKeep
                    },
                    writeHeader = { stream, headerSegs ->
                        val app1 = if (keepExifApp1) null else {
                            JpegExifTiffParser.buildCleanApp1Segment(
                                preservedOrientation ?: 1,
                                CameraMetadataEngine.resolveEffectiveLocation(config),
                            )
                        }
                        writeKeptSegmentsWithOptionalApp1(stream, headerSegs, app1)
                    },
                )
                check(ok) { "Truncated or invalid JPEG scan stream" }
                out.flush()
            }
            true
        }.getOrDefault(false)
    }

    private fun writeKeptSegmentsWithOptionalApp1(
        out: java.io.OutputStream,
        kept: List<ByteArray>,
        app1: ByteArray?,
    ) {
        val hasApp0First = kept.firstOrNull()?.let(::isApp0Segment) == true
        var inserted = app1 == null
        if (!inserted && !hasApp0First && app1 != null) {
            out.write(app1)
            inserted = true
        }
        for (seg in kept) {
            out.write(seg)
            if (!inserted && app1 != null && isApp0Segment(seg)) {
                out.write(app1)
                inserted = true
            }
        }
    }

    private fun isApp0Segment(seg: ByteArray): Boolean =
        seg.size >= 2 && (seg[1].toInt() and BYTE_MASK) == JPEG_APP0

    fun extractJpegOrientation(jpegBytes: ByteArray): Int {
        val app1 = findExifApp1Payload(jpegBytes) ?: return 1
        return JpegExifTiffParser.parseOrientationFromExifPayload(app1) ?: 1
    }

    fun extractJpegGpsLocation(jpegBytes: ByteArray): Pair<Double, Double>? {
        val payload = findExifApp1Payload(jpegBytes) ?: return null
        val bigEndian = JpegExifTiffParser.parseTiffEndianness(payload) ?: return null
        val magicOffset = JpegExifTiffParser.EXIF_HEADER_LEN + 2
        if (JpegExifTiffParser.readTiffU16(payload, magicOffset, bigEndian) != JpegExifTiffParser.TIFF_MAGIC) return null
        val ifd0Offset = JpegExifTiffParser.EXIF_HEADER_LEN + JpegExifTiffParser.TAG_COUNT_OFFSET
        val ifd0Rel = JpegExifTiffParser.readTiffU32Bounded(payload, ifd0Offset, bigEndian) ?: return null
        val ifd0 = JpegExifTiffParser.EXIF_HEADER_LEN + ifd0Rel
        val gpsRel = JpegExifTiffParser.findGpsIfdPointer(payload, ifd0, bigEndian) ?: return null
        val gpsOffset = JpegExifTiffParser.EXIF_HEADER_LEN + gpsRel
        if (gpsOffset + 2 > payload.size) return null
        return JpegExifTiffParser.parseGpsCoordsFromIfd(payload, gpsOffset, bigEndian)
    }


    private fun findExifApp1Payload(jpegBytes: ByteArray): ByteArray? {
        if (!isJpegHeaderStart(jpegBytes)) return null
        var pos = JPEG_SEG_LEN_MIN
        var found: ByteArray? = null
        var stop = false
        var scanned = 0
        while (pos < jpegBytes.size && !stop && scanned < JPEG_MAX_SEGMENT_SCAN) {
            scanned++
            when (val step = readNextJpegSegmentStep(jpegBytes, pos)) {
                null, is JpegSegmentStep.TerminateScan -> stop = true
                JpegSegmentStep.SkipMarker -> pos = advancePastMarkerBytes(jpegBytes, pos)
                is JpegSegmentStep.AppSegment -> {
                    val candidate = if (step.marker == JPEG_APP1) jpegBytes.copyOfRange(step.payloadStart, step.payloadEnd) else null
                    if (candidate != null && JpegExifTiffParser.isExifApp1Payload(candidate)) {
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
