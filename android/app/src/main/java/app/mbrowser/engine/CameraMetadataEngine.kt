package app.mbrowser.engine

import androidx.exifinterface.media.ExifInterface
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

data class CameraLocationPreset(
    val id: String,
    val name: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
)

data class EffectiveCameraLocation(
    val latitude: Double,
    val longitude: Double,
    val label: String,
)

/**
 * Управление метаданными фото (JPEG EXIF) и видео (MP4 ISO-BMFF `©xyz`):
 * удаление сведений об устройстве и запись выбранного местоположения или полного отсутствия геоданных.
 */
object CameraMetadataEngine {

    val CAMERA_LOCATION_PRESETS: List<CameraLocationPreset> = listOf(
        CameraLocationPreset("amsterdam", "Амстердам", "Нидерланды", 52.3676, 4.9041),
        CameraLocationPreset("london", "Лондон", "Великобритания", 51.5074, -0.1278),
        CameraLocationPreset("berlin", "Берлин", "Германия", 52.5200, 13.4050),
        CameraLocationPreset("paris", "Париж", "Франция", 48.8566, 2.3522),
        CameraLocationPreset("zurich", "Цюрих", "Швейцария", 47.3769, 8.5417),
        CameraLocationPreset("reykjavik", "Рейкьявик", "Исландия", 64.1466, -21.9426),
        CameraLocationPreset("tokyo", "Токио", "Япония", 35.6762, 139.6503),
        CameraLocationPreset("singapore", "Сингапур", "Сингапур", 1.3521, 103.8198),
        CameraLocationPreset("new_york", "Нью-Йорк", "США", 40.7128, -74.0060),
        CameraLocationPreset("san_francisco", "Сан-Франциско", "США", 37.7749, -122.4194),
        CameraLocationPreset("toronto", "Торонто", "Канада", 43.6532, -79.3832),
        CameraLocationPreset("sydney", "Сидней", "Австралия", -33.8688, 151.2093),
        CameraLocationPreset("dubai", "Дубай", "ОАЭ", 25.2048, 55.2708),
        CameraLocationPreset("istanbul", "Стамбул", "Турция", 41.0082, 28.9784),
        CameraLocationPreset("moscow", "Москва", "Россия", 55.7558, 37.6173),
        CameraLocationPreset("null_island", "Нулевой остров", "Атлантика", 0.0, 0.0),
    )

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

    private val BOX_UDTA = byteArrayOf('u'.code.toByte(), 'd'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())
    private val BOX_CXYZ = byteArrayOf(0xA9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte())
    private val BOX_MOOV = byteArrayOf('m'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte())

    fun findPreset(id: String): CameraLocationPreset =
        CAMERA_LOCATION_PRESETS.firstOrNull { it.id == id } ?: CAMERA_LOCATION_PRESETS.first()

    fun isValidCoordinates(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    fun parseCoordinate(raw: String, min: Double, max: Double): Double? {
        val cleaned = raw.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        val value = cleaned.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < min || value > max) return null
        return value
    }

    fun formatCoordinates(lat: Double, lon: Double): String =
        String.format(Locale.US, "%.4f, %.4f", lat, lon)

    fun formatIso6709Location(lat: Double, lon: Double): String =
        String.format(Locale.US, "%+08.4f%+09.4f/", lat, lon)

    fun resolveEffectiveLocation(config: CameraPrivacyConfig): EffectiveCameraLocation? =
        when (config.locationMode) {
            CameraLocationMode.NONE -> null
            CameraLocationMode.PRESET -> {
                val preset = findPreset(config.presetId)
                EffectiveCameraLocation(
                    latitude = preset.latitude,
                    longitude = preset.longitude,
                    label = preset.name,
                )
            }
            CameraLocationMode.CUSTOM -> {
                if (!isValidCoordinates(config.customLatitude, config.customLongitude)) {
                    null
                } else {
                    val label = config.customPlaceLabel.trim().ifBlank {
                        formatCoordinates(config.customLatitude, config.customLongitude)
                    }
                    EffectiveCameraLocation(
                        latitude = config.customLatitude,
                        longitude = config.customLongitude,
                        label = label,
                    )
                }
            }
        }

    fun summarizeCameraPrivacy(config: CameraPrivacyConfig): String =
        when (config.locationMode) {
            CameraLocationMode.NONE -> "Без геоданных"
            CameraLocationMode.PRESET -> findPreset(config.presetId).name
            CameraLocationMode.CUSTOM -> {
                val loc = resolveEffectiveLocation(config)
                loc?.label ?: "Без геоданных"
            }
        }

    fun describeMetadataEffect(config: CameraPrivacyConfig): String {
        val loc = resolveEffectiveLocation(config)
        val locationText = if (loc == null) {
            "Геолокация в метаданные видео и фото не записывается."
        } else {
            "В метаданные запишется место: ${loc.label} (${formatCoordinates(loc.latitude, loc.longitude)})."
        }
        val deviceText = if (config.stripDeviceMetadata) {
            "Модель, производитель и служебные теги устройства удаляются."
        } else {
            "Технические теги камеры сохраняются, меняется только геолокация."
        }
        return "$locationText $deviceText"
    }

