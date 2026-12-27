package app.mbrowser.engine

import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream

internal object Mp4BoxTreeSanitizer {
    const val BYTE_MASK = 0xFF
    const val INT32_BYTE_COUNT = 4
    const val BYTE_OFFSET_3 = 3
    const val BOX_HEADER_SIZE = 8
    const val EXTENDED_BOX_HEADER_SIZE = 16
    const val SHIFT_8 = 8
    const val QT_CXYZ_TAG_PREFIX = 0xA9
    const val QT_LANG_UND_HI: Byte = 0x15
    const val QT_LANG_UND_LO: Byte = 0xC7.toByte()
    const val CXYZ_HEADER_BYTES = 4
    const val MAX_METADATA_BOX_BYTES = 32L * 1024L * 1024L
    const val MAX_TOTAL_METADATA_BYTES = 64L * 1024L * 1024L
    const val MAX_KEYS_COUNT = 4096L
    const val MAX_BOX_SCAN_COUNT = 4096
    const val MAX_BOX_DEPTH = 16
    const val MDAT_COPY_CHUNK_BYTES = 64 * 1024
    const val FULLBOX_HEADER_EXTRA = 4
    const val HDLR_VENDOR_OFFSET_V0 = 24
    const val MVHD_TIMESTAMPS_V0_LEN = 8
    const val MVHD_TIMESTAMPS_V1_LEN = 16
    val XMP_UUID_BYTES = byteArrayOf(
        0xBE.toByte(), 0x7A.toByte(), 0xCF.toByte(), 0xCB.toByte(),
        0x97.toByte(), 0xA9.toByte(), 0x42.toByte(), 0xE8.toByte(),
        0x9C.toByte(), 0x71.toByte(), 0x99.toByte(), 0x94.toByte(),
        0x91.toByte(), 0xE3.toByte(), 0xAF.toByte(), 0xAC.toByte(),
    )
    val LOCATION_KEY_TOKENS = listOf(
        "location", "gps", "xyz", "coord", "latitude", "longitude",
        "altitude", "geo", "iso6709", "place", "city", "country",
    )

    val BOX_UDTA = byteArrayOf('u'.code.toByte(), 'd'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())
    val BOX_CXYZ = byteArrayOf(QT_CXYZ_TAG_PREFIX.toByte(), 'x'.code.toByte(), 'y'.code.toByte(), 'z'.code.toByte())
    val BOX_MOOV = byteArrayOf('m'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte())
    val BOX_TRAK = byteArrayOf('t'.code.toByte(), 'r'.code.toByte(), 'a'.code.toByte(), 'k'.code.toByte())
    val BOX_META = byteArrayOf('m'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte())
    val BOX_ILST = byteArrayOf('i'.code.toByte(), 'l'.code.toByte(), 's'.code.toByte(), 't'.code.toByte())

    fun readUInt32(bytes: ByteArray, offset: Int): Long = Mp4OffsetAndQueryHelper.readUInt32(bytes, offset)

    fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) = Mp4OffsetAndQueryHelper.writeUInt32(bytes, offset, value)

    fun readInt64(bytes: ByteArray, offset: Int): Long = Mp4OffsetAndQueryHelper.readInt64(bytes, offset)

    fun readBoxType(bytes: ByteArray, offset: Int): String =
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

    fun decodeBoxHeader(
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

    fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<Mp4BoxSlice>? {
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
        if (boxBytes.size >= BOX_HEADER_SIZE + XMP_UUID_BYTES.size) {
            var matchesXmpUuid = true
            for (i in XMP_UUID_BYTES.indices) {
                if (boxBytes[BOX_HEADER_SIZE + i] != XMP_UUID_BYTES[i]) {
                    matchesXmpUuid = false
                    break
                }
            }
            if (matchesXmpUuid) return true
        }
        val candidates = listOf(
            String(boxBytes, Charsets.ISO_8859_1).lowercase(),
            String(boxBytes, Charsets.UTF_16LE).lowercase(),
            String(boxBytes, Charsets.UTF_16BE).lowercase(),
        )
        return candidates.any { text ->
            "adobe" in text || "ns.adobe.com" in text || "xmp" in text || "gps" in text || "location" in text
        }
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

    private fun zeroFullBoxTimestamps(box: ByteArray, headerSize: Int) {
        if (box.size < headerSize + FULLBOX_HEADER_EXTRA + MVHD_TIMESTAMPS_V0_LEN) return
        val version = box[headerSize].toInt() and BYTE_MASK
        val tsLen = if (version == 1) MVHD_TIMESTAMPS_V1_LEN else MVHD_TIMESTAMPS_V0_LEN
        val tsStart = headerSize + FULLBOX_HEADER_EXTRA
        if (tsStart + tsLen <= box.size) {
            java.util.Arrays.fill(box, tsStart, tsStart + tsLen, 0.toByte())
        }
    }

    private fun stripHdlrVendorString(box: ByteArray, headerSize: Int) {
        val vendorStart = headerSize + HDLR_VENDOR_OFFSET_V0
        if (vendorStart < box.size) {
            java.util.Arrays.fill(box, vendorStart, box.size, 0.toByte())
        }
    }

    private fun rebuildContainerChildren(
        containerBytes: ByteArray,
        boxType: ByteArray,
        headerSize: Int,
        stripDeviceMetadata: Boolean,
        depth: Int,
    ): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val children = parseChildBoxes(containerBytes, headerSize, containerBytes.size) ?: return null
        val out = ByteArrayOutputStream()
        for (child in children) {
            val start = child.offset.toInt()
            val slice = containerBytes.copyOfRange(start, start + child.totalSize.toInt())
            val rebuilt = rebuildNestedChild(slice, child, stripDeviceMetadata, depth + 1)
            if (rebuilt != null) out.write(rebuilt)
        }
        return wrapMp4Box(boxType, out.toByteArray())
    }

    private fun rebuildNestedChild(
        slice: ByteArray,
        child: Mp4BoxSlice,
        stripDeviceMetadata: Boolean,
        depth: Int,
    ): ByteArray? = when (child.type) {
        "meta" -> if (stripDeviceMetadata) null else filterMetaLocationBox(slice, child.headerSize, depth)
        "udta" -> if (stripDeviceMetadata) null else filterUdtaBox(slice, child.headerSize, null, depth)
        "uuid" -> if (stripDeviceMetadata || isXmpOrLocationUuid(slice)) null else slice
        "free", "skip", "wide" -> if (stripDeviceMetadata) null else slice
        "tkhd", "mdhd" -> slice.also { if (stripDeviceMetadata) zeroFullBoxTimestamps(it, child.headerSize) }
        "hdlr" -> slice.also { if (stripDeviceMetadata) stripHdlrVendorString(it, child.headerSize) }
        "mdia", "minf", "stbl", "edts", "traf" -> {
            if (stripDeviceMetadata) {
                rebuildContainerChildren(
                    slice,
                    child.type.toByteArray(Charsets.ISO_8859_1),
                    child.headerSize,
                    stripDeviceMetadata = true,
                    depth = depth,
                )
            } else {
                slice
            }
        }
        else -> slice
    }

    private fun rebuildTrakBox(
        trakBytes: ByteArray,
        headerSize: Int,
        stripDeviceMetadata: Boolean,
        depth: Int = 0,
    ): ByteArray? = rebuildContainerChildren(trakBytes, BOX_TRAK, headerSize, stripDeviceMetadata, depth)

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
            "mvhd" -> slice.also { if (config.stripDeviceMetadata) zeroFullBoxTimestamps(it, child.headerSize) }
            "meta" -> if (config.stripDeviceMetadata) null else filterMetaLocationBox(slice, child.headerSize, depth + 1)
            "udta" -> if (config.stripDeviceMetadata) null else filterUdtaBox(slice, child.headerSize, locToWrite, depth + 1)
            "uuid" -> if (config.stripDeviceMetadata || isXmpOrLocationUuid(slice)) null else slice
            "free", "skip", "wide" -> if (config.stripDeviceMetadata) null else slice
            "trak" -> rebuildTrakBox(slice, child.headerSize, config.stripDeviceMetadata, depth + 1)
            else -> slice
        }
    }

    private fun filterMetaLocationBox(metaBytes: ByteArray, headerSize: Int, depth: Int = 0): ByteArray? {
        if (depth > MAX_BOX_DEPTH) return null
        val fullBoxOffset = headerSize + INT32_BYTE_COUNT
        val resolved = when {
            fullBoxOffset <= metaBytes.size -> parseChildBoxes(metaBytes, fullBoxOffset, metaBytes.size)
                ?.let { it to metaBytes.copyOfRange(headerSize, fullBoxOffset) }
            else -> null
        } ?: parseChildBoxes(metaBytes, headerSize, metaBytes.size)?.let { it to ByteArray(0) } ?: return null
        val (children, prefix) = resolved
        val blockedKeyIndices = parseBlockedLocationKeyIndices(metaBytes, children) ?: return null
        val out = ByteArrayOutputStream()
        out.write(prefix)
        for (child in children) {
            val start = child.offset.toInt()
            val len = child.totalSize.toInt()
            when {
                isUdtaLocationType(metaBytes, start + INT32_BYTE_COUNT) -> Unit
                child.type == "ilst" -> filterIlstLocationEntries(
                    metaBytes.copyOfRange(start, start + len),
                    child.headerSize,
                    blockedKeyIndices,
                )?.let(out::write)
                else -> out.write(metaBytes, start, len)
            }
        }
        val payload = out.toByteArray()
        return if (payload.size <= prefix.size) null else wrapMp4Box(BOX_META, payload)
    }

    fun parseBlockedLocationKeyIndices(metaBytes: ByteArray, children: List<Mp4BoxSlice>): Set<Int>? {
        val keysBox = children.firstOrNull { it.type == "keys" } ?: return emptySet()
        val pStart = keysBox.offset.toInt() + keysBox.headerSize + INT32_BYTE_COUNT
        val pEnd = keysBox.offset.toInt() + keysBox.totalSize.toInt()
        if (pStart + INT32_BYTE_COUNT > pEnd) return null
        val entryCount = readUInt32(metaBytes, pStart)
        if (entryCount > MAX_KEYS_COUNT) return null
        var pos = pStart + INT32_BYTE_COUNT
        val blocked = mutableSetOf<Int>()
        val limit = entryCount.toInt()
        for (idx in 1..limit) {
            if (pos + BOX_HEADER_SIZE > pEnd) return null
            val keySize = readUInt32(metaBytes, pos)
            if (keySize < BOX_HEADER_SIZE || pos + keySize > pEnd) return null
            val nameLen = (keySize - BOX_HEADER_SIZE).toInt()
            val keyName = String(metaBytes, pos + BOX_HEADER_SIZE, nameLen, Charsets.UTF_8).lowercase()
            if (isLocationKeyName(keyName)) blocked += idx
            pos += keySize.toInt()
        }
        return blocked
    }

    private fun isLocationKeyName(keyName: String): Boolean =
        LOCATION_KEY_TOKENS.any { it in keyName }

    private fun filterIlstLocationEntries(
        ilstBytes: ByteArray,
        headerSize: Int,
        blockedKeyIndices: Set<Int>,
    ): ByteArray? {
        val children = parseChildBoxes(ilstBytes, headerSize, ilstBytes.size) ?: return null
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

    fun rebuildBoxBytes(raw: ByteArray, box: Mp4BoxSlice, config: CameraPrivacyConfig): ByteArray? = when (box.type) {
        "meta" -> if (config.stripDeviceMetadata) null else filterMetaLocationBox(raw, box.headerSize)
        "uuid" -> if (config.stripDeviceMetadata || isXmpOrLocationUuid(raw)) null else raw
        "udta" -> if (config.stripDeviceMetadata) null else filterUdtaBox(raw, box.headerSize, null)
        "free", "skip", "wide" -> if (config.stripDeviceMetadata) null else raw
        "moof" -> if (config.stripDeviceMetadata) {
            rebuildContainerChildren(raw, "moof".toByteArray(Charsets.ISO_8859_1), box.headerSize, true, 1)
        } else raw
        "moov" -> rebuildMoovBox(raw, box.headerSize, config)
        else -> raw
    }

    fun shiftMoovOffsetsIfNeeded(moov: ByteArray?, shifts: List<Mp4OffsetAndQueryHelper.MdatShift>): Boolean {
        if (shifts.isEmpty() || shifts.all { it.delta == 0L }) return true
        val targetMoov = moov ?: return false
        val headerSize = if (readUInt32(targetMoov, 0) == 1L) EXTENDED_BOX_HEADER_SIZE else BOX_HEADER_SIZE
        return Mp4OffsetAndQueryHelper.shiftChunkOffsetsInContainer(targetMoov, headerSize, targetMoov.size, shifts, ::parseChildBoxes)
    }

}
