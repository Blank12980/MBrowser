package app.mbrowser.engine

import app.mbrowser.data.CameraPrivacyConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

internal data class Mp4BoxSlice(
    val type: String,
    val offset: Long,
    val headerSize: Int,
    val totalSize: Long,
)

internal object Mp4MetadataCodec {

    private sealed interface Mp4OutPart {
        class Bytes(val data: ByteArray) : Mp4OutPart
        class StreamSlice(val offset: Long, val size: Long) : Mp4OutPart
    }


    fun buildCxyzBox(iso6709: String): ByteArray = Mp4BoxTreeSanitizer.buildCxyzBox(iso6709)

    fun buildUdtaLocationBox(iso6709: String): ByteArray = Mp4BoxTreeSanitizer.buildUdtaLocationBox(iso6709)

    fun sanitizeMp4Bytes(input: ByteArray, config: CameraPrivacyConfig): ByteArray =
        sanitizeMp4BytesOrNull(input, config)
            ?: throw IllegalArgumentException("Unable to safely sanitize MP4 metadata")

    fun sanitizeMp4BytesOrNull(input: ByteArray, config: CameraPrivacyConfig): ByteArray? {
        val topBoxes = Mp4BoxTreeSanitizer.parseChildBoxes(input, 0, input.size) ?: return null
        if (topBoxes.count { it.type == "moov" } != 1) return null
        val processed = mutableListOf<Pair<String, ByteArray>>()
        val mdatShifts = mutableListOf<Mp4OffsetAndQueryHelper.MdatShift>()
        val moofShifts = mutableListOf<Mp4OffsetAndQueryHelper.MdatShift>()
        var runningOffset = 0L

        for (box in topBoxes) {
            val rebuilt = rebuildTopLevelBox(input, box, config)
            if (box.type == "moov" && rebuilt == null) return null
            if (rebuilt != null) {
                if (box.type == "mdat") {
                    mdatShifts.add(Mp4OffsetAndQueryHelper.MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                } else if (box.type == "moof") {
                    moofShifts.add(Mp4OffsetAndQueryHelper.MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                }
                processed.add(box.type to rebuilt)
                runningOffset += rebuilt.size
            }
        }
        return finalizeSanitizedMp4(processed, mdatShifts, moofShifts, runningOffset, input.size)
    }

    private fun rebuildTopLevelBox(input: ByteArray, box: Mp4BoxSlice, config: CameraPrivacyConfig): ByteArray? {
        val start = box.offset.toInt()
        val raw = input.copyOfRange(start, start + box.totalSize.toInt())
        return if (box.type == "mdat") raw else Mp4BoxTreeSanitizer.rebuildBoxBytes(raw, box, config)
    }

    private fun finalizeSanitizedMp4(
        processed: List<Pair<String, ByteArray>>,
        mdatShifts: List<Mp4OffsetAndQueryHelper.MdatShift>,
        moofShifts: List<Mp4OffsetAndQueryHelper.MdatShift>,
        runningOffset: Long,
        fallbackCap: Int,
    ): ByteArray? {
        val moovBytes = processed.firstOrNull { it.first == "moov" }?.second
        val allShifts = mdatShifts + moofShifts
        val shiftOk = Mp4BoxTreeSanitizer.shiftMoovOffsetsIfNeeded(moovBytes, mdatShifts) &&
            processed.filter { it.first == "moof" }.all {
                Mp4OffsetAndQueryHelper.shiftMoofBaseOffsets(it.second, allShifts, Mp4BoxTreeSanitizer::parseChildBoxes)
            } &&
            processed.filter { it.first == "mfra" }.all {
                Mp4OffsetAndQueryHelper.shiftMfraOffsets(it.second, moofShifts, Mp4BoxTreeSanitizer::parseChildBoxes)
            }
        if (!shiftOk) return null
        return ByteArrayOutputStream(runningOffset.toInt().coerceAtLeast(fallbackCap)).apply {
            processed.forEach { (_, bytes) -> write(bytes) }
        }.toByteArray()
    }

    private fun scanTopBoxesFromFile(file: File): List<Mp4BoxSlice>? {
        val fileLen = file.length()
        val headerBuf = ByteArray(Mp4BoxTreeSanitizer.EXTENDED_BOX_HEADER_SIZE)
        val topBoxes = mutableListOf<Mp4BoxSlice>()
        val ok = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos < fileLen) {
                    val overLimit = topBoxes.size >= Mp4BoxTreeSanitizer.MAX_BOX_SCAN_COUNT ||
                        pos + Mp4BoxTreeSanitizer.BOX_HEADER_SIZE > fileLen
                    if (overLimit) return@use false
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE)
                    val box = Mp4BoxTreeSanitizer.decodeBoxHeader(headerBuf, pos, fileLen) { buf ->
                        raf.readFully(buf, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE)
                        true
                    } ?: return@use false
                    topBoxes.add(box)
                    pos += box.totalSize
                }
                true
            }
        }.getOrDefault(false)
        return topBoxes.takeIf { ok && it.count { box -> box.type == "moov" } == 1 }
    }

    private fun readNonMdatBoxes(file: File, topBoxes: List<Mp4BoxSlice>): Map<Long, ByteArray>? {
        val map = HashMap<Long, ByteArray>()
        var totalBytes = 0L
        val ok = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                for (box in topBoxes.filter { it.type != "mdat" }) {
                    val tooLarge = box.totalSize > Mp4BoxTreeSanitizer.MAX_METADATA_BOX_BYTES ||
                        totalBytes + box.totalSize > Mp4BoxTreeSanitizer.MAX_TOTAL_METADATA_BYTES
                    if (tooLarge) {
                        return@use false
                    }
                    val buf = ByteArray(box.totalSize.toInt())
                    raf.seek(box.offset)
                    raf.readFully(buf)
                    totalBytes += box.totalSize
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
        val mdatShifts = mutableListOf<Mp4OffsetAndQueryHelper.MdatShift>()
        val moofShifts = mutableListOf<Mp4OffsetAndQueryHelper.MdatShift>()
        var moovBytes: ByteArray? = null
        val moofParts = mutableListOf<ByteArray>()
        val mfraParts = mutableListOf<ByteArray>()
        var runningOffset = 0L

        for (box in topBoxes) {
            if (box.type == "mdat") {
                mdatShifts.add(Mp4OffsetAndQueryHelper.MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                parts.add(Mp4OutPart.StreamSlice(box.offset, box.totalSize))
                runningOffset += box.totalSize
                continue
            }
            val raw = nonMdatBytes[box.offset] ?: return null
            val rebuilt = Mp4BoxTreeSanitizer.rebuildBoxBytes(raw, box, config)
            if (box.type == "moov") {
                moovBytes = rebuilt ?: return null
            }
            if (rebuilt != null) {
                if (box.type == "moof") {
                    moofShifts.add(Mp4OffsetAndQueryHelper.MdatShift(box.offset, box.offset + box.totalSize, runningOffset - box.offset))
                    moofParts.add(rebuilt)
                } else if (box.type == "mfra") {
                    mfraParts.add(rebuilt)
                }
                parts.add(Mp4OutPart.Bytes(rebuilt))
                runningOffset += rebuilt.size
            }
        }
        val allShifts = mdatShifts + moofShifts
        val shiftOk = Mp4BoxTreeSanitizer.shiftMoovOffsetsIfNeeded(moovBytes, mdatShifts) &&
            moofParts.all { Mp4OffsetAndQueryHelper.shiftMoofBaseOffsets(it, allShifts, Mp4BoxTreeSanitizer::parseChildBoxes) } &&
            mfraParts.all { Mp4OffsetAndQueryHelper.shiftMfraOffsets(it, moofShifts, Mp4BoxTreeSanitizer::parseChildBoxes) }
        return parts.takeIf { shiftOk }
    }

    /**
     * Streaming MP4 processor: `mdat` slices copy in 64 KiB chunks without loading full video frames into RAM.
     */
    fun applyVideoMetadata(file: File, config: CameraPrivacyConfig): Boolean {
        if (!file.isFile || file.length() < Mp4BoxTreeSanitizer.BOX_HEADER_SIZE) return false
        val topBoxes = scanTopBoxesFromFile(file) ?: return false
        val nonMdatBytes = readNonMdatBoxes(file, topBoxes) ?: return false
        val parts = assembleFileParts(topBoxes, nonMdatBytes, config) ?: return false

        val parent = file.parentFile ?: File(".")
        val tmp = runCatching { File.createTempFile("mb_mp4_", ".tmp", parent) }.getOrNull() ?: return false
        return runCatching {
            val chunkBuf = ByteArray(Mp4BoxTreeSanitizer.MDAT_COPY_CHUNK_BYTES)
            RandomAccessFile(file, "r").use { raf ->
                FileOutputStream(tmp).use { fos ->
                    parts.forEach { writePartToStream(raf, fos, it, chunkBuf) }
                    fos.flush()
                    fos.fd.sync()
                }
            }
            if (!tmp.isFile || tmp.length() <= 0L) {
                tmp.delete()
                false
            } else {
                moveFileAtomically(tmp, file)
            }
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

    fun extractMp4Location(input: ByteArray): String? =
        Mp4OffsetAndQueryHelper.extractLocation(
            input,
            Mp4BoxTreeSanitizer::parseChildBoxes,
            Mp4BoxTreeSanitizer::parseBlockedLocationKeyIndices,
        )

    fun extractMp4Location(file: File): String? {
        if (!file.isFile || file.length() < Mp4BoxTreeSanitizer.BOX_HEADER_SIZE) return null
        val fileLen = file.length()
        val headerBuf = ByteArray(Mp4BoxTreeSanitizer.EXTENDED_BOX_HEADER_SIZE)
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                var scanned = 0
                while (pos + Mp4BoxTreeSanitizer.BOX_HEADER_SIZE <= fileLen && scanned < Mp4BoxTreeSanitizer.MAX_BOX_SCAN_COUNT) {
                    scanned++
                    raf.seek(pos)
                    raf.readFully(headerBuf, 0, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE)
                    val box = Mp4BoxTreeSanitizer.decodeBoxHeader(headerBuf, pos, fileLen) { buf ->
                        raf.readFully(buf, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE, Mp4BoxTreeSanitizer.BOX_HEADER_SIZE)
                        true
                    } ?: return@use null
                    if (box.type == "moov" && box.totalSize <= Mp4BoxTreeSanitizer.MAX_METADATA_BOX_BYTES) {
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