    // -------------------------------------------------------------------------
    // MP4 / ISO-BMFF Video Metadata Engine
    // -------------------------------------------------------------------------

    private data class Mp4BoxSlice(
        val type: String,
        val offset: Long,
        val headerSize: Int,
        val totalSize: Long,
    )

    private sealed interface Mp4OutPart {
        class Bytes(val data: ByteArray) : Mp4OutPart
        class StreamSlice(val offset: Long, val size: Long) : Mp4OutPart
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = ((value ushr 24) and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readInt64(bytes: ByteArray, offset: Int): Long {
        var acc = 0L
        for (i in 0 until 8) {
            acc = (acc shl 8) or (bytes[offset + i].toLong() and 0xFF)
        }
        return acc
    }

    private fun writeInt64(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            bytes[offset + i] = ((value ushr (56 - i * 8)) and 0xFF).toByte()
        }
    }

    private fun readBoxType(bytes: ByteArray, offset: Int): String =
        buildString(4) {
            for (i in 0 until 4) {
                append((bytes[offset + i].toInt() and 0xFF).toChar())
            }
        }

    private fun isUdtaLocationType(bytes: ByteArray, typeOffset: Int): Boolean {
        val b0 = bytes[typeOffset].toInt() and 0xFF
        val b1 = bytes[typeOffset + 1].toInt() and 0xFF
        val b2 = bytes[typeOffset + 2].toInt() and 0xFF
        val b3 = bytes[typeOffset + 3].toInt() and 0xFF
        val isCxyz = b0 == 0xA9 && b1 == 'x'.code && b2 == 'y'.code && b3 == 'z'.code
        val isLoci = b0 == 'l'.code && b1 == 'o'.code && b2 == 'c'.code && b3 == 'i'.code
        return isCxyz || isLoci
    }

    private fun wrapMp4Box(typeBytes: ByteArray, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        writeUInt32(out, 0, total.toLong())
        System.arraycopy(typeBytes, 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    fun buildCxyzBox(iso6709: String): ByteArray {
        val strBytes = iso6709.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(4 + strBytes.size)
        payload[0] = ((strBytes.size ushr 8) and 0xFF).toByte()
        payload[1] = (strBytes.size and 0xFF).toByte()
        // ISO-639-2 packed language 'und' (0x55C4) / QuickTime 'und' (0x15C7)
        payload[2] = 0x15
        payload[3] = 0xC7.toByte()
        System.arraycopy(strBytes, 0, payload, 4, strBytes.size)
        return wrapMp4Box(BOX_CXYZ, payload)
    }

    fun buildUdtaLocationBox(iso6709: String): ByteArray =
        wrapMp4Box(BOX_UDTA, buildCxyzBox(iso6709))

    private fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<Mp4BoxSlice>? {
        val boxes = mutableListOf<Mp4BoxSlice>()
        var pos = start
        while (pos < end) {
            if (pos + 8 > end) return null
            val rawSize = readUInt32(data, pos)
            val type = readBoxType(data, pos + 4)
            val headerSize: Int
            val totalSize: Long
            when (rawSize) {
                0L -> {
                    headerSize = 8
                    totalSize = (end - pos).toLong()
                }
                1L -> {
                    if (pos + 16 > end) return null
                    headerSize = 16
                    totalSize = readInt64(data, pos + 8)
                }
                else -> {
                    headerSize = 8
                    totalSize = rawSize
                }
            }
            if (totalSize < headerSize || pos + totalSize > end) return null
            boxes.add(Mp4BoxSlice(type = type, offset = pos.toLong(), headerSize = headerSize, totalSize = totalSize))
            pos += totalSize.toInt()
        }
        return boxes
    }

    private fun filterUdtaBox(udtaBytes: ByteArray, headerSize: Int, appendLocation: EffectiveCameraLocation?): ByteArray? {
        val children = parseChildBoxes(udtaBytes, headerSize, udtaBytes.size) ?: return null
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            if (isUdtaLocationType(udtaBytes, start + 4)) continue
            out.write(udtaBytes, start, child.totalSize.toInt())
        }
        if (appendLocation != null) {
            out.write(buildCxyzBox(formatIso6709Location(appendLocation.latitude, appendLocation.longitude)))
        }
        val payload = out.toByteArray()
        return if (payload.isEmpty()) null else wrapMp4Box(BOX_UDTA, payload)
    }

    private fun rebuildTrakBox(trakBytes: ByteArray, headerSize: Int, stripDeviceMetadata: Boolean): ByteArray {
        val children = parseChildBoxes(trakBytes, headerSize, trakBytes.size) ?: return trakBytes
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when (child.type) {
                "meta" -> if (!stripDeviceMetadata) out.write(trakBytes, start, len)
                "udta" -> {
                    if (!stripDeviceMetadata) {
                        val copy = trakBytes.copyOfRange(start, start + len)
                        filterUdtaBox(copy, child.headerSize, null)?.let(out::write)
                    }
                }
                else -> out.write(trakBytes, start, len)
            }
        }
        return wrapMp4Box(byteArrayOf('t'.code.toByte(), 'r'.code.toByte(), 'a'.code.toByte(), 'k'.code.toByte()), out.toByteArray())
    }

