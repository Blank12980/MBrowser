package app.mbrowser.engine

import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

internal object Mp4MetadataCodec {
    private const val BYTE_MASK = 0xFF
    private const val LONG_BYTE_MASK = 0xFFL
    private const val UINT32_MAX = 0xFFFFFFFFL
    private const val INT32_BYTE_COUNT = 4
    private const val INT64_BYTE_COUNT = 8
    private const val BYTE_OFFSET_3 = 3
    private const val BOX_HEADER_SIZE = 8
    private const val EXTENDED_BOX_HEADER_SIZE = 16
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val TOP_BYTE_SHIFT = 56
    private const val QT_CXYZ_TAG_PREFIX = 0xA9
    private const val QT_LANG_UND_HI: Byte = 0x15
    private const val QT_LANG_UND_LO: Byte = 0xC7.toByte()
    private const val CXYZ_HEADER_BYTES = 4
    private const val STCO_HEADER_BYTES = 8
    private const val STCO_ENTRY_BYTES = 4L
    private const val CO64_ENTRY_BYTES = 8L
    private const val MAX_METADATA_BOX_BYTES = 32L * 1024L * 1024L
    private const val MAX_KEYS_COUNT = 4096L
    private const val MAX_BOX_SCAN_COUNT = 4096
    private const val MAX_BOX_DEPTH = 16
    private const val MDAT_COPY_CHUNK_BYTES = 64 * 1024

    private val BOX_UDTA = byteArrayOf('u'.code.toByte(), 'd'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())
    private val BOX_CXYZ = byteArrayOf(QT_CXYZ_TAG_PREFIX.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte())
    private val BOX_MOOV = byteArrayOf('m'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte())
    private val BOX_TRAK = byteArrayOf('t'.code.toByte(), 'r'.code.toByte(), 'a'.code.toByte(), 'k'.code.toByte())
    private val BOX_META = byteArrayOf('m'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())
    private val BOX_ILST = byteArrayOf('i'.code.toByte(), 'l'.code.toByte(), 's'.code.toByte(), 't'.code.toByte())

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
        ((bytes[offset].toLong() and LONG_BYTE_MASK) shl SHIFT_24) or
            ((bytes[offset + 1].toLong() and LONG_BYTE_MASK) shl SHIFT_16) or
            ((bytes[offset + 2].toLong() and LONG_BYTE_MASK) shl SHIFT_8) or
            (bytes[offset + BYTE_OFFSET_3].toLong() and LONG_BYTE_MASK)

