package app.mbrowser.engine

/**
 * Helper handling MP4 chunk/fragment offset shifting (`stco`/`co64`/`tfhd`/`tfra`)
 * and location extraction (`©xyz`, `loci`, `meta/ilst`, `trak/udta`).
 */
internal object Mp4OffsetAndQueryHelper {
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
    private const val SHIFT_4 = 4
    private const val SHIFT_2 = 2
    private const val TOP_BYTE_SHIFT = 56
    private const val QT_CXYZ_TAG_PREFIX = 0xA9
    private const val CXYZ_HEADER_BYTES = 4
    private const val STCO_HEADER_BYTES = 8
    private const val STCO_ENTRY_BYTES = 4L
    private const val CO64_ENTRY_BYTES = 8L
    private const val MAX_BOX_DEPTH = 16
    private const val TFHD_FLAG_BASE_DATA_OFFSET = 0x000001L
    private const val TFHD_FLAGS_MASK = 0x00FFFFFFL
    private const val TFHD_BASE_DATA_OFFSET_POS = 8
    private const val TFRA_HEADER_FIXED_BYTES = 12
    private const val TFRA_ENTRY_BYTES_MASK = 0x03
    private const val TFRA_V0_FIXED_BYTES = 8
    private const val TFRA_V1_FIXED_BYTES = 16
    private const val TFRA_V0_OFFSET_POS = 4
    private const val TFRA_V1_OFFSET_POS = 8
    private const val LOCI_PREFIX_BYTES = 6

    internal data class MdatShift(val origStart: Long, val origEnd: Long, val delta: Long)