    private fun rebuildMoovBox(moovBytes: ByteArray, headerSize: Int, config: CameraPrivacyConfig): ByteArray? {
        val children = parseChildBoxes(moovBytes, headerSize, moovBytes.size) ?: return null
        val effectiveLoc = resolveEffectiveLocation(config)
        val out = ByteArrayOutputStream()
        var wroteUdta = false

        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when (child.type) {
                "meta" -> {
                    if (!config.stripDeviceMetadata) {
                        out.write(moovBytes, start, len)
                    }
                }
                "udta" -> {
                    if (!config.stripDeviceMetadata) {
                        val copy = moovBytes.copyOfRange(start, start + len)
                        val locToWrite = if (!wroteUdta) effectiveLoc else null
                        val rebuiltUdta = filterUdtaBox(copy, child.headerSize, locToWrite)
                        if (rebuiltUdta != null) {
                            out.write(rebuiltUdta)
                            if (locToWrite != null) wroteUdta = true
                        }
                    }
                }
                "trak" -> {
                    val copy = moovBytes.copyOfRange(start, start + len)
                    out.write(rebuildTrakBox(copy, child.headerSize, config.stripDeviceMetadata))
                }
                else -> out.write(moovBytes, start, len)
            }
        }

        if (!wroteUdta && effectiveLoc != null) {
            out.write(buildUdtaLocationBox(formatIso6709Location(effectiveLoc.latitude, effectiveLoc.longitude)))
        }
        return wrapMp4Box(BOX_MOOV, out.toByteArray())
    }

    private fun shiftChunkOffsetsInContainer(data: ByteArray, start: Int, end: Int, delta: Long): Boolean {
        val boxes = parseChildBoxes(data, start, end) ?: return false
        for (box in boxes) {
            val bStart = box.offset.toInt()
            val bEnd = bStart + box.totalSize.toInt()
            val payloadStart = bStart + box.headerSize
            when (box.type) {
                "trak", "mdia", "minf", "stbl" -> {
                    if (!shiftChunkOffsetsInContainer(data, payloadStart, bEnd, delta)) return false
                }
                "stco" -> {
                    if (payloadStart + 8 > bEnd) return false
                    val countLong = readUInt32(data, payloadStart + 4)
                    val entriesEnd = payloadStart + 8L + countLong * 4L
                    if (countLong > Int.MAX_VALUE || entriesEnd > bEnd) return false
                    var pos = payloadStart + 8
                    repeat(countLong.toInt()) {
                        val updated = readUInt32(data, pos) + delta
                        if (updated < 0L || updated > 0xFFFFFFFFL) return false
                        writeUInt32(data, pos, updated)
                        pos += 4
                    }
                }
                "co64" -> {
                    if (payloadStart + 8 > bEnd) return false
                    val countLong = readUInt32(data, payloadStart + 4)
                    val entriesEnd = payloadStart + 8L + countLong * 8L
                    if (countLong > Int.MAX_VALUE || entriesEnd > bEnd) return false
                    var pos = payloadStart + 8
                    repeat(countLong.toInt()) {
                        val updated = readInt64(data, pos) + delta
                        if (updated < 0L) return false
                        writeInt64(data, pos, updated)
                        pos += 8
                    }
                }
            }
        }
        return true
    }