    private fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = ((value ushr SHIFT_24) and LONG_BYTE_MASK).toByte()
        bytes[offset + 1] = ((value ushr SHIFT_16) and LONG_BYTE_MASK).toByte()
        bytes[offset + 2] = ((value ushr SHIFT_8) and LONG_BYTE_MASK).toByte()
        bytes[offset + BYTE_OFFSET_3] = (value and LONG_BYTE_MASK).toByte()
    }

    private fun readInt64(bytes: ByteArray, offset: Int): Long {
        var acc = 0L
        for (i in 0 until INT64_BYTE_COUNT) {
            acc = (acc shl SHIFT_8) or (bytes[offset + i].toLong() and LONG_BYTE_MASK)
        }
        return acc
    }

    private fun writeInt64(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until INT64_BYTE_COUNT) {
            bytes[offset + i] = ((value ushr (TOP_BYTE_SHIFT - i * SHIFT_8)) and LONG_BYTE_MASK).toByte()
        }
    }

    private fun readBoxType(bytes: ByteArray, offset: Int): String =
        buildString(INT32_BYTE_COUNT) {
            for (i in 0 until INT32_BYTE_COUNT) {
                append((bytes[offset + i].toInt() and BYTE_MASK).toChar())
            }
        }

    private fun isUdtaLocationType(bytes: ByteArray, typeOffset: Int): Boolean {
        val b0 = bytes[typeOffset].toInt() and BYTE_MASK
        val b1 = bytes[typeOffset + 1].toInt() and BYTE_MASK
        val b2 = bytes[typeOffset + 2].toInt() and BYTE_MASK
        val b3 = bytes[typeOffset + 3].toInt() and BYTE_MASK
        val isCxyz = b0 == QT_CXYZ_TAG_PREFIX && b1 == 'x'.code && b2 == 'y'.code && b3 == 'z'.code
        val isLoci = b0 == 'l'.code && b1 == 'o'.code && b2 == 'c'.code && b3 == 'i'.code
        return isCxyz || isLoci
    }

    private fun wrapMp4Box(typeBytes: ByteArray, payload: ByteArray): ByteArray {
        val total = BOX_HEADER_SIZE + payload.size
        val out = ByteArray(total)
        writeUInt32(out, 0, total.toLong())
        System.arraycopy(typeBytes, 0, out, INT32_BYTE_COUNT, INT32_BYTE_COUNT)
        System.arraycopy(payload, 0, out, BOX_HEADER_SIZE, payload.size)
        return out
    }

    fun buildCxyzBox(iso6709: String): ByteArray {
        val strBytes = iso6709.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(CXYZ_HEADER_BYTES + strBytes.size)
        payload[0] = ((strBytes.size ushr SHIFT_8) and BYTE_MASK).toByte()
        payload[1] = (strBytes.size and BYTE_MASK).toByte()
        // QuickTime packed 'und' language code (0x15C7)
        payload[2] = QT_LANG_UND_HI
        payload[BYTE_OFFSET_3] = QT_LANG_UND_LO
        System.arraycopy(strBytes, 0, payload, CXYZ_HEADER_BYTES, strBytes.size)
        return wrapMp4Box(BOX_CXYZ, payload)
    }

    fun buildUdtaLocationBox(iso6709: String): ByteArray =
        wrapMp4Box(BOX_UDTA, buildCxyzBox(iso6709))

    private fun decodeBoxHeader(
        headerBuf: ByteArray,
        offset: Long,
        containerEnd: Long,
        readExtended: ((ByteArray) -> Boolean)? = null,
    ): Mp4BoxSlice? {
        if (offset + BOX_HEADER_SIZE > containerEnd) return null
        val rawSize = readUInt32(headerBuf, 0)
        val type = readBoxType(headerBuf, INT32_BYTE_COUNT)
        var headerSize = BOX_HEADER_SIZE
        val totalSize: Long = when (rawSize) {
            0L -> containerEnd - offset
            1L -> {
                if (offset + EXTENDED_BOX_HEADER_SIZE > containerEnd) return null
                if (readExtended != null && !readExtended(headerBuf)) return null
                headerSize = EXTENDED_BOX_HEADER_SIZE
                readInt64(headerBuf, BOX_HEADER_SIZE)
            }
            else -> rawSize
        }
        return if (offset >= 0L && totalSize >= headerSize && totalSize <= containerEnd - offset) {
            Mp4BoxSlice(type = type, offset = offset, headerSize = headerSize, totalSize = totalSize)
        } else {
            null
        }
    }

    private fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<Mp4BoxSlice>? {
        if (start < 0 || end < start || end > data.size) return null
        val boxes = mutableListOf<Mp4BoxSlice>()
        var pos = start.toLong()
        val endLong = end.toLong()
        var valid = true
        val sliceHeader = ByteArray(EXTENDED_BOX_HEADER_SIZE)
        while (pos < endLong && valid) {
            if (boxes.size >= MAX_BOX_SCAN_COUNT || pos + BOX_HEADER_SIZE > endLong) {
                valid = false
            } else {
                val posInt = pos.toInt()
                val copyLen = minOf(EXTENDED_BOX_HEADER_SIZE, end - posInt)
                System.arraycopy(data, posInt, sliceHeader, 0, copyLen)
                val box = decodeBoxHeader(sliceHeader, pos, endLong)
                if (box == null) {
                    valid = false
                } else {
                    boxes.add(box)
                    pos += box.totalSize
                }
            }
        }
        return boxes.takeIf { valid }
    }

    private fun isXmpOrLocationUuid(boxBytes: ByteArray): Boolean {
        val text = String(boxBytes, Charsets.ISO_8859_1).lowercase()
        return "adobe" in text || "ns.adobe.com" in text || "xmp" in text || "gps" in text || "location" in text
    }

    private fun filterUdtaBox(
        udtaBytes: ByteArray,
        headerSize: Int,
        appendLocation: EffectiveCameraLocation?,
        depth: Int = 0,
    ): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val children = parseChildBoxes(udtaBytes, headerSize, udtaBytes.size) ?: return null
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when {
                isUdtaLocationType(udtaBytes, start + INT32_BYTE_COUNT) -> Unit
                child.type == "meta" -> {
                    val sub = udtaBytes.copyOfRange(start, start + len)
                    filterMetaLocationBox(sub, child.headerSize, depth + 1)?.let(out::write)
                }
                child.type == "uuid" -> {
                    val sub = udtaBytes.copyOfRange(start, start + len)
                    if (!isXmpOrLocationUuid(sub)) out.write(sub)
                }
                else -> out.write(udtaBytes, start, len)
            }
        }
        if (appendLocation != null) {
            out.write(buildCxyzBox(CameraMetadataEngine.formatIso6709Location(appendLocation.latitude, appendLocation.longitude)))
        }
        val payload = out.toByteArray()
        return if (payload.isEmpty()) null else wrapMp4Box(BOX_UDTA, payload)
    }

    private fun rebuildTrakBox(
        trakBytes: ByteArray,
        headerSize: Int,
        stripDeviceMetadata: Boolean,
        depth: Int = 0,
    ): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val children = parseChildBoxes(trakBytes, headerSize, trakBytes.size) ?: return null
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when (child.type) {
                "meta" -> if (!stripDeviceMetadata) {
                    filterMetaLocationBox(trakBytes.copyOfRange(start, start + len), child.headerSize, depth + 1)?.let(out::write)
                }
                "udta" -> if (!stripDeviceMetadata) {
                    filterUdtaBox(trakBytes.copyOfRange(start, start + len), child.headerSize, null, depth + 1)?.let(out::write)
                }
                "uuid" -> {
                    val sub = trakBytes.copyOfRange(start, start + len)
                    if (!stripDeviceMetadata && !isXmpOrLocationUuid(sub)) out.write(sub)
                }
                else -> out.write(trakBytes, start, len)
            }
        }
        return wrapMp4Box(BOX_TRAK, out.toByteArray())
    }

    private fun rebuildMoovBox(
        moovBytes: ByteArray,
        headerSize: Int,
        config: CameraPrivacyConfig,
        depth: Int = 0,
    ): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val children = parseChildBoxes(moovBytes, headerSize, moovBytes.size) ?: return null
        val effectiveLoc = CameraMetadataEngine.resolveEffectiveLocation(config)
        val out = ByteArrayOutputStream()
        var wroteUdta = false

        for (child in children) {
            val locToWrite = if (!wroteUdta) effectiveLoc else null
            val childOut = rebuildMoovChild(moovBytes, child, config, locToWrite, depth)
            if (childOut == null) {
                if (child.type == "trak") return null
                continue
            }
            out.write(childOut)
            if (child.type == "udta" && !config.stripDeviceMetadata && locToWrite != null) {
                wroteUdta = true
            }
        }
        if (!wroteUdta && effectiveLoc != null) {
            out.write(buildUdtaLocationBox(CameraMetadataEngine.formatIso6709Location(effectiveLoc.latitude, effectiveLoc.longitude)))
        }
        return wrapMp4Box(BOX_MOOV, out.toByteArray())
    }

    private fun rebuildMoovChild(
        moovBytes: ByteArray,
        child: Mp4BoxSlice,
        config: CameraPrivacyConfig,
        locToWrite: EffectiveCameraLocation?,
        depth: Int,
    ): ByteArray? {
        val start = child.offset.toInt()
        val slice = moovBytes.copyOfRange(start, start + child.totalSize.toInt())
        return when (child.type) {
            "meta" -> if (config.stripDeviceMetadata) null else filterMetaLocationBox(slice, child.headerSize, depth + 1)
            "udta" -> if (config.stripDeviceMetadata) null else filterUdtaBox(slice, child.headerSize, locToWrite, depth + 1)
            "uuid" -> if (config.stripDeviceMetadata || isXmpOrLocationUuid(slice)) null else slice
            "trak" -> rebuildTrakBox(slice, child.headerSize, config.stripDeviceMetadata, depth + 1)
            else -> slice
        }
    }

    private fun filterMetaLocationBox(metaBytes: ByteArray, headerSize: Int, depth: Int = 0): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val fullBoxOffset = headerSize + INT32_BYTE_COUNT
        val (childStart, prefix) = when {
            fullBoxOffset <= metaBytes.size && parseChildBoxes(metaBytes, fullBoxOffset, metaBytes.size) != null ->
                fullBoxOffset to metaBytes.copyOfRange(headerSize, fullBoxOffset)
            parseChildBoxes(metaBytes, headerSize, metaBytes.size) != null ->
                headerSize to ByteArray(0)
            else -> return metaBytes
        }
        val children = parseChildBoxes(metaBytes, childStart, metaBytes.size) ?: return metaBytes
        val blockedKeyIndices = parseBlockedLocationKeyIndices(metaBytes, children)
        val out = ByteArrayOutputStream()
        out.write(prefix)
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when {
                isUdtaLocationType(metaBytes, start + INT32_BYTE_COUNT) -> Unit
                child.type == "ilst" -> {
                    val filtered = filterIlstLocationEntries(
                        metaBytes.copyOfRange(start, start + len),
                        child.headerSize,
                        blockedKeyIndices,
                    )
                    filtered?.let(out::write)
                }
                else -> out.write(metaBytes, start, len)
            }
        }
        val payload = out.toByteArray()
        return if (payload.size <= prefix.size) null else wrapMp4Box(BOX_META, payload)
    }

    private fun parseBlockedLocationKeyIndices(metaBytes: ByteArray, children: List<Mp4BoxSlice>): Set<Int> {
        val keysBox = children.firstOrNull { it.type == "keys" } ?: return emptySet()
        val pStart = keysBox.offset.toInt() + keysBox.headerSize + INT32_BYTE_COUNT
        val pEnd = keysBox.offset.toInt() + keysBox.totalSize.toInt()
        if (pStart + INT32_BYTE_COUNT > pEnd) return emptySet()
        val entryCount = readUInt32(metaBytes, pStart).coerceAtMost(MAX_KEYS_COUNT)
        var pos = pStart + INT32_BYTE_COUNT
        val blocked = mutableSetOf<Int>()
        var idx = 1
        val limit = entryCount.toInt()
        while (idx <= limit && pos + BOX_HEADER_SIZE <= pEnd) {
            val keySize = readUInt32(metaBytes, pos)
            if (keySize < BOX_HEADER_SIZE || pos + keySize > pEnd) break
            val nameLen = (keySize - BOX_HEADER_SIZE).toInt()
            val keyName = String(metaBytes, pos + BOX_HEADER_SIZE, nameLen, Charsets.UTF_8).lowercase()
            if (isLocationKeyName(keyName)) blocked += idx
            pos += keySize.toInt()
            idx++
        }
        return blocked
    }

    private fun isLocationKeyName(keyName: String): Boolean =
        "location" in keyName || "gps" in keyName || "xyz" in keyName

    private fun filterIlstLocationEntries(
        ilstBytes: ByteArray,
        headerSize: Int,
        blockedKeyIndices: Set<Int>,
    ): ByteArray? {
        val children = parseChildBoxes(ilstBytes, headerSize, ilstBytes.size) ?: return ilstBytes
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            val keyIdx = readUInt32(ilstBytes, start + INT32_BYTE_COUNT)
            val blockedByKey = keyIdx in 1..MAX_KEYS_COUNT && keyIdx.toInt() in blockedKeyIndices
            if (!blockedByKey && !isUdtaLocationType(ilstBytes, start + INT32_BYTE_COUNT)) {
                out.write(ilstBytes, start, len)
            }
        }
        val payload = out.toByteArray()
        return if (payload.isEmpty()) null else wrapMp4Box(BOX_ILST, payload)
    }

    private data class MdatShift(val origStart: Long, val origEnd: Long, val delta: Long)

    private fun shiftChunkOffsetsInContainer(
        data: ByteArray,
        start: Int,
        end: Int,
        shifts: List<MdatShift>,
        depth: Int = 0,
    ): Boolean {
        if (depth > MAX_BOX_DEPTH) return false
        val boxes = parseChildBoxes(data, start, end) ?: return false
        return boxes.all { box ->
            val bStart = box.offset.toInt()
            val bEnd = bStart + box.totalSize.toInt()
            val payloadStart = bStart + box.headerSize
            when (box.type) {
                "trak", "mdia", "minf", "stbl" -> shiftChunkOffsetsInContainer(data, payloadStart, bEnd, shifts, depth + 1)
                "stco" -> shiftStcoEntries(data, payloadStart, bEnd, shifts)
                "co64" -> shiftCo64Entries(data, payloadStart, bEnd, shifts)
                else -> true
            }
        }
    }

    private fun resolveMdatDelta(offset: Long, shifts: List<MdatShift>): Long? {
        if (shifts.size == 1) return shifts[0].delta
        return shifts.firstOrNull { offset in it.origStart until it.origEnd }?.delta
    }

    private fun shiftStcoEntries(data: ByteArray, payloadStart: Int, bEnd: Int, shifts: List<MdatShift>): Boolean {
        if (payloadStart + STCO_HEADER_BYTES > bEnd) return false
        val countLong = readUInt32(data, payloadStart + INT32_BYTE_COUNT)
        val entriesEnd = payloadStart + STCO_HEADER_BYTES.toLong() + countLong * STCO_ENTRY_BYTES
        if (countLong > Int.MAX_VALUE || entriesEnd > bEnd) return false
        var pos = payloadStart + STCO_HEADER_BYTES
        for (i in 0 until countLong.toInt()) {
            val orig = readUInt32(data, pos)
            val delta = resolveMdatDelta(orig, shifts) ?: return false
            val updated = orig + delta
            if (updated < 0L || updated > UINT32_MAX) return false
            writeUInt32(data, pos, updated)
            pos += STCO_ENTRY_BYTES.toInt()
        }
        return true
    }

    private fun shiftCo64Entries(data: ByteArray, payloadStart: Int, bEnd: Int, shifts: List<MdatShift>): Boolean {
        if (payloadStart + STCO_HEADER_BYTES > bEnd) return false
        val countLong = readUInt32(data, payloadStart + INT32_BYTE_COUNT)
        val entriesEnd = payloadStart + STCO_HEADER_BYTES.toLong() + countLong * CO64_ENTRY_BYTES
        if (countLong > Int.MAX_VALUE || entriesEnd > bEnd) return false
        var pos = payloadStart + STCO_HEADER_BYTES
        for (i in 0 until countLong.toInt()) {
            val orig = readInt64(data, pos)
            val delta = resolveMdatDelta(orig, shifts) ?: return false
            val updated = orig + delta
            if (updated < 0L) return false
            writeInt64(data, pos, updated)
            pos += CO64_ENTRY_BYTES.toInt()
        }
        return true
    }

    private fun rebuildBoxBytes(raw: ByteArray, box: Mp4BoxSlice, config: CameraPrivacyConfig): ByteArray? = when (box.type) {
        "meta" -> if (config.stripDeviceMetadata) null else filterMetaLocationBox(raw, box.headerSize)
        "uuid" -> if (config.stripDeviceMetadata || isXmpOrLocationUuid(raw)) null else raw
        "udta" -> if (config.stripDeviceMetadata) null else filterUdtaBox(raw, box.headerSize, null)
        "moov" -> rebuildMoovBox(raw, box.headerSize, config)
        else -> raw
    }

    private fun shiftMoovOffsetsIfNeeded(moov: ByteArray?, shifts: List<MdatShift>): Boolean {
        if (shifts.isEmpty() || shifts.all { it.delta == 0L }) return true
        val targetMoov = moov ?: return false
        val headerSize = if (readUInt32(targetMoov, 0) == 1L) EXTENDED_BOX_HEADER_SIZE else BOX_HEADER_SIZE
        return shiftChunkOffsetsInContainer(targetMoov, headerSize, targetMoov.size, shifts)
    }

    fun sanitizeMp4Bytes(input: ByteArray, config: CameraPrivacyConfig): ByteArray {
        val topBoxes = parseChildBoxes(input, 0, input.size) ?: return input
        val effectiveLoc = CameraMetadataEngine.resolveEffectiveLocation(config)
        val processed = mutableListOf<Pair<String, ByteArray>>()
        val mdatShifts = mutableListOf<MdatShift>()
        var runningOffset = 0L

        for (box in topBoxes) {
            val start = box.offset.toInt()
            val raw = input.copyOfRange(start, start + box.totalSize.toInt())
            val rebuilt = if (box.type == "mdat") {
                mdatShifts.add(MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                raw
            } else {
                val out = rebuildBoxBytes(raw, box, config)
                if (box.type == "moov" && out == null) return input
                out ?: continue
            }
            processed.add(box.type to rebuilt)
            runningOffset += rebuilt.size
        }

        val moovBytes = processed.firstOrNull { it.first == "moov" }?.second
        val shouldAbort = !shiftMoovOffsetsIfNeeded(moovBytes, mdatShifts) ||
            (moovBytes == null && effectiveLoc != null)
        if (shouldAbort) return input

        return ByteArrayOutputStream(runningOffset.toInt().coerceAtLeast(input.size)).apply {
            processed.forEach { (_, bytes) -> write(bytes) }
        }.toByteArray()
    }

    private fun scanTopBoxesFromFile(file: File): List<Mp4BoxSlice>? {
        val fileLen = file.length()
        val headerBuf = ByteArray(EXTENDED_BOX_HEADER_SIZE)
        val topBoxes = mutableListOf<Mp4BoxSlice>()
        val ok = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos < fileLen) {
                    if (topBoxes.size >= MAX_BOX_SCAN_COUNT || pos + BOX_HEADER_SIZE > fileLen) return@use false
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, BOX_HEADER_SIZE)
                    val box = decodeBoxHeader(headerBuf, pos, fileLen) { buf ->
                        raf.readFully(buf, BOX_HEADER_SIZE, BOX_HEADER_SIZE)
                        true
                    } ?: return@use false
                    topBoxes.add(box)
                    pos += box.totalSize
                }
                true
            }
        }.getOrDefault(false)
        return topBoxes.takeIf { ok && it.any { box -> box.type == "moov" } }
    }

    private fun readNonMdatBoxes(file: File, topBoxes: List<Mp4BoxSlice>): Map<Long, ByteArray>? {
        val map = HashMap<Long, ByteArray>()
        val ok = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                for (box in topBoxes.filter { it.type != "mdat" }) {
                    if (box.totalSize > MAX_METADATA_BOX_BYTES) return@use false
                    val buf = ByteArray(box.totalSize.toInt())
                    raf.seek(box.offset)
                    raf.readFully(buf)
                    map[box.offset] = buf
                }
                true
            }
        }.getOrDefault(false)
        return map.takeIf { ok }
    }

    private fun assembleFileParts(
        topBoxes: List<Mp4BoxSlice>,
        nonMdatBytes: Map<Long, ByteArray>,
        config: CameraPrivacyConfig,
    ): List<Mp4OutPart>? {
        val parts = mutableListOf<Mp4OutPart>()
        val mdatShifts = mutableListOf<MdatShift>()
        var moovBytes: ByteArray? = null
        var runningOffset = 0L

        for (box in topBoxes) {
            if (box.type == "mdat") {
                mdatShifts.add(MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                parts.add(Mp4OutPart.StreamSlice(box.offset, box.totalSize))
                runningOffset += box.totalSize
                continue
            }
            val raw = nonMdatBytes[box.offset] ?: return null
            val rebuilt = rebuildBoxBytes(raw, box, config)
            if (box.type == "moov") {
                moovBytes = rebuilt ?: return null
            }
            if (rebuilt != null) {
                parts.add(Mp4OutPart.Bytes(rebuilt))
                runningOffset += rebuilt.size
            }
        }
        return parts.takeIf { shiftMoovOffsetsIfNeeded(moovBytes, mdatShifts) }
    }

    /**
     * Streaming MP4 processor: `mdat` slices copy in 64 KiB chunks without loading full video frames into RAM.
     */
    fun applyVideoMetadata(file: File, config: CameraPrivacyConfig): Boolean {
        if (!file.isFile || file.length() < BOX_HEADER_SIZE) return false
        val topBoxes = scanTopBoxesFromFile(file) ?: return false
        val nonMdatBytes = readNonMdatBoxes(file, topBoxes) ?: return false
        val parts = assembleFileParts(topBoxes, nonMdatBytes, config) ?: return false

        val tmp = File(file.parentFile, "${file.name}.meta.tmp")
        return runCatching {
            val chunkBuf = ByteArray(MDAT_COPY_CHUNK_BYTES)
            RandomAccessFile(file, "r").use { raf ->
                FileOutputStream(tmp).use { fos ->
                    parts.forEach { writePartToStream(raf, fos, it, chunkBuf) }
                    fos.fd.sync()
                }
            }
            replaceTargetFile(tmp, file)
        }.getOrElse {
            tmp.delete()
            false
        }
    }

    private fun writePartToStream(raf: RandomAccessFile, fos: FileOutputStream, part: Mp4OutPart, chunkBuf: ByteArray) {
        when (part) {
            is Mp4OutPart.Bytes -> fos.write(part.data)
            is Mp4OutPart.StreamSlice -> {
                raf.seek(part.offset)
                var remaining = part.size
                while (remaining > 0L) {
                    val toRead = minOf(chunkBuf.size.toLong(), remaining).toInt()
                    val read = raf.read(chunkBuf, 0, toRead)
                    check(read > 0) { "Unexpected EOF while copying mdat" }
                    fos.write(chunkBuf, 0, read)
                    remaining -= read
                }
            }
        }
    }

    private fun replaceTargetFile(tmp: File, file: File): Boolean {
        if (!tmp.isFile || tmp.length() <= 0L) return false
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return true
    }

    fun extractMp4Location(input: ByteArray): String? {
        val topBoxes = parseChildBoxes(input, 0, input.size) ?: return null
        val moov = topBoxes.firstOrNull { it.type == "moov" } ?: return null
        val moovStart = moov.offset.toInt()
        val moovChildren = parseChildBoxes(input, moovStart + moov.headerSize, moovStart + moov.totalSize.toInt()) ?: return null
        return moovChildren
            .filter { it.type == "udta" }
            .firstNotNullOfOrNull { extractCxyzFromUdta(input, it) }
    }

    private fun extractCxyzFromUdta(input: ByteArray, udta: Mp4BoxSlice): String? {
        val uStart = udta.offset.toInt()
        val uChildren = parseChildBoxes(input, uStart + udta.headerSize, uStart + udta.totalSize.toInt()) ?: return null
        for (uChild in uChildren) {
            val cStart = uChild.offset.toInt()
            if (isCxyzBoxAt(input, cStart + INT32_BYTE_COUNT)) {
                val pStart = cStart + uChild.headerSize
                val pEnd = cStart + uChild.totalSize.toInt()
                if (pStart + CXYZ_HEADER_BYTES <= pEnd) {
                    val strLen = ((input[pStart].toInt() and BYTE_MASK) shl SHIFT_8) or (input[pStart + 1].toInt() and BYTE_MASK)
                    if (pStart + CXYZ_HEADER_BYTES + strLen <= pEnd) {
                        return String(input, pStart + CXYZ_HEADER_BYTES, strLen, Charsets.UTF_8)
                    }
                }
            }
        }
        return null
    }

    private fun isCxyzBoxAt(input: ByteArray, offset: Int): Boolean =
        (input[offset].toInt() and BYTE_MASK) == QT_CXYZ_TAG_PREFIX &&
            (input[offset + 1].toInt() and BYTE_MASK) == 'x'.code &&
            (input[offset + 2].toInt() and BYTE_MASK) == 'y'.code &&
            (input[offset + BYTE_OFFSET_3].toInt() and BYTE_MASK) == 'z'.code

    fun extractMp4Location(file: File): String? {
        if (!file.isFile || file.length() < BOX_HEADER_SIZE) return null
        val fileLen = file.length()
        val headerBuf = ByteArray(EXTENDED_BOX_HEADER_SIZE)
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos + BOX_HEADER_SIZE <= fileLen) {
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, BOX_HEADER_SIZE)
                    val box = decodeBoxHeader(headerBuf, pos, fileLen) { buf ->
                        raf.readFully(buf, BOX_HEADER_SIZE, BOX_HEADER_SIZE)
                        true
                    } ?: return@use null
                    if (box.type == "moov" && box.totalSize <= MAX_METADATA_BOX_BYTES) {
                        val moovBuf = ByteArray(box.totalSize.toInt())
                        raf.seek(pos)
                        raf.readFully(moovBuf)
                        return@use extractMp4Location(moovBuf)
                    }
                    pos += box.totalSize
                }
                null
            }
        }.getOrNull()
    }
}