    internal fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and LONG_BYTE_MASK) shl SHIFT_24) or
            ((bytes[offset + 1].toLong() and LONG_BYTE_MASK) shl SHIFT_16) or
            ((bytes[offset + 2].toLong() and LONG_BYTE_MASK) shl SHIFT_8) or
            (bytes[offset + BYTE_OFFSET_3].toLong() and LONG_BYTE_MASK)

    internal fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = ((value ushr SHIFT_24) and LONG_BYTE_MASK).toByte()
        bytes[offset + 1] = ((value ushr SHIFT_16) and LONG_BYTE_MASK).toByte()
        bytes[offset + 2] = ((value ushr SHIFT_8) and LONG_BYTE_MASK).toByte()
        bytes[offset + BYTE_OFFSET_3] = (value and LONG_BYTE_MASK).toByte()
    }

    internal fun readInt64(bytes: ByteArray, offset: Int): Long {
        var acc = 0L
        for (i in 0 until INT64_BYTE_COUNT) {
            acc = (acc shl SHIFT_8) or (bytes[offset + i].toLong() and LONG_BYTE_MASK)
        }
        return acc
    }

    internal fun writeInt64(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until INT64_BYTE_COUNT) {
            bytes[offset + i] = ((value ushr (TOP_BYTE_SHIFT - i * SHIFT_8)) and LONG_BYTE_MASK).toByte()
        }
    }

    fun shiftChunkOffsetsInContainer(
        data: ByteArray,
        start: Int,
        end: Int,
        shifts: List<MdatShift>,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
        depth: Int = 0,
    ): Boolean {
        if (depth > MAX_BOX_DEPTH) return false
        val boxes = parseChildren(data, start, end) ?: return false
        return boxes.all { box ->
            val bStart = box.offset.toInt()
            val bEnd = bStart + box.totalSize.toInt()
            val payloadStart = bStart + box.headerSize
            when (box.type) {
                "trak", "mdia", "minf", "stbl" ->
                    shiftChunkOffsetsInContainer(data, payloadStart, bEnd, shifts, parseChildren, depth + 1)
                "stco" -> shiftStcoEntries(data, payloadStart, bEnd, shifts)
                "co64" -> shiftCo64Entries(data, payloadStart, bEnd, shifts)
                else -> true
            }
        }
    }

    private fun resolveMdatDelta(offset: Long, shifts: List<MdatShift>): Long? =
        if (shifts.size == 1) shifts[0].delta else shifts.firstOrNull { offset in it.origStart until it.origEnd }?.delta

    private fun shiftStcoEntries(data: ByteArray, payloadStart: Int, bEnd: Int, shifts: List<MdatShift>): Boolean {
        if (payloadStart + STCO_HEADER_BYTES > bEnd) return false
        val countLong = readUInt32(data, payloadStart + INT32_BYTE_COUNT)
        val entriesEnd = payloadStart + STCO_HEADER_BYTES.toLong() + countLong * STCO_ENTRY_BYTES
        if (countLong > Int.MAX_VALUE || entriesEnd > bEnd) return false
        var pos = payloadStart + STCO_HEADER_BYTES
        for (i in 0 until countLong.toInt()) {
            val orig = readUInt32(data, pos)
            if (orig != 0L) {
                val delta = resolveMdatDelta(orig, shifts) ?: return false
                val updated = orig + delta
                if (updated < 0L || updated > UINT32_MAX) return false
                writeUInt32(data, pos, updated)
            }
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
            if (orig != 0L) {
                val delta = resolveMdatDelta(orig, shifts) ?: return false
                val updated = orig + delta
                if (updated < 0L) return false
                writeInt64(data, pos, updated)
            }
            pos += CO64_ENTRY_BYTES.toInt()
        }
        return true
    }

    fun shiftMoofBaseOffsets(
        moof: ByteArray,
        boxShifts: List<MdatShift>,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
    ): Boolean {
        if (boxShifts.isEmpty()) return true
        val headerSize = if (readUInt32(moof, 0) == 1L) EXTENDED_BOX_HEADER_SIZE else BOX_HEADER_SIZE
        val children = parseChildren(moof, headerSize, moof.size) ?: return false
        return children.filter { it.type == "traf" }.all { traf ->
            val trafChildren = parseChildren(moof, traf.offset.toInt() + traf.headerSize, traf.offset.toInt() + traf.totalSize.toInt())
                ?: return@all false
            trafChildren.filter { it.type == "tfhd" }.all { tfhd ->
                shiftTfhdBaseOffset(moof, tfhd.offset.toInt() + tfhd.headerSize, tfhd.offset.toInt() + tfhd.totalSize.toInt(), boxShifts)
            }
        }
    }

    private fun shiftTfhdBaseOffset(data: ByteArray, payloadStart: Int, bEnd: Int, shifts: List<MdatShift>): Boolean {
        if (payloadStart + TFHD_BASE_DATA_OFFSET_POS > bEnd) return false
        val flags = readUInt32(data, payloadStart) and TFHD_FLAGS_MASK
        if ((flags and TFHD_FLAG_BASE_DATA_OFFSET) == 0L) return true
        val pos = payloadStart + TFHD_BASE_DATA_OFFSET_POS
        if (pos + INT64_BYTE_COUNT > bEnd) return false
        val orig = readInt64(data, pos)
        val delta = shifts.firstOrNull { orig in it.origStart until it.origEnd }?.delta ?: return true
        val updated = orig + delta
        if (updated < 0L) return false
        writeInt64(data, pos, updated)
        return true
    }

    fun shiftMfraOffsets(
        mfra: ByteArray,
        moofShifts: List<MdatShift>,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
    ): Boolean {
        if (moofShifts.isEmpty()) return true
        val headerSize = if (readUInt32(mfra, 0) == 1L) EXTENDED_BOX_HEADER_SIZE else BOX_HEADER_SIZE
        val children = parseChildren(mfra, headerSize, mfra.size) ?: return false
        return children.filter { it.type == "tfra" }.all { tfra ->
            shiftTfraEntries(mfra, tfra.offset.toInt() + tfra.headerSize, tfra.offset.toInt() + tfra.totalSize.toInt(), moofShifts)
        }
    }

    private fun shiftTfraEntries(data: ByteArray, payloadStart: Int, bEnd: Int, moofShifts: List<MdatShift>): Boolean {
        if (payloadStart + TFRA_HEADER_FIXED_BYTES + INT32_BYTE_COUNT > bEnd) return false
        val version = data[payloadStart].toInt() and BYTE_MASK
        val lenSpec = data[payloadStart + TFRA_HEADER_FIXED_BYTES - 1].toInt() and BYTE_MASK
        val trafLen = ((lenSpec ushr SHIFT_4) and TFRA_ENTRY_BYTES_MASK) + 1
        val trunLen = ((lenSpec ushr SHIFT_2) and TFRA_ENTRY_BYTES_MASK) + 1
        val sampleLen = (lenSpec and TFRA_ENTRY_BYTES_MASK) + 1
        val entryCount = readUInt32(data, payloadStart + TFRA_HEADER_FIXED_BYTES)
        val fixedSize = if (version == 1) TFRA_V1_FIXED_BYTES else TFRA_V0_FIXED_BYTES
        val entrySize = fixedSize.toLong() + trafLen + trunLen + sampleLen
        var pos = payloadStart + TFRA_HEADER_FIXED_BYTES + INT32_BYTE_COUNT
        if (entryCount > Int.MAX_VALUE || pos.toLong() + entryCount * entrySize > bEnd) return false
        for (i in 0 until entryCount.toInt()) {
            val moofPos = pos + if (version == 1) TFRA_V1_OFFSET_POS else TFRA_V0_OFFSET_POS
            val orig = if (version == 1) readInt64(data, moofPos) else readUInt32(data, moofPos)
            val delta = moofShifts.firstOrNull { orig == it.origStart }?.delta ?: 0L
            val updated = orig + delta
            if (updated < 0L || (version != 1 && updated > UINT32_MAX)) return false
            if (version == 1) writeInt64(data, moofPos, updated) else writeUInt32(data, moofPos, updated)
            pos += entrySize.toInt()
        }
        return true
    }

    fun extractLocation(
        input: ByteArray,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
        parseBlockedKeys: (ByteArray, List<Mp4BoxSlice>) -> Set<Int>?,
    ): String? {
        val topBoxes = parseChildren(input, 0, input.size) ?: return null
        val moov = topBoxes.firstOrNull { it.type == "moov" } ?: return null
        val mStart = moov.offset.toInt()
        val moovChildren = parseChildren(input, mStart + moov.headerSize, mStart + moov.totalSize.toInt()) ?: return null
        return moovChildren.filter { it.type == "udta" }.firstNotNullOfOrNull { extractCxyzOrLoci(input, it, parseChildren) }
            ?: moovChildren.filter { it.type == "meta" }
                .firstNotNullOfOrNull { extractLocationFromMeta(input, it, parseChildren, parseBlockedKeys) }
            ?: moovChildren.filter { it.type == "trak" }.firstNotNullOfOrNull { trak ->
                val tStart = trak.offset.toInt()
                val tChildren = parseChildren(input, tStart + trak.headerSize, tStart + trak.totalSize.toInt())
                    ?: return@firstNotNullOfOrNull null
                tChildren.filter { it.type == "udta" }.firstNotNullOfOrNull { extractCxyzOrLoci(input, it, parseChildren) }
            }
    }

    private fun extractLocationFromMeta(
        input: ByteArray,
        meta: Mp4BoxSlice,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
        parseBlockedKeys: (ByteArray, List<Mp4BoxSlice>) -> Set<Int>?,
    ): String? {
        val mStart = meta.offset.toInt()
        val mEnd = mStart + meta.totalSize.toInt()
        val fullStart = mStart + meta.headerSize + INT32_BYTE_COUNT
        val resolved = (if (fullStart <= mEnd) parseChildren(input, fullStart, mEnd) else null)
            ?: parseChildren(input, mStart + meta.headerSize, mEnd)
            ?: return null
        val blocked = parseBlockedKeys(input, resolved)?.takeIf { it.isNotEmpty() } ?: return null
        val ilst = resolved.firstOrNull { it.type == "ilst" } ?: return null
        val iStart = ilst.offset.toInt()
        val iChildren = parseChildren(input, iStart + ilst.headerSize, iStart + ilst.totalSize.toInt()) ?: return null
        return iChildren.firstNotNullOfOrNull { entry ->
            extractMetaEntryValue(input, entry, blocked, parseChildren)
        }
    }

    private fun extractMetaEntryValue(
        input: ByteArray,
        entry: Mp4BoxSlice,
        blocked: Set<Int>,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
    ): String? {
        val eStart = entry.offset.toInt()
        val keyIdx = readUInt32(input, eStart + INT32_BYTE_COUNT)
        if (keyIdx.toInt() !in blocked) return null
        val dataBox = parseChildren(input, eStart + entry.headerSize, eStart + entry.totalSize.toInt())
            ?.firstOrNull { it.type == "data" } ?: return null
        val dPayload = dataBox.offset.toInt() + dataBox.headerSize + BOX_HEADER_SIZE
        val dEnd = dataBox.offset.toInt() + dataBox.totalSize.toInt()
        return if (dPayload < dEnd) String(input, dPayload, dEnd - dPayload, Charsets.UTF_8) else null
    }

    private fun extractCxyzOrLoci(
        input: ByteArray,
        udta: Mp4BoxSlice,
        parseChildren: (ByteArray, Int, Int) -> List<Mp4BoxSlice>?,
    ): String? {
        val uStart = udta.offset.toInt()
        val uChildren = parseChildren(input, uStart + udta.headerSize, uStart + udta.totalSize.toInt()) ?: return null
        return uChildren.firstNotNullOfOrNull { uChild ->
            val cStart = uChild.offset.toInt()
            val pStart = cStart + uChild.headerSize
            val pEnd = cStart + uChild.totalSize.toInt()
            when {
                isCxyzBoxAt(input, cStart + INT32_BYTE_COUNT) && pStart + CXYZ_HEADER_BYTES <= pEnd -> {
                    val strLen = ((input[pStart].toInt() and BYTE_MASK) shl SHIFT_8) or (input[pStart + 1].toInt() and BYTE_MASK)
                    if (pStart + CXYZ_HEADER_BYTES + strLen <= pEnd) {
                        String(input, pStart + CXYZ_HEADER_BYTES, strLen, Charsets.UTF_8)
                    } else null
                }
                uChild.type == "loci" && pStart + LOCI_PREFIX_BYTES < pEnd -> {
                    val nul = (pStart + LOCI_PREFIX_BYTES until pEnd).firstOrNull { input[it] == 0.toByte() } ?: pEnd
                    if (nul > pStart + LOCI_PREFIX_BYTES) {
                        String(input, pStart + LOCI_PREFIX_BYTES, nul - (pStart + LOCI_PREFIX_BYTES), Charsets.UTF_8)
                    } else null
                }
                else -> null
            }
        }
    }

    private fun isCxyzBoxAt(input: ByteArray, offset: Int): Boolean =
        (input[offset].toInt() and BYTE_MASK) == QT_CXYZ_TAG_PREFIX &&
            (input[offset + 1].toInt() and BYTE_MASK) == 'x'.code &&
            (input[offset + 2].toInt() and BYTE_MASK) == 'y'.code &&
            (input[offset + BYTE_OFFSET_3].toInt() and BYTE_MASK) == 'z'.code
}