    fun sanitizeMp4Bytes(input: ByteArray, config: CameraPrivacyConfig): ByteArray {
        val topBoxes = parseChildBoxes(input, 0, input.size) ?: return input
        val effectiveLoc = resolveEffectiveLocation(config)
        val firstMdat = topBoxes.firstOrNull { it.type == "mdat" }

        val processedBoxes = mutableListOf<Pair<String, ByteArray>>()
        var runningNewOffset = 0L
        var newMdatOffset = -1L

        for (box in topBoxes) {
            val start = box.offset.toInt()
            val len = box.totalSize.toInt()
            when (box.type) {
                "meta", "uuid" -> {
                    if (!config.stripDeviceMetadata) {
                        val raw = input.copyOfRange(start, start + len)
                        processedBoxes.add(box.type to raw)
                        runningNewOffset += raw.size
                    }
                }
                "udta" -> {
                    if (!config.stripDeviceMetadata) {
                        val raw = input.copyOfRange(start, start + len)
                        val filtered = filterUdtaBox(raw, box.headerSize, null)
                        if (filtered != null) {
                            processedBoxes.add(box.type to filtered)
                            runningNewOffset += filtered.size
                        }
                    }
                }
                "moov" -> {
                    val raw = input.copyOfRange(start, start + len)
                    val rebuilt = rebuildMoovBox(raw, box.headerSize, config) ?: return input
                    processedBoxes.add("moov" to rebuilt)
                    runningNewOffset += rebuilt.size
                }
                "mdat" -> {
                    if (newMdatOffset < 0L) newMdatOffset = runningNewOffset
                    val raw = input.copyOfRange(start, start + len)
                    processedBoxes.add("mdat" to raw)
                    runningNewOffset += raw.size
                }
                else -> {
                    val raw = input.copyOfRange(start, start + len)
                    processedBoxes.add(box.type to raw)
                    runningNewOffset += raw.size
                }
            }
        }

        val mdatDelta = if (firstMdat != null && newMdatOffset >= 0L) {
            newMdatOffset - firstMdat.offset
        } else 0L

        if (mdatDelta != 0L) {
            val moovEntry = processedBoxes.firstOrNull { it.first == "moov" }?.second ?: return input
            val headerSize = if (readUInt32(moovEntry, 0) == 1L) 16 else 8
            if (!shiftChunkOffsetsInContainer(moovEntry, headerSize, moovEntry.size, mdatDelta)) {
                return input
            }
        }

        // Edge case: MP4 without moov box shouldn't happen for valid video, preserve as-is
        if (processedBoxes.none { it.first == "moov" } && effectiveLoc != null) {
            return input
        }

        val out = ByteArrayOutputStream(runningNewOffset.toInt().coerceAtLeast(input.size))
        for ((_, bytes) in processedBoxes) {
            out.write(bytes)
        }
        return out.toByteArray()
    }

    /**
     * Потоковая обработка MP4-файла: `mdat` копируется блоками по 64 КБ без загрузки видео в память.
     */
    fun applyVideoMetadata(file: File, config: CameraPrivacyConfig): Boolean {
        if (!file.isFile || file.length() < 8L) return false
        val fileLen = file.length()
        val topBoxes = mutableListOf<Mp4BoxSlice>()
        val headerBuf = ByteArray(16)

        val scanOk = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos < fileLen) {
                    if (pos + 8L > fileLen) return@use false
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, 8)
                    val rawSize = readUInt32(headerBuf, 0)
                    val type = readBoxType(headerBuf, 4)
                    val headerSize: Int
                    val totalSize: Long
                    when (rawSize) {
                        0L -> {
                            headerSize = 8
                            totalSize = fileLen - pos
                        }
                        1L -> {
                            if (pos + 16L > fileLen) return@use false
                            raf.readFully(headerBuf, 8, 8)
                            headerSize = 16
                            totalSize = readInt64(headerBuf, 8)
                        }
                        else -> {
                            headerSize = 8
                            totalSize = rawSize
                        }
                    }
                    if (totalSize < headerSize || pos + totalSize > fileLen) return@use false
                    topBoxes.add(Mp4BoxSlice(type = type, offset = pos, headerSize = headerSize, totalSize = totalSize))
                    pos += totalSize
                }
                true
            }
        }.getOrDefault(false)

        if (!scanOk || topBoxes.none { it.type == "moov" }) return false

        val firstMdat = topBoxes.firstOrNull { it.type == "mdat" }
        val nonMdatBytes = HashMap<Long, ByteArray>()

        val readBoxesOk = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                for (box in topBoxes) {
                    if (box.type == "mdat") continue
                    if (box.totalSize > 32L * 1024L * 1024L) return@use false
                    val buf = ByteArray(box.totalSize.toInt())
                    raf.seek(box.offset)
                    raf.readFully(buf)
                    nonMdatBytes[box.offset] = buf
                }
                true
            }
        }.getOrDefault(false)

        if (!readBoxesOk) return false

        val parts = mutableListOf<Mp4OutPart>()
        var moovBytes: ByteArray? = null
        var runningNewOffset = 0L
        var newMdatOffset = -1L

        for (box in topBoxes) {
            if (box.type == "mdat") {
                if (newMdatOffset < 0L) newMdatOffset = runningNewOffset
                parts.add(Mp4OutPart.StreamSlice(box.offset, box.totalSize))
                runningNewOffset += box.totalSize
                continue
            }
            val raw = nonMdatBytes[box.offset] ?: return false
            when (box.type) {
                "meta", "uuid" -> {
                    if (!config.stripDeviceMetadata) {
                        parts.add(Mp4OutPart.Bytes(raw))
                        runningNewOffset += raw.size
                    }
                }
                "udta" -> {
                    if (!config.stripDeviceMetadata) {
                        val filtered = filterUdtaBox(raw, box.headerSize, null)
                        if (filtered != null) {
                            parts.add(Mp4OutPart.Bytes(filtered))
                            runningNewOffset += filtered.size
                        }
                    }
                }
                "moov" -> {
                    val rebuilt = rebuildMoovBox(raw, box.headerSize, config) ?: return false
                    moovBytes = rebuilt
                    parts.add(Mp4OutPart.Bytes(rebuilt))
                    runningNewOffset += rebuilt.size
                }
                else -> {
                    parts.add(Mp4OutPart.Bytes(raw))
                    runningNewOffset += raw.size
                }
            }
        }

        val mdatDelta = if (firstMdat != null && newMdatOffset >= 0L) {
            newMdatOffset - firstMdat.offset
        } else 0L

        if (mdatDelta != 0L) {
            val moov = moovBytes ?: return false
            val headerSize = if (readUInt32(moov, 0) == 1L) 16 else 8
            if (!shiftChunkOffsetsInContainer(moov, headerSize, moov.size, mdatDelta)) {
                return false
            }
        }

        val tmp = File(file.parentFile, "${file.name}.meta.tmp")
        val writeOk = runCatching {
            val chunkBuf = ByteArray(64 * 1024)
            RandomAccessFile(file, "r").use { raf ->
                FileOutputStream(tmp).use { fos ->
                    for (part in parts) {
                        when (part) {
                            is Mp4OutPart.Bytes -> fos.write(part.data)
                            is Mp4OutPart.StreamSlice -> {
                                raf.seek(part.offset)
                                var remaining = part.size
                                while (remaining > 0L) {
                                    val toRead = minOf(chunkBuf.size.toLong(), remaining).toInt()
                                    val read = raf.read(chunkBuf, 0, toRead)
                                    if (read <= 0) throw IllegalStateException("Unexpected EOF while copying mdat")
                                    fos.write(chunkBuf, 0, read)
                                    remaining -= read
                                }
                            }
                        }
                    }
                    fos.fd.sync()
                }
            }
            if (!tmp.isFile || tmp.length() <= 0L) return@runCatching false
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrElse {
            tmp.delete()
            false
        }
        return writeOk
    }

    fun extractMp4Location(input: ByteArray): String? {
        val topBoxes = parseChildBoxes(input, 0, input.size) ?: return null
        val moov = topBoxes.firstOrNull { it.type == "moov" } ?: return null
        val moovStart = moov.offset.toInt()
        val moovChildren = parseChildBoxes(input, moovStart + moov.headerSize, moovStart + moov.totalSize.toInt())
            ?: return null
        for (child in moovChildren) {
            if (child.type != "udta") continue
            val uStart = child.offset.toInt()
            val uChildren = parseChildBoxes(input, uStart + child.headerSize, uStart + child.totalSize.toInt())
                ?: continue
            for (uChild in uChildren) {
                val cStart = uChild.offset.toInt()
                val b0 = input[cStart + 4].toInt() and 0xFF
                val b1 = input[cStart + 5].toInt() and 0xFF
                val b2 = input[cStart + 6].toInt() and 0xFF
                val b3 = input[cStart + 7].toInt() and 0xFF
                if (b0 == 0xA9 && b1 == 'x'.code && b2 == 'y'.code && b3 == 'z'.code) {
                    val pStart = cStart + uChild.headerSize
                    val pEnd = cStart + uChild.totalSize.toInt()
                    if (pStart + 4 <= pEnd) {
                        val strLen = ((input[pStart].toInt() and 0xFF) shl 8) or (input[pStart + 1].toInt() and 0xFF)
                        if (pStart + 4 + strLen <= pEnd) {
                            return String(input, pStart + 4, strLen, Charsets.UTF_8)
                        }
                    }
                }
            }
        }
        return null
    }

    fun extractMp4Location(file: File): String? {
        if (!file.isFile || file.length() < 8L) return null
        val fileLen = file.length()
        val headerBuf = ByteArray(16)
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, 8)
                    val rawSize = readUInt32(headerBuf, 0)
                    val type = readBoxType(headerBuf, 4)
                    val headerSize: Int
                    val totalSize: Long
                    when (rawSize) {
                        0L -> {
                            headerSize = 8
                            totalSize = fileLen - pos
                        }
                        1L -> {
                            if (pos + 16L > fileLen) return@use null
                            raf.readFully(headerBuf, 8, 8)
                            headerSize = 16
                            totalSize = readInt64(headerBuf, 8)
                        }
                        else -> {
                            headerSize = 8
                            totalSize = rawSize
                        }
                    }
                    if (totalSize < headerSize || pos + totalSize > fileLen) return@use null
                    if (type == "moov" && totalSize <= 32L * 1024L * 1024L) {
                        val moovBuf = ByteArray(totalSize.toInt())
                        raf.seek(pos)
                        raf.readFully(moovBuf)
                        return@use extractMp4Location(moovBuf)
                    }
                    pos += totalSize
                }
                null
            }
        }.getOrNull()
    }

    // -------------------------------------------------------------------------
    // JPEG EXIF Metadata Engine
    // -------------------------------------------------------------------------

    private fun readTiffU16(data: ByteArray, offset: Int, bigEndian: Boolean): Int =
        if (bigEndian) {
            ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        } else {
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
        }

    private fun readTiffU32(data: ByteArray, offset: Int, bigEndian: Boolean): Long =
        if (bigEndian) {
            ((data[offset].toLong() and 0xFF) shl 24) or
                ((data[offset + 1].toLong() and 0xFF) shl 16) or
                ((data[offset + 2].toLong() and 0xFF) shl 8) or
                (data[offset + 3].toLong() and 0xFF)
        } else {
            (data[offset].toLong() and 0xFF) or
                ((data[offset + 1].toLong() and 0xFF) shl 8) or
                ((data[offset + 2].toLong() and 0xFF) shl 16) or
                ((data[offset + 3].toLong() and 0xFF) shl 24)
        }

    private fun isExifApp1Payload(payload: ByteArray): Boolean =
        payload.size >= 14 &&
            payload[0] == 'E'.code.toByte() &&
            payload[1] == 'x'.code.toByte() &&
            payload[2] == 'i'.code.toByte() &&
            payload[3] == 'f'.code.toByte() &&
            payload[4] == 0.toByte() &&
            payload[5] == 0.toByte()

    private fun parseOrientationFromExifPayload(payload: ByteArray): Int? {
        if (!isExifApp1Payload(payload)) return null
        val tiff = 6
        val bigEndian = when {
            payload[tiff] == 'M'.code.toByte() && payload[tiff + 1] == 'M'.code.toByte() -> true
            payload[tiff] == 'I'.code.toByte() && payload[tiff + 1] == 'I'.code.toByte() -> false
            else -> return null
        }
        if (readTiffU16(payload, tiff + 2, bigEndian) != 0x002A) return null
        val ifd0Rel = readTiffU32(payload, tiff + 4, bigEndian)
        if (ifd0Rel < 8L || tiff + ifd0Rel + 2 > payload.size) return null
        val ifd0 = tiff + ifd0Rel.toInt()
        val count = readTiffU16(payload, ifd0, bigEndian)
        for (i in 0 until count) {
            val entry = ifd0 + 2 + i * 12
            if (entry + 12 > payload.size) break
            val tag = readTiffU16(payload, entry, bigEndian)
            if (tag == 0x0112) {
                val type = readTiffU16(payload, entry + 2, bigEndian)
                val valCount = readTiffU32(payload, entry + 4, bigEndian)
                if (type == 3 && valCount == 1L) {
                    val orient = readTiffU16(payload, entry + 8, bigEndian)
                    if (orient in 1..8) return orient
                }
            }
        }
        return null
    }

    private fun toDmsRationals(coordAbs: Double): List<Pair<Int, Int>> {
        val clamped = coordAbs.coerceAtLeast(0.0)
        val deg = floor(clamped).toInt()
        val minFloat = (clamped - deg) * 60.0
        var min = floor(minFloat).toInt()
        var secScaled = ((minFloat - min) * 60.0 * 10_000.0).roundToLong().toInt()
        if (secScaled >= 600_000) {
            secScaled -= 600_000
            min += 1
        }
        return if (min >= 60) {
            listOf((deg + 1) to 1, 0 to 1, 0 to 10_000)
        } else {
            listOf(deg to 1, min to 1, secScaled to 10_000)
        }
    }

    private fun buildCleanApp1Segment(orientation: Int, location: EffectiveCameraLocation?): ByteArray {
        val tiffBuf = ByteArrayOutputStream()

        fun writeU16(v: Int) {
            tiffBuf.write((v ushr 8) and 0xFF)
            tiffBuf.write(v and 0xFF)
        }

        fun writeU32(v: Long) {
            tiffBuf.write(((v ushr 24) and 0xFF).toInt())
            tiffBuf.write(((v ushr 16) and 0xFF).toInt())
            tiffBuf.write(((v ushr 8) and 0xFF).toInt())
            tiffBuf.write((v and 0xFF).toInt())
        }

        fun writeIfdEntryShort(tag: Int, value: Int) {
            writeU16(tag)
            writeU16(3) // SHORT
            writeU32(1)
            writeU16(value)
            writeU16(0)
        }

        fun writeIfdEntryAsciiInline(tag: Int, c0: Char, c1: Char = '\u0000') {
            writeU16(tag)
            writeU16(2) // ASCII
            writeU32(2)
            tiffBuf.write(c0.code and 0xFF)
            tiffBuf.write(c1.code and 0xFF)
            tiffBuf.write(0)
            tiffBuf.write(0)
        }

        fun writeIfdEntryBytes4(tag: Int, b0: Int, b1: Int, b2: Int, b3: Int) {
            writeU16(tag)
            writeU16(1) // BYTE
            writeU32(4)
            tiffBuf.write(b0)
            tiffBuf.write(b1)
            tiffBuf.write(b2)
            tiffBuf.write(b3)
        }

        // TIFF header (big-endian MM)
        tiffBuf.write('M'.code)
        tiffBuf.write('M'.code)
        writeU16(0x002A)
        writeU32(8L) // IFD0 offset

        val ifd0Count = if (location != null) 2 else 1
        val ifd0Size = 2 + ifd0Count * 12 + 4
        val gpsIfdOffset = 8 + ifd0Size

        // IFD0
        writeU16(ifd0Count)
        writeIfdEntryShort(0x0112, orientation.coerceIn(1, 8)) // Orientation
        if (location != null) {
            writeU16(0x8825) // GPSInfoIFDPointer
            writeU16(4) // LONG
            writeU32(1)
            writeU32(gpsIfdOffset.toLong())
        }
        writeU32(0L) // Next IFD = 0

        if (location != null) {
            val gpsCount = 5
            val gpsIfdSize = 2 + gpsCount * 12 + 4
            val latDataOffset = gpsIfdOffset + gpsIfdSize
            val lonDataOffset = latDataOffset + 24

            // GPS IFD (strictly ascending tags: 0, 1, 2, 3, 4)
            writeU16(gpsCount)
            writeIfdEntryBytes4(0x0000, 2, 3, 0, 0) // GPSVersionID 2.3.0.0
            writeIfdEntryAsciiInline(0x0001, if (location.latitude >= 0.0) 'N' else 'S')
            writeU16(0x0002) // GPSLatitude
            writeU16(5) // RATIONAL
            writeU32(3)
            writeU32(latDataOffset.toLong())
            writeIfdEntryAsciiInline(0x0003, if (location.longitude >= 0.0) 'E' else 'W')
            writeU16(0x0004) // GPSLongitude
            writeU16(5) // RATIONAL
            writeU32(3)
            writeU32(lonDataOffset.toLong())
            writeU32(0L)

            for ((num, den) in toDmsRationals(abs(location.latitude))) {
                writeU32(num.toLong())
                writeU32(den.toLong())
            }
            for ((num, den) in toDmsRationals(abs(location.longitude))) {
                writeU32(num.toLong())
                writeU32(den.toLong())
            }
        }

        val tiffBytes = tiffBuf.toByteArray()
        val payloadLen = 6 + tiffBytes.size
        val segLen = 2 + payloadLen
        val segment = ByteArrayOutputStream(2 + segLen)
        segment.write(0xFF)
        segment.write(0xE1)
        segment.write((segLen ushr 8) and 0xFF)
        segment.write(segLen and 0xFF)
        segment.write('E'.code)
        segment.write('x'.code)
        segment.write('i'.code)
        segment.write('f'.code)
        segment.write(0)
        segment.write(0)
        segment.write(tiffBytes)
        return segment.toByteArray()
    }

    fun sanitizeJpegBytes(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray {
        if (jpegBytes.size < 4 || (jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return jpegBytes
        }
        val effectiveLoc = resolveEffectiveLocation(config)
        var preservedOrientation: Int? = null
        val keptHeaderSegments = mutableListOf<ByteArray>()
        var scanOffset = -1

        var pos = 2
        while (pos < jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) return jpegBytes
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) {
                pos++
            }
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                continue
            }
            if (marker == 0xD9) { // EOI before SOS (degenerate)
                scanOffset = pos - 2
                break
            }
            if (marker == 0xDA) { // SOS
                scanOffset = pos - 2
                break
            }
            if (pos + 2 > jpegBytes.size) return jpegBytes
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) return jpegBytes
            val payloadStart = pos + 2
            val payloadEnd = pos + segLen

            when (marker) {
                0xE1 -> { // APP1 (EXIF, XMP, etc.)
                    if (preservedOrientation == null) {
                        val payload = jpegBytes.copyOfRange(payloadStart, payloadEnd)
                        preservedOrientation = parseOrientationFromExifPayload(payload)
                    }
                    if (!config.stripDeviceMetadata && !isExifApp1Payload(jpegBytes.copyOfRange(payloadStart, payloadEnd))) {
                        keptHeaderSegments.add(jpegBytes.copyOfRange(pos - 2, payloadEnd))
                    }
                }
                0xED, 0xFE -> { // APP13 (IPTC) & COM
                    if (!config.stripDeviceMetadata) {
                        keptHeaderSegments.add(jpegBytes.copyOfRange(pos - 2, payloadEnd))
                    }
                }
                else -> {
                    keptHeaderSegments.add(jpegBytes.copyOfRange(pos - 2, payloadEnd))
                }
            }
            pos = payloadEnd
        }

        if (scanOffset < 0) return jpegBytes

        val out = ByteArrayOutputStream(jpegBytes.size)
        out.write(0xFF)
        out.write(0xD8)

        val orient = preservedOrientation ?: 1
        var insertedExif = false
        for (seg in keptHeaderSegments) {
            out.write(seg)
            // Place clean EXIF right after APP0 (JFIF) if present
            if (!insertedExif && seg.size >= 2 && (seg[1].toInt() and 0xFF) == 0xE0) {
                out.write(buildCleanApp1Segment(orient, effectiveLoc))
                insertedExif = true
            }
        }
        if (!insertedExif) {
            val existing = out.toByteArray()
            val reordered = ByteArrayOutputStream(jpegBytes.size)
            reordered.write(0xFF)
            reordered.write(0xD8)
            reordered.write(buildCleanApp1Segment(orient, effectiveLoc))
            reordered.write(existing, 2, existing.size - 2)
            reordered.write(jpegBytes, scanOffset, jpegBytes.size - scanOffset)
            return reordered.toByteArray()
        }

        out.write(jpegBytes, scanOffset, jpegBytes.size - scanOffset)
        return out.toByteArray()
    }

    fun applyPhotoMetadataToFile(file: File, config: CameraPrivacyConfig): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        if (config.stripDeviceMetadata) {
            val raw = runCatching { file.readBytes() }.getOrNull() ?: return false
            val sanitized = sanitizeJpegBytes(raw, config)
            val tmp = File(file.parentFile, "${file.name}.meta.tmp")
            return runCatching {
                tmp.writeBytes(sanitized)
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
        return runCatching {
            val exif = ExifInterface(file)
            for (tag in ALL_GPS_EXIF_TAGS) {
                exif.setAttribute(tag, null)
            }
            resolveEffectiveLocation(config)?.let { loc ->
                exif.setLatLong(loc.latitude, loc.longitude)
            }
            exif.saveAttributes()
            true
        }.getOrDefault(false)
    }

    fun extractJpegOrientation(jpegBytes: ByteArray): Int {
        val app1 = findExifApp1Payload(jpegBytes) ?: return 1
        return parseOrientationFromExifPayload(app1) ?: 1
    }

    fun extractJpegGpsLocation(jpegBytes: ByteArray): Pair<Double, Double>? {
        val payload = findExifApp1Payload(jpegBytes) ?: return null
        val tiff = 6
        val bigEndian = when {
            payload[tiff] == 'M'.code.toByte() && payload[tiff + 1] == 'M'.code.toByte() -> true
            payload[tiff] == 'I'.code.toByte() && payload[tiff + 1] == 'I'.code.toByte() -> false
            else -> return null
        }
        val ifd0Rel = readTiffU32(payload, tiff + 4, bigEndian).toInt()
        val ifd0 = tiff + ifd0Rel
        if (ifd0 + 2 > payload.size) return null
        val count0 = readTiffU16(payload, ifd0, bigEndian)
        var gpsRel: Long? = null
        for (i in 0 until count0) {
            val entry = ifd0 + 2 + i * 12
            if (entry + 12 > payload.size) break
            if (readTiffU16(payload, entry, bigEndian) == 0x8825) {
                gpsRel = readTiffU32(payload, entry + 8, bigEndian)
                break
            }
        }
        val gpsOffset = tiff + (gpsRel?.toInt() ?: return null)
        if (gpsOffset + 2 > payload.size) return null
        val gpsCount = readTiffU16(payload, gpsOffset, bigEndian)
        var latRef: Char? = null
        var lonRef: Char? = null
        var latOffset: Int? = null
        var lonOffset: Int? = null

        for (i in 0 until gpsCount) {
            val entry = gpsOffset + 2 + i * 12
            if (entry + 12 > payload.size) break
            when (readTiffU16(payload, entry, bigEndian)) {
                0x0001 -> latRef = (payload[entry + 8].toInt() and 0xFF).toChar()
                0x0002 -> latOffset = tiff + readTiffU32(payload, entry + 8, bigEndian).toInt()
                0x0003 -> lonRef = (payload[entry + 8].toInt() and 0xFF).toChar()
                0x0004 -> lonOffset = tiff + readTiffU32(payload, entry + 8, bigEndian).toInt()
            }
        }

        fun readCoord(offset: Int, ref: Char): Double? {
            if (offset + 24 > payload.size) return null
            val dNum = readTiffU32(payload, offset, bigEndian).toDouble()
            val dDen = readTiffU32(payload, offset + 4, bigEndian).toDouble().takeIf { it != 0.0 } ?: return null
            val mNum = readTiffU32(payload, offset + 8, bigEndian).toDouble()
            val mDen = readTiffU32(payload, offset + 12, bigEndian).toDouble().takeIf { it != 0.0 } ?: return null
            val sNum = readTiffU32(payload, offset + 16, bigEndian).toDouble()
            val sDen = readTiffU32(payload, offset + 20, bigEndian).toDouble().takeIf { it != 0.0 } ?: return null
            val absVal = (dNum / dDen) + (mNum / mDen) / 60.0 + (sNum / sDen) / 3600.0
            return if (ref == 'S' || ref == 'W') -absVal else absVal
        }

        val lat = readCoord(latOffset ?: return null, latRef ?: return null) ?: return null
        val lon = readCoord(lonOffset ?: return null, lonRef ?: return null) ?: return null
        return lat to lon
    }

    private fun findExifApp1Payload(jpegBytes: ByteArray): ByteArray? {
        if (jpegBytes.size < 4 || (jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        var pos = 2
        while (pos < jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) return null
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) return null
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xDA || marker == 0xD9) return null
            if (pos + 2 > jpegBytes.size) return null
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) return null
            if (marker == 0xE1) {
                val payload = jpegBytes.copyOfRange(pos + 2, pos + segLen)
                if (isExifApp1Payload(payload)) return payload
            }
            pos += segLen
        }
        return null
    }
}
